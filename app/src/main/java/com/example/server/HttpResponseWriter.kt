package com.example.server

import com.example.data.model.FolderEntry
import com.example.data.model.ServerInstance
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.GZIPOutputStream

internal object HttpResponseWriter {

    data class CorsPolicy(
        val allowOrigin: String? = null,
        val allowCredentials: Boolean = false,
        val varyOrigin: Boolean = false
    )

    private val httpDateFormatter = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat {
            return SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("GMT")
            }
        }
    }

    private val directoryDateFormatter = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat {
            return SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
        }
    }

    fun sanitizeHeaderName(name: String): String =
        name.replace("\r", "").replace("\n", "").replace("\u0000", "").replace(":", "").trim()

    fun sanitizeHeaderValue(value: String): String =
        value.replace("\r", "").replace("\n", "").replace("\u0000", "").trim()

    fun resolveCorsPolicy(
        corsEnabled: Boolean,
        allowedOrigins: List<String>,
        originHeader: String?
    ): CorsPolicy {
        if (!corsEnabled) return CorsPolicy()
        val cleanOrigin = originHeader?.let { sanitizeHeaderValue(it) }?.takeIf { it.isNotBlank() }
        val cleanAllowlist = allowedOrigins.map { it.trim().trimEnd('/').lowercase(Locale.US) }.filter { it.isNotBlank() }
        if (cleanAllowlist.isEmpty()) {
            // Safe wildcard default: never emit Access-Control-Allow-Credentials with unvalidated Origin
            return CorsPolicy(allowOrigin = "*", allowCredentials = false, varyOrigin = false)
        }
        if (cleanOrigin == null) {
            return CorsPolicy(allowOrigin = null, allowCredentials = false, varyOrigin = true)
        }
        val normalizedOrigin = cleanOrigin.trimEnd('/').lowercase(Locale.US)
        val matched = cleanAllowlist.any { pattern ->
            when {
                pattern == "*" -> true
                pattern == normalizedOrigin -> true
                pattern.startsWith("https://*.") -> {
                    normalizedOrigin.startsWith("https://") &&
                        normalizedOrigin.endsWith(pattern.removePrefix("https://*"))
                }
                pattern.startsWith("http://*.") -> {
                    normalizedOrigin.startsWith("http://") &&
                        normalizedOrigin.endsWith(pattern.removePrefix("http://*"))
                }
                else -> false
            }
        }
        return if (matched) {
            CorsPolicy(allowOrigin = cleanOrigin, allowCredentials = true, varyOrigin = true)
        } else {
            CorsPolicy(allowOrigin = null, allowCredentials = false, varyOrigin = true)
        }
    }

    fun writeCorsPreflight(
        output: OutputStream,
        corsPolicy: CorsPolicy,
        requestedHeaders: String? = null,
        keepAlive: Boolean = false
    ): Long {
        val baseHeaders = listOf("Content-Type", "Authorization", "X-Requested-With", "Cache-Control")
        val extraRequested = requestedHeaders
            ?.split(',')
            ?.map { sanitizeHeaderValue(it) }
            ?.filter { it.isNotBlank() && baseHeaders.none { b -> b.equals(it, ignoreCase = true) } }
            .orEmpty()
        val allowHeaders = (baseHeaders + extraRequested).joinToString(", ")
        val connHeader = if (keepAlive) "keep-alive" else "close"
        val headers = buildString {
            append("HTTP/1.1 204 No Content\r\n")
            if (corsPolicy.allowOrigin != null) {
                append("Access-Control-Allow-Origin: ${corsPolicy.allowOrigin}\r\n")
                if (corsPolicy.allowCredentials) {
                    append("Access-Control-Allow-Credentials: true\r\n")
                }
                append("Access-Control-Allow-Methods: GET, HEAD, POST, PUT, PATCH, DELETE, OPTIONS\r\n")
                append("Access-Control-Allow-Headers: $allowHeaders\r\n")
                append("Access-Control-Max-Age: 86400\r\n")
            }
            if (corsPolicy.varyOrigin) {
                append("Vary: Origin\r\n")
            }
            append("Content-Length: 0\r\n")
            append("Connection: $connHeader\r\n\r\n")
        }.toByteArray(Charsets.US_ASCII)
        output.write(headers)
        output.flush()
        return headers.size.toLong()
    }

    fun writeSimpleResponse(
        output: OutputStream,
        statusCode: Int,
        statusText: String,
        contentType: String,
        body: ByteArray,
        corsPolicy: CorsPolicy,
        sendBody: Boolean,
        extraHeaders: Map<String, String> = emptyMap(),
        keepAlive: Boolean = false,
        acceptsGzip: Boolean = false
    ): Long {
        val sanitizedContentType = sanitizeHeaderValue(contentType)
        val shouldGzip = acceptsGzip &&
            sendBody &&
            statusCode != 204 &&
            statusCode != 304 &&
            body.size >= 256 &&
            isCompressibleMime(sanitizedContentType) &&
            extraHeaders.keys.none { it.equals("Content-Encoding", ignoreCase = true) }

        val finalBody = if (shouldGzip) {
            val gz = gzipBytes(body)
            if (gz.size < body.size) gz else body
        } else {
            body
        }
        val gzipApplied = shouldGzip && finalBody !== body
        val contentLen = if (statusCode == 204 || statusCode == 304) 0 else finalBody.size
        val connHeader = if (keepAlive) "keep-alive" else "close"

        val headers = buildString {
            append("HTTP/1.1 $statusCode ${sanitizeHeaderValue(statusText)}\r\n")
            append("Content-Type: $sanitizedContentType\r\n")
            if (gzipApplied) {
                append("Content-Encoding: gzip\r\n")
            }
            append("Content-Length: $contentLen\r\n")
            val varyTokens = mutableListOf<String>()
            if (corsPolicy.allowOrigin != null) {
                append("Access-Control-Allow-Origin: ${corsPolicy.allowOrigin}\r\n")
                if (corsPolicy.allowCredentials) {
                    append("Access-Control-Allow-Credentials: true\r\n")
                }
            }
            if (corsPolicy.varyOrigin) {
                varyTokens.add("Origin")
            }
            if (gzipApplied) varyTokens.add("Accept-Encoding")
            if (varyTokens.isNotEmpty() && extraHeaders.keys.none { it.equals("Vary", ignoreCase = true) }) {
                append("Vary: ${varyTokens.joinToString(", ")}\r\n")
            }
            extraHeaders.forEach { (k, v) ->
                val cleanKey = sanitizeHeaderName(k)
                if (cleanKey.isNotEmpty()) {
                    append("$cleanKey: ${sanitizeHeaderValue(v)}\r\n")
                }
            }
            append("Server: LocalHost/1.0\r\n")
            append("Connection: $connHeader\r\n\r\n")
        }.toByteArray(Charsets.US_ASCII)
        output.write(headers)
        if (sendBody && contentLen > 0) {
            output.write(finalBody)
        }
        output.flush()
        return headers.size.toLong() + if (sendBody && contentLen > 0) finalBody.size.toLong() else 0L
    }

    /**
     * Wraps an OutputStream so every write emits an HTTP/1.1 chunked transfer-encoding frame.
     */
    class ChunkedOutputStream(private val target: OutputStream) : OutputStream() {
        private var bytesWrittenOnWire: Long = 0L
        private var finished = false

        val wireBytes: Long get() = bytesWrittenOnWire

        override fun write(b: Int) {
            write(byteArrayOf(b.toByte()), 0, 1)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len <= 0 || finished) return
            val header = "${Integer.toHexString(len)}\r\n".toByteArray(Charsets.US_ASCII)
            target.write(header)
            target.write(b, off, len)
            target.write(CRLF)
            bytesWrittenOnWire += header.size + len + CRLF.size
        }

        fun finish() {
            if (finished) return
            finished = true
            target.write(FINAL_CHUNK)
            bytesWrittenOnWire += FINAL_CHUNK.size
            target.flush()
        }

        override fun flush() {
            target.flush()
        }

        companion object {
            private val CRLF = "\r\n".toByteArray(Charsets.US_ASCII)
            private val FINAL_CHUNK = "0\r\n\r\n".toByteArray(Charsets.US_ASCII)
        }
    }

    fun isCompressibleMime(mimeType: String): Boolean {
        val base = mimeType.substringBefore(';').trim().lowercase(Locale.US)
        return base.startsWith("text/") ||
            base == "application/json" ||
            base == "application/javascript" ||
            base == "text/javascript" ||
            base == "application/xml" ||
            base == "image/svg+xml" ||
            base.endsWith("+json") ||
            base.endsWith("+xml")
    }

    fun gzipBytes(data: ByteArray): ByteArray {
        val bos = ByteArrayOutputStream(data.size / 2)
        GZIPOutputStream(bos).use { it.write(data) }
        return bos.toByteArray()
    }

    fun formatHttpDate(timeMs: Long): String {
        return httpDateFormatter.get()!!.format(Date(timeMs))
    }

    fun parseHttpDate(raw: String): Long? {
        val trimmed = raw.trim()
        val formats = listOf(
            "EEE, dd MMM yyyy HH:mm:ss zzz",
            "EEE, dd-MMM-yy HH:mm:ss zzz",
            "EEE MMM d HH:mm:ss yyyy"
        )
        for (pattern in formats) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("GMT")
                }.parse(trimmed)?.time
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return null
    }

    fun buildDirectoryListingHtml(
        server: ServerInstance,
        relativePath: String,
        entries: List<FolderEntry>
    ): String {
        val dateFmt = directoryDateFormatter.get()!!
        val baseHref = encodePathSegments(relativePath).let { if (it.endsWith("/")) it else "$it/" }
        val rows = buildString {
            if (relativePath != "/") {
                val parent = relativePath.trimEnd('/').substringBeforeLast('/', "").let {
                    if (it.isEmpty()) "/" else "$it/"
                }
                val encodedParent = encodePathSegments(parent).let { if (it.endsWith("/")) it else "$it/" }
                append("<tr><td><a href=\"${escapeHtml(encodedParent)}\">.. (Voltar)</a></td><td>Pasta</td><td>—</td></tr>")
            }
            for (entry in entries) {
                val safeLabel = escapeHtml(entry.name)
                val encodedSegment = encodePathSegment(entry.name)
                val href = if (entry.isDirectory) "$baseHref$encodedSegment/" else "$baseHref$encodedSegment"
                val kind = if (entry.isDirectory) "Pasta" else escapeHtml(entry.mimeType.substringBefore(';'))
                val size = if (entry.isDirectory) "—" else formatBytesHtml(entry.sizeBytes)
                val date = if (entry.lastModified > 0) dateFmt.format(Date(entry.lastModified)) else "—"
                val icon = if (entry.isDirectory) "&#128193;" else "&#128196;"
                append("<tr><td>$icon <a href=\"${escapeHtml(href)}\">$safeLabel</a></td><td>$kind</td><td>$size &middot; $date</td></tr>")
            }
        }
        val safeServerName = escapeHtml(server.name)
        val safeRelPath = escapeHtml(relativePath)
        return """
            <!DOCTYPE html>
            <html lang="pt">
            <head>
              <meta charset="UTF-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1.0" />
              <title>$safeServerName &mdash; $safeRelPath</title>
              <style>
                body { font-family: system-ui, sans-serif; background: #0b1117; color: #f1f5f9; margin: 0; padding: 24px; }
                .wrap { max-width: 820px; margin: 0 auto; background: #111923; border: 1px solid #2b3a4e; border-radius: 16px; padding: 24px; }
                h1 { margin: 0 0 6px; font-size: 20px; color: #34d399; }
                .path { font-family: monospace; color: #94a3b8; margin-bottom: 18px; }
                table { width: 100%; border-collapse: collapse; }
                th, td { text-align: left; padding: 10px 8px; border-bottom: 1px solid #1d2836; font-size: 14px; }
                th { color: #94a3b8; font-size: 12px; text-transform: uppercase; letter-spacing: 0.06em; }
                a { color: #22d3ee; text-decoration: none; }
                a:hover { text-decoration: underline; }
              </style>
            </head>
            <body>
              <div class="wrap">
                <h1>$safeServerName</h1>
                <div class="path">Índice de $safeRelPath</div>
                <table>
                  <thead><tr><th>Nome</th><th>Tipo</th><th>Tamanho</th></tr></thead>
                  <tbody>$rows</tbody>
                </table>
              </div>
            </body>
            </html>
        """.trimIndent()
    }

    fun buildUnknownHostHtml(host: String, port: Int, instances: List<ServerInstance>): String {
        val hosts = instances.flatMap { it.hostnames }.distinct().joinToString("") {
            "<li><code>${escapeHtml(it)}</code></li>"
        }
        val safeHost = escapeHtml(host.ifBlank { "(vazio)" })
        return """
            <!DOCTYPE html><html lang="pt"><head><meta charset="UTF-8"><title>404 Host Virtual</title>
            <style>body{font-family:system-ui;background:#0b1117;color:#f1f5f9;padding:32px}.box{max-width:520px;margin:auto;background:#111923;border:1px solid #2b3a4e;border-radius:16px;padding:24px}code{color:#22d3ee}</style>
            </head><body><div class="box"><h2>Host virtual não encontrado</h2>
            <p>Nenhum servidor na porta <code>$port</code> responde por <code>$safeHost</code>.</p>
            <p>Endereços configurados nesta porta:</p><ul>$hosts</ul></div></body></html>
        """.trimIndent()
    }

    fun build404Html(server: ServerInstance, path: String): String = """
        <!DOCTYPE html><html lang="pt"><head><meta charset="UTF-8"><title>404 Não Encontrado</title>
        <style>body{font-family:system-ui;background:#0b1117;color:#f1f5f9;padding:32px}.box{max-width:520px;margin:auto;background:#111923;border:1px solid #2b3a4e;border-radius:16px;padding:24px}code{color:#f59e0b}</style>
        </head><body><div class="box"><h2>404 &mdash; Ficheiro não encontrado</h2>
        <p>O recurso <code>${escapeHtml(path)}</code> não existe na pasta de <strong>${escapeHtml(server.name)}</strong>.</p></div></body></html>
    """.trimIndent()

    fun encodePathSegment(segment: String): String =
        URLEncoder.encode(segment, "UTF-8").replace("+", "%20")

    fun encodePathSegments(path: String): String {
        if (path == "/" || path.isBlank()) return "/"
        return "/" + path.trim('/')
            .split('/')
            .filter { it.isNotEmpty() }
            .joinToString("/") { encodePathSegment(it) }
    }

    fun escapeHtml(raw: String): String {
        return buildString(raw.length) {
            for (ch in raw) {
                when (ch) {
                    '&' -> append("&amp;")
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    '"' -> append("&quot;")
                    '\'' -> append("&#39;")
                    else -> append(ch)
                }
            }
        }
    }

    private fun formatBytesHtml(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
    }
}
