package com.example.server

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.example.data.local.AppDatabase
import com.example.data.model.BabyFeedData
import com.example.data.model.BabyFeedPushEvent
import com.example.data.model.BabyFeedPushSubscription
import com.example.data.model.BabyFeedSession
import com.example.data.model.BabyFeedUser
import com.example.data.model.FolderSourceType
import com.example.data.model.ServerDataRecord
import com.example.data.model.ServerInstance
import com.example.data.model.ServerSession
import com.example.data.model.ServerUser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class SiteStoragePermissionException(
    val folderUri: String,
    message: String,
    cause: Throwable? = null
) : IOException(message, cause)

class StreamAbortedException(
    val reason: String
) : IOException(reason)

data class SiteUploadedFile(
    val siteFolderUri: String,
    val siteName: String,
    val owner: String,
    val relativeName: String,
    val sizeBytes: Long,
    val mimeType: String,
    val updated: Long
)

data class BabyFeedFileEntry(
    val name: String,
    val size: Long,
    val updated: Long
)

data class SiteStorageSummary(
    val folderUri: String,
    val folderDisplayName: String,
    val totalBytes: Long,
    val babyFeedUserCount: Int,
    val backendUserCount: Int,
    val backendRecordCount: Int,
    val uploadedFileCount: Int,
    val uploadedFilesBytes: Long,
    val writePermissionMissing: Boolean
)

/**
 * Manages all persistent site data stored directly inside `<site>/localhost-data/` for both
 * LOCAL_DIR (File I/O) and SAF_TREE (DocumentsContract) folders.
 *
 * Implements:
 * - Atomic `.tmp` writes + `.tmp` read fallback (A1)
 * - Per-site-folder ReentrantLock concurrency control (A2)
 * - In-memory mtime/size-validated JSON cache for `users.json` and `sessions.json` (A3)
 * - One-time Room -> folder migration without deleting Room backup tables (A5)
 * - Read-only SAF detection & write-permission error propagation (A6)
 */
