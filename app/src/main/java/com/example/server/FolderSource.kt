package com.example.server

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.example.data.model.FolderEntry
import com.example.data.model.FolderSourceType
import com.example.data.model.ServerInstance
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap

sealed class ResolvedResource {
    data class FileResource(
        val name: String,
        val mimeType: String,
        val sizeBytes: Long,
        val lastModified: Long,
        val openStream: () -> InputStream?
    ) : ResolvedResource()

    data class DirectoryResource(
        val relativePath: String,
        val entries: List<FolderEntry>,
        val indexFile: FileResource?
    ) : ResolvedResource()

    data object NotFound : ResolvedResource()
    data object Forbidden : ResolvedResource()
}

open class FolderSource(private val context: Context) {

    private data class CachedSafChildren(
        val fetchedAtMs: Long,
        val nodes: List<SafNode>
    )

    private val safChildrenCache = ConcurrentHashMap<String, CachedSafChildren>()

    fun invalidateCache() {
        safChildrenCache.clear()
    }

    open fun resolve(server: ServerInstance, rawRequestPath: String): ResolvedResource {
        val segments = sanitizePathSegments(rawRequestPath) ?: return ResolvedResource.Forbidden
        if (segments.any { it.equals(SiteDataStorage.DATA_DIR_NAME, ignoreCase = true) }) {
            return ResolvedResource.NotFound
        }

        return when (server.folderSourceType) {
            FolderSourceType.LOCAL_DIR -> resolveLocalDir(server.folderUri, segments, server.pythonEnabled)
            FolderSourceType.SAF_TREE -> resolveSafTree(Uri.parse(server.folderUri), segments, server.pythonEnabled)
        }
    }

    fun readRelativeText(server: ServerInstance, relativePath: String): String? {
        val normalized = if (relativePath.startsWith("/")) relativePath else "/$relativePath"
        val res = resolve(server, normalized) as? ResolvedResource.FileResource ?: return null
        return runCatching {
            res.openStream()?.use { it.readBytes().toString(Charsets.UTF_8) }
        }.getOrNull()
    }

    fun listRootEntries(server: ServerInstance): List<FolderEntry> {
        return when (val res = resolve(server, "/")) {
            is ResolvedResource.DirectoryResource -> res.entries
            else -> emptyList()
        }
    }

    private fun resolveLocalDir(rootPathOrUri: String, segments: List<String>, pythonEnabled: Boolean): ResolvedResource {
        val cleanPath = if (rootPathOrUri.startsWith("file://")) {
            Uri.parse(rootPathOrUri).path ?: return ResolvedResource.NotFound
        } else {
            rootPathOrUri
        }
        val rootDir = File(cleanPath)
        if (!rootDir.exists() || !rootDir.isDirectory) return ResolvedResource.NotFound

        var current = rootDir
        for (seg in segments) {
            current = File(current, seg)
        }
        val canonicalRoot = rootDir.canonicalPath
        val canonicalTarget = current.canonicalPath
        if (canonicalTarget != canonicalRoot && !canonicalTarget.startsWith("$canonicalRoot${File.separator}")) {
            return ResolvedResource.Forbidden
        }
        if (!current.exists()) return ResolvedResource.NotFound

        if (current.isFile) {
            val mime = MimeTypes.fromFilename(current.name)
            return ResolvedResource.FileResource(
                name = current.name,
                mimeType = mime,
                sizeBytes = current.length(),
                lastModified = current.lastModified(),
                openStream = { FileInputStream(current) }
            )
        }

        val children = current.listFiles()
            ?.filterNot { it.name.equals(SiteDataStorage.DATA_DIR_NAME, ignoreCase = true) }
            ?.sortedWith(
                compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() }
            )?.map { f ->
                FolderEntry(
                    name = f.name,
                    isDirectory = f.isDirectory,
                    sizeBytes = if (f.isFile) f.length() else 0L,
                    lastModified = f.lastModified(),
                    mimeType = if (f.isDirectory) "inode/directory" else MimeTypes.fromFilename(f.name)
                )
            } ?: emptyList()

        val indexNames = if (pythonEnabled) {
            listOf("index.html", "index.htm", "index.py", "app.py", "main.py")
        } else {
            listOf("index.html", "index.htm")
        }
        val indexCandidate = indexNames
            .map { File(current, it) }
            .firstOrNull { it.exists() && it.isFile }
            ?.let { idx ->
                ResolvedResource.FileResource(
                    name = idx.name,
                    mimeType = MimeTypes.fromFilename(idx.name),
                    sizeBytes = idx.length(),
                    lastModified = idx.lastModified(),
                    openStream = { FileInputStream(idx) }
                )
            }

