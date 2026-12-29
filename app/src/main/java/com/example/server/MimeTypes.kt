package com.example.server

import android.webkit.MimeTypeMap
import java.util.Locale

object MimeTypes {
    private val known = mapOf(
        "html" to "text/html; charset=utf-8",
        "htm" to "text/html; charset=utf-8",
        "css" to "text/css; charset=utf-8",
        "js" to "application/javascript; charset=utf-8",
        "mjs" to "application/javascript; charset=utf-8",
        "json" to "application/json; charset=utf-8",
        "webmanifest" to "application/manifest+json; charset=utf-8",
        "manifest" to "application/manifest+json; charset=utf-8",
        "xml" to "application/xml; charset=utf-8",
        "txt" to "text/plain; charset=utf-8",
        "py" to "text/x-python; charset=utf-8",
        "pyw" to "text/x-python; charset=utf-8",
        "md" to "text/markdown; charset=utf-8",
        "csv" to "text/csv; charset=utf-8",
        "svg" to "image/svg+xml",
        "png" to "image/png",
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "gif" to "image/gif",
        "webp" to "image/webp",
        "ico" to "image/x-icon",
        "avif" to "image/avif",
        "mp4" to "video/mp4",
        "webm" to "video/webm",
        "mkv" to "video/x-matroska",
        "mp3" to "audio/mpeg",
        "wav" to "audio/wav",
        "ogg" to "audio/ogg",
        "m4a" to "audio/mp4",
        "pdf" to "application/pdf",
        "zip" to "application/zip",
        "gz" to "application/gzip",
        "tar" to "application/x-tar",
        "woff" to "font/woff",
        "woff2" to "font/woff2",
        "ttf" to "font/ttf",
        "otf" to "font/otf",
        "wasm" to "application/wasm",
        "apk" to "application/vnd.android.package-archive"
    )

    fun knownForFilename(filename: String): String? {
        val ext = filename.substringAfterLast('.', "").lowercase(Locale.US)
        if (ext.isBlank()) return null
        return known[ext]
    }

    fun fromFilename(filename: String): String {
        val ext = filename.substringAfterLast('.', "").lowercase(Locale.US)
        if (ext.isBlank()) return "application/octet-stream"
        known[ext]?.let { return it }
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: "application/octet-stream"
    }
}
