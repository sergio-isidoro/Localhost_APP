package com.example.server

import com.example.data.local.AppDatabase
import com.example.data.local.ServerRepository
import com.example.data.model.ServerDataRecord
import com.example.data.model.ServerInstance
import com.example.data.model.ServerSession
import com.example.data.model.ServerUser
import com.example.security.PasswordHasher
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.util.Locale
import java.util.UUID

import java.util.concurrent.ConcurrentHashMap

class LocalBackendHandler(
    private val repository: ServerRepository,
    private val siteStorage: SiteDataStorage = SiteDataStorage(null),
    private val database: AppDatabase? = null,
    private val allServersProvider: () -> List<ServerInstance> = { emptyList() },
    private val onDataChanged: ((folderKey: String, eventType: String, payloadJson: String) -> Unit)? = null
) {
    private val authFailureBuckets = ConcurrentHashMap<String, MutableList<Long>>()
    private val dummySalt = PasswordHasher.generateSalt()

    data class ApiResponse(
        val statusCode: Int,
        val statusText: String,
        val bodyJson: String,
        val extraHeaders: Map<String, String> = emptyMap(),
        val fileResource: ResolvedResource.FileResource? = null
    )

    fun resolveUsername(server: ServerInstance, headers: Map<String, String>): String? {
        val token = extractToken(headers) ?: return null
        return runCatching {
            if (server.folderUri.isBlank()) {
                runBlocking { repository.resolveSession(server.id, token)?.username }
            } else {
                ensureMigrated(server)
                resolveFolderSession(server, token)?.username
            }
        }.getOrNull()
    }

    fun createStorageBridge(server: ServerInstance): PythonStorageBridge = object : PythonStorageBridge {
        override fun list(collection: String): List<Map<String, Any?>> {
            if (server.folderUri.isBlank()) {
                return runBlocking { repository.getRecords(server.id, collection).map { recordToJvmMap(it) } }
            }
            ensureMigrated(server)
            return getFolderRecords(server, collection).map { recordToJvmMap(it) }
        }

        override fun get(collection: String, key: String): Map<String, Any?>? {
            if (server.folderUri.isBlank()) {
                return runBlocking { repository.getRecord(server.id, collection, key)?.let { recordToJvmMap(it) } }
            }
            ensureMigrated(server)
            return getFolderRecord(server, collection, key)?.let { recordToJvmMap(it) }
        }

        override fun save(collection: String, key: String?, data: Any?): Map<String, Any?> {
            val jsonStr = when (data) {
                is Map<*, *> -> JSONObject(data).toString()
                is List<*> -> JSONArray(data).toString()
                is String -> {
                    val trimmed = data.trim()
                    val isValidJson = (trimmed.startsWith("{") && runCatching { JSONObject(trimmed) }.isSuccess) ||
                        (trimmed.startsWith("[") && runCatching { JSONArray(trimmed) }.isSuccess)
                    if (isValidJson) trimmed else JSONObject().put("value", data).toString()
                }
                null -> "{}"
                else -> JSONObject().put("value", data).toString()
            }
            val rec = if (server.folderUri.isBlank()) {
                runBlocking { repository.upsertRecord(server.id, collection, key, jsonStr, ownerUsername = "python") }
            } else {
                ensureMigrated(server)
                upsertFolderRecord(server, collection, key, jsonStr, ownerUsername = "python")
            }
            return recordToJvmMap(rec)
        }

        override fun delete(collection: String, key: String): Boolean {
            if (server.folderUri.isBlank()) {
                return runBlocking { repository.deleteRecord(server.id, collection, key) }
            }
            ensureMigrated(server)
            return deleteFolderRecord(server, collection, key)
        }

        private fun recordToJvmMap(rec: ServerDataRecord): Map<String, Any?> = mapOf(
            "key" to rec.recordKey,
            "collection" to rec.collection,
            "owner" to rec.ownerUsername,
            "data" to parseJsonValueToJvm(rec.payloadJson),
            "createdAt" to rec.createdAt,
            "updatedAt" to rec.updatedAt
        )

        private fun parseJsonValueToJvm(raw: String): Any? {
            val trimmed = raw.trim()
            return when {
                trimmed.startsWith("{") -> runCatching { jsonObjToMap(JSONObject(trimmed)) }.getOrDefault(raw)
                trimmed.startsWith("[") -> runCatching { jsonArrToList(JSONArray(trimmed)) }.getOrDefault(raw)
                else -> raw
            }
        }

        private fun jsonObjToMap(obj: JSONObject): Map<String, Any?> {
            val map = linkedMapOf<String, Any?>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                map[k] = unwrapJson(obj.get(k))
            }
            return map
        }

        private fun jsonArrToList(arr: JSONArray): List<Any?> {
            return (0 until arr.length()).map { unwrapJson(arr.get(it)) }
        }

        private fun unwrapJson(v: Any?): Any? = when (v) {
            null, JSONObject.NULL -> null
            is JSONObject -> jsonObjToMap(v)
            is JSONArray -> jsonArrToList(v)
            is Int -> v.toLong()
            else -> v
        }
    }

    fun handle(
        server: ServerInstance,
        method: String,
        rawPath: String,
        headers: Map<String, String>,
        bodyBytes: ByteArray,
        clientIp: String = "unknown"
    ): ApiResponse = try {
        val cleanPath = rawPath.substringBefore('?').trimEnd('/').ifBlank { "/" }
        val rawSuffix = cleanPath.removePrefix("/_api")
        val rawSegments = rawSuffix.trim('/').split('/').filter { it.isNotEmpty() }
        val token = extractToken(headers)

        if (rawSegments.isEmpty()) {
            ApiResponse(
                200, "OK",
                JSONObject()
                    .put("ok", true)
                    .put("server", server.name)
                    .put(
                        "endpoints",
                        JSONArray(
                            listOf(
                                "POST /_api/auth/register",
                                "POST /_api/auth/login",
                                "GET /_api/auth/me",
                                "POST /_api/auth/logout",
                                "GET /_api/data",
                                "GET|POST|PUT|PATCH|DELETE /_api/data/{collection}",
                                "GET|PUT|PATCH|DELETE /_api/data/{collection}/{key}",
                                "GET /_api/files",
                                "PUT|GET|DELETE /_api/files/{name}"
                            )
                        )
                    )
                    .toString()
            )
        } else {
            val rootSegment = decodeSegment(rawSegments[0])
            when (rootSegment) {
                "auth" -> {
                    ensureMigrated(server)
                    val decodedSub = rawSegments.drop(1).map { decodeSegment(it) }
                    val bodyStr = bodyBytes.toString(Charsets.UTF_8).trim()
                    handleAuth(server, method, decodedSub, bodyStr, token, clientIp)
                }
                "data" -> {
                    ensureMigrated(server)
                    val decodedSub = rawSegments.drop(1).map { decodeSegment(it) }
                    val bodyStr = bodyBytes.toString(Charsets.UTF_8).trim()
                    handleData(server, method, decodedSub, bodyStr, token)
                }
                "files" -> {
                    ensureMigrated(server)
                    // Pass raw path remainder after `/_api/files` so strict validation catches encoded `..`, `%2F`, `\`
                    val rawFileRemainder = rawPath.substringBefore('?')
                        .removePrefix("/_api/files")
                    handleFiles(server, method, rawFileRemainder, headers, bodyBytes, token)
                }
                else -> jsonError(404, "Not Found", "Endpoint API desconhecido: $cleanPath")
            }
        }
    } catch (_: SiteStoragePermissionException) {
        ApiResponse(
            statusCode = 503,
            statusText = "Service Unavailable",
            bodyJson = """{"ok":false,"error":"storage"}"""
        )
    }

    // --- Section C: /_api/files ---

    fun isFileUploadRoute(rawPath: String): Boolean {
        val clean = rawPath.substringBefore('?')
        return clean.startsWith("/_api/files/") && clean.length > "/_api/files/".length
    }

    fun handlePutFileStream(
        server: ServerInstance,
        rawPath: String,
        headers: Map<String, String>,
        expectedContentLength: Long?,
        isChunked: Boolean,
        streamBodyTo: (java.io.OutputStream, Long) -> Long
    ): ApiResponse {
        return try {
            ensureMigrated(server)
            val token = extractToken(headers)
            val session = token?.let { resolveFolderSession(server, it) }
                ?: return jsonError(401, "Unauthorized", "Sessão inválida ou expirada.")
            val rawRemainder = rawPath.substringBefore('?').removePrefix("/_api/files")
            val trimmedRemainder = rawRemainder.removePrefix("/")
            val validatedSegments = validateUploadedFilePath(trimmedRemainder)
                ?: return ApiResponse(400, "Bad Request", """{"ok":false,"error":"bad_name"}""")

            if (!isChunked && expectedContentLength != null && expectedContentLength > MAX_UPLOAD_FILE_BYTES.toLong()) {
                return ApiResponse(413, "Payload Too Large", """{"ok":false,"error":"too_big"}""")
            }

            val owner = sanitizeOwnerSegment(session.username)
            val normalizedName = validatedSegments.joinToString("/")
            val fileRelPath = listOf("files", owner) + validatedSegments
            val metaRelPath = listOf("files", owner) + validatedSegments.dropLast(1) + "${validatedSegments.last()}${SiteDataStorage.META_SUFFIX}"
            val contentType = headers["content-type"]
                ?.substringBefore(';')
                ?.trim()
                ?.takeIf { it.isNotBlank() && it.length <= 120 }
                ?: MimeTypes.fromFilename(validatedSegments.last())
            val now = System.currentTimeMillis()

            val sizeBytes = siteStorage.withFolderLock(server.folderUri) {
                val written = siteStorage.writeStreamAtomic(server, fileRelPath, contentType) { out ->
                    streamBodyTo(out, MAX_UPLOAD_FILE_BYTES.toLong())
                }
                val metaJson = JSONObject()
                    .put("type", contentType)
                    .put("size", written)
                    .put("updated", now)
                    .toString()
                siteStorage.writeTextAtomic(server, metaRelPath, metaJson, "application/json")
                siteStorage.notifyChanged()
                emitSseEvent(server, "file_updated", JSONObject().put("name", normalizedName).put("size", written).toString())
                written
            }

            ApiResponse(
                statusCode = 200,
                statusText = "OK",
                bodyJson = JSONObject()
                    .put("ok", true)
                    .put("name", normalizedName)
                    .put("size", sizeBytes)
                    .put("type", contentType)
                    .put("updated", now)
                    .toString()
            )
        } catch (aborted: StreamAbortedException) {
            when (aborted.reason) {
                "too_big" -> ApiResponse(413, "Payload Too Large", """{"ok":false,"error":"too_big"}""")
                else -> ApiResponse(400, "Bad Request", """{"ok":false,"error":"bad_request"}""")
            }
        } catch (_: SiteStoragePermissionException) {
            ApiResponse(
                statusCode = 503,
                statusText = "Service Unavailable",
                bodyJson = """{"ok":false,"error":"storage"}"""
            )
        }
    }

    private fun handleFiles(
        server: ServerInstance,
        method: String,
        rawRemainder: String,
        headers: Map<String, String>,
        bodyBytes: ByteArray,
        token: String?
    ): ApiResponse {
        val session = token?.let { resolveFolderSession(server, it) }
            ?: return jsonError(401, "Unauthorized", "Sessão inválida ou expirada.")

        val owner = sanitizeOwnerSegment(session.username)
        val trimmedRemainder = rawRemainder.removePrefix("/")

        // List files: GET /_api/files or GET /_api/files/
        if (trimmedRemainder.isEmpty()) {
            if (method != "GET" && method != "HEAD") {
                return jsonError(405, "Method Not Allowed", "Use GET.")
            }
            val files = siteStorage.withFolderLock(server.folderUri) {
                siteStorage.listUploadedFilesForUser(server, owner)
            }
            val arr = JSONArray()
            for (f in files) {
                arr.put(
                    JSONObject()
                        .put("name", f.relativeName)
                        .put("size", f.sizeBytes)
                        .put("type", f.mimeType)
                        .put("updated", f.updated)
                )
            }
            return ApiResponse(
                statusCode = 200,
                statusText = "OK",
                bodyJson = JSONObject().put("ok", true).put("files", arr).toString()
            )
        }

        val validatedSegments = validateUploadedFilePath(trimmedRemainder)
            ?: return ApiResponse(400, "Bad Request", """{"ok":false,"error":"bad_name"}""")

        val normalizedName = validatedSegments.joinToString("/")
        val fileRelPath = listOf("files", owner) + validatedSegments
        val metaRelPath = listOf("files", owner) + validatedSegments.dropLast(1) + "${validatedSegments.last()}${SiteDataStorage.META_SUFFIX}"

        return when (method) {
            "PUT" -> {
                if (bodyBytes.size > MAX_UPLOAD_FILE_BYTES) {
                    return ApiResponse(413, "Payload Too Large", """{"ok":false,"error":"too_big"}""")
                }
                val contentType = headers["content-type"]
                    ?.substringBefore(';')
                    ?.trim()
                    ?.takeIf { it.isNotBlank() && it.length <= 120 }
                    ?: MimeTypes.fromFilename(validatedSegments.last())
                val now = System.currentTimeMillis()
                val sizeBytes = bodyBytes.size.toLong()
                val metaJson = JSONObject()
                    .put("type", contentType)
                    .put("size", sizeBytes)
                    .put("updated", now)
                    .toString()

                siteStorage.withFolderLock(server.folderUri) {
                    siteStorage.writeBytesAtomic(server, fileRelPath, bodyBytes, contentType)
                    siteStorage.writeTextAtomic(server, metaRelPath, metaJson, "application/json")
                    siteStorage.notifyChanged()
                }
                emitSseEvent(server, "file_updated", JSONObject().put("name", normalizedName).put("size", sizeBytes).toString())

                ApiResponse(
                    statusCode = 200,
                    statusText = "OK",
                    bodyJson = JSONObject()
                        .put("ok", true)
                        .put("name", normalizedName)
                        .put("size", sizeBytes)
                        .put("type", contentType)
                        .put("updated", now)
                        .toString()
                )
            }

            "GET", "HEAD" -> {
                val resource = siteStorage.withFolderLock(server.folderUri) {
                    val metaObj = siteStorage.readTextAtomic(server, metaRelPath)
                        ?.let { runCatching { JSONObject(it) }.getOrNull() }
                    val mime = metaObj?.optString("type")?.takeIf { it.isNotBlank() }
                        ?: MimeTypes.fromFilename(validatedSegments.last())
                    siteStorage.openFileResourceAtomic(server, fileRelPath, mime)
                } ?: return jsonError(404, "Not Found", "Ficheiro não encontrado.")

                ApiResponse(
                    statusCode = 200,
                    statusText = "OK",
                    bodyJson = "",
                    fileResource = resource
                )
            }

            "DELETE" -> {
                siteStorage.withFolderLock(server.folderUri) {
                    val d1 = siteStorage.deleteFile(server, fileRelPath)
                    val d2 = siteStorage.deleteFile(server, metaRelPath)
                    if (d1 || d2) {
                        siteStorage.notifyChanged()
                        emitSseEvent(server, "file_deleted", JSONObject().put("name", normalizedName).toString())
                    }
                }
                ApiResponse(
                    statusCode = 200,
                    statusText = "OK",
                    bodyJson = JSONObject().put("ok", true).toString()
                )
            }

            else -> jsonError(405, "Method Not Allowed", "Método não suportado.")
        }
    }

    // --- /_api/auth ---

    private fun handleAuth(
        server: ServerInstance,
        method: String,
        subSegments: List<String>,
        bodyStr: String,
        token: String?,
        clientIp: String = "unknown"
    ): ApiResponse {
        val action = subSegments.firstOrNull() ?: return jsonError(404, "Not Found", "Ação auth não especificada.")
        return when (action) {
            "register" -> {
                if (method != "POST") return jsonError(405, "Method Not Allowed", "Use POST.")
                val now = System.currentTimeMillis()
                if (isAuthRateLimited(clientIp, now)) {
                    return jsonError(429, "Too Many Requests", "Demasiadas tentativas. Tente novamente mais tarde.")
                }
                val json = parseJsonObject(bodyStr)
                    ?: return jsonError(400, "Bad Request", "JSON inválido.")
                val username = json.optString("username", "")
                    .ifBlank { json.optString("user", "") }
                    .ifBlank { json.optString("email", "") }
                val password = json.optString("password", "")
                val displayName = json.optString("displayName", json.optString("name", ""))
                val regResult = createFolderUser(
                    server = server,
                    rawUsername = username,
                    password = password,
                    displayName = displayName
                )
                regResult.fold(
                    onSuccess = {
                        val authRes = authenticateFolderUser(server, username, password)
                        val (user, session) = authRes.getOrThrow()
                        val payload = JSONObject()
                            .put("ok", true)
                            .put("token", session.token)
                            .put("expiresAt", session.expiresAt)
                            .put("user", userToJson(user))
                        ApiResponse(
                            statusCode = 201,
                            statusText = "Created",
                            bodyJson = payload.toString(),
                            extraHeaders = mapOf(
                                "Set-Cookie" to "lh_session=${session.token}; Path=/; HttpOnly; SameSite=Lax"
                            )
                        )
                    },
                    onFailure = { err ->
                        recordAuthFailure(clientIp, now)
                        val code = if (err is IllegalStateException) 409 else 400
                        val text = if (code == 409) "Conflict" else "Bad Request"
                        jsonError(code, text, err.message ?: "Erro ao registar utilizador.")
                    }
                )
            }

            "login" -> {
                if (method != "POST") return jsonError(405, "Method Not Allowed", "Use POST.")
                val now = System.currentTimeMillis()
                if (isAuthRateLimited(clientIp, now)) {
                    return jsonError(429, "Too Many Requests", "Demasiadas tentativas. Tente novamente mais tarde.")
                }
                val json = parseJsonObject(bodyStr)
                    ?: return jsonError(400, "Bad Request", "JSON inválido.")
                val username = json.optString("username", "")
                    .ifBlank { json.optString("user", "") }
                    .ifBlank { json.optString("email", "") }
                val password = json.optString("password", "")
                authenticateFolderUser(server, username, password).fold(
                    onSuccess = { (user, session) ->
                        val payload = JSONObject()
                            .put("ok", true)
                            .put("token", session.token)
                            .put("expiresAt", session.expiresAt)
                            .put("user", userToJson(user))
                        ApiResponse(
                            statusCode = 200,
                            statusText = "OK",
                            bodyJson = payload.toString(),
                            extraHeaders = mapOf(
                                "Set-Cookie" to "lh_session=${session.token}; Path=/; HttpOnly; SameSite=Lax"
                            )
                        )
                    },
                    onFailure = { err ->
                        recordAuthFailure(clientIp, now)
                        jsonError(401, "Unauthorized", err.message ?: "Credenciais inválidas.")
                    }
                )
            }

            "me" -> {
                if (method != "GET") return jsonError(405, "Method Not Allowed", "Use GET.")
                val session = token?.let { resolveFolderSession(server, it) }
                    ?: return jsonError(401, "Unauthorized", "Sessão inválida ou expirada.")
                val payload = JSONObject()
                    .put("ok", true)
                    .put("authenticated", true)
                    .put(
                        "user",
                        JSONObject()
                            .put("username", session.username)
                            .put("displayName", session.displayName)
                            .put("role", session.role)
                    )
                    .put("expiresAt", session.expiresAt)
                ApiResponse(200, "OK", payload.toString())
            }

            "logout" -> {
                if (method != "POST") return jsonError(405, "Method Not Allowed", "Use POST.")
                if (!token.isNullOrBlank()) logoutFolderSession(server, token)
                ApiResponse(
                    statusCode = 200,
                    statusText = "OK",
                    bodyJson = JSONObject().put("ok", true).toString(),
                    extraHeaders = mapOf(
                        "Set-Cookie" to "lh_session=; Path=/; Max-Age=0; HttpOnly; SameSite=Lax"
                    )
                )
            }

            else -> jsonError(404, "Not Found", "Rota auth desconhecida.")
        }
    }

    // --- /_api/data ---

    private fun handleData(
        server: ServerInstance,
        method: String,
        subSegments: List<String>,
        bodyStr: String,
        token: String?
    ): ApiResponse {
        val activeSession = token?.let { resolveFolderSession(server, it) }
        if (server.requireAuthForDataApi && activeSession == null) {
            return jsonError(401, "Unauthorized", "Autenticação obrigatória para aceder a /_api/data.")
        }

        fun canModifyRecord(existingOwner: String?): Boolean {
            if (!server.requireAuthForDataApi) return true
            val session = activeSession ?: return false
            if (existingOwner.isNullOrBlank()) return true
            return existingOwner.equals(session.username, ignoreCase = true) ||
                session.role.equals("admin", ignoreCase = true)
        }

        if (subSegments.isEmpty()) {
            if (method != "GET") return jsonError(405, "Method Not Allowed", "Use GET.")
            val cols = listFolderCollections(server)
            val arr = JSONArray()
            cols.forEach { (name, count) ->
                arr.put(JSONObject().put("collection", name).put("count", count))
            }
            return ApiResponse(200, "OK", JSONObject().put("ok", true).put("collections", arr).toString())
        }

        val collection = subSegments[0]
        val key = subSegments.getOrNull(1)

        if (key == null) {
            return when (method) {
                "GET" -> {
                    val records = getFolderRecords(server, collection)
                    val arr = JSONArray()
                    records.forEach { arr.put(recordToJson(it)) }
                    ApiResponse(
                        200, "OK",
                        JSONObject()
                            .put("ok", true)
                            .put("collection", normalizeCollection(collection))
                            .put("count", records.size)
                            .put("items", arr)
                            .toString()
                    )
                }

                "POST" -> {
                    if (bodyStr.isBlank()) return jsonError(400, "Bad Request", "Corpo JSON obrigatório.")
                    val parsedObj = parseJsonObject(bodyStr)
                    val explicitKey = parsedObj?.optString("key", "")?.takeIf { it.isNotBlank() }
                        ?: parsedObj?.optString("id", "")?.takeIf { it.isNotBlank() }
                    val payloadToStore = extractPayloadToStore(parsedObj, bodyStr)
                    val saved = upsertFolderRecord(
                        server = server,
                        collection = collection,
                        recordKey = explicitKey,
                        payloadJson = payloadToStore,
                        ownerUsername = activeSession?.username
                    )
                    ApiResponse(
                        201, "Created",
                        JSONObject().put("ok", true).put("item", recordToJson(saved)).toString()
                    )
                }

                "PUT", "PATCH" -> {
                    if (bodyStr.isBlank()) return jsonError(400, "Bad Request", "Corpo JSON obrigatório.")
                    val parsedObj = parseJsonObject(bodyStr)
                    val targetKey = parsedObj?.optString("key", "")?.takeIf { it.isNotBlank() }
                        ?: parsedObj?.optString("id", "")?.takeIf { it.isNotBlank() }
                        ?: activeSession?.username
                        ?: "default"
                    val existingRec = getFolderRecord(server, collection, targetKey)
                    if (existingRec != null && !canModifyRecord(existingRec.ownerUsername)) {
                        return jsonError(403, "Forbidden", "Sem permissão para alterar este registo.")
                    }
                    val rawPayload = extractPayloadToStore(parsedObj, bodyStr)
                    val finalPayload = if (method == "PATCH") {
                        mergePatchPayload(
                            existingPayload = existingRec?.payloadJson,
                            incomingPayload = rawPayload
                        )
                    } else {
                        rawPayload
                    }
                    val saved = upsertFolderRecord(
                        server = server,
                        collection = collection,
                        recordKey = targetKey,
                        payloadJson = finalPayload,
                        ownerUsername = activeSession?.username
                    )
                    ApiResponse(
                        200, "OK",
                        JSONObject().put("ok", true).put("item", recordToJson(saved)).toString()
                    )
                }

                "DELETE" -> {
                    if (server.requireAuthForDataApi && activeSession != null) {
                        val isAdmin = activeSession.role.equals("admin", ignoreCase = true)
                        if (!isAdmin) {
                            val records = getFolderRecords(server, collection)
                            val hasForeign = records.any {
                                !it.ownerUsername.isNullOrBlank() &&
                                    !it.ownerUsername.equals(activeSession.username, ignoreCase = true)
                            }
                            if (hasForeign) {
                                return jsonError(403, "Forbidden", "Apenas administradores podem apagar registos de outros utilizadores.")
                            }
                        }
                    }
                    deleteFolderCollection(server, collection)
                    ApiResponse(
                        200,
                        "OK",
                        JSONObject().put("ok", true).put("cleared", normalizeCollection(collection)).toString()
                    )
                }

                else -> jsonError(405, "Method Not Allowed", "Método não suportado nesta coleção.")
            }
        } else {
            return when (method) {
                "GET" -> {
                    val rec = getFolderRecord(server, collection, key)
                        ?: return jsonError(404, "Not Found", "Registo '$key' não encontrado.")
                    ApiResponse(200, "OK", JSONObject().put("ok", true).put("item", recordToJson(rec)).toString())
                }

                "PUT", "PATCH", "POST" -> {
                    if (bodyStr.isBlank()) return jsonError(400, "Bad Request", "Corpo JSON obrigatório.")
                    val existingRec = getFolderRecord(server, collection, key)
                    if (existingRec != null && !canModifyRecord(existingRec.ownerUsername)) {
                        return jsonError(403, "Forbidden", "Sem permissão para alterar este registo.")
                    }
                    val finalPayload = if (method == "PATCH") {
                        mergePatchPayload(
                            existingPayload = existingRec?.payloadJson,
                            incomingPayload = bodyStr
                        )
                    } else {
                        bodyStr
                    }
                    val saved = upsertFolderRecord(
                        server = server,
                        collection = collection,
                        recordKey = key,
                        payloadJson = finalPayload,
                        ownerUsername = activeSession?.username
                    )
                    ApiResponse(200, "OK", JSONObject().put("ok", true).put("item", recordToJson(saved)).toString())
                }

                "DELETE" -> {
                    val existingRec = getFolderRecord(server, collection, key)
                        ?: return jsonError(404, "Not Found", "Registo '$key' não encontrado.")
                    if (!canModifyRecord(existingRec.ownerUsername)) {
                        return jsonError(403, "Forbidden", "Sem permissão para apagar este registo.")
                    }
                    val deleted = deleteFolderRecord(server, collection, key)
                    if (!deleted) return jsonError(404, "Not Found", "Registo '$key' não encontrado.")
                    ApiResponse(200, "OK", JSONObject().put("ok", true).put("deleted", key).toString())
                }

                else -> jsonError(405, "Method Not Allowed", "Método não suportado.")
            }
        }
    }

    // --- Folder-Backed Backend Operations (<site>/localhost-data/backend/) ---

    private fun ensureMigrated(server: ServerInstance) {
        if (server.folderUri.isBlank()) return
        val servers = allServersProvider().ifEmpty { listOf(server) }
        siteStorage.ensureBackendMigrated(server, database, servers)
    }

    private fun createFolderUser(
        server: ServerInstance,
        rawUsername: String,
        password: String,
        displayName: String = "",
        role: String = "user",
        overwriteIfExists: Boolean = false
    ): Result<ServerUser> {
        val username = rawUsername.trim().lowercase(Locale.US)
        if (username.length < 2) {
            return Result.failure(IllegalArgumentException("O utilizador deve ter pelo menos 2 caracteres."))
        }
        if (password.length < 4) {
            return Result.failure(IllegalArgumentException("A palavra-passe deve ter pelo menos 4 caracteres."))
        }
        val salt = PasswordHasher.generateSalt()
        val hash = PasswordHasher.hashPassword(password, salt)

        return siteStorage.withFolderLock(server.folderUri) {
            val usersObj = siteStorage.readCachedJsonObject(server, BACKEND_USERS_PATH)
            val existingObj = usersObj.optJSONObject(username)
            if (existingObj != null && !overwriteIfExists) {
                return@withFolderLock Result.failure(
                    IllegalStateException("Utilizador '$username' já existe neste servidor.")
                )
            }
            val now = System.currentTimeMillis()
            val createdAt = existingObj?.optLong("createdAt", now) ?: now
            val lastLoginAt = if (existingObj != null && !existingObj.isNull("lastLoginAt")) {
                existingObj.optLong("lastLoginAt")
            } else null
            val user = ServerUser(
                serverId = server.id,
                username = username,
                displayName = displayName.trim().ifBlank { username },
                role = role.trim().ifBlank { "user" },
                passwordSalt = salt,
                passwordHash = hash,
                createdAt = createdAt,
                lastLoginAt = lastLoginAt
            )
            usersObj.put(username, serverUserToJson(user))
            siteStorage.writeCachedJsonObject(server, BACKEND_USERS_PATH, usersObj)
            Result.success(user)
        }
    }

    private fun authenticateFolderUser(
        server: ServerInstance,
        rawUsername: String,
        password: String
    ): Result<Pair<ServerUser, ServerSession>> {
        val username = rawUsername.trim().lowercase(Locale.US)
        val user = siteStorage.withFolderLock(server.folderUri) {
            val usersObj = siteStorage.readCachedJsonObject(server, BACKEND_USERS_PATH)
            parseServerUser(server.id, username, usersObj.optJSONObject(username))
        } ?: run {
            // Equalize CPU time to mitigate username enumeration timing attacks
            PasswordHasher.hashPassword(password.take(128), dummySalt)
            return Result.failure(IllegalArgumentException("Credenciais inválidas."))
        }

        if (!PasswordHasher.verifyPassword(password, user.passwordSalt, user.passwordHash)) {
            return Result.failure(IllegalArgumentException("Credenciais inválidas."))
        }

        val now = System.currentTimeMillis()
        val session = ServerSession(
            token = PasswordHasher.generateSessionToken(),
            serverId = server.id,
            username = user.username,
            displayName = user.displayName,
            role = user.role,
            createdAt = now,
            expiresAt = now + SESSION_TTL_MS
        )
        val tokenHash = PasswordHasher.sha256Hex(session.token)

        siteStorage.withFolderLock(server.folderUri) {
            val usersObj = siteStorage.readCachedJsonObject(server, BACKEND_USERS_PATH)
            val uObj = usersObj.optJSONObject(username)
            if (uObj != null) {
                uObj.put("lastLoginAt", now)
                usersObj.put(username, uObj)
                siteStorage.writeCachedJsonObject(server, BACKEND_USERS_PATH, usersObj)
            }

            val sessionsObj = siteStorage.readCachedJsonObject(server, BACKEND_SESSIONS_PATH)
            pruneExpiredBackendSessions(sessionsObj, now)
            sessionsObj.put(
                tokenHash,
                JSONObject()
                    .put("username", session.username)
                    .put("displayName", session.displayName)
                    .put("role", session.role)
                    .put("createdAt", session.createdAt)
                    .put("expiresAt", session.expiresAt)
                    .put("hashed", true)
            )
            siteStorage.writeCachedJsonObject(server, BACKEND_SESSIONS_PATH, sessionsObj)
        }

        return Result.success(user.copy(lastLoginAt = now) to session)
    }

    private fun resolveFolderSession(server: ServerInstance, token: String): ServerSession? {
        if (token.isBlank()) return null
        val now = System.currentTimeMillis()
        val tokenHash = PasswordHasher.sha256Hex(token)
        return siteStorage.withFolderLock(server.folderUri) {
            val sessionsObj = siteStorage.readCachedJsonObject(server, BACKEND_SESSIONS_PATH)
            val matchedKey = when {
                sessionsObj.has(tokenHash) -> tokenHash
                sessionsObj.has(token) -> token
                else -> return@withFolderLock null
            }
            val sObj = sessionsObj.optJSONObject(matchedKey) ?: return@withFolderLock null
            val expiresAt = sObj.optLong("expiresAt", 0L)
            if (expiresAt <= now) {
                sessionsObj.remove(matchedKey)
                siteStorage.writeCachedJsonObject(server, BACKEND_SESSIONS_PATH, sessionsObj)
                return@withFolderLock null
            }
            ServerSession(
                token = matchedKey,
                serverId = server.id,
                username = sObj.optString("username", ""),
                displayName = sObj.optString("displayName", ""),
                role = sObj.optString("role", "user"),
                createdAt = sObj.optLong("createdAt", 0L),
                expiresAt = expiresAt
            )
        }
    }

    private fun logoutFolderSession(server: ServerInstance, token: String) {
        val tokenHash = PasswordHasher.sha256Hex(token)
        siteStorage.withFolderLock(server.folderUri) {
            val sessionsObj = siteStorage.readCachedJsonObject(server, BACKEND_SESSIONS_PATH)
            val removedHashed = sessionsObj.remove(tokenHash) != null
            val removedLegacy = sessionsObj.remove(token) != null
            if (removedHashed || removedLegacy) {
                siteStorage.writeCachedJsonObject(server, BACKEND_SESSIONS_PATH, sessionsObj)
            }
        }
    }

    private fun listFolderCollections(server: ServerInstance): List<Pair<String, Int>> {
        return siteStorage.withFolderLock(server.folderUri) {
            siteStorage.listBackendCollections(server).map { col ->
                val obj = readCollectionJson(server, col)
                col to obj.length()
            }
        }
    }

    private fun getFolderRecords(server: ServerInstance, collection: String): List<ServerDataRecord> {
        val cleanCol = normalizeCollection(collection)
        return siteStorage.withFolderLock(server.folderUri) {
            val colObj = readCollectionJson(server, cleanCol)
            val out = mutableListOf<ServerDataRecord>()
            val keys = colObj.keys()
            while (keys.hasNext()) {
                val recKey = keys.next()
                val item = colObj.optJSONObject(recKey) ?: continue
                out.add(parseCollectionRecord(server.id, cleanCol, recKey, item))
            }
            out.sortedByDescending { it.updatedAt }
        }
    }

    private fun getFolderRecord(server: ServerInstance, collection: String, key: String): ServerDataRecord? {
        val cleanCol = normalizeCollection(collection)
        val cleanKey = key.trim()
        return siteStorage.withFolderLock(server.folderUri) {
            val colObj = readCollectionJson(server, cleanCol)
            val item = colObj.optJSONObject(cleanKey) ?: return@withFolderLock null
            parseCollectionRecord(server.id, cleanCol, cleanKey, item)
        }
    }

    private fun upsertFolderRecord(
        server: ServerInstance,
        collection: String,
        recordKey: String?,
        payloadJson: String,
        ownerUsername: String? = null
    ): ServerDataRecord {
        val cleanCol = normalizeCollection(collection)
        val cleanKey = recordKey?.trim()?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString().take(12)
        val now = System.currentTimeMillis()
        return siteStorage.withFolderLock(server.folderUri) {
            val colObj = readCollectionJson(server, cleanCol)
            val existing = colObj.optJSONObject(cleanKey)
            val existingOwner = if (existing != null && !existing.isNull("owner")) {
                existing.optString("owner").takeIf { it.isNotBlank() }
            } else null
            val createdAt = existing?.optLong("createdAt", now) ?: now
            val finalOwner = ownerUsername ?: existingOwner

            val payloadAny: Any = runCatching { JSONObject(payloadJson) }.getOrNull()
                ?: runCatching { JSONArray(payloadJson) }.getOrNull()
                ?: payloadJson

            colObj.put(
                cleanKey,
                JSONObject()
                    .put("owner", finalOwner ?: JSONObject.NULL)
                    .put("payload", payloadAny)
                    .put("createdAt", createdAt)
                    .put("updatedAt", now)
            )
            siteStorage.writeTextAtomic(
                server,
                listOf("backend", "collections", "$cleanCol.json"),
                colObj.toString(),
                "application/json"
            )
            siteStorage.notifyChanged()
            emitSseEvent(
                server,
                "data_updated",
                JSONObject().put("collection", cleanCol).put("key", cleanKey).toString()
            )
            ServerDataRecord(
                serverId = server.id,
                collection = cleanCol,
                recordKey = cleanKey,
                ownerUsername = finalOwner,
                payloadJson = payloadJson,
                createdAt = createdAt,
                updatedAt = now
            )
        }
    }

    private fun deleteFolderRecord(server: ServerInstance, collection: String, key: String): Boolean {
        val cleanCol = normalizeCollection(collection)
        val cleanKey = key.trim()
        return siteStorage.withFolderLock(server.folderUri) {
            val colObj = readCollectionJson(server, cleanCol)
            if (!colObj.has(cleanKey)) return@withFolderLock false
            colObj.remove(cleanKey)
            if (colObj.length() == 0) {
                siteStorage.deleteFile(server, listOf("backend", "collections", "$cleanCol.json"))
            } else {
                siteStorage.writeTextAtomic(
                    server,
                    listOf("backend", "collections", "$cleanCol.json"),
                    colObj.toString(),
                    "application/json"
                )
            }
            siteStorage.notifyChanged()
            emitSseEvent(
                server,
                "data_deleted",
                JSONObject().put("collection", cleanCol).put("key", cleanKey).toString()
            )
            true
        }
    }

    private fun deleteFolderCollection(server: ServerInstance, collection: String) {
        val cleanCol = normalizeCollection(collection)
        siteStorage.withFolderLock(server.folderUri) {
            if (siteStorage.deleteFile(server, listOf("backend", "collections", "$cleanCol.json"))) {
                siteStorage.notifyChanged()
                emitSseEvent(
                    server,
                    "collection_cleared",
                    JSONObject().put("collection", cleanCol).toString()
                )
            }
        }
    }

    private fun readCollectionJson(server: ServerInstance, cleanCol: String): JSONObject {
        val raw = siteStorage.readTextAtomic(server, listOf("backend", "collections", "$cleanCol.json"))
            ?: return JSONObject()
        return runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
    }

    private fun parseCollectionRecord(
        serverId: String,
        collection: String,
        recordKey: String,
        item: JSONObject
    ): ServerDataRecord {
        val payloadRaw = item.opt("payload")
        val payloadJson = when (payloadRaw) {
            is JSONObject -> payloadRaw.toString()
            is JSONArray -> payloadRaw.toString()
            null, JSONObject.NULL -> "{}"
            else -> payloadRaw.toString()
        }
        val owner = if (item.isNull("owner")) null else item.optString("owner").takeIf { it.isNotBlank() }
        return ServerDataRecord(
            serverId = serverId,
            collection = collection,
            recordKey = recordKey,
            ownerUsername = owner,
            payloadJson = payloadJson,
            createdAt = item.optLong("createdAt", 0L),
            updatedAt = item.optLong("updatedAt", 0L)
        )
    }

    private fun serverUserToJson(user: ServerUser): JSONObject = JSONObject()
        .put("username", user.username)
        .put("displayName", user.displayName)
        .put("role", user.role)
        .put("passwordSalt", user.passwordSalt)
        .put("passwordHash", user.passwordHash)
        .put("createdAt", user.createdAt)
        .put("lastLoginAt", user.lastLoginAt ?: JSONObject.NULL)

    private fun parseServerUser(serverId: String, username: String, obj: JSONObject?): ServerUser? {
        obj ?: return null
        return ServerUser(
            serverId = serverId,
            username = username,
            displayName = obj.optString("displayName", username),
            role = obj.optString("role", "user"),
            passwordSalt = obj.optString("passwordSalt", ""),
            passwordHash = obj.optString("passwordHash", ""),
            createdAt = obj.optLong("createdAt", 0L),
            lastLoginAt = if (obj.isNull("lastLoginAt")) null else obj.optLong("lastLoginAt")
        )
    }

    private fun emitSseEvent(server: ServerInstance, eventType: String, payloadJson: String) {
        val cb = onDataChanged ?: return
        val folderKey = siteStorage.normalizeFolderKey(server.folderUri)
        if (folderKey.isNotBlank()) {
            runCatching { cb(folderKey, eventType, payloadJson) }
        }
    }

    private fun isAuthRateLimited(clientIp: String, nowMs: Long): Boolean {
        val bucket = authFailureBuckets[clientIp] ?: return false
        synchronized(bucket) {
            bucket.removeAll { (nowMs - it) > AUTH_RATE_WINDOW_MS }
            return bucket.size >= AUTH_MAX_FAILURES
        }
    }

    private fun recordAuthFailure(clientIp: String, nowMs: Long) {
        val bucket = authFailureBuckets.getOrPut(clientIp) { mutableListOf() }
        synchronized(bucket) {
            bucket.removeAll { (nowMs - it) > AUTH_RATE_WINDOW_MS }
            bucket.add(nowMs)
        }
    }

    private fun pruneExpiredBackendSessions(sessionsObj: JSONObject, now: Long) {
        val expired = mutableListOf<String>()
        val iter = sessionsObj.keys()
        while (iter.hasNext()) {
            val key = iter.next()
            val s = sessionsObj.optJSONObject(key) ?: continue
            if (s.optLong("expiresAt", 0L) <= now) {
                expired.add(key)
            }
        }
        expired.forEach { sessionsObj.remove(it) }
    }

    private fun normalizeCollection(raw: String): String {
        return raw.trim()
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9_-]"), "_")
            .ifBlank { "default" }
    }

    private fun sanitizeOwnerSegment(username: String): String {
        val clean = username.trim().lowercase(Locale.US)
            .replace(Regex("[^a-z0-9._-]"), "_")
            .trimStart('.')
        return clean.ifBlank { "public" }
    }

    private fun decodeSegment(raw: String): String =
        runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)

    private fun extractPayloadToStore(parsedObj: JSONObject?, bodyStr: String): String {
        if (parsedObj == null || !parsedObj.has("data")) return bodyStr
        val isWrapped = (parsedObj.length() == 1) ||
            (parsedObj.length() == 2 && (parsedObj.has("key") || parsedObj.has("id")))
        return if (isWrapped) parsedObj.get("data").toString() else bodyStr
    }

    private fun mergePatchPayload(existingPayload: String?, incomingPayload: String): String {
        val existingObj = existingPayload?.let { parseJsonObject(it) } ?: return incomingPayload
        val incomingObj = parseJsonObject(incomingPayload) ?: return incomingPayload
        val merged = JSONObject(existingObj.toString())
        val keys = incomingObj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            merged.put(k, incomingObj.get(k))
        }
        return merged.toString()
    }

    private fun extractToken(headers: Map<String, String>): String? {
        val auth = headers["authorization"]
        if (!auth.isNullOrBlank() && auth.startsWith("Bearer ", ignoreCase = true)) {
            return auth.substring(7).trim().takeIf { it.isNotBlank() }
        }
        val cookieHeader = headers["cookie"] ?: return null
        return cookieHeader.split(';')
            .map { it.trim() }
            .firstOrNull { it.startsWith("lh_session=") }
            ?.substringAfter("lh_session=")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
    }

    private fun parseJsonObject(raw: String): JSONObject? =
        runCatching { JSONObject(raw) }.getOrNull()

    private fun userToJson(user: ServerUser): JSONObject = JSONObject()
        .put("username", user.username)
        .put("displayName", user.displayName)
        .put("role", user.role)
        .put("createdAt", user.createdAt)
        .put("lastLoginAt", user.lastLoginAt)

    private fun recordToJson(record: ServerDataRecord): JSONObject {
        val dataValue: Any = runCatching { JSONObject(record.payloadJson) }.getOrNull()
            ?: runCatching { JSONArray(record.payloadJson) }.getOrNull()
            ?: record.payloadJson
        return JSONObject()
            .put("key", record.recordKey)
            .put("collection", record.collection)
            .put("owner", record.ownerUsername ?: JSONObject.NULL)
            .put("data", dataValue)
            .put("createdAt", record.createdAt)
            .put("updatedAt", record.updatedAt)
    }

    private fun jsonError(statusCode: Int, statusText: String, message: String): ApiResponse {
        return ApiResponse(
            statusCode = statusCode,
            statusText = statusText,
            bodyJson = JSONObject().put("ok", false).put("error", message).toString()
        )
    }

    companion object {
        private val BACKEND_USERS_PATH = listOf("backend", "users.json")
        private val BACKEND_SESSIONS_PATH = listOf("backend", "sessions.json")
        private const val SESSION_TTL_MS = 7L * 24L * 60L * 60L * 1000L
        private const val AUTH_RATE_WINDOW_MS = 15L * 60L * 1000L
        private const val AUTH_MAX_FAILURES = 10
        const val MAX_UPLOAD_FILE_BYTES = 50 * 1024 * 1024
        private const val MAX_FILE_NAME_LENGTH = 120
        private val FILE_SEGMENT_REGEX = Regex("^[A-Za-z0-9._-]+$")

        /**
         * Strictly validates `<name>` for `/_api/files/<name>`:
         * - Only `[A-Za-z0-9._-]` per segment
         * - Up to 2 subfolders (1..3 segments total)
         * - No `..`, `\`, `:`, null byte, empty segments, or segments starting with `.`
         * - Total length <= 120 characters
         */
        fun validateUploadedFilePath(rawName: String): List<String>? {
            if (rawName.isEmpty() || rawName.length > MAX_FILE_NAME_LENGTH) return null
            // Reject encoded slashes/backslashes/dots in raw path before decoding
            if (rawName.contains("..") || rawName.contains('\\') || rawName.contains(':') || rawName.contains('\u0000')) {
                return null
            }
            val decoded = runCatching { URLDecoder.decode(rawName, "UTF-8") }.getOrNull() ?: return null
            if (decoded.isEmpty() || decoded.length > MAX_FILE_NAME_LENGTH) return null
            if (decoded.startsWith("/") || decoded.endsWith("/") || decoded.contains("//")) return null
            if (decoded.contains("..") || decoded.contains('\\') || decoded.contains(':') || decoded.contains('\u0000')) {
                return null
            }
            val segments = decoded.split('/')
            // Up to 2 subfolders => at most 3 segments total
            if (segments.isEmpty() || segments.size > 3) return null
            for (seg in segments) {
                if (seg.isEmpty() || seg.startsWith(".") || seg == "." || seg == "..") return null
                if (!FILE_SEGMENT_REGEX.matches(seg)) return null
                if (seg.endsWith(SiteDataStorage.META_SUFFIX, ignoreCase = true) ||
                    seg.endsWith(SiteDataStorage.TMP_SUFFIX, ignoreCase = true)
                ) {
                    return null
                }
            }
            return segments
        }
    }
}