        val rel = if (segments.isEmpty()) "/" else "/${segments.joinToString("/")}/"
        return ResolvedResource.DirectoryResource(
            relativePath = rel,
            entries = children,
            indexFile = indexCandidate
        )
    }

    private fun resolveSafTree(treeUri: Uri, segments: List<String>, pythonEnabled: Boolean): ResolvedResource {
        val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return ResolvedResource.NotFound

        var currentDocId = rootDocId
        var currentName = "/"
        var currentMime = DocumentsContract.Document.MIME_TYPE_DIR
        var currentSize = -1L
        var currentModified = 0L

        for (segment in segments) {
            val child = findChildInSaf(treeUri, currentDocId, segment) ?: return ResolvedResource.NotFound
            currentDocId = child.docId
            currentName = child.name
            currentMime = child.mimeType
            currentSize = child.size
            currentModified = child.lastModified
        }

        val isDir = currentMime == DocumentsContract.Document.MIME_TYPE_DIR
        if (!isDir) {
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, currentDocId)
            val resolvedMime = MimeTypes.knownForFilename(currentName)
                ?: if (currentMime.isBlank() || currentMime == "application/octet-stream") {
                    MimeTypes.fromFilename(currentName)
                } else if (currentMime.startsWith("text/") && !currentMime.contains("charset")) {
                    "$currentMime; charset=utf-8"
                } else {
                    currentMime
                }
            return ResolvedResource.FileResource(
                name = currentName,
                mimeType = resolvedMime,
                sizeBytes = currentSize,
                lastModified = currentModified,
                openStream = { context.contentResolver.openInputStream(docUri) }
            )
        }

        val children = listChildrenInSaf(treeUri, currentDocId)
        val entries = children
            .filterNot { it.name.equals(SiteDataStorage.DATA_DIR_NAME, ignoreCase = true) }
            .sortedWith(compareByDescending<SafNode> { it.isDirectory }.thenBy { it.name.lowercase() })
            .map { node ->
                FolderEntry(
                    name = node.name,
                    isDirectory = node.isDirectory,
                    sizeBytes = if (node.isDirectory) 0L else node.size.coerceAtLeast(0L),
                    lastModified = node.lastModified,
                    mimeType = if (node.isDirectory) "inode/directory" else MimeTypes.fromFilename(node.name)
                )
            }

        val htmlIndex = children.firstOrNull {
            !it.isDirectory && (it.name.equals("index.html", ignoreCase = true) ||
                it.name.equals("index.htm", ignoreCase = true))
        }
        val pyIndex = if (htmlIndex == null && pythonEnabled) {
            listOf("index.py", "app.py", "main.py").firstNotNullOfOrNull { target ->
                children.firstOrNull { !it.isDirectory && it.name.equals(target, ignoreCase = true) }
            }
        } else null
        val indexNode = htmlIndex ?: pyIndex
        val indexFile = indexNode?.let { idx ->
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, idx.docId)
            ResolvedResource.FileResource(
                name = idx.name,
                mimeType = MimeTypes.fromFilename(idx.name),
                sizeBytes = idx.size,
                lastModified = idx.lastModified,
                openStream = { context.contentResolver.openInputStream(docUri) }
            )
        }

        val rel = if (segments.isEmpty()) "/" else "/${segments.joinToString("/")}/"
        return ResolvedResource.DirectoryResource(
            relativePath = rel,
            entries = entries,
            indexFile = indexFile
        )
    }

    private data class SafNode(
        val docId: String,
        val name: String,
        val mimeType: String,
        val size: Long,
        val lastModified: Long
    ) {
        val isDirectory: Boolean get() = mimeType == DocumentsContract.Document.MIME_TYPE_DIR
    }

    private fun findChildInSaf(treeUri: Uri, parentDocId: String, targetName: String): SafNode? {
        return listChildrenInSaf(treeUri, parentDocId).firstOrNull { it.name == targetName }
    }

    private fun listChildrenInSaf(treeUri: Uri, parentDocId: String): List<SafNode> {
        val cacheKey = "$treeUri|$parentDocId"
        val now = System.currentTimeMillis()
        val cached = safChildrenCache[cacheKey]
        if (cached != null && (now - cached.fetchedAtMs) <= SAF_CACHE_TTL_MS) {
            return cached.nodes
        }

        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )
        val result = mutableListOf<SafNode>()
        runCatching {
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                val modIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

                while (cursor.moveToNext()) {
                    val docId = if (idIdx >= 0) cursor.getString(idIdx) ?: "" else ""
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx) ?: "" else ""
                    val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx) ?: "" else ""
                    val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else -1L
                    val mod = if (modIdx >= 0 && !cursor.isNull(modIdx)) cursor.getLong(modIdx) else 0L
                    if (docId.isNotBlank() && name.isNotBlank()) {
                        result.add(SafNode(docId, name, mime, size, mod))
                    }
                }
            }
        }
        if (safChildrenCache.size >= SAF_CACHE_MAX_ENTRIES) {
            safChildrenCache.clear()
        }
        safChildrenCache[cacheKey] = CachedSafChildren(now, result)
        return result
    }

    private fun sanitizePathSegments(rawPath: String): List<String>? {
        val pathOnly = rawPath.substringBefore('?').substringBefore('#')
        val decoded = runCatching { URLDecoder.decode(pathOnly, "UTF-8") }.getOrElse { pathOnly }
        val rawSegments = decoded.split('/').filter { it.isNotEmpty() }
        for (seg in rawSegments) {
            if (seg == "." || seg == ".." || seg.contains('\u0000') || seg.contains('\\')) {
                return null
            }
        }
        return rawSegments
    }

    companion object {
        private const val SAF_CACHE_TTL_MS = 3_000L
        private const val SAF_CACHE_MAX_ENTRIES = 250
    }
}
