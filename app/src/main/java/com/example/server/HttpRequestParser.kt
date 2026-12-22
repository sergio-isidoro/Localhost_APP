package com.example.server

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.URLDecoder
import java.util.Locale

internal data class ParsedRequest(
    val method: String,
    val path: String,
    val httpVersion: String,
    val headers: Map<String, String>,
    val body: ByteArray = ByteArray(0),
    val forceCloseConnection: Boolean = false,
    val bodyTooLarge: Boolean = false,
    val isStreamedBody: Boolean = false,
    val isChunkedBody: Boolean = false,
    val declaredContentLength: Long? = null
)

internal data class ChunkedReadResult(
    val bytes: ByteArray,
    val complete: Boolean,
    val tooLarge: Boolean = false
)

internal object HttpRequestParser {

    fun parseHttpRequest(
        input: InputStream,
        output: OutputStream,
        maxRequestBodyBytes: Int,
        maxStreamUploadBytes: Int,
        isStreamingUploadTarget: (cleanPath: String) -> Boolean
    ): ParsedRequest? {
        val headerBuf = ByteArrayOutputStream()
        var prev1 = 0
        var prev2 = 0
        var prev3 = 0
        var count = 0
        var headersComplete = false
        while (count < 32 * 1024) {
            val b = input.read()
            if (b == -1) break
            headerBuf.write(b)
            count++
            if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) {
                headersComplete = true
                break
            }
            prev3 = prev2
            prev2 = prev1
            prev1 = b
        }
        val raw = String(headerBuf.toByteArray(), Charsets.ISO_8859_1)
        val lines = raw.split("\r\n").filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null

        val parts = lines.first().split(" ")
        if (parts.size < 2) return null
        val method = parts[0].uppercase(Locale.US)
        val rawTarget = parts[1]
        val httpVersion = parts.getOrNull(2)?.uppercase(Locale.US) ?: "HTTP/1.1"
        val path = if (rawTarget.startsWith("http://") || rawTarget.startsWith("https://")) {
            "/" + rawTarget.substringAfter("://").substringAfter("/", "")
        } else {
            rawTarget
        }

        val headers = mutableMapOf<String, String>()
        for (i in 1 until lines.size) {
            val idx = lines[i].indexOf(':')
            if (idx > 0) {
                val key = lines[i].substring(0, idx).trim().lowercase(Locale.US)
                val value = lines[i].substring(idx + 1).trim()
                headers[key] = if (key == "cookie" && headers.containsKey(key)) {
                    "${headers[key]}; $value"
                } else {
                    value
                }
            }
        }

        var forceClose = !headersComplete
        var bodyTooLarge = false
        val isChunked = headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true
        val contentLenHeader = if (!isChunked) headers["content-length"]?.trim() else null
        val rawContentLength = contentLenHeader?.toLongOrNull()

        val cleanPath = path.substringBefore('?')
        val shouldStreamPut = method == "PUT" &&
            !HttpServerEngine.containsProtectedDataSegment(path) &&
            isStreamingUploadTarget(cleanPath)
        val effectiveMaxBodyBytes = if (shouldStreamPut) maxStreamUploadBytes.toLong() else maxRequestBodyBytes.toLong()

        if (!isChunked && rawContentLength != null && rawContentLength > effectiveMaxBodyBytes) {
            // Reject oversized payload without sending 100-continue or allocating a giant buffer
            return ParsedRequest(
                method = method,
                path = path,
                httpVersion = httpVersion,
                headers = headers,
                body = ByteArray(0),
                forceCloseConnection = true,
                bodyTooLarge = true
            )
        }

        if (shouldStreamPut) {
            if (contentLenHeader != null && (rawContentLength == null || rawContentLength < 0L)) {
                forceClose = true
            }
            return ParsedRequest(
                method = method,
                path = path,
                httpVersion = httpVersion,
                headers = headers,
                body = ByteArray(0),
                forceCloseConnection = forceClose,
                bodyTooLarge = false,
                isStreamedBody = true,
                isChunkedBody = isChunked,
                declaredContentLength = rawContentLength
            )
        }