class SiteDataStorage(
    private val context: Context?
) {
    private data class FileStat(
        val lastModified: Long,
        val sizeBytes: Long
    )

    private data class CachedJsonEntry(
        val lastModified: Long,
        val sizeBytes: Long,
        val rawJson: String
    )

    private data class SafChild(
        val docId: String,
        val name: String,
        val mimeType: String,
        val sizeBytes: Long,
        val lastModified: Long
    ) {
        val isDirectory: Boolean get() = mimeType == DocumentsContract.Document.MIME_TYPE_DIR
    }

    private val folderLocks = ConcurrentHashMap<String, ReentrantLock>()
    private val jsonCache = ConcurrentHashMap<String, CachedJsonEntry>()
    private val migratedBabyFeedFolders = ConcurrentHashMap.newKeySet<String>()
    private val migratedBackendFolders = ConcurrentHashMap.newKeySet<String>()

    private val _unwritableFolders = MutableStateFlow<Set<String>>(emptySet())
    val unwritableFolders: StateFlow<Set<String>> = _unwritableFolders.asStateFlow()

    private val _changeVersion = MutableStateFlow(0L)
    val changeVersion: StateFlow<Long> = _changeVersion.asStateFlow()

    fun notifyChanged() {
        _changeVersion.update { it + 1L }
    }

    fun normalizeFolderKey(uri: String): String {
        val trimmed = uri.trim()
        return if (trimmed.startsWith("/")) trimmed.trimEnd('/') else trimmed
    }

    fun <T> withFolderLock(folderUri: String, block: () -> T): T {
        val key = normalizeFolderKey(folderUri)
        val lock = folderLocks.computeIfAbsent(key) { ReentrantLock() }
        return lock.withLock(block)
    }

    fun markFolderUnwritable(folderUri: String) {
        val key = normalizeFolderKey(folderUri)
        _unwritableFolders.update { it + key }
    }

    fun markFolderWritable(folderUri: String) {
        val key = normalizeFolderKey(folderUri)
        _unwritableFolders.update { it - key }
        // Invalidate caches for this folder in case URI was re-granted
        invalidateFolderCache(key)
    }

    fun invalidateFolderCache(folderUri: String) {
        val prefix = "${normalizeFolderKey(folderUri)}|"
        jsonCache.keys.removeIf { it.startsWith(prefix) }
    }

    fun hasWritePermission(server: ServerInstance): Boolean =
        hasWritePermission(server.folderUri, server.folderSourceType)

    fun hasWritePermission(folderUri: String, sourceType: FolderSourceType): Boolean {
        if (folderUri.isBlank()) return false
        val key = normalizeFolderKey(folderUri)
        if (key in _unwritableFolders.value) return false
        return when (sourceType) {
            FolderSourceType.LOCAL_DIR -> {
                val root = resolveLocalRootDir(folderUri) ?: return false
                root.exists() && root.isDirectory && root.canWrite()
            }
            FolderSourceType.SAF_TREE -> {
                val ctx = context ?: return false
                val targetUri = runCatching { Uri.parse(folderUri) }.getOrNull() ?: return false
                val persisted = runCatching { ctx.contentResolver.persistedUriPermissions }.getOrNull().orEmpty()
                val match = persisted.firstOrNull { it.uri == targetUri || it.uri.toString() == folderUri }
                if (match != null) {
                    match.isWritePermission
                } else {
                    // Fallback check if URI wasn't persisted yet (e.g. unit test / transient grant)
                    false
                }
            }
        }
    }

    // --- Atomic File Primitives ---

    fun exists(server: ServerInstance, vararg relSegments: String): Boolean {
        return when (server.folderSourceType) {
            FolderSourceType.LOCAL_DIR -> {
                val root = resolveLocalRootDir(server.folderUri) ?: return false
                val target = resolveLocalFile(root, relSegments.toList())
                val tmp = File(target.parentFile, "${target.name}$TMP_SUFFIX")
                target.exists() || tmp.exists()
            }
            FolderSourceType.SAF_TREE -> {
                val ctx = context ?: return false
                val treeUri = Uri.parse(server.folderUri)
                val parentDocId = findSafDirectory(ctx, treeUri, relSegments.dropLast(1)) ?: return false
                val name = relSegments.last()
                findSafChild(ctx, treeUri, parentDocId, name) != null ||
                    findSafChild(ctx, treeUri, parentDocId, "$name$TMP_SUFFIX") != null
            }
        }
    }

    fun readBytesAtomic(server: ServerInstance, relSegments: List<String>): ByteArray? {
        require(relSegments.isNotEmpty())
        return when (server.folderSourceType) {
            FolderSourceType.LOCAL_DIR -> {
                val root = resolveLocalRootDir(server.folderUri) ?: return null
                val target = resolveLocalFile(root, relSegments)
                val effective = when {
                    target.exists() && target.isFile -> target
                    else -> {
                        val tmp = File(target.parentFile, "${target.name}$TMP_SUFFIX")
                        if (tmp.exists() && tmp.isFile) tmp else null
                    }
                } ?: return null
                runCatching { effective.readBytes() }.getOrNull()
            }
            FolderSourceType.SAF_TREE -> {
                val ctx = context ?: return null
                val treeUri = Uri.parse(server.folderUri)
                val parentDocId = findSafDirectory(ctx, treeUri, relSegments.dropLast(1)) ?: return null
                val name = relSegments.last()
                val node = findSafChild(ctx, treeUri, parentDocId, name)
                    ?: findSafChild(ctx, treeUri, parentDocId, "$name$TMP_SUFFIX")
                    ?: return null
                if (node.isDirectory) return null
                val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, node.docId)
                runCatching {
                    ctx.contentResolver.openInputStream(docUri)?.use { it.readBytes() }
                }.getOrNull()
            }
        }
    }

    fun readTextAtomic(server: ServerInstance, relSegments: List<String>): String? =
        readBytesAtomic(server, relSegments)?.toString(Charsets.UTF_8)

    fun writeBytesAtomic(
        server: ServerInstance,
        relSegments: List<String>,
        bytes: ByteArray,
        mimeType: String = "application/octet-stream"
    ) {
        writeStreamAtomic(server, relSegments, mimeType) { out ->
            out.write(bytes)
            bytes.size.toLong()
        }
    }

    /**
     * Streams data directly to a `.tmp` sibling file without buffering the full payload in memory,
     * then atomically swaps it into place. If [writer] throws (e.g. size exceeded, empty body, or
     * client disconnect), the partial `.tmp` file is deleted and the existing main file stays intact.
     */
    fun writeStreamAtomic(
        server: ServerInstance,
        relSegments: List<String>,
        mimeType: String = "application/octet-stream",
        writer: (java.io.OutputStream) -> Long
    ): Long {
        require(relSegments.isNotEmpty())
        val folderKey = normalizeFolderKey(server.folderUri)
        return when (server.folderSourceType) {
            FolderSourceType.LOCAL_DIR -> {
                val root = resolveLocalRootDir(server.folderUri)
                    ?: run {
                        markFolderUnwritable(folderKey)
                        throw SiteStoragePermissionException(server.folderUri, "Pasta local inválida.")
                    }
                if (!root.exists() || !root.isDirectory || !root.canWrite()) {
                    markFolderUnwritable(folderKey)
                    throw SiteStoragePermissionException(server.folderUri, "Pasta local sem permissão de escrita.")
                }
                val target = resolveLocalFile(root, relSegments)
                val parent = target.parentFile
                    ?: throw SiteStoragePermissionException(server.folderUri, "Diretório pai inválido.")
                val tmp = File(parent, "${target.name}$TMP_SUFFIX")
                try {
                    if (!parent.exists() && !parent.mkdirs()) {
                        markFolderUnwritable(folderKey)
                        throw SiteStoragePermissionException(server.folderUri, "Não foi possível criar diretório ${parent.name}.")
                    }
                    if (!parent.canWrite()) {
                        markFolderUnwritable(folderKey)
                        throw SiteStoragePermissionException(server.folderUri, "Sem permissão de escrita em ${parent.name}.")
                    }
                    val written = try {
                        FileOutputStream(tmp).use { out ->
                            val count = writer(out)
                            out.flush()
                            runCatching { out.fd.sync() }
                            count
                        }
                    } catch (t: Throwable) {
                        runCatching { if (tmp.exists()) tmp.delete() }
                        throw t
                    }
                    if (!tmp.renameTo(target)) {
                        if (target.exists()) {
                            target.delete()
                        }
                        if (!tmp.renameTo(target)) {
                            runCatching { if (tmp.exists()) tmp.delete() }
                            throw IOException("Falha ao renomear ${tmp.name} para ${target.name}")
                        }
                    }
                    _unwritableFolders.update { it - folderKey }
                    written
                } catch (se: SecurityException) {
                    markFolderUnwritable(folderKey)
                    throw SiteStoragePermissionException(server.folderUri, "Sem permissão de escrita na pasta.", se)
                } catch (e: SiteStoragePermissionException) {
                    throw e
                } catch (aborted: StreamAbortedException) {
                    throw aborted
                } catch (io: IOException) {
                    if (!parent.canWrite() || !root.canWrite() ||
                        io.message?.contains("Permission denied", ignoreCase = true) == true ||
                        io.message?.contains("Read-only", ignoreCase = true) == true
                    ) {
                        markFolderUnwritable(folderKey)
                        throw SiteStoragePermissionException(server.folderUri, "Sem permissão de escrita na pasta.", io)
                    }
                    throw io
                }
            }

            FolderSourceType.SAF_TREE -> {
                val ctx = context ?: run {
                    markFolderUnwritable(folderKey)
                    throw SiteStoragePermissionException(server.folderUri, "Contexto indisponível para SAF.")
                }
                val treeUri = Uri.parse(server.folderUri)
                var createdTmpUri: Uri? = null
                try {
                    val parentDocId = ensureSafDirectory(ctx, treeUri, relSegments.dropLast(1))
                    val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
                    val fileName = relSegments.last()
                    val tmpName = "$fileName$TMP_SUFFIX"

                    // Remove any stale .tmp from an interrupted write
                    findSafChild(ctx, treeUri, parentDocId, tmpName)?.let { staleTmp ->
                        runCatching {
                            DocumentsContract.deleteDocument(
                                ctx.contentResolver,
                                DocumentsContract.buildDocumentUriUsingTree(treeUri, staleTmp.docId)
                            )
                        }
                    }

                    // Create temporary file using octet-stream so DocumentProviders do not alter .tmp extension
                    val tmpUri = DocumentsContract.createDocument(
                        ctx.contentResolver,
                        parentDocUri,
                        "application/octet-stream",
                        tmpName
                    ) ?: throw SiteStoragePermissionException(server.folderUri, "Não foi possível criar $tmpName via SAF.")
                    createdTmpUri = tmpUri

                    val outStream = runCatching {
                        ctx.contentResolver.openOutputStream(tmpUri, "wt")
                    }.getOrNull() ?: ctx.contentResolver.openOutputStream(tmpUri, "w")
                        ?: throw SiteStoragePermissionException(server.folderUri, "Não foi possível abrir escrita para $tmpName.")

                    val written = try {
                        outStream.use { out ->
                            val count = writer(out)
                            out.flush()
                            count
                        }
                    } catch (t: Throwable) {
                        runCatching { DocumentsContract.deleteDocument(ctx.contentResolver, tmpUri) }
                        createdTmpUri = null
                        throw t
                    }

                    // Delete previous main file before renaming .tmp -> main
                    findSafChild(ctx, treeUri, parentDocId, fileName)?.let { existing ->
                        val existingUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, existing.docId)
                        DocumentsContract.deleteDocument(ctx.contentResolver, existingUri)
                    }

                    val renamed = DocumentsContract.renameDocument(ctx.contentResolver, tmpUri, fileName)
                    if (renamed == null) {
                        runCatching { DocumentsContract.deleteDocument(ctx.contentResolver, tmpUri) }
                        throw IOException("Falha ao renomear $tmpName para $fileName via SAF.")
                    }
                    createdTmpUri = null
                    _unwritableFolders.update { it - folderKey }
                    written
                } catch (se: SecurityException) {
                    createdTmpUri?.let { u -> runCatching { DocumentsContract.deleteDocument(ctx.contentResolver, u) } }
                    markFolderUnwritable(folderKey)
                    throw SiteStoragePermissionException(server.folderUri, "Sem permissão de escrita SAF.", se)
                } catch (e: SiteStoragePermissionException) {
                    createdTmpUri?.let { u -> runCatching { DocumentsContract.deleteDocument(ctx.contentResolver, u) } }
                    throw e
                } catch (aborted: StreamAbortedException) {
                    createdTmpUri?.let { u -> runCatching { DocumentsContract.deleteDocument(ctx.contentResolver, u) } }
                    throw aborted
                } catch (iae: IllegalArgumentException) {
                    createdTmpUri?.let { u -> runCatching { DocumentsContract.deleteDocument(ctx.contentResolver, u) } }
                    if (!hasWritePermission(server.folderUri, FolderSourceType.SAF_TREE)) {
                        markFolderUnwritable(folderKey)
                        throw SiteStoragePermissionException(server.folderUri, "Pasta SAF só de leitura.", iae)
                    }
                    throw iae
                }
            }
        }
    }

    fun writeTextAtomic(
        server: ServerInstance,
        relSegments: List<String>,
        text: String,
        mimeType: String = "application/json"
    ) {
        writeBytesAtomic(server, relSegments, text.toByteArray(Charsets.UTF_8), mimeType)
    }

    fun deleteFile(server: ServerInstance, relSegments: List<String>): Boolean {
        require(relSegments.isNotEmpty())
        val folderKey = normalizeFolderKey(server.folderUri)
        return when (server.folderSourceType) {
            FolderSourceType.LOCAL_DIR -> {
                val root = resolveLocalRootDir(server.folderUri) ?: return false
                val target = resolveLocalFile(root, relSegments)
                val tmp = File(target.parentFile, "${target.name}$TMP_SUFFIX")
                if (!root.canWrite()) {
                    markFolderUnwritable(folderKey)
                    throw SiteStoragePermissionException(server.folderUri, "Pasta sem permissão de escrita.")
                }
                val d1 = if (target.exists()) target.delete() else false
                val d2 = if (tmp.exists()) tmp.delete() else false
                d1 || d2
            }
            FolderSourceType.SAF_TREE -> {
                val ctx = context ?: return false
                val treeUri = Uri.parse(server.folderUri)
                try {
                    val parentDocId = findSafDirectory(ctx, treeUri, relSegments.dropLast(1)) ?: return false
                    val name = relSegments.last()
                    var deletedAny = false
                    findSafChild(ctx, treeUri, parentDocId, name)?.let { existing ->
                        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, existing.docId)
                        if (DocumentsContract.deleteDocument(ctx.contentResolver, uri)) deletedAny = true
                    }
                    findSafChild(ctx, treeUri, parentDocId, "$name$TMP_SUFFIX")?.let { existingTmp ->
                        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, existingTmp.docId)
                        if (DocumentsContract.deleteDocument(ctx.contentResolver, uri)) deletedAny = true
                    }
                    deletedAny
                } catch (se: SecurityException) {
                    markFolderUnwritable(folderKey)
                    throw SiteStoragePermissionException(server.folderUri, "Sem permissão de escrita SAF.", se)
                }
            }
        }
    }

    fun openFileResourceAtomic(
        server: ServerInstance,
        relSegments: List<String>,
        mimeType: String
    ): ResolvedResource.FileResource? {
        require(relSegments.isNotEmpty())
        return when (server.folderSourceType) {
            FolderSourceType.LOCAL_DIR -> {
                val root = resolveLocalRootDir(server.folderUri) ?: return null
                val target = resolveLocalFile(root, relSegments)
                val effective = when {
                    target.exists() && target.isFile -> target
                    else -> {
                        val tmp = File(target.parentFile, "${target.name}$TMP_SUFFIX")
                        if (tmp.exists() && tmp.isFile) tmp else null
                    }
                } ?: return null
                ResolvedResource.FileResource(
                    name = relSegments.last(),
                    mimeType = mimeType,
                    sizeBytes = effective.length(),
                    lastModified = effective.lastModified(),
                    openStream = { runCatching { FileInputStream(effective) }.getOrNull() }
                )
            }
            FolderSourceType.SAF_TREE -> {
                val ctx = context ?: return null
                val treeUri = Uri.parse(server.folderUri)
                val parentDocId = findSafDirectory(ctx, treeUri, relSegments.dropLast(1)) ?: return null
                val name = relSegments.last()
                val node = findSafChild(ctx, treeUri, parentDocId, name)
                    ?: findSafChild(ctx, treeUri, parentDocId, "$name$TMP_SUFFIX")
                    ?: return null
                if (node.isDirectory) return null
                val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, node.docId)
                ResolvedResource.FileResource(
                    name = name,
                    mimeType = mimeType,
                    sizeBytes = node.sizeBytes,
                    lastModified = node.lastModified,
                    openStream = { runCatching { ctx.contentResolver.openInputStream(docUri) }.getOrNull() }
                )
            }
        }
    }

    // --- Cached JSON Object Read/Write (A3) ---

    fun readCachedJsonObject(server: ServerInstance, relSegments: List<String>): JSONObject {
        val folderKey = normalizeFolderKey(server.folderUri)
        val cacheKey = "$folderKey|${relSegments.joinToString("/")}"
        val stat = statAtomic(server, relSegments) ?: run {
            jsonCache.remove(cacheKey)
            return JSONObject()
        }
        val cached = jsonCache[cacheKey]
        if (cached != null && cached.lastModified == stat.lastModified && cached.sizeBytes == stat.sizeBytes) {
            return runCatching { JSONObject(cached.rawJson) }.getOrElse { JSONObject() }
        }
        val text = readTextAtomic(server, relSegments) ?: return JSONObject()
        val parsed = runCatching { JSONObject(text) }.getOrElse { JSONObject() }
        val normalized = parsed.toString()
        jsonCache[cacheKey] = CachedJsonEntry(stat.lastModified, stat.sizeBytes, normalized)
        return runCatching { JSONObject(normalized) }.getOrElse { JSONObject() }
    }

    fun writeCachedJsonObject(server: ServerInstance, relSegments: List<String>, obj: JSONObject) {
        val raw = obj.toString()
        writeTextAtomic(server, relSegments, raw, "application/json")
        val folderKey = normalizeFolderKey(server.folderUri)
        val cacheKey = "$folderKey|${relSegments.joinToString("/")}"
        val stat = statAtomic(server, relSegments)
        if (stat != null) {
            jsonCache[cacheKey] = CachedJsonEntry(stat.lastModified, stat.sizeBytes, raw)
        } else {
            jsonCache.remove(cacheKey)
        }
        notifyChanged()
    }

    // --- One-Time Migration from Room (A5) ---

    fun ensureBabyFeedMigrated(server: ServerInstance, database: AppDatabase?): Boolean {
        val key = normalizeFolderKey(server.folderUri)
        if (key.isBlank()) return false
        if (key in migratedBabyFeedFolders) {
            // Double-check file wasn't externally deleted
            if (exists(server, "babycare", "users.json")) return false
            migratedBabyFeedFolders.remove(key)
        }
        return withFolderLock(server.folderUri) {
            if (exists(server, "babycare", "users.json")) {
                migratedBabyFeedFolders.add(key)
                return@withFolderLock false
            }
            val dao = database?.babyFeedDao()
            val usersObj = JSONObject()
            val sessionsObj = JSONObject()
            val pushSubsObj = JSONObject()
            val pushEventsObj = JSONObject()

            if (dao != null) {
                val users = runCatching { dao.getAllUsers() }.getOrDefault(emptyList())
                users.forEach { u ->
                    usersObj.put(u.username, babyFeedUserToJson(u))
                }
                val sessions = runCatching { dao.getAllSessions() }.getOrDefault(emptyList())
                sessions.forEach { s ->
                    sessionsObj.put(
                        s.tokenHash,
                        JSONObject()
                            .put("user", s.username)
                            .put("created", s.created)
                            .put("seen", s.seen)
                    )
                }
                val dataRows = runCatching { dao.getAllData() }.getOrDefault(emptyList())
                dataRows.forEach { d ->
                    val dataJson = runCatching { JSONObject(d.json) }.getOrElse { JSONObject() }
                    val fileObj = JSONObject()
                        .put("rev", d.rev)
                        .put("updated", d.updated)
                        .put("data", dataJson)
                    writeTextAtomic(
                        server,
                        listOf("babycare", "data", "${babyFeedDataFileHash(d.username)}.json"),
                        fileObj.toString(),
                        "application/json"
                    )
                }
                val pushSubs = runCatching { dao.getAllPushSubs() }.getOrDefault(emptyList())
                pushSubs.groupBy { it.username }.forEach { (user, list) ->
                    val arr = JSONArray()
                    list.forEach { sub ->
                        arr.put(
                            JSONObject()
                                .put("endpoint", sub.endpoint)
                                .put(
                                    "keys",
                                    JSONObject()
                                        .put("p256dh", sub.p256dh)
                                        .put("auth", sub.auth)
                                )
                                .put("added", sub.added)
                        )
                    }
                    pushSubsObj.put(user, arr)
                }
                val pushEvents = runCatching { dao.getAllPushEvents() }.getOrDefault(emptyList())
                pushEvents.groupBy { it.username }.forEach { (user, list) ->
                    val evMap = JSONObject()
                    list.forEach { ev ->
                        evMap.put(
                            ev.id,
                            JSONObject()
                                .put("at", ev.at)
                                .put("title", ev.title)
                                .put("body", ev.body)
                                .put("silent", ev.silent != 0)
                        )
                    }
                    pushEventsObj.put(user, evMap)
                }
            }

            writeCachedJsonObject(server, listOf("babycare", "users.json"), usersObj)
            if (sessionsObj.length() > 0 || !exists(server, "babycare", "sessions.json")) {
                writeCachedJsonObject(server, listOf("babycare", "sessions.json"), sessionsObj)
            }
            if ((pushSubsObj.length() > 0 || pushEventsObj.length() > 0) &&
                !exists(server, "babycare", "push", "state.json")
            ) {
                val stateObj = JSONObject()
                    .put("subs", pushSubsObj)
                    .put("events", pushEventsObj)
                writeTextAtomic(server, listOf("babycare", "push", "state.json"), stateObj.toString(), "application/json")
            }

            // Migrate legacy app-level VAPID key (filesDir/push/vapid.pk8) so existing subscriptions stay valid
            val legacyPk8 = context?.let { File(File(it.filesDir, "push"), "vapid.pk8") }
            if (legacyPk8 != null && legacyPk8.exists() && !exists(server, "babycare", "push", "vapid.pem")) {
                runCatching {
                    val pk8Der = legacyPk8.readBytes()
                    // Verify it parses cleanly before writing PEM
                    EcP256KeyCodec.loadKeyPairFromPkcs8Der(pk8Der)
                    val pem = EcP256KeyCodec.encodePkcs8DerToPem(pk8Der)
                    writeTextAtomic(server, listOf("babycare", "push", "vapid.pem"), pem, "application/x-pem-file")
                }
            }

            migratedBabyFeedFolders.add(key)
            true
        }
    }

    fun ensureBackendMigrated(
        server: ServerInstance,
        database: AppDatabase?,
        allServers: List<ServerInstance> = listOf(server)
    ): Boolean {
        val key = normalizeFolderKey(server.folderUri)
        if (key.isBlank()) return false
        if (key in migratedBackendFolders) {
            if (exists(server, "backend", "users.json")) return false
            migratedBackendFolders.remove(key)
        }
        return withFolderLock(server.folderUri) {
            if (exists(server, "backend", "users.json")) {
                migratedBackendFolders.add(key)
                return@withFolderLock false
            }
            val dao = database?.serverBackendDao()
            val matchingServerIds = allServers
                .filter { normalizeFolderKey(it.folderUri) == key }
                .map { it.id }
                .toMutableSet()
                .apply { add(server.id) }

            val usersObj = JSONObject()
            val sessionsObj = JSONObject()

            if (dao != null) {
                runBlocking {
                    val users = runCatching { dao.getAllUsers() }.getOrDefault(emptyList())
                        .filter { it.serverId in matchingServerIds }
                    users.forEach { u ->
                        usersObj.put(
                            u.username,
                            JSONObject()
                                .put("username", u.username)
                                .put("displayName", u.displayName)
                                .put("role", u.role)
                                .put("passwordSalt", u.passwordSalt)
                                .put("passwordHash", u.passwordHash)
                                .put("createdAt", u.createdAt)
                                .put("lastLoginAt", u.lastLoginAt ?: JSONObject.NULL)
                        )
                    }

                    val sessions = runCatching { dao.getAllSessions() }.getOrDefault(emptyList())
                        .filter { it.serverId in matchingServerIds }
                    sessions.forEach { s ->
                        val hashedKey = com.example.security.PasswordHasher.sha256Hex(s.token)
                        sessionsObj.put(
                            hashedKey,
                            JSONObject()
                                .put("username", s.username)
                                .put("displayName", s.displayName)
                                .put("role", s.role)
                                .put("createdAt", s.createdAt)
                                .put("expiresAt", s.expiresAt)
                                .put("hashed", true)
                        )
                    }

                    val records = runCatching { dao.getAllRecords() }.getOrDefault(emptyList())
                        .filter { it.serverId in matchingServerIds }
                    records.groupBy { it.collection }.forEach { (col, list) ->
                        val colObj = JSONObject()
                        list.forEach { rec ->
                            colObj.put(
                                rec.recordKey,
                                JSONObject()
                                    .put("owner", rec.ownerUsername ?: JSONObject.NULL)
                                    .put("payload", parseJsonAnyOrString(rec.payloadJson))
                                    .put("createdAt", rec.createdAt)
                                    .put("updatedAt", rec.updatedAt)
                            )
                        }
                        writeTextAtomic(
                            server,
                            listOf("backend", "collections", "$col.json"),
                            colObj.toString(),
                            "application/json"
                        )
                    }
                }
            }

            writeCachedJsonObject(server, listOf("backend", "users.json"), usersObj)
            if (sessionsObj.length() > 0 || !exists(server, "backend", "sessions.json")) {
                writeCachedJsonObject(server, listOf("backend", "sessions.json"), sessionsObj)
            }
            migratedBackendFolders.add(key)
            true
        }
    }

    // --- Backend Collection Listing ---

    fun listBackendCollections(server: ServerInstance): List<String> {
        return listDirectoryChildren(server, listOf("backend", "collections"))
            .filter { !it.isDirectory && it.name.endsWith(".json", ignoreCase = true) && !it.name.endsWith(TMP_SUFFIX) }
            .map { it.name.removeSuffix(".json") }
            .sorted()
    }

    // --- BabyFeed Inspection Helpers (for StorageScreen / Dashboard) ---

    fun listBabyFeedUsers(server: ServerInstance): List<BabyFeedUser> {
        val obj = readCachedJsonObject(server, listOf("babycare", "users.json"))
        val out = mutableListOf<BabyFeedUser>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val username = keys.next()
            val u = obj.optJSONObject(username) ?: continue
            val rec = u.optJSONObject("recovery")
            out.add(
                BabyFeedUser(
                    username = username,
                    salt = u.optString("salt", ""),
                    hash = u.optString("hash", ""),
                    iterations = u.optInt("iterations", 240_000),
                    created = u.optLong("created", 0L),
                    recoverySalt = rec?.optString("salt", "") ?: "",
                    recoveryHash = rec?.optString("hash", "") ?: "",
                    recoveryIterations = rec?.optInt("iterations", 0) ?: 0
                )
            )
        }
        return out.sortedByDescending { it.created }
    }

    fun listBabyFeedSessions(server: ServerInstance): List<BabyFeedSession> {
        val obj = readCachedJsonObject(server, listOf("babycare", "sessions.json"))
        val out = mutableListOf<BabyFeedSession>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val tokenHash = keys.next()
            val s = obj.optJSONObject(tokenHash) ?: continue
            out.add(
                BabyFeedSession(
                    tokenHash = tokenHash,
                    username = s.optString("user", ""),
                    created = s.optLong("created", 0L),
                    seen = s.optLong("seen", 0L)
                )
            )
        }
        return out.sortedByDescending { it.seen }
    }

    fun listBabyFeedData(server: ServerInstance): List<BabyFeedData> {
        val users = listBabyFeedUsers(server)
        val out = mutableListOf<BabyFeedData>()
        for (u in users) {
            val fileHash = babyFeedDataFileHash(u.username)
            val raw = readTextAtomic(server, listOf("babycare", "data", "$fileHash.json")) ?: continue
            val obj = runCatching { JSONObject(raw) }.getOrNull() ?: continue
            val dataVal = obj.opt("data")
            val dataStr = when (dataVal) {
                is JSONObject -> dataVal.toString()
                is JSONArray -> dataVal.toString()
                null, JSONObject.NULL -> "{}"
                else -> dataVal.toString()
            }
            out.add(
                BabyFeedData(
                    username = u.username,
                    rev = obj.optInt("rev", 0),
                    updated = obj.optLong("updated", 0L),
                    json = dataStr
                )
            )
        }
        return out.sortedByDescending { it.updated }
    }

    fun listBackendUsers(server: ServerInstance): List<ServerUser> {
        val obj = readCachedJsonObject(server, listOf("backend", "users.json"))
        val out = mutableListOf<ServerUser>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val username = keys.next()
            val u = obj.optJSONObject(username) ?: continue
            out.add(
                ServerUser(
                    serverId = server.id,
                    username = username,
                    displayName = u.optString("displayName", username),
                    role = u.optString("role", "user"),
                    passwordSalt = u.optString("passwordSalt", ""),
                    passwordHash = u.optString("passwordHash", ""),
                    createdAt = u.optLong("createdAt", 0L),
                    lastLoginAt = if (u.isNull("lastLoginAt")) null else u.optLong("lastLoginAt")
                )
            )
        }
        return out.sortedByDescending { it.createdAt }
    }

    fun listBackendSessions(server: ServerInstance): List<ServerSession> {
        val obj = readCachedJsonObject(server, listOf("backend", "sessions.json"))
        val out = mutableListOf<ServerSession>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val token = keys.next()
            val s = obj.optJSONObject(token) ?: continue
            out.add(
                ServerSession(
                    token = token,
                    serverId = server.id,
                    username = s.optString("username", ""),
                    displayName = s.optString("displayName", ""),
                    role = s.optString("role", "user"),
                    createdAt = s.optLong("createdAt", 0L),
                    expiresAt = s.optLong("expiresAt", 0L)
                )
            )
        }
        return out.sortedByDescending { it.createdAt }
    }

    fun listBackendRecords(server: ServerInstance): List<ServerDataRecord> {
        val cols = listBackendCollections(server)
        val out = mutableListOf<ServerDataRecord>()
        for (col in cols) {
            val raw = readTextAtomic(server, listOf("backend", "collections", "$col.json")) ?: continue
            val colObj = runCatching { JSONObject(raw) }.getOrNull() ?: continue
            val keys = colObj.keys()
            while (keys.hasNext()) {
                val recKey = keys.next()
                val item = colObj.optJSONObject(recKey) ?: continue
                val payloadRaw = item.opt("payload")
                val payloadJson = when (payloadRaw) {
                    is JSONObject -> payloadRaw.toString()
                    is JSONArray -> payloadRaw.toString()
                    null, JSONObject.NULL -> "{}"
                    else -> payloadRaw.toString()
                }
                out.add(
                    ServerDataRecord(
                        serverId = server.id,
                        collection = col,
                        recordKey = recKey,
                        ownerUsername = if (item.isNull("owner")) null else item.optString("owner").takeIf { it.isNotBlank() },
                        payloadJson = payloadJson,
                        createdAt = item.optLong("createdAt", 0L),
                        updatedAt = item.optLong("updatedAt", 0L)
                    )
                )
            }
        }
        return out.sortedByDescending { it.updatedAt }
    }

    // --- Uploaded Files Listing & Inspection (Section C & D) ---

    fun listUploadedFilesForUser(server: ServerInstance, owner: String): List<SiteUploadedFile> {
        val results = mutableListOf<SiteUploadedFile>()
        collectUploadedFilesRecursive(
            server = server,
            owner = owner,
            subSegments = emptyList(),
            depth = 0,
            out = results
        )
        return results.sortedByDescending { it.updated }
    }

    fun listAllUploadedFiles(server: ServerInstance): List<SiteUploadedFile> {
        val owners = listDirectoryChildren(server, listOf("files"))
            .filter { it.isDirectory }
            .map { it.name }
            .sorted()
        val out = mutableListOf<SiteUploadedFile>()
        for (owner in owners) {
            out.addAll(listUploadedFilesForUser(server, owner))
        }
        return out.sortedByDescending { it.updated }
    }

    fun listBabyFeedFiles(server: ServerInstance, userIdHash: String): List<BabyFeedFileEntry> {
        return listDirectoryChildren(server, listOf("files", "babycare", userIdHash))
            .filter { !it.isDirectory && !it.name.endsWith(TMP_SUFFIX) && !it.name.startsWith(".tmp-") }
            .map {
                BabyFeedFileEntry(
                    name = it.name,
                    size = it.sizeBytes.coerceAtLeast(0L),
                    updated = it.lastModified
                )
            }
            .sortedByDescending { it.updated }
    }

    private fun collectUploadedFilesRecursive(
        server: ServerInstance,
        owner: String,
        subSegments: List<String>,
        depth: Int,
        out: MutableList<SiteUploadedFile>
    ) {
        if (depth > 3) return
        val dirPath = listOf("files", owner) + subSegments
        val children = listDirectoryChildren(server, dirPath)
        val metaByFileName = children
            .filter { !it.isDirectory && it.name.endsWith(META_SUFFIX) }
            .associateBy { it.name.removeSuffix(META_SUFFIX) }

        for (child in children) {
            if (child.isDirectory) {
                collectUploadedFilesRecursive(server, owner, subSegments + child.name, depth + 1, out)
            } else {
                if (child.name.endsWith(META_SUFFIX) || child.name.endsWith(TMP_SUFFIX) || child.name.startsWith(".tmp-")) continue
                val relName = (subSegments + child.name).joinToString("/")
                val metaJson = if (metaByFileName.containsKey(child.name)) {
                    readTextAtomic(server, dirPath + "${child.name}$META_SUFFIX")
                        ?.let { runCatching { JSONObject(it) }.getOrNull() }
                } else null
                val mime = metaJson?.optString("type")?.takeIf { it.isNotBlank() }
                    ?: MimeTypes.fromFilename(child.name)
                val size = metaJson?.optLong("size", child.sizeBytes)?.takeIf { it >= 0L }
                    ?: child.sizeBytes.coerceAtLeast(0L)
                val updated = metaJson?.optLong("updated", child.lastModified)?.takeIf { it > 0L }
                    ?: child.lastModified
                out.add(
                    SiteUploadedFile(
                        siteFolderUri = server.folderUri,
                        siteName = server.name,
                        owner = owner,
                        relativeName = relName,
                        sizeBytes = size,
                        mimeType = mime,
                        updated = updated
                    )
                )
            }
        }
    }

    fun inspectSiteStorage(server: ServerInstance): SiteStorageSummary {
        val totalBytes = calculateDirectorySize(server, emptyList())
        val bfUsersCount = runCatching { listBabyFeedUsers(server).size }.getOrDefault(0)
        val backendUsersCount = runCatching { listBackendUsers(server).size }.getOrDefault(0)
        val backendRecordsCount = runCatching { listBackendRecords(server).size }.getOrDefault(0)
        val uploadedFiles = runCatching { listAllUploadedFiles(server) }.getOrDefault(emptyList())
        val writeMissing = !hasWritePermission(server)
        return SiteStorageSummary(
            folderUri = server.folderUri,
            folderDisplayName = server.folderDisplayName.ifBlank { server.name },
            totalBytes = totalBytes,
            babyFeedUserCount = bfUsersCount,
            backendUserCount = backendUsersCount,
            backendRecordCount = backendRecordsCount,
            uploadedFileCount = uploadedFiles.size,
            uploadedFilesBytes = uploadedFiles.sumOf { it.sizeBytes },
            writePermissionMissing = writeMissing
        )
    }

    // --- Internal Low-Level Directory / Stat Helpers ---

    private data class DirChildInfo(
        val name: String,
        val isDirectory: Boolean,
        val sizeBytes: Long,
        val lastModified: Long
    )

    private fun listDirectoryChildren(server: ServerInstance, relDirSegments: List<String>): List<DirChildInfo> {
        return when (server.folderSourceType) {
            FolderSourceType.LOCAL_DIR -> {
                val root = resolveLocalRootDir(server.folderUri) ?: return emptyList()
                val dir = resolveLocalFile(root, relDirSegments)
                if (!dir.exists() || !dir.isDirectory) return emptyList()
                dir.listFiles()?.map { f ->
                    DirChildInfo(
                        name = f.name,
                        isDirectory = f.isDirectory,
                        sizeBytes = if (f.isFile) f.length() else 0L,
                        lastModified = f.lastModified()
                    )
                }.orEmpty()
            }
            FolderSourceType.SAF_TREE -> {
                val ctx = context ?: return emptyList()
                val treeUri = Uri.parse(server.folderUri)
                val parentDocId = findSafDirectory(ctx, treeUri, relDirSegments) ?: return emptyList()
                listSafChildren(ctx, treeUri, parentDocId).map { c ->
                    DirChildInfo(
                        name = c.name,
                        isDirectory = c.isDirectory,
                        sizeBytes = if (c.isDirectory) 0L else c.sizeBytes.coerceAtLeast(0L),
                        lastModified = c.lastModified
                    )
                }
            }
        }
    }

    private fun calculateDirectorySize(server: ServerInstance, relDirSegments: List<String>, depth: Int = 0): Long {
        if (depth > 6) return 0L
        val children = listDirectoryChildren(server, relDirSegments)
        var sum = 0L
        for (child in children) {
            sum += if (child.isDirectory) {
                calculateDirectorySize(server, relDirSegments + child.name, depth + 1)
            } else {
                child.sizeBytes.coerceAtLeast(0L)
            }
        }
        return sum
    }

    private fun statAtomic(server: ServerInstance, relSegments: List<String>): FileStat? {
        return when (server.folderSourceType) {
            FolderSourceType.LOCAL_DIR -> {
                val root = resolveLocalRootDir(server.folderUri) ?: return null
                val target = resolveLocalFile(root, relSegments)
                val effective = when {
                    target.exists() && target.isFile -> target
                    else -> {
                        val tmp = File(target.parentFile, "${target.name}$TMP_SUFFIX")
                        if (tmp.exists() && tmp.isFile) tmp else null
                    }
                } ?: return null
                FileStat(effective.lastModified(), effective.length())
            }
            FolderSourceType.SAF_TREE -> {
                val ctx = context ?: return null
                val treeUri = Uri.parse(server.folderUri)
                val parentDocId = findSafDirectory(ctx, treeUri, relSegments.dropLast(1)) ?: return null
                val name = relSegments.last()
                val node = findSafChild(ctx, treeUri, parentDocId, name)
                    ?: findSafChild(ctx, treeUri, parentDocId, "$name$TMP_SUFFIX")
                    ?: return null
                if (node.isDirectory) return null
                FileStat(node.lastModified, node.sizeBytes)
            }
        }
    }

    private fun resolveLocalRootDir(folderUri: String): File? {
        if (folderUri.isBlank()) return null
        val path = if (folderUri.startsWith("file://")) {
            runCatching { Uri.parse(folderUri).path }.getOrNull()
        } else {
            folderUri
        } ?: return null
        return File(path)
    }

    private fun resolveLocalFile(siteRoot: File, relSegments: List<String>): File {
        var current = File(siteRoot, DATA_DIR_NAME)
        for (seg in relSegments) {
            current = File(current, seg)
        }
        return current
    }

    private fun findSafDirectory(ctx: Context, treeUri: Uri, relDirSegments: List<String>): String? {
        val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return null
        var current = findSafChild(ctx, treeUri, rootDocId, DATA_DIR_NAME)?.takeIf { it.isDirectory }?.docId
            ?: return null
        for (seg in relDirSegments) {
            current = findSafChild(ctx, treeUri, current, seg)?.takeIf { it.isDirectory }?.docId ?: return null
        }
        return current
    }

    private fun ensureSafDirectory(ctx: Context, treeUri: Uri, relDirSegments: List<String>): String {
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        var currentDocId = ensureSingleSafDir(ctx, treeUri, rootDocId, DATA_DIR_NAME)
        for (seg in relDirSegments) {
            currentDocId = ensureSingleSafDir(ctx, treeUri, currentDocId, seg)
        }
        return currentDocId
    }

    private fun ensureSingleSafDir(ctx: Context, treeUri: Uri, parentDocId: String, dirName: String): String {
        val existing = findSafChild(ctx, treeUri, parentDocId, dirName)
        if (existing != null && existing.isDirectory) {
            return existing.docId
        }
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
        val created = DocumentsContract.createDocument(
            ctx.contentResolver,
            parentUri,
            DocumentsContract.Document.MIME_TYPE_DIR,
            dirName
        ) ?: throw SiteStoragePermissionException(treeUri.toString(), "Não foi possível criar pasta $dirName via SAF.")
        return DocumentsContract.getDocumentId(created)
    }

    private fun findSafChild(ctx: Context, treeUri: Uri, parentDocId: String, name: String): SafChild? {
        return listSafChildren(ctx, treeUri, parentDocId).firstOrNull { it.name == name }
    }

    private fun listSafChildren(ctx: Context, treeUri: Uri, parentDocId: String): List<SafChild> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )
        val out = mutableListOf<SafChild>()
        runCatching {
            ctx.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
                val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                val modIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                while (c.moveToNext()) {
                    val docId = if (idIdx >= 0) c.getString(idIdx).orEmpty() else ""
                    val name = if (nameIdx >= 0) c.getString(nameIdx).orEmpty() else ""
                    val mime = if (mimeIdx >= 0) c.getString(mimeIdx).orEmpty() else ""
                    val size = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx) else -1L
                    val mod = if (modIdx >= 0 && !c.isNull(modIdx)) c.getLong(modIdx) else 0L
                    if (docId.isNotBlank() && name.isNotBlank()) {
                        out.add(SafChild(docId, name, mime, size, mod))
                    }
                }
            }
        }
        return out
    }

    private fun parseJsonAnyOrString(raw: String): Any {
        val trimmed = raw.trim()
        if (trimmed.startsWith("{")) {
            runCatching { return JSONObject(trimmed) }
        } else if (trimmed.startsWith("[")) {
            runCatching { return JSONArray(trimmed) }
        }
        return raw
    }

    companion object {
        const val DATA_DIR_NAME = "localhost-data"
        const val TMP_SUFFIX = ".tmp"
        const val META_SUFFIX = ".meta.json"

        fun babyFeedDataFileHash(username: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(username.trim().lowercase(Locale.US).toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }.take(32)
        }

        fun babyFeedUserToJson(u: BabyFeedUser): JSONObject {
            val obj = JSONObject()
                .put("salt", u.salt)
                .put("hash", u.hash)
                .put("iterations", u.iterations)
                .put("created", u.created)
            if (u.recoverySalt.isNotEmpty() && u.recoveryHash.isNotEmpty() && u.recoveryIterations > 0) {
                obj.put(
                    "recovery",
                    JSONObject()
                        .put("salt", u.recoverySalt)
                        .put("hash", u.recoveryHash)
                        .put("iterations", u.recoveryIterations)
                )
            }
            return obj
        }
    }
}
