package com.example.server

import android.util.Base64
import com.example.data.local.AppDatabase
import com.example.data.model.BabyFeedSession
import com.example.data.model.BabyFeedUser
import com.example.data.model.ServerInstance
import com.example.data.model.SslMode
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

class BabyFeedApiHandler(
    private val database: AppDatabase,
    private val activeServersProvider: () -> List<ServerInstance> = { emptyList() },
    private val webPushManager: WebPushManager? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val publicSecureUrlProvider: ((folderUri: String) -> String?)? = null,
    private val siteStorage: SiteDataStorage = SiteDataStorage(null)
) {
    private val random = SecureRandom()
    private val failureBuckets = ConcurrentHashMap<String, MutableList<Long>>()

    data class ApiResponse(
        val statusCode: Int,
        val statusText: String,
        val bodyJson: String,
        val extraHeaders: Map<String, String> = mapOf("Cache-Control" to "no-store"),
        val rawBodyBytes: ByteArray? = null,
        val contentType: String = "application/json; charset=utf-8",
        val fileResource: ResolvedResource.FileResource? = null
    )

    fun extractApiRoute(rawPath: String): String? {
        val cleanPath = rawPath.substringBefore('?')
        val idx = cleanPath.indexOf("/api/")
        return if (idx >= 0) cleanPath.substring(idx) else null
    }

    fun isFileUploadRoute(rawPath: String): Boolean {
        val route = extractApiRoute(rawPath) ?: return false
        return route.startsWith("/api/files/") && route.length > "/api/files/".length
    }

    fun handle(
        server: ServerInstance,
        method: String,
        rawPath: String,
        headers: Map<String, String>,
        bodyBytes: ByteArray,
        clientIp: String
    ): ApiResponse {
        val rawRoute = extractApiRoute(rawPath)
            ?: return jsonError(404, "Not Found", "not_found")
        val apiRoute = rawRoute.trimEnd('/').ifBlank { "/" }
        val normalizedMethod = if (method == "HEAD") "GET" else method

        return try {
            when {
                apiRoute == "/api/ping" && normalizedMethod == "GET" -> handlePing(server)
                apiRoute == "/api/register" && method == "POST" -> handleRegister(server, bodyBytes, clientIp)
                apiRoute == "/api/login" && method == "POST" -> handleLogin(server, bodyBytes, clientIp)
                apiRoute == "/api/logout" && method == "POST" -> handleLogout(server, headers)
                apiRoute == "/api/recover" && method == "POST" -> handleRecover(server, bodyBytes, clientIp)
                apiRoute == "/api/password" && method == "POST" -> handleChangePassword(server, headers, bodyBytes)
                apiRoute == "/api/recovery" && method == "POST" -> handleRegenerateRecovery(server, headers)
                apiRoute == "/api/data" && normalizedMethod == "GET" -> handleGetData(server, headers)
                apiRoute == "/api/data" && method == "PUT" -> handlePutData(server, headers, bodyBytes)
                apiRoute == "/api/push/subscribe" && method == "POST" -> handlePushSubscribe(server, headers, bodyBytes)
                apiRoute == "/api/push/unsubscribe" && method == "POST" -> handlePushUnsubscribe(server, headers, bodyBytes)
                apiRoute == "/api/push/schedule" && method == "POST" -> handlePushSchedule(server, headers, bodyBytes)
                rawRoute == "/api/files" && normalizedMethod == "GET" -> handleListFiles(server, headers)
                rawRoute.startsWith("/api/files/") -> {
                    val rawFileName = rawRoute.removePrefix("/api/files/")
                    when {
                        rawFileName.isEmpty() && normalizedMethod == "GET" -> handleListFiles(server, headers)
                        method == "PUT" -> handlePutFile(server, headers, rawFileName, bodyBytes)
                        normalizedMethod == "GET" -> handleGetFile(server, headers, rawFileName)
                        method == "DELETE" -> handleDeleteFile(server, headers, rawFileName)
                        else -> jsonError(404, "Not Found", "not_found")
                    }
                }
                else -> jsonError(404, "Not Found", "not_found")
            }
        } catch (_: SiteStoragePermissionException) {
            jsonError(503, "Service Unavailable", "storage")
        }
    }

    private fun handlePing(server: ServerInstance): ApiResponse {
        val targetFolder = normalizeFolder(server.folderUri)
        val httpsPort = activeServersProvider()
            .firstOrNull { candidate ->
                candidate.sslEnabled &&
                    candidate.sslMode != SslMode.NONE &&
                    normalizeFolder(candidate.folderUri) == targetFolder
            }?.port ?: 0

        val publicBaseUrl = publicSecureUrlProvider?.invoke(server.folderUri)?.trimEnd('/')
        val securePublic = !publicBaseUrl.isNullOrBlank()
        val secureUrl = if (securePublic) "$publicBaseUrl/" else ""
        val pushKey = runCatching { webPushManager?.getPublicKeyB64(server) }.getOrNull().orEmpty()

        val body = JSONObject()
            .put("ok", true)
            .put("accounts", true)
            .put("https", httpsPort)
            .put("push", pushKey)
            .put("secure_url", secureUrl)
            .put("secure_public", securePublic)
            .put("files", true)
            .put("files_max", MAX_FILE_BYTES)
            .toString()
        return jsonOk(body)
    }

    private fun handleRegister(server: ServerInstance, bodyBytes: ByteArray, clientIp: String): ApiResponse {
        val now = clock()
        if (isRateLimited(clientIp, now)) {
            return jsonError(429, "Too Many Requests", "too_many_attempts")
        }
        if (bodyBytes.size > MAX_BODY_BYTES) {
            return jsonError(413, "Payload Too Large", "too_big")
        }
        val json = parseJsonObject(bodyBytes)
            ?: return jsonError(400, "Bad Request", "bad_json")

        val rawUser = json.opt("user") as? String ?: ""
        val username = rawUser.trim().lowercase(Locale.US)
        if (!USERNAME_REGEX.matches(username)) {
            recordFailure(clientIp, now)
            return jsonError(400, "Bad Request", "bad_name")
        }

        val password = json.opt("password") as? String ?: ""
        if (password.length !in PASSWORD_MIN_LEN..PASSWORD_MAX_LEN) {
            recordFailure(clientIp, now)
            return jsonError(400, "Bad Request", "bad_password")
        }

        siteStorage.ensureBabyFeedMigrated(server, database)

        val saltBytes = ByteArray(SALT_BYTES).also { random.nextBytes(it) }
        val hashBytes = pbkdf2(password, saltBytes, PBKDF2_ITERATIONS)
        val saltHex = saltBytes.toHex()
        val hashHex = hashBytes.toHex()

        val recoveryCode = generateRecoveryCode()
        val recSaltBytes = ByteArray(SALT_BYTES).also { random.nextBytes(it) }
        val recHashBytes = pbkdf2(normalizeRecoveryCode(recoveryCode), recSaltBytes, PBKDF2_ITERATIONS)

        val token = generateToken()
        val tokenHash = sha256Hex(token)

        val inserted = siteStorage.withFolderLock(server.folderUri) {
            val usersObj = siteStorage.readCachedJsonObject(server, USERS_PATH)
            if (usersObj.has(username)) {
                false
            } else {
                val userRecord = BabyFeedUser(
                    username = username,
                    salt = saltHex,
                    hash = hashHex,
                    iterations = PBKDF2_ITERATIONS,
                    created = now,
                    recoverySalt = recSaltBytes.toHex(),
                    recoveryHash = recHashBytes.toHex(),
                    recoveryIterations = PBKDF2_ITERATIONS
                )
                usersObj.put(username, SiteDataStorage.babyFeedUserToJson(userRecord))
                siteStorage.writeCachedJsonObject(server, USERS_PATH, usersObj)

                val sessionsObj = siteStorage.readCachedJsonObject(server, SESSIONS_PATH)
                sessionsObj.put(
                    tokenHash,
                    JSONObject()
                        .put("user", username)
                        .put("created", now)
                        .put("seen", now)
                )
                siteStorage.writeCachedJsonObject(server, SESSIONS_PATH, sessionsObj)
                true
            }
        }

        if (!inserted) {
            recordFailure(clientIp, now)
            return jsonError(409, "Conflict", "name_taken")
        }

        val payload = JSONObject()
            .put("ok", true)
            .put("token", token)
            .put("user", username)
            .put("recovery", recoveryCode)
            .toString()
        return jsonOk(payload)
    }

    private fun handleLogin(server: ServerInstance, bodyBytes: ByteArray, clientIp: String): ApiResponse {
        val now = clock()
        if (isRateLimited(clientIp, now)) {
            return jsonError(429, "Too Many Requests", "too_many_attempts")
        }
        if (bodyBytes.size > MAX_BODY_BYTES) {
            return jsonError(413, "Payload Too Large", "too_big")
        }
        val json = parseJsonObject(bodyBytes)
            ?: return jsonError(400, "Bad Request", "bad_json")

        val rawUser = json.opt("user") as? String ?: ""
        val username = rawUser.trim().lowercase(Locale.US)
        val password = json.opt("password") as? String ?: ""

        siteStorage.ensureBabyFeedMigrated(server, database)

        val user = if (USERNAME_REGEX.matches(username)) {
            siteStorage.withFolderLock(server.folderUri) {
                parseBabyFeedUser(
                    username,
                    siteStorage.readCachedJsonObject(server, USERS_PATH).optJSONObject(username)
                )
            }
        } else null

        if (user == null || password.isEmpty() || password.length > PASSWORD_MAX_LEN) {
            // Spend equal PBKDF2 CPU time to mitigate username enumeration timing attacks
            pbkdf2(password.take(PASSWORD_MAX_LEN), DUMMY_SALT, PBKDF2_ITERATIONS)
            recordFailure(clientIp, now)
            return jsonError(401, "Unauthorized", "wrong_login")
        }

        val saltBytes = hexToBytes(user.salt)
        val expectedHash = hexToBytes(user.hash)
        val computedHash = pbkdf2(password, saltBytes, user.iterations)
        if (!MessageDigest.isEqual(computedHash, expectedHash)) {
            recordFailure(clientIp, now)
            return jsonError(401, "Unauthorized", "wrong_login")
        }

        val token = generateToken()
        val tokenHash = sha256Hex(token)
        siteStorage.withFolderLock(server.folderUri) {
            val sessionsObj = siteStorage.readCachedJsonObject(server, SESSIONS_PATH)
            sessionsObj.put(
                tokenHash,
                JSONObject()
                    .put("user", user.username)
                    .put("created", now)
                    .put("seen", now)
            )
            siteStorage.writeCachedJsonObject(server, SESSIONS_PATH, sessionsObj)
        }

        val payload = JSONObject()
            .put("ok", true)
            .put("token", token)
            .put("user", user.username)
            .toString()
        return jsonOk(payload)
    }

    private fun handleRecover(server: ServerInstance, bodyBytes: ByteArray, clientIp: String): ApiResponse {
        val now = clock()
        if (isRateLimited(clientIp, now)) {
            return jsonError(429, "Too Many Requests", "too_many_attempts")
        }
        if (bodyBytes.size > MAX_BODY_BYTES) {
            return jsonError(413, "Payload Too Large", "too_big")
        }
        val json = parseJsonObject(bodyBytes)
            ?: return jsonError(400, "Bad Request", "bad_json")

        val rawUser = json.opt("user") as? String ?: ""
        val username = rawUser.trim().lowercase(Locale.US)
        val normalizedCode = normalizeRecoveryCode(json.opt("code") as? String ?: "")
        val newPassword = json.opt("password") as? String ?: ""

        siteStorage.ensureBabyFeedMigrated(server, database)

        val user = if (USERNAME_REGEX.matches(username)) {
            siteStorage.withFolderLock(server.folderUri) {
                parseBabyFeedUser(
                    username,
                    siteStorage.readCachedJsonObject(server, USERS_PATH).optJSONObject(username)
                )
            }
        } else null

        val hasRecovery = user != null &&
            user.recoverySalt.isNotEmpty() &&
            user.recoveryHash.isNotEmpty() &&
            user.recoveryIterations > 0

        if (!hasRecovery || normalizedCode.isEmpty()) {
            pbkdf2(normalizedCode.take(32), DUMMY_SALT, PBKDF2_ITERATIONS)
            recordFailure(clientIp, now)
            return jsonError(401, "Unauthorized", "wrong_code")
        }

        val recSaltBytes = hexToBytes(user!!.recoverySalt)
        val expectedRecHash = hexToBytes(user.recoveryHash)
        val computedRecHash = pbkdf2(normalizedCode, recSaltBytes, user.recoveryIterations)
        if (!MessageDigest.isEqual(computedRecHash, expectedRecHash)) {
            recordFailure(clientIp, now)
            return jsonError(401, "Unauthorized", "wrong_code")
        }

        if (newPassword.length !in PASSWORD_MIN_LEN..PASSWORD_MAX_LEN) {
            return jsonError(400, "Bad Request", "bad_password")
        }

        val newSaltBytes = ByteArray(SALT_BYTES).also { random.nextBytes(it) }
        val newHashBytes = pbkdf2(newPassword, newSaltBytes, PBKDF2_ITERATIONS)

        val newRecoveryCode = generateRecoveryCode()
        val newRecSaltBytes = ByteArray(SALT_BYTES).also { random.nextBytes(it) }
        val newRecHashBytes = pbkdf2(normalizeRecoveryCode(newRecoveryCode), newRecSaltBytes, PBKDF2_ITERATIONS)

        val newToken = generateToken()
        val newTokenHash = sha256Hex(newToken)

        siteStorage.withFolderLock(server.folderUri) {
            val usersObj = siteStorage.readCachedJsonObject(server, USERS_PATH)
            val updatedUser = user.copy(
                salt = newSaltBytes.toHex(),
                hash = newHashBytes.toHex(),
                iterations = PBKDF2_ITERATIONS,
                recoverySalt = newRecSaltBytes.toHex(),
                recoveryHash = newRecHashBytes.toHex(),
                recoveryIterations = PBKDF2_ITERATIONS
            )
            usersObj.put(user.username, SiteDataStorage.babyFeedUserToJson(updatedUser))
            siteStorage.writeCachedJsonObject(server, USERS_PATH, usersObj)

            val sessionsObj = siteStorage.readCachedJsonObject(server, SESSIONS_PATH)
            removeSessionsForUser(sessionsObj, user.username, keepTokenHash = null)
            sessionsObj.put(
                newTokenHash,
                JSONObject()
                    .put("user", user.username)
                    .put("created", now)
                    .put("seen", now)
            )
            siteStorage.writeCachedJsonObject(server, SESSIONS_PATH, sessionsObj)
        }

        val payload = JSONObject()
            .put("ok", true)
            .put("token", newToken)
            .put("user", user.username)
            .put("recovery", newRecoveryCode)
            .toString()
        return jsonOk(payload)
    }

    private fun handleChangePassword(
        server: ServerInstance,
        headers: Map<String, String>,
        bodyBytes: ByteArray
    ): ApiResponse {
        val now = clock()
        siteStorage.ensureBabyFeedMigrated(server, database)
        val session = resolveAndTouchSession(server, headers, now)
            ?: return jsonError(401, "Unauthorized", "no_session")

        if (bodyBytes.size > MAX_BODY_BYTES) {
            return jsonError(413, "Payload Too Large", "too_big")
        }
        val json = parseJsonObject(bodyBytes)
            ?: return jsonError(400, "Bad Request", "bad_json")

        val newPassword = json.opt("password") as? String ?: ""
        if (newPassword.length !in PASSWORD_MIN_LEN..PASSWORD_MAX_LEN) {
            return jsonError(400, "Bad Request", "bad_password")
        }

        val newSaltBytes = ByteArray(SALT_BYTES).also { random.nextBytes(it) }
        val newHashBytes = pbkdf2(newPassword, newSaltBytes, PBKDF2_ITERATIONS)

        val updated = siteStorage.withFolderLock(server.folderUri) {
            val usersObj = siteStorage.readCachedJsonObject(server, USERS_PATH)
            val user = parseBabyFeedUser(session.username, usersObj.optJSONObject(session.username))
                ?: return@withFolderLock false

            usersObj.put(
                user.username,
                SiteDataStorage.babyFeedUserToJson(
                    user.copy(
                        salt = newSaltBytes.toHex(),
                        hash = newHashBytes.toHex(),
                        iterations = PBKDF2_ITERATIONS
                    )
                )
            )
            siteStorage.writeCachedJsonObject(server, USERS_PATH, usersObj)

            val sessionsObj = siteStorage.readCachedJsonObject(server, SESSIONS_PATH)
            removeSessionsForUser(sessionsObj, session.username, keepTokenHash = session.tokenHash)
            siteStorage.writeCachedJsonObject(server, SESSIONS_PATH, sessionsObj)
            true
        }

        if (!updated) return jsonError(401, "Unauthorized", "no_session")
        return jsonOk(JSONObject().put("ok", true).toString())
    }

    private fun handleRegenerateRecovery(server: ServerInstance, headers: Map<String, String>): ApiResponse {
        val now = clock()
        siteStorage.ensureBabyFeedMigrated(server, database)
        val session = resolveAndTouchSession(server, headers, now)
            ?: return jsonError(401, "Unauthorized", "no_session")

        val newRecoveryCode = generateRecoveryCode()
        val recSaltBytes = ByteArray(SALT_BYTES).also { random.nextBytes(it) }
        val recHashBytes = pbkdf2(normalizeRecoveryCode(newRecoveryCode), recSaltBytes, PBKDF2_ITERATIONS)

        val updated = siteStorage.withFolderLock(server.folderUri) {
            val usersObj = siteStorage.readCachedJsonObject(server, USERS_PATH)
            val user = parseBabyFeedUser(session.username, usersObj.optJSONObject(session.username))
                ?: return@withFolderLock false

            usersObj.put(
                user.username,
                SiteDataStorage.babyFeedUserToJson(
                    user.copy(
                        recoverySalt = recSaltBytes.toHex(),
                        recoveryHash = recHashBytes.toHex(),
                        recoveryIterations = PBKDF2_ITERATIONS
                    )
                )
            )
            siteStorage.writeCachedJsonObject(server, USERS_PATH, usersObj)
            true
        }

        if (!updated) return jsonError(401, "Unauthorized", "no_session")
        val payload = JSONObject()
            .put("ok", true)
            .put("recovery", newRecoveryCode)
            .toString()
        return jsonOk(payload)
    }

    private fun handleLogout(server: ServerInstance, headers: Map<String, String>): ApiResponse {
        val token = extractBearerToken(headers)
        if (token != null) {
            siteStorage.ensureBabyFeedMigrated(server, database)
            val tokenHash = sha256Hex(token)
            siteStorage.withFolderLock(server.folderUri) {
                val sessionsObj = siteStorage.readCachedJsonObject(server, SESSIONS_PATH)
                if (sessionsObj.has(tokenHash)) {
                    sessionsObj.remove(tokenHash)
                    siteStorage.writeCachedJsonObject(server, SESSIONS_PATH, sessionsObj)
                }
            }
        }
        return jsonOk(JSONObject().put("ok", true).toString())
    }

    private fun handleGetData(server: ServerInstance, headers: Map<String, String>): ApiResponse {
        val now = clock()
        siteStorage.ensureBabyFeedMigrated(server, database)
        val session = resolveAndTouchSession(server, headers, now)
            ?: return jsonError(401, "Unauthorized", "no_session")

        val dataPath = listOf("babycare", "data", "${SiteDataStorage.babyFeedDataFileHash(session.username)}.json")
        val raw = siteStorage.withFolderLock(server.folderUri) {
            siteStorage.readTextAtomic(server, dataPath)
        }
        val payload = JSONObject().put("ok", true)
        val storedObj = raw?.let { runCatching { JSONObject(it) }.getOrNull() }
        if (storedObj == null) {
            payload.put("rev", 0)
                .put("updated", 0L)
                .put("data", JSONObject.NULL)
        } else {
            val dataVal = storedObj.opt("data") ?: JSONObject.NULL
            payload.put("rev", storedObj.optInt("rev", 0))
                .put("updated", storedObj.optLong("updated", 0L))
                .put("data", dataVal)
        }
        return jsonOk(payload.toString())
    }

    private fun handlePutData(
        server: ServerInstance,
        headers: Map<String, String>,
        bodyBytes: ByteArray
    ): ApiResponse {
        val now = clock()
        siteStorage.ensureBabyFeedMigrated(server, database)
        val session = resolveAndTouchSession(server, headers, now)
            ?: return jsonError(401, "Unauthorized", "no_session")

        if (bodyBytes.size > MAX_BODY_BYTES) {
            return jsonError(413, "Payload Too Large", "too_big")
        }
        val json = parseJsonObject(bodyBytes)
            ?: return jsonError(400, "Bad Request", "bad_json")

        val rawRev = json.opt("rev")
        val rev = when (rawRev) {
            is Int -> rawRev
            is Long -> if (rawRev in Int.MIN_VALUE..Int.MAX_VALUE) rawRev.toInt() else null
            else -> null
        } ?: return jsonError(400, "Bad Request", "bad_rev")

        val dataObj = json.opt("data") as? JSONObject
            ?: return jsonError(400, "Bad Request", "bad_data")

        val dataStr = dataObj.toString()
        if (dataStr.toByteArray(Charsets.UTF_8).size > MAX_DATA_BYTES) {
            return jsonError(413, "Payload Too Large", "too_big")
        }

        val dataPath = listOf("babycare", "data", "${SiteDataStorage.babyFeedDataFileHash(session.username)}.json")
        val result = siteStorage.withFolderLock(server.folderUri) {
            val existingRaw = siteStorage.readTextAtomic(server, dataPath)
            val existingObj = existingRaw?.let { runCatching { JSONObject(it) }.getOrNull() }
            val currentRev = existingObj?.optInt("rev", 0) ?: 0
            if (rev != currentRev) {
                null
            } else {
                val newRev = currentRev + 1
                val toWrite = JSONObject()
                    .put("rev", newRev)
                    .put("updated", now)
                    .put("data", dataObj)
                    .toString()
                siteStorage.writeTextAtomic(server, dataPath, toWrite, "application/json")
                siteStorage.notifyChanged()
                newRev to now
            }
        } ?: return jsonError(409, "Conflict", "stale")

        val payload = JSONObject()
            .put("ok", true)
            .put("rev", result.first)
            .put("updated", result.second)
            .toString()
        return jsonOk(payload)
    }

    private fun handlePushSubscribe(
        server: ServerInstance,
        headers: Map<String, String>,
        bodyBytes: ByteArray
    ): ApiResponse {
        val now = clock()
        siteStorage.ensureBabyFeedMigrated(server, database)
        val session = resolveAndTouchSession(server, headers, now)
            ?: return jsonError(401, "Unauthorized", "no_session")

        val mgr = webPushManager ?: return jsonError(404, "Not Found", "not_found")
        if (bodyBytes.size > MAX_BODY_BYTES) {
            return jsonError(413, "Payload Too Large", "too_big")
        }
        val json = parseJsonObject(bodyBytes)
            ?: return jsonError(400, "Bad Request", "bad_json")

        val subObj = json.opt("subscription") as? JSONObject
            ?: return jsonError(400, "Bad Request", "bad_subscription")
        val endpoint = (subObj.opt("endpoint") as? String)?.trim() ?: ""
        val keysObj = subObj.opt("keys") as? JSONObject
            ?: return jsonError(400, "Bad Request", "bad_subscription")
        val p256dh = (keysObj.opt("p256dh") as? String)?.trim() ?: ""
        val auth = (keysObj.opt("auth") as? String)?.trim() ?: ""

        if (!mgr.subscribe(server, session.username, endpoint, p256dh, auth)) {
            return jsonError(400, "Bad Request", "bad_subscription")
        }
        return jsonOk(JSONObject().put("ok", true).toString())
    }

    private fun handlePushUnsubscribe(
        server: ServerInstance,
        headers: Map<String, String>,
        bodyBytes: ByteArray
    ): ApiResponse {
        val now = clock()
        siteStorage.ensureBabyFeedMigrated(server, database)
        val session = resolveAndTouchSession(server, headers, now)
            ?: return jsonError(401, "Unauthorized", "no_session")

        val mgr = webPushManager ?: return jsonError(404, "Not Found", "not_found")
        if (bodyBytes.size > MAX_BODY_BYTES) {
            return jsonError(413, "Payload Too Large", "too_big")
        }
        val json = parseJsonObject(bodyBytes)
            ?: return jsonError(400, "Bad Request", "bad_json")

        val endpoint = (json.opt("endpoint") as? String)?.trim() ?: ""
        mgr.unsubscribe(server, session.username, endpoint)
        return jsonOk(JSONObject().put("ok", true).toString())
    }

    private fun handlePushSchedule(
        server: ServerInstance,
        headers: Map<String, String>,
        bodyBytes: ByteArray
    ): ApiResponse {
        val now = clock()
        siteStorage.ensureBabyFeedMigrated(server, database)
        val session = resolveAndTouchSession(server, headers, now)
            ?: return jsonError(401, "Unauthorized", "no_session")

        val mgr = webPushManager ?: return jsonError(404, "Not Found", "not_found")
        if (bodyBytes.size > MAX_BODY_BYTES) {
            return jsonError(413, "Payload Too Large", "too_big")
        }
        val json = parseJsonObject(bodyBytes)
            ?: return jsonError(400, "Bad Request", "bad_json")

        val eventsArr = json.opt("events") as? JSONArray
            ?: return jsonError(400, "Bad Request", "bad_events")

        val parsedEvents = mutableListOf<WebPushManager.ScheduledEventInput>()
        val limit = minOf(eventsArr.length(), 64)
        for (i in 0 until limit) {
            val item = eventsArr.optJSONObject(i) ?: continue
            val id = item.opt("id") as? String ?: continue
            val rawAt = item.opt("at")
            val atMs = (rawAt as? Number)?.toLong()
            val title = item.opt("title") as? String ?: ""
            val body = item.opt("body") as? String ?: ""
            val silent = item.optBoolean("silent", false)
            parsedEvents.add(
                WebPushManager.ScheduledEventInput(
                    id = id,
                    at = atMs,
                    title = title,
                    body = body,
                    silent = silent
                )
            )
        }
        mgr.scheduleEvents(server, session.username, parsedEvents)
        return jsonOk(JSONObject().put("ok", true).toString())
    }

    private fun resolveAndTouchSession(
        server: ServerInstance,
        headers: Map<String, String>,
        now: Long
    ): BabyFeedSession? {
        val token = extractBearerToken(headers) ?: return null
        val tokenHash = sha256Hex(token)
        return siteStorage.withFolderLock(server.folderUri) {
            val sessionsObj = siteStorage.readCachedJsonObject(server, SESSIONS_PATH)
            val sObj = sessionsObj.optJSONObject(tokenHash) ?: return@withFolderLock null
            val username = sObj.optString("user", "")
            if (username.isBlank()) return@withFolderLock null
            val created = sObj.optLong("created", 0L)
            val seen = sObj.optLong("seen", 0L)
            if (now - seen > SESSION_TTL_MS) {
                sessionsObj.remove(tokenHash)
                siteStorage.writeCachedJsonObject(server, SESSIONS_PATH, sessionsObj)
                return@withFolderLock null
            }
            if (now - seen >= SEEN_UPDATE_INTERVAL_MS) {
                sObj.put("seen", now)
                sessionsObj.put(tokenHash, sObj)
                siteStorage.writeCachedJsonObject(server, SESSIONS_PATH, sessionsObj)
                return@withFolderLock BabyFeedSession(tokenHash, username, created, now)
            }
            BabyFeedSession(tokenHash, username, created, seen)
        }
    }

    private fun parseBabyFeedUser(username: String, obj: JSONObject?): BabyFeedUser? {
        obj ?: return null
        val rec = obj.optJSONObject("recovery")
        return BabyFeedUser(
            username = username,
            salt = obj.optString("salt", ""),
            hash = obj.optString("hash", ""),
            iterations = obj.optInt("iterations", PBKDF2_ITERATIONS),
            created = obj.optLong("created", 0L),
            recoverySalt = rec?.optString("salt", "") ?: "",
            recoveryHash = rec?.optString("hash", "") ?: "",
            recoveryIterations = rec?.optInt("iterations", 0) ?: 0
        )
    }

    private fun removeSessionsForUser(sessionsObj: JSONObject, username: String, keepTokenHash: String?) {
        val toRemove = mutableListOf<String>()
        val iter = sessionsObj.keys()
        while (iter.hasNext()) {
            val hash = iter.next()
            if (hash == keepTokenHash) continue
            val s = sessionsObj.optJSONObject(hash) ?: continue
            if (s.optString("user") == username) {
                toRemove.add(hash)
            }
        }
        toRemove.forEach { sessionsObj.remove(it) }
    }

    private fun extractBearerToken(headers: Map<String, String>): String? {
        val auth = headers["authorization"] ?: return null
        if (!auth.startsWith("Bearer ", ignoreCase = true)) return null
        return auth.substring(7).trim().takeIf { it.isNotBlank() }
    }

    private fun isRateLimited(ip: String, now: Long): Boolean {
        val key = ip.ifBlank { "unknown" }
        val bucket = failureBuckets[key] ?: return false
        synchronized(bucket) {
            pruneOldFailures(bucket, now)
            return bucket.size >= MAX_FAILURES_PER_WINDOW
        }
    }

    private fun recordFailure(ip: String, now: Long) {
        if (failureBuckets.size > 64) {
            val cutoff = now - RATE_WINDOW_MS
            failureBuckets.entries.removeIf { entry ->
                synchronized(entry.value) {
                    entry.value.removeAll { it < cutoff }
                    entry.value.isEmpty()
                }
            }
        }
        val key = ip.ifBlank { "unknown" }
        val bucket = failureBuckets.getOrPut(key) { mutableListOf() }
        synchronized(bucket) {
            pruneOldFailures(bucket, now)
            bucket.add(now)
        }
    }

    private fun pruneOldFailures(bucket: MutableList<Long>, now: Long) {
        val cutoff = now - RATE_WINDOW_MS
        bucket.removeAll { it < cutoff }
    }

    private fun parseJsonObject(bodyBytes: ByteArray): JSONObject? {
        val text = bodyBytes.toString(Charsets.UTF_8).trim()
        if (!text.startsWith("{") || !text.endsWith("}")) return null
        return runCatching { JSONObject(text) }.getOrNull()
    }

    private fun generateRecoveryCode(): String {
        val chars = CharArray(12) {
            RECOVERY_ALPHABET[random.nextInt(RECOVERY_ALPHABET.length)]
        }
        return "${String(chars, 0, 4)}-${String(chars, 4, 4)}-${String(chars, 8, 4)}"
    }

    private fun normalizeRecoveryCode(raw: String): String {
        return raw.uppercase(Locale.US).filter { it in 'A'..'Z' || it in '0'..'9' }
    }

    private fun pbkdf2(password: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, HASH_BYTES * 8)
        return try {
            SecretKeyFactory.getInstance(PBKDF2_ALGO).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun generateToken(): String {
        val bytes = ByteArray(TOKEN_BYTES)
        random.nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    private fun sha256Hex(value: String): String {
        return MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .toHex()
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun hexToBytes(hex: String): ByteArray {
        if (hex.length % 2 != 0) return ByteArray(0)
        return ByteArray(hex.length / 2) { idx ->
            hex.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
        }
    }

    // --- Baby Feed Diary Files (/api/files) ---

    private fun handleListFiles(server: ServerInstance, headers: Map<String, String>): ApiResponse {
        val now = clock()
        siteStorage.ensureBabyFeedMigrated(server, database)
        val session = resolveAndTouchSession(server, headers, now)
            ?: return jsonError(401, "Unauthorized", "no_session")
        val userIdHash = SiteDataStorage.babyFeedDataFileHash(session.username)
        val entries = siteStorage.withFolderLock(server.folderUri) {
            siteStorage.listBabyFeedFiles(server, userIdHash)
        }
        val arr = JSONArray()
        for (entry in entries) {
            arr.put(
                JSONObject()
                    .put("name", entry.name)
                    .put("size", entry.size)
                    .put("updated", entry.updated)
            )
        }
        return jsonOk(JSONObject().put("ok", true).put("files", arr).toString())
    }

    private fun handlePutFile(
        server: ServerInstance,
        headers: Map<String, String>,
        rawName: String,
        bodyBytes: ByteArray
    ): ApiResponse {
        val now = clock()
        siteStorage.ensureBabyFeedMigrated(server, database)
        val session = resolveAndTouchSession(server, headers, now)
            ?: return jsonError(401, "Unauthorized", "no_session")
        val fileName = validateBabyFeedFileName(rawName)
            ?: return jsonError(400, "Bad Request", "bad_name")
        if (bodyBytes.size > MAX_FILE_BYTES) {
            return jsonError(413, "Payload Too Large", "too_big")
        }
        if (bodyBytes.isEmpty()) {
            return jsonError(400, "Bad Request", "empty")
        }
        val userIdHash = SiteDataStorage.babyFeedDataFileHash(session.username)
        val relPath = listOf("files", "babycare", userIdHash, fileName)
        val mime = babyFeedFileMimeType(fileName)
        siteStorage.withFolderLock(server.folderUri) {
            siteStorage.writeBytesAtomic(server, relPath, bodyBytes, mime)
            siteStorage.notifyChanged()
        }
        val body = JSONObject()
            .put("ok", true)
            .put("name", fileName)
            .put("size", bodyBytes.size)
            .put("updated", now)
            .toString()
        return jsonOk(body)
    }

    fun handlePutFileStream(
        server: ServerInstance,
        rawPath: String,
        headers: Map<String, String>,
        expectedContentLength: Long?,
        isChunked: Boolean,
        streamBodyTo: (java.io.OutputStream, Long) -> Long
    ): ApiResponse {
        val rawRoute = extractApiRoute(rawPath)
            ?: return jsonError(404, "Not Found", "not_found")
        if (!rawRoute.startsWith("/api/files/")) {
            return jsonError(404, "Not Found", "not_found")
        }
        val rawName = rawRoute.removePrefix("/api/files/")
        return try {
            val now = clock()
            siteStorage.ensureBabyFeedMigrated(server, database)
            val session = resolveAndTouchSession(server, headers, now)
                ?: return jsonError(401, "Unauthorized", "no_session")
            val fileName = validateBabyFeedFileName(rawName)
                ?: return jsonError(400, "Bad Request", "bad_name")
            if (!isChunked && expectedContentLength != null) {
                if (expectedContentLength > MAX_FILE_BYTES.toLong()) {
                    return jsonError(413, "Payload Too Large", "too_big")
                }
                if (expectedContentLength <= 0L) {
                    return jsonError(400, "Bad Request", "empty")
                }
            } else if (!isChunked && expectedContentLength == null) {
                return jsonError(400, "Bad Request", "empty")
            }

            val userIdHash = SiteDataStorage.babyFeedDataFileHash(session.username)
            val relPath = listOf("files", "babycare", userIdHash, fileName)
            val mime = babyFeedFileMimeType(fileName)
            val writtenBytes = siteStorage.withFolderLock(server.folderUri) {
                val n = siteStorage.writeStreamAtomic(server, relPath, mime) { out ->
                    val copied = streamBodyTo(out, MAX_FILE_BYTES.toLong())
                    if (copied <= 0L) throw StreamAbortedException("empty")
                    copied
                }
                siteStorage.notifyChanged()
                n
            }
            val body = JSONObject()
                .put("ok", true)
                .put("name", fileName)
                .put("size", writtenBytes)
                .put("updated", now)
                .toString()
            jsonOk(body)
        } catch (aborted: StreamAbortedException) {
            when (aborted.reason) {
                "too_big" -> jsonError(413, "Payload Too Large", "too_big")
                "empty" -> jsonError(400, "Bad Request", "empty")
                else -> jsonError(400, "Bad Request", "bad_request")
            }
        } catch (_: SiteStoragePermissionException) {
            jsonError(503, "Service Unavailable", "storage")
        }
    }

    private fun handleGetFile(
        server: ServerInstance,
        headers: Map<String, String>,
        rawName: String
    ): ApiResponse {
        val now = clock()
        siteStorage.ensureBabyFeedMigrated(server, database)
        val session = resolveAndTouchSession(server, headers, now)
            ?: return jsonError(401, "Unauthorized", "no_session")
        val fileName = validateBabyFeedFileName(rawName)
            ?: return jsonError(400, "Bad Request", "bad_name")
        val userIdHash = SiteDataStorage.babyFeedDataFileHash(session.username)
        val relPath = listOf("files", "babycare", userIdHash, fileName)
        val mime = babyFeedFileMimeType(fileName)
        val resource = siteStorage.withFolderLock(server.folderUri) {
            siteStorage.openFileResourceAtomic(server, relPath, mime)
        } ?: return jsonError(404, "Not Found", "no_file")
        return ApiResponse(
            statusCode = 200,
            statusText = "OK",
            bodyJson = "",
            extraHeaders = mapOf("Cache-Control" to "no-store"),
            contentType = mime,
            fileResource = resource
        )
    }

    private fun handleDeleteFile(
        server: ServerInstance,
        headers: Map<String, String>,
        rawName: String
    ): ApiResponse {
        val now = clock()
        siteStorage.ensureBabyFeedMigrated(server, database)
        val session = resolveAndTouchSession(server, headers, now)
            ?: return jsonError(401, "Unauthorized", "no_session")
        val fileName = validateBabyFeedFileName(rawName)
            ?: return jsonError(400, "Bad Request", "bad_name")
        val userIdHash = SiteDataStorage.babyFeedDataFileHash(session.username)
        val relPath = listOf("files", "babycare", userIdHash, fileName)
        siteStorage.withFolderLock(server.folderUri) {
            if (siteStorage.deleteFile(server, relPath)) {
                siteStorage.notifyChanged()
            }
        }
        return jsonOk("""{"ok":true}""")
    }

    private fun validateBabyFeedFileName(rawName: String): String? {
        if (rawName.isEmpty()) return null
        val decoded = decodePercentOnce(rawName) ?: return null
        if (decoded.startsWith(".tmp-")) return null
        if (!BABY_FILE_NAME_REGEX.matches(decoded)) return null
        return decoded
    }

    private fun decodePercentOnce(raw: String): String? {
        val out = java.io.ByteArrayOutputStream(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '%') {
                if (i + 2 >= raw.length) return null
                val hi = Character.digit(raw[i + 1], 16)
                val lo = Character.digit(raw[i + 2], 16)
                if (hi < 0 || lo < 0) return null
                out.write((hi shl 4) or lo)
                i += 3
            } else {
                val bytes = ch.toString().toByteArray(Charsets.UTF_8)
                out.write(bytes)
                i++
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun babyFeedFileMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        return when (ext) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "pdf" -> "application/pdf"
            "zip" -> "application/zip"
            else -> "application/octet-stream"
        }
    }

    private fun normalizeFolder(uri: String): String {
        val trimmed = uri.trim()
        return if (trimmed.startsWith("/")) trimmed.trimEnd('/') else trimmed
    }

    private fun jsonOk(bodyJson: String): ApiResponse = ApiResponse(
        statusCode = 200,
        statusText = "OK",
        bodyJson = bodyJson,
        extraHeaders = mapOf("Cache-Control" to "no-store")
    )

    private fun jsonError(statusCode: Int, statusText: String, errorCode: String): ApiResponse = ApiResponse(
        statusCode = statusCode,
        statusText = statusText,
        bodyJson = JSONObject().put("ok", false).put("error", errorCode).toString(),
        extraHeaders = mapOf("Cache-Control" to "no-store")
    )

    companion object {
        private val USERS_PATH = listOf("babycare", "users.json")
        private val SESSIONS_PATH = listOf("babycare", "sessions.json")

        private val USERNAME_REGEX = Regex("^[a-z0-9._-]{3,32}$")
        private val BABY_FILE_NAME_REGEX = Regex("^[A-Za-z0-9_-][A-Za-z0-9._-]{0,119}$")
        private const val RECOVERY_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        private const val PASSWORD_MIN_LEN = 6
        private const val PASSWORD_MAX_LEN = 128
        private const val PBKDF2_ALGO = "PBKDF2WithHmacSHA256"
        private const val PBKDF2_ITERATIONS = 240_000
        private const val SALT_BYTES = 16
        private const val HASH_BYTES = 32
        private const val TOKEN_BYTES = 32
        private const val MAX_FAILURES_PER_WINDOW = 8
        private const val RATE_WINDOW_MS = 5L * 60L * 1000L
        private const val SESSION_TTL_MS = 365L * 24L * 60L * 60L * 1000L
        private const val SEEN_UPDATE_INTERVAL_MS = 24L * 60L * 60L * 1000L
        const val MAX_BODY_BYTES = 4_200_000
        const val MAX_DATA_BYTES = 4_000_000
        const val MAX_FILE_BYTES = 50_000_000
        private val DUMMY_SALT = ByteArray(SALT_BYTES) { idx -> (idx + 0x5A).toByte() }
    }
}