        if (headers["expect"]?.contains("100-continue", ignoreCase = true) == true) {
            runCatching {
                output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.US_ASCII))
                output.flush()
            }
        }

        val body = if (isChunked) {
            val chunkRes = readChunkedBody(input, maxRequestBodyBytes)
            if (!chunkRes.complete) forceClose = true
            if (chunkRes.tooLarge) {
                forceClose = true
                bodyTooLarge = true
            }
            chunkRes.bytes
        } else {
            if (contentLenHeader != null && (rawContentLength == null || rawContentLength < 0L)) {
                forceClose = true
            }
            val contentLength = rawContentLength?.coerceIn(0L, maxRequestBodyBytes.toLong())?.toInt() ?: 0
            if (contentLength > 0) {
                val buf = ByteArray(contentLength)
                var offset = 0
                while (offset < contentLength) {
                    val read = input.read(buf, offset, contentLength - offset)
                    if (read <= 0) {
                        forceClose = true
                        break
                    }
                    offset += read
                }
                if (offset == contentLength) buf else buf.copyOf(offset)
            } else {
                ByteArray(0)
            }
        }

        return ParsedRequest(
            method = method,
            path = path,
            httpVersion = httpVersion,
            headers = headers,
            body = body,
            forceCloseConnection = forceClose,
            bodyTooLarge = bodyTooLarge
        )
    }

    fun readChunkedBody(input: InputStream, maxBytes: Int): ChunkedReadResult {
        val out = object : ByteArrayOutputStream(8192) {
            fun toExactBytes(): ByteArray = if (count == buf.size) buf else buf.copyOf(count)
        }
        var reachedEndChunk = false
        while (true) {
            val sizeLine = readCrLfLine(input) ?: break
            val chunkSize = sizeLine.substringBefore(';').trim().toIntOrNull(16) ?: break
            if (chunkSize == 0) {
                while (true) {
                    val trailer = readCrLfLine(input)
                    if (trailer.isNullOrEmpty()) break
                }
                reachedEndChunk = true
                break
            }
            if (out.size().toLong() + chunkSize.toLong() > maxBytes.toLong()) {
                return ChunkedReadResult(ByteArray(0), complete = false, tooLarge = true)
            }
            var remaining = chunkSize
            val buf = ByteArray(minOf(chunkSize, 32 * 1024))
            while (remaining > 0) {
                val toRead = minOf(remaining, buf.size)
                val read = input.read(buf, 0, toRead)
                if (read <= 0) return ChunkedReadResult(out.toExactBytes(), complete = false)
                out.write(buf, 0, read)
                remaining -= read
            }
            if (readCrLfLine(input) == null) {
                return ChunkedReadResult(out.toExactBytes(), complete = false)
            }
        }
        return ChunkedReadResult(out.toExactBytes(), complete = reachedEndChunk)
    }

    fun streamFixedLengthBodyTo(
        input: InputStream,
        output: OutputStream,
        length: Long
    ): Long {
        if (length <= 0L) return 0L
        var remaining = length
        var total = 0L
        val buf = ByteArray(64 * 1024)
        while (remaining > 0L) {
            val toRead = minOf(remaining, buf.size.toLong()).toInt()
            val read = input.read(buf, 0, toRead)
            if (read <= 0) {
                throw StreamAbortedException("incomplete")
            }
            output.write(buf, 0, read)
            remaining -= read.toLong()
            total += read.toLong()
        }
        return total
    }

    fun streamChunkedBodyTo(
        input: InputStream,
        output: OutputStream,
        maxBytes: Long
    ): Long {
        var total = 0L
        val buf = ByteArray(64 * 1024)
        while (true) {
            val sizeLine = readCrLfLine(input) ?: throw StreamAbortedException("incomplete")
            val chunkSize = sizeLine.substringBefore(';').trim().toIntOrNull(16)
                ?: throw StreamAbortedException("incomplete")
            if (chunkSize == 0) {
                while (true) {
                    val trailer = readCrLfLine(input)
                    if (trailer.isNullOrEmpty()) break
                }
                return total
            }
            if (total + chunkSize.toLong() > maxBytes) {
                throw StreamAbortedException("too_big")
            }
            var remaining = chunkSize
            while (remaining > 0) {
                val toRead = minOf(remaining, buf.size)
                val read = input.read(buf, 0, toRead)
                if (read <= 0) throw StreamAbortedException("incomplete")
                output.write(buf, 0, read)
                remaining -= read
                total += read.toLong()
            }
            if (readCrLfLine(input) == null) {
                throw StreamAbortedException("incomplete")
            }
        }
    }

    fun drainExactBytes(input: InputStream, length: Long) {
        var remaining = length
        val discard = ByteArray(64 * 1024)
        while (remaining > 0L) {
            val toRead = minOf(remaining, discard.size.toLong()).toInt()
            val read = input.read(discard, 0, toRead)
            if (read <= 0) break
            remaining -= read.toLong()
        }
    }

    fun readCrLfLine(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        var prev = -1
        while (buf.size() < 4096) {
            val b = input.read()
            if (b == -1) {
                return if (buf.size() == 0) null else String(buf.toByteArray(), Charsets.ISO_8859_1)
            }
            if (b == '\n'.code) {
                val raw = buf.toByteArray()
                val len = if (prev == '\r'.code && raw.isNotEmpty()) raw.size - 1 else raw.size
                return String(raw, 0, len, Charsets.ISO_8859_1)
            }
            buf.write(b)
            prev = b
        }
        return String(buf.toByteArray(), Charsets.ISO_8859_1)
    }

    fun parseQueryParams(rawQuery: String): Map<String, String> {
        if (rawQuery.isBlank()) return emptyMap()
        val map = linkedMapOf<String, String>()
        rawQuery.split('&').filter { it.isNotBlank() }.forEach { pair ->
            val key = runCatching { URLDecoder.decode(pair.substringBefore('='), "UTF-8") }
                .getOrDefault(pair.substringBefore('='))
            val value = runCatching { URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8") }
                .getOrDefault(pair.substringAfter('=', ""))
            map[key] = value
        }
        return map
    }
}
