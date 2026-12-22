package com.example.server

import android.content.Context
import android.util.Base64
import com.example.data.model.ServerInstance
import com.example.data.model.SslMode
import com.example.data.model.TestRequestResult
import com.example.data.model.TrafficLog
import com.example.security.CertificateManager
import com.example.security.PasswordHasher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.zip.GZIPOutputStream
import javax.net.ssl.ExtendedSSLSession
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

class HttpServerEngine(
    private val context: Context,
    private val certificateManager: CertificateManager,
    private val trafficMonitor: TrafficMonitor,
    private val onPersistLog: (TrafficLog) -> Unit,
    private val backendHandler: LocalBackendHandler? = null,
    private val pythonEngine: PythonScriptEngine = PythonScriptEngine(),
    private val babyFeedApiHandler: BabyFeedApiHandler? = null,
    private val folderSource: FolderSource = FolderSource(context),
    private val publicSecureUrlProvider: ((folderUri: String) -> String?)? = null,
    private val sseEventBroker: SseEventBroker = SseEventBroker()
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val portListeners = ConcurrentHashMap<Int, PortListener>()
    private val connectionSemaphore = Semaphore(MAX_CONCURRENT_CONNECTIONS, true)

    private val _activeServerIds = MutableStateFlow<Set<String>>(emptySet())
    val activeServerIds: StateFlow<Set<String>> = _activeServerIds.asStateFlow()

    private val _serverErrors = MutableStateFlow<Map<String, String>>(emptyMap())
    val serverErrors: StateFlow<Map<String, String>> = _serverErrors.asStateFlow()

    data class EnginePerformanceConfig(
        val lowLatencyTcp: Boolean = true,
        val gzipEnabled: Boolean = true,
        val httpKeepAliveEnabled: Boolean = true,
        val socketTimeoutSeconds: Int = 20
    )

    @Volatile
    var performanceConfig: EnginePerformanceConfig = EnginePerformanceConfig()
        private set

    fun updatePerformanceConfig(config: EnginePerformanceConfig) {
        performanceConfig = config.copy(
            socketTimeoutSeconds = config.socketTimeoutSeconds.coerceIn(5, 120)
        )
    }

    @Synchronized
    fun ensureListenersHealthy(
        expectedServers: List<ServerInstance>? = null,
        forceProbe: Boolean = false
    ): Boolean {
        val current = expectedServers ?: getActiveInstances()
        if (current.isEmpty()) return false
        val deadListeners = portListeners.values.filter { listener ->
            val socketUnhealthy = listener.serverSocket.isClosed ||
                !listener.serverSocket.isBound ||
                listener.acceptJob?.isActive != true
            socketUnhealthy || (forceProbe && !probePortAccepting(listener.port))
        }
        val missingPort = current.any { srv ->
            val listener = portListeners[srv.port]
            listener == null ||
                listener.serverSocket.isClosed ||
                !listener.serverSocket.isBound ||
                listener.acceptJob?.isActive != true ||
                listener.instances.none { it.id == srv.id } ||
                listener in deadListeners
        }
        if (deadListeners.isNotEmpty() || missingPort) {
            deadListeners.forEach { dead ->
                portListeners.remove(dead.port)
                runCatching { dead.serverSocket.close() }
                dead.acceptJob?.cancel()
            }
            syncActiveServers(current)
            return true
        }
        return false
    }

    private fun probePortAccepting(port: Int, timeoutMs: Int = 450): Boolean {
        return runCatching {
            Socket().use { sock ->
                sock.soTimeout = timeoutMs
                sock.connect(InetSocketAddress("127.0.0.1", port), timeoutMs)
            }
            true
        }.getOrDefault(false)
    }

    private class PortListener(
        val port: Int,
        val isHttps: Boolean,
        val serverSocket: ServerSocket,
        @Volatile var sslContext: SSLContext? = null,
        @Volatile var acceptJob: Job? = null,
        @Volatile var instances: List<ServerInstance>,
        @Volatile var sslSig: String
    )

    @Synchronized
    fun reloadPortSslContext(port: Int, updatedInstances: List<ServerInstance>? = null): Boolean {
        val listener = portListeners[port] ?: return false
        if (!listener.isHttps) return false
        val targetInstances = updatedInstances ?: listener.instances
        val newCtx = certificateManager.buildPortSslContext(targetInstances) ?: return false
        listener.sslContext = newCtx
        listener.instances = targetInstances
        listener.sslSig = buildSslSig(true, targetInstances)
        _activeServerIds.value = portListeners.values.flatMap { l -> l.instances.map { it.id } }.toSet()
        return true
    }

    private fun buildSslSig(useHttps: Boolean, instances: List<ServerInstance>): String {
        return if (useHttps) {
            instances.joinToString(";") {
                "${it.id}:${it.sslMode.name}:${it.sslKeystorePath}:${it.sslExpiresAt}:${it.hostnames.joinToString(",")}"
            }
        } else {
            "http"
        }
    }

    fun getActiveInstances(): List<ServerInstance> =
        portListeners.values.flatMap { it.instances }.distinctBy { it.id }

    @Synchronized
    fun syncActiveServers(desiredActive: List<ServerInstance>) {
        val currentIps = NetworkUtils.getLocalIpv4Addresses()
        val resolvedActive = desiredActive.map { srv ->
            if (srv.sslEnabled && srv.sslMode == SslMode.SELF_SIGNED) {
                val renewed = runCatching {
                    certificateManager.ensureValidServerCertificate(srv, currentIps)
                }.getOrNull()
                if (renewed != null) {
                    srv.copy(
                        sslKeystorePath = renewed.keystorePath,
                        sslKeystorePassword = renewed.password,
                        sslSubjectCn = renewed.metadata.subjectCn,
                        sslFingerprintSha256 = renewed.metadata.sha256Fingerprint,
                        sslExpiresAt = renewed.metadata.validUntil
                    )
                } else srv
            } else srv
        }
        val grouped = resolvedActive.groupBy { it.port }
        val newErrors = mutableMapOf<String, String>()
        val newActiveIds = mutableSetOf<String>()

        val portsToRemove = portListeners.keys.filter { it !in grouped.keys }
        portsToRemove.forEach { port ->
            portListeners.remove(port)?.let { listener ->
                runCatching { listener.serverSocket.close() }
                listener.acceptJob?.cancel()
            }
        }

        for ((port, instances) in grouped) {
            val sslFlags = instances.map { it.sslEnabled && it.sslMode != SslMode.NONE }.distinct()
            if (sslFlags.size > 1) {
                instances.forEach { srv ->
                    newErrors[srv.id] = "Conflito na porta $port: HTTP e HTTPS não podem partilhar a mesma porta."
                }
                portListeners.remove(port)?.let { listener ->
                    runCatching { listener.serverSocket.close() }
                    listener.acceptJob?.cancel()
                }
                continue
            }

            val useHttps = sslFlags.firstOrNull() == true
            val sslSig = buildSslSig(useHttps, instances)

            val existing = portListeners[port]
            if (existing != null && existing.isHttps == useHttps && !existing.serverSocket.isClosed) {
                if (existing.sslSig == sslSig) {
                    existing.instances = instances
                    instances.forEach { newActiveIds.add(it.id) }
                    continue
                }
                if (useHttps) {
                    val hotCtx = certificateManager.buildPortSslContext(instances)
                    if (hotCtx != null) {
                        existing.sslContext = hotCtx
                        existing.instances = instances
                        existing.sslSig = sslSig
                        instances.forEach { newActiveIds.add(it.id) }
                        continue
                    }
                }
            }

            if (existing != null) {
                portListeners.remove(port)
                runCatching { existing.serverSocket.close() }
                existing.acceptJob?.cancel()
            }

            var initialSslCtx: SSLContext? = null
            val bindResult = runCatching {
                if (useHttps) {
                    initialSslCtx = certificateManager.buildPortSslContext(instances)
                        ?: throw IllegalStateException("Certificado SSL não encontrado ou inválido para a porta $port.")
                }
                ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(port), 128)
                }
            }

            if (bindResult.isFailure) {
                val ex = bindResult.exceptionOrNull()
                val msg = when {
                    port < 1024 -> "Porta $port bloqueada pelo Android sem root. Deixe 8080/8443 ou use encaminhamento no router (80/443 → 8080/8443)."
                    else -> ex?.message ?: "Erro ao iniciar servidor na porta $port."
                }
                instances.forEach { newErrors[it.id] = msg }
                continue
            }

            val serverSocket = bindResult.getOrThrow()
            val listener = PortListener(
                port = port,
                isHttps = useHttps,
                serverSocket = serverSocket,
                sslContext = initialSslCtx,
                acceptJob = null,
                instances = instances,
                sslSig = sslSig
            )

            val job = scope.launch {
                while (isActive && !serverSocket.isClosed) {
                    val client = try {
                        serverSocket.accept()
                    } catch (_: Throwable) {
                        if (!isActive || serverSocket.isClosed) break
                        Thread.sleep(50)
                        continue
                    }
                    if (!connectionSemaphore.tryAcquire()) {
                        runCatching {
                            val resp = "HTTP/1.1 503 Service Unavailable\r\nContent-Type: text/plain\r\nContent-Length: 23\r\nConnection: close\r\n\r\n503 Service Unavailable"
                            client.getOutputStream().write(resp.toByteArray(Charsets.US_ASCII))
                            client.getOutputStream().flush()
                        }
                        runCatching { client.close() }
                        continue
                    }
                    launch {
                        try {
                            handleClientSocket(client, listener)
                        } finally {
                            connectionSemaphore.release()
                        }
                    }
                }
            }
            listener.acceptJob = job
            portListeners[port] = listener
            instances.forEach { newActiveIds.add(it.id) }
        }

        _activeServerIds.value = newActiveIds
        _serverErrors.value = newErrors
    }

    @Synchronized
    fun shutdownAll() {
        val entries = portListeners.values.toList()
        portListeners.clear()
        entries.forEach { listener ->
            runCatching { listener.serverSocket.close() }
            listener.acceptJob?.cancel()
        }
        _activeServerIds.value = emptySet()
    }

    fun sendRealTestRequest(
        server: ServerInstance,
        hostHeader: String,
        path: String = "/"
    ): TestRequestResult {
        val startNs = System.nanoTime()
        val cleanPath = if (path.startsWith("/")) path else "/$path"
        return runCatching {
            val socket: Socket = if (server.sslEnabled && server.sslMode != SslMode.NONE) {
                val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
                    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                })
                val ctx = SSLContext.getInstance("TLS").apply {
                    init(null, trustAll, SecureRandom())
                }
                val rawTcp = Socket().apply {
                    soTimeout = 6000
                    connect(InetSocketAddress("127.0.0.1", server.port), 4000)
                }
                val sniOrIp = if (!isIpOrLocalhost(hostHeader)) hostHeader else "127.0.0.1"
                val sslSock = ctx.socketFactory.createSocket(rawTcp, sniOrIp, server.port, true) as SSLSocket
                if (!isIpOrLocalhost(hostHeader)) {
                    val params = sslSock.sslParameters
                    params.serverNames = listOf(SNIHostName(hostHeader))
                    sslSock.sslParameters = params
                }
                sslSock.startHandshake()
                sslSock
            } else {
                Socket().apply {
                    soTimeout = 6000
                    connect(InetSocketAddress("127.0.0.1", server.port), 4000)
                }
            }

            socket.use { sock ->
                val tlsProtocol = (sock as? SSLSocket)?.session?.protocol
                val peerCn = (sock as? SSLSocket)?.session?.peerCertificates
                    ?.firstOrNull()
                    ?.let { it as? X509Certificate }
                    ?.subjectX500Principal
                    ?.name

                val hostHeaderValue = if (server.usesStandardPort) hostHeader else "$hostHeader:${server.port}"
                val req = buildString {
                    append("GET $cleanPath HTTP/1.1\r\n")
                    append("Host: $hostHeaderValue\r\n")
                    append("User-Agent: LocalHost-Diagnostic/1.0\r\n")
                    append("Connection: close\r\n\r\n")
                }
                sock.getOutputStream().write(req.toByteArray(Charsets.US_ASCII))
                sock.getOutputStream().flush()

                val rawBytes = sock.getInputStream().readBytes()
                val rawStr = rawBytes.toString(Charsets.UTF_8)
                val headerEnd = rawStr.indexOf("\r\n\r\n")
                val headerBlock = if (headerEnd >= 0) rawStr.substring(0, headerEnd) else rawStr
                val bodyBlock = if (headerEnd >= 0) rawStr.substring(headerEnd + 4) else ""
                val statusLine = headerBlock.lineSequence().firstOrNull() ?: ""
                val statusCode = statusLine.split(" ").getOrNull(1)?.toIntOrNull() ?: 0
                val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)

                TestRequestResult(
                    success = statusCode in 200..399,
                    statusCode = statusCode,
                    url = "${server.urlForHost(hostHeader)}$cleanPath",
                    hostHeader = hostHeader,
                    bytesReceived = rawBytes.size.toLong(),
                    durationMs = elapsedMs,
                    tlsProtocol = tlsProtocol,
                    peerCertCn = peerCn,
                    bodyPreview = bodyBlock.take(1500)
                )
            }
        }.getOrElse { err ->
            val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
            TestRequestResult(
                success = false,
                statusCode = 0,
                url = "${server.urlForHost(hostHeader)}$cleanPath",
                hostHeader = hostHeader,
                bytesReceived = 0L,
                durationMs = elapsedMs,
                tlsProtocol = null,
                peerCertCn = null,
                bodyPreview = "",
                errorMessage = err.message ?: "Falha na ligação local"
            )
        }
    }

    private fun handleClientSocket(rawSocket: Socket, listener: PortListener) {
        val clientIp = rawSocket.inetAddress?.hostAddress ?: "unknown"
        var trackedServerId: String? = null
        var socket: Socket = rawSocket

        try {
            val cfg = performanceConfig
            rawSocket.soTimeout = (cfg.socketTimeoutSeconds * 1000).coerceIn(5_000, 120_000)
            runCatching { rawSocket.tcpNoDelay = cfg.lowLatencyTcp }
            runCatching { rawSocket.keepAlive = cfg.lowLatencyTcp }
            var sniHost: String? = null
            if (listener.isHttps) {
                val sslCtx = listener.sslContext ?: run {
                    runCatching { rawSocket.close() }
                    return
                }
                val sslSocket = (sslCtx.socketFactory.createSocket(
                    rawSocket,
                    rawSocket.inetAddress?.hostAddress,
                    rawSocket.port,
                    true
                ) as SSLSocket).apply {
                    useClientMode = false
                    soTimeout = rawSocket.soTimeout
                }
                socket = sslSocket
                sslSocket.startHandshake()
                val session = sslSocket.session
                sniHost = runCatching {
                    (session as? ExtendedSSLSession)?.requestedServerNames
                        ?.filterIsInstance<SNIHostName>()
                        ?.firstOrNull()
                        ?.asciiName
                        ?.lowercase()
                }.getOrNull() ?: runCatching {
                    val m = session.javaClass.getMethod("getRequestedServerName")
                    m.isAccessible = true
                    (m.invoke(session) as? String)?.lowercase()
                }.getOrNull()
            }

            val input = BufferedInputStream(socket.getInputStream())
            val output = BufferedOutputStream(socket.getOutputStream())

            for (reqIndex in 0 until MAX_KEEPALIVE_REQUESTS) {
                val startNs = System.nanoTime()
                val parsed = HttpRequestParser.parseHttpRequest(
                    input = input,
                    output = output,
                    maxRequestBodyBytes = MAX_REQUEST_BODY_BYTES,
                    maxStreamUploadBytes = MAX_STREAM_UPLOAD_BYTES,
                    isStreamingUploadTarget = { cleanPath ->
                        (babyFeedApiHandler != null && babyFeedApiHandler.isFileUploadRoute(cleanPath)) ||
                            (backendHandler != null && backendHandler.isFileUploadRoute(cleanPath))
                    }
                ) ?: break
                val keepAlive = reqIndex < MAX_KEEPALIVE_REQUESTS - 1 && shouldKeepAlive(parsed)

                val resultServerId = processSingleRequest(
                    parsed = parsed,
                    listener = listener,
                    clientIp = clientIp,
                    sniHost = sniHost,
                    input = input,
                    output = output,
                    socket = socket,
                    startNs = startNs,
                    keepAlive = keepAlive,
                    previousTrackedServerId = trackedServerId
                )
                trackedServerId = resultServerId.first
                if (!keepAlive || !resultServerId.second) {
                    break
                }
            }
        } catch (_: Throwable) {
            // Connection reset, timeout, or closed by peer
        } finally {
            trackedServerId?.let { trafficMonitor.onConnectionClosed(it) }
            runCatching { socket.close() }
        }
    }

    private fun processSingleRequest(
        parsed: ParsedRequest,
        listener: PortListener,
        clientIp: String,
        sniHost: String?,
        input: InputStream,
        output: OutputStream,
        socket: Socket,
        startNs: Long,
        keepAlive: Boolean,
        previousTrackedServerId: String?
    ): Pair<String?, Boolean> {
        var trackedId = previousTrackedServerId
        val hostWithoutPort = parsed.headers["host"]
            ?.let { stripHostPort(it) }
            ?.takeIf { it.isNotBlank() }
            ?: sniHost?.trimEnd('.')
            ?: ""

        val acceptsGzip = performanceConfig.gzipEnabled &&
            parsed.headers["accept-encoding"]?.contains("gzip", ignoreCase = true) == true
        val instances = listener.instances
        val matchedServer = resolveVirtualHost(instances, hostWithoutPort)
        if (matchedServer == null) {
            val body = HttpResponseWriter.buildUnknownHostHtml(hostWithoutPort, listener.port, instances)
            val bodyBytes = body.toByteArray(Charsets.UTF_8)
            val bytesSent = HttpResponseWriter.writeSimpleResponse(
                output = output,
                statusCode = 404,
                statusText = "Not Found",
                contentType = "text/html; charset=utf-8",
                body = bodyBytes,
                corsPolicy = HttpResponseWriter.CorsPolicy(),
                sendBody = parsed.method != "HEAD",
                keepAlive = keepAlive,
                acceptsGzip = acceptsGzip
            )
            val fallbackId = instances.firstOrNull()?.id ?: "port_${listener.port}"
            val fallbackName = instances.firstOrNull()?.name ?: "Porta ${listener.port}"
            emitLog(
                TrafficLog(
                    serverId = fallbackId,
                    serverName = fallbackName,
                    method = parsed.method,
                    host = hostWithoutPort.ifBlank { "unknown" },
                    path = parsed.path,
                    statusCode = 404,
                    bytesSent = bytesSent,
                    durationMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L),
                    clientIp = clientIp,
                    isHttps = listener.isHttps,
                    sniHost = sniHost,
                    userAgent = parsed.headers["user-agent"] ?: "",
                    mimeType = "text/html"
                )
            )
            return trackedId to keepAlive
        }

        if (matchedServer.id != trackedId) {
            trackedId?.let { trafficMonitor.onConnectionClosed(it) }
            trafficMonitor.onConnectionOpened(matchedServer.id)
            trackedId = matchedServer.id
        }

        val originHeader = parsed.headers["origin"]
        val corsPolicy = HttpResponseWriter.resolveCorsPolicy(
            corsEnabled = matchedServer.corsEnabled,
            allowedOrigins = matchedServer.corsAllowedOrigins,
            originHeader = originHeader
        )
        val effectiveHost = hostWithoutPort.ifBlank { matchedServer.hostnames.firstOrNull() ?: "localhost" }

        // Optional client IP allowlist (loopback always allowed for local diagnostics)
        if (!isClientIpAllowed(clientIp, matchedServer.allowedClientIps)) {
            val bodyBytes = "403 Forbidden".toByteArray(Charsets.UTF_8)
            val bytesSent = HttpResponseWriter.writeSimpleResponse(
                output = output,
                statusCode = 403,
                statusText = "Forbidden",
                contentType = "text/plain; charset=utf-8",
                body = bodyBytes,
                corsPolicy = HttpResponseWriter.CorsPolicy(),
                sendBody = parsed.method != "HEAD",
                keepAlive = false,
                acceptsGzip = false
            )
            recordHandled(matchedServer, parsed, effectiveHost, 403, bytesSent, startNs, clientIp, listener.isHttps, sniHost, "text/plain")
            return trackedId to false
        }

        if (parsed.method == "OPTIONS") {
            val bytesSent = HttpResponseWriter.writeCorsPreflight(
                output = output,
                corsPolicy = corsPolicy,
                requestedHeaders = parsed.headers["access-control-request-headers"],
                keepAlive = keepAlive
            )
            emitLog(
                TrafficLog(
                    serverId = matchedServer.id,
                    serverName = matchedServer.name,
                    method = parsed.method,
                    host = effectiveHost,
                    path = parsed.path,
                    statusCode = 204,
                    bytesSent = bytesSent,
                    durationMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L),
                    clientIp = clientIp,
                    isHttps = listener.isHttps,
                    sniHost = sniHost,
                    userAgent = parsed.headers["user-agent"] ?: "",
                    mimeType = ""
                )
            )
            return trackedId to keepAlive
        }

        if (parsed.bodyTooLarge) {
            val bodyBytes = """{"ok":false,"error":"too_big"}""".toByteArray(Charsets.UTF_8)
            val bytesSent = HttpResponseWriter.writeSimpleResponse(
                output = output,
                statusCode = 413,
                statusText = "Payload Too Large",
                contentType = "application/json; charset=utf-8",
                body = bodyBytes,
                corsPolicy = corsPolicy,
                sendBody = parsed.method != "HEAD",
                extraHeaders = mapOf("Cache-Control" to "no-store"),
                keepAlive = false,
                acceptsGzip = false
            )
            recordHandled(matchedServer, parsed, effectiveHost, 413, bytesSent, startNs, clientIp, listener.isHttps, sniHost, "application/json")
            return trackedId to false
        }

        val cleanApiPath = parsed.path.substringBefore('?')
        if (containsProtectedDataSegment(parsed.path)) {
            val notFoundBytes = "404 Not Found".toByteArray(Charsets.UTF_8)
            val bytesSent = HttpResponseWriter.writeSimpleResponse(
                output = output,
                statusCode = 404,
                statusText = "Not Found",
                contentType = "text/plain; charset=utf-8",
                body = notFoundBytes,
                corsPolicy = corsPolicy,
                sendBody = parsed.method != "HEAD",
                extraHeaders = mapOf("Cache-Control" to "no-store"),
                keepAlive = keepAlive,
                acceptsGzip = false
            )
            recordHandled(matchedServer, parsed, effectiveHost, 404, bytesSent, startNs, clientIp, listener.isHttps, sniHost, "text/plain")
            return trackedId to keepAlive
        }

        if (cleanApiPath == "/ca.crt" && (parsed.method == "GET" || parsed.method == "HEAD")) {
            val caPem = certificateManager.getLocalCaCertificatePem().toByteArray(Charsets.UTF_8)
            val bytesSent = HttpResponseWriter.writeSimpleResponse(
                output = output,
                statusCode = 200,
                statusText = "OK",
                contentType = "application/x-x509-ca-cert",
                body = caPem,
                corsPolicy = corsPolicy,
                sendBody = parsed.method != "HEAD",
                extraHeaders = mapOf(
                    "Content-Disposition" to "attachment; filename=\"localhost-ca.crt\"",
                    "Cache-Control" to "no-store"
                ),
                keepAlive = keepAlive,
                acceptsGzip = false
            )
            recordHandled(matchedServer, parsed, effectiveHost, 200, bytesSent, startNs, clientIp, listener.isHttps, sniHost, "application/x-x509-ca-cert")
            return trackedId to keepAlive
        }

        val isBabyFeedPing = matchedServer.babyFeedApiEnabled &&
            babyFeedApiHandler?.extractApiRoute(cleanApiPath)?.trimEnd('/') == "/api/ping"

        // Optional HTTP Basic Auth (keeps /ca.crt and /api/ping reachable for discovery)
        if (matchedServer.basicAuthEnabled && !isBabyFeedPing && !checkBasicAuth(matchedServer, parsed.headers)) {
            val safeRealm = matchedServer.name.replace("\"", "'").replace("\r", "").replace("\n", "")
            val bodyBytes = "401 Unauthorized".toByteArray(Charsets.UTF_8)
            val bytesSent = HttpResponseWriter.writeSimpleResponse(
                output = output,
                statusCode = 401,
                statusText = "Unauthorized",
                contentType = "text/plain; charset=utf-8",
                body = bodyBytes,
                corsPolicy = corsPolicy,
                sendBody = parsed.method != "HEAD",
                extraHeaders = mapOf(
                    "WWW-Authenticate" to "Basic realm=\"$safeRealm\", charset=\"UTF-8\"",
                    "Cache-Control" to "no-store"
                ),
                keepAlive = keepAlive,
                acceptsGzip = false
            )
            recordHandled(matchedServer, parsed, effectiveHost, 401, bytesSent, startNs, clientIp, listener.isHttps, sniHost, "text/plain")
            return trackedId to keepAlive
        }

        val isBabyFeedPushAsset = matchedServer.babyFeedApiEnabled &&
            (parsed.method == "GET" || parsed.method == "HEAD") &&
            (cleanApiPath.endsWith("/sw.js") || cleanApiPath.endsWith("/push-icon.png"))
        if (isBabyFeedPushAsset) {
            val sendBody = parsed.method == "GET"
            val directFile = folderSource.resolve(matchedServer, cleanApiPath)
            if (directFile is ResolvedResource.FileResource) {
                val serveRes = serveFileResource(
                    output = output,
                    file = directFile,
                    requestHeaders = parsed.headers,
                    corsPolicy = corsPolicy,
                    sendBody = sendBody,
                    keepAlive = keepAlive,
                    acceptsGzip = acceptsGzip,
                    httpVersion = parsed.httpVersion
                )
                recordHandled(matchedServer, parsed, effectiveHost, serveRes.statusCode, serveRes.bytesSent, startNs, clientIp, listener.isHttps, sniHost, directFile.mimeType)
                return trackedId to serveRes.keepAliveAfter
            }

            val parentDir = cleanApiPath.substringBeforeLast('/', "")
            val indexPath = if (parentDir.isBlank()) "/index.html" else "$parentDir/index.html"
            val indexHtml = folderSource.readRelativeText(matchedServer, indexPath)
                ?: if (indexPath != "/index.html") folderSource.readRelativeText(matchedServer, "/index.html") else null

            if (cleanApiPath.endsWith("/sw.js")) {
                val swCode = indexHtml?.let { extractSwSource(it) }
                if (swCode != null) {
                    val bytesSent = HttpResponseWriter.writeSimpleResponse(
                        output = output,
                        statusCode = 200,
                        statusText = "OK",
                        contentType = "text/javascript; charset=utf-8",
                        body = swCode.toByteArray(Charsets.UTF_8),
                        corsPolicy = corsPolicy,
                        sendBody = sendBody,
                        extraHeaders = mapOf("Cache-Control" to "no-cache"),
                        keepAlive = keepAlive,
                        acceptsGzip = acceptsGzip
                    )
                    recordHandled(matchedServer, parsed, effectiveHost, 200, bytesSent, startNs, clientIp, listener.isHttps, sniHost, "text/javascript")
                    return trackedId to keepAlive
                }
            } else {
                val pngBytes = indexHtml?.let { extractPushIconPng(it) }
                if (pngBytes != null) {
                    val bytesSent = HttpResponseWriter.writeSimpleResponse(
                        output = output,
                        statusCode = 200,
                        statusText = "OK",
                        contentType = "image/png",
                        body = pngBytes,
                        corsPolicy = corsPolicy,
                        sendBody = sendBody,
                        extraHeaders = mapOf("Cache-Control" to "no-cache"),
                        keepAlive = keepAlive,
                        acceptsGzip = false
                    )
                    recordHandled(matchedServer, parsed, effectiveHost, 200, bytesSent, startNs, clientIp, listener.isHttps, sniHost, "image/png")
                    return trackedId to keepAlive
                }
            }

            val notFoundBytes = "404 Not Found".toByteArray(Charsets.UTF_8)
            val bytesSent = HttpResponseWriter.writeSimpleResponse(
                output = output,
                statusCode = 404,
                statusText = "Not Found",
                contentType = "text/plain; charset=utf-8",
                body = notFoundBytes,
                corsPolicy = corsPolicy,
                sendBody = sendBody,
                keepAlive = keepAlive,
                acceptsGzip = false
            )
            recordHandled(matchedServer, parsed, effectiveHost, 404, bytesSent, startNs, clientIp, listener.isHttps, sniHost, "text/plain")
            return trackedId to keepAlive
        }

        if (!listener.isHttps && matchedServer.httpRedirectHttps &&
            (parsed.method == "GET" || parsed.method == "HEAD") &&
            !isBabyFeedPing
        ) {
            val targetHttps = findTargetHttpsServer(matchedServer, effectiveHost)
            if (targetHttps != null) {
                val publicBase = publicSecureUrlProvider?.invoke(matchedServer.folderUri)?.trimEnd('/')
                val location = if (!publicBase.isNullOrBlank()) {
                    "$publicBase${parsed.path}"
                } else {
                    val portSuffix = if (targetHttps.port == 443) "" else ":${targetHttps.port}"
                    "https://$effectiveHost$portSuffix${parsed.path}"
                }
                val bodyBytes = "Redirecting to $location".toByteArray(Charsets.UTF_8)
                val bytesSent = HttpResponseWriter.writeSimpleResponse(
                    output = output,
                    statusCode = 302,
                    statusText = "Found",
                    contentType = "text/plain; charset=utf-8",
                    body = bodyBytes,
                    corsPolicy = corsPolicy,
                    sendBody = parsed.method != "HEAD",
                    extraHeaders = mapOf(
                        "Location" to location,
                        "Cache-Control" to "no-store"
                    ),
                    keepAlive = keepAlive,
                    acceptsGzip = false
                )
                recordHandled(matchedServer, parsed, effectiveHost, 302, bytesSent, startNs, clientIp, false, sniHost, "text/plain")
                return trackedId to keepAlive
            }
        }

        if (matchedServer.babyFeedApiEnabled && babyFeedApiHandler != null && cleanApiPath.contains("/api/")) {
            val (bfResp, streamKeepAlive) = if (parsed.isStreamedBody && parsed.method == "PUT" && babyFeedApiHandler.isFileUploadRoute(cleanApiPath)) {
                executeStreamingUpload(parsed, input, output) { streamBodyTo ->
                    babyFeedApiHandler.handlePutFileStream(
                        server = matchedServer,
                        rawPath = parsed.path,
                        headers = parsed.headers,
                        expectedContentLength = parsed.declaredContentLength,
                        isChunked = parsed.isChunkedBody,
                        streamBodyTo = streamBodyTo
                    )
                }
            } else {
                babyFeedApiHandler.handle(
                    server = matchedServer,
                    method = parsed.method,
                    rawPath = parsed.path,
                    headers = parsed.headers,
                    bodyBytes = parsed.body,
                    clientIp = clientIp
                ) to !parsed.isStreamedBody
            }
            val effectiveKeepAlive = keepAlive && streamKeepAlive
            val fileRes = bfResp.fileResource
            if (fileRes != null && bfResp.statusCode == 200) {
                val serveRes = serveFileResource(
                    output = output,
                    file = fileRes,
                    requestHeaders = parsed.headers,
                    corsPolicy = corsPolicy,
                    sendBody = parsed.method != "HEAD",
                    keepAlive = effectiveKeepAlive,
                    acceptsGzip = false,
                    cacheControl = bfResp.extraHeaders["Cache-Control"] ?: "no-store",
                    httpVersion = parsed.httpVersion
                )
                recordHandled(matchedServer, parsed, effectiveHost, serveRes.statusCode, serveRes.bytesSent, startNs, clientIp, listener.isHttps, sniHost, fileRes.mimeType)
                return trackedId to serveRes.keepAliveAfter
            }
            val isBinary = bfResp.rawBodyBytes != null
            val bodyBytes = bfResp.rawBodyBytes ?: bfResp.bodyJson.toByteArray(Charsets.UTF_8)
            val respContentType = bfResp.contentType
            val bytesSent = HttpResponseWriter.writeSimpleResponse(
                output = output,
                statusCode = bfResp.statusCode,
                statusText = bfResp.statusText,
                contentType = respContentType,
                body = bodyBytes,
                corsPolicy = corsPolicy,
                sendBody = parsed.method != "HEAD",
                extraHeaders = bfResp.extraHeaders,
                keepAlive = effectiveKeepAlive,
                acceptsGzip = if (isBinary) false else acceptsGzip
            )
            recordHandled(matchedServer, parsed, effectiveHost, bfResp.statusCode, bytesSent, startNs, clientIp, listener.isHttps, sniHost, respContentType.substringBefore(';').trim())
            return trackedId to effectiveKeepAlive
        }

        // Server-Sent Events (SSE) stream: GET /_api/events
        if (matchedServer.backendApiEnabled && cleanApiPath == "/_api/events" && parsed.method == "GET") {
            if (matchedServer.requireAuthForDataApi && backendHandler?.resolveUsername(matchedServer, parsed.headers) == null) {
                val errBody = """{"ok":false,"error":"unauthorized"}""".toByteArray(Charsets.UTF_8)
                val bytesSent = HttpResponseWriter.writeSimpleResponse(
                    output = output,
                    statusCode = 401,
                    statusText = "Unauthorized",
                    contentType = "application/json; charset=utf-8",
                    body = errBody,
                    corsPolicy = corsPolicy,
                    sendBody = true,
                    keepAlive = false,
                    acceptsGzip = false
                )
                recordHandled(matchedServer, parsed, effectiveHost, 401, bytesSent, startNs, clientIp, listener.isHttps, sniHost, "application/json")
                return trackedId to false
            }
            val bytesSent = streamSseEvents(
                server = matchedServer,
                socket = socket,
                output = output,
                corsPolicy = corsPolicy
            )
            recordHandled(matchedServer, parsed, effectiveHost, 200, bytesSent, startNs, clientIp, listener.isHttps, sniHost, "text/event-stream")
            return trackedId to false
        }

        if (matchedServer.backendApiEnabled && backendHandler != null &&
            (cleanApiPath == "/_api" || cleanApiPath.startsWith("/_api/"))
        ) {
            val allowedApiMethods = setOf("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE")
            if (parsed.method !in allowedApiMethods) {
                val bodyBytes = """{"ok":false,"error":"Method Not Allowed"}""".toByteArray(Charsets.UTF_8)
                val bytesSent = HttpResponseWriter.writeSimpleResponse(
                    output = output,
                    statusCode = 405,
                    statusText = "Method Not Allowed",
                    contentType = "application/json; charset=utf-8",
                    body = bodyBytes,
                    corsPolicy = corsPolicy,
                    sendBody = parsed.method != "HEAD",
                    keepAlive = false,
                    acceptsGzip = acceptsGzip
                )
                recordHandled(matchedServer, parsed, effectiveHost, 405, bytesSent, startNs, clientIp, listener.isHttps, sniHost, "application/json")
                return trackedId to false
            }
            val (apiResp, streamKeepAlive) = if (parsed.isStreamedBody && parsed.method == "PUT" && backendHandler.isFileUploadRoute(cleanApiPath)) {
                executeStreamingUpload(parsed, input, output) { streamBodyTo ->
                    backendHandler.handlePutFileStream(
                        server = matchedServer,
                        rawPath = parsed.path,
                        headers = parsed.headers,
                        expectedContentLength = parsed.declaredContentLength,
                        isChunked = parsed.isChunkedBody,
                        streamBodyTo = streamBodyTo
                    )
                }
            } else {
                backendHandler.handle(
                    server = matchedServer,
                    method = if (parsed.method == "HEAD") "GET" else parsed.method,
                    rawPath = parsed.path,
                    headers = parsed.headers,
                    bodyBytes = parsed.body,
                    clientIp = clientIp
                ) to !parsed.isStreamedBody
            }
            val effectiveKeepAlive = keepAlive && streamKeepAlive
            val fileRes = apiResp.fileResource
            if (fileRes != null && apiResp.statusCode == 200) {
                val serveRes = serveFileResource(
                    output = output,
                    file = fileRes,
                    requestHeaders = parsed.headers,
                    corsPolicy = corsPolicy,
                    sendBody = parsed.method != "HEAD",
                    keepAlive = effectiveKeepAlive,
                    acceptsGzip = false,
                    httpVersion = parsed.httpVersion
                )
                recordHandled(matchedServer, parsed, effectiveHost, serveRes.statusCode, serveRes.bytesSent, startNs, clientIp, listener.isHttps, sniHost, fileRes.mimeType)
                return trackedId to serveRes.keepAliveAfter
            }
            val bodyBytes = apiResp.bodyJson.toByteArray(Charsets.UTF_8)
            val bytesSent = HttpResponseWriter.writeSimpleResponse(
                output = output,
                statusCode = apiResp.statusCode,
                statusText = apiResp.statusText,
                contentType = "application/json; charset=utf-8",
                body = bodyBytes,
                corsPolicy = corsPolicy,
                sendBody = parsed.method != "HEAD",
                extraHeaders = apiResp.extraHeaders,
                keepAlive = effectiveKeepAlive,
                acceptsGzip = acceptsGzip
            )
            recordHandled(matchedServer, parsed, effectiveHost, apiResp.statusCode, bytesSent, startNs, clientIp, listener.isHttps, sniHost, "application/json")
            return trackedId to effectiveKeepAlive
        }

        val resource = folderSource.resolve(matchedServer, parsed.path)
        val pythonTarget: ResolvedResource.FileResource? = if (matchedServer.pythonEnabled && !wantsRawPython(parsed.path)) {
            when (resource) {
                is ResolvedResource.FileResource -> if (isPythonFilename(resource.name)) resource else null
                is ResolvedResource.DirectoryResource -> {
                    val idx = resource.indexFile
                    if (matchedServer.autoIndex && idx != null && isPythonFilename(idx.name)) idx else null
                }
                else -> null
            }
        } else null

        if (pythonTarget != null) {
            val allowedPyMethods = setOf("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE")
            if (parsed.method !in allowedPyMethods) {
                val bodyBytes = "405 Method Not Allowed".toByteArray(Charsets.UTF_8)
                val bytesSent = HttpResponseWriter.writeSimpleResponse(
                    output, 405, "Method Not Allowed", "text/plain; charset=utf-8",
                    bodyBytes, corsPolicy, true,
                    keepAlive = keepAlive, acceptsGzip = acceptsGzip
                )
                recordHandled(matchedServer, parsed, effectiveHost, 405, bytesSent, startNs, clientIp, listener.isHttps, sniHost, "text/plain")
                return trackedId to keepAlive
            }
            val sourceCode = pythonTarget.openStream()?.use { it.readBytes().toString(Charsets.UTF_8) }
            if (sourceCode == null) {
                val bodyBytes = "500 Erro ao ler script Python".toByteArray(Charsets.UTF_8)
                val bytesSent = HttpResponseWriter.writeSimpleResponse(
                    output, 500, "Internal Server Error", "text/plain; charset=utf-8",
                    bodyBytes, corsPolicy, parsed.method != "HEAD",
                    keepAlive = keepAlive, acceptsGzip = acceptsGzip
                )
                recordHandled(matchedServer, parsed, effectiveHost, 500, bytesSent, startNs, clientIp, listener.isHttps, sniHost, "text/plain")
                return trackedId to keepAlive
            }
            val rawQuery = parsed.path.substringAfter('?', "")
            val reqCtx = PythonRequestContext(
                method = if (parsed.method == "HEAD") "GET" else parsed.method,
                path = parsed.path,
                rawQuery = rawQuery,
                queryParams = HttpRequestParser.parseQueryParams(rawQuery),
                headers = parsed.headers,
                body = parsed.body.toString(Charsets.UTF_8),
                host = effectiveHost,
                port = matchedServer.port,
                clientIp = clientIp,
                authenticatedUsername = backendHandler?.resolveUsername(matchedServer, parsed.headers)
            )
            val storageBridge = if (matchedServer.backendApiEnabled) backendHandler?.createStorageBridge(matchedServer) else null
            val folderBridge = object : PythonFolderBridge {
                override fun readTextFile(relativePath: String): String? =
                    folderSource.readRelativeText(matchedServer, relativePath)
            }
            val pyResult = pythonEngine.execute(
                source = sourceCode,
                request = reqCtx,
                storageBridge = storageBridge,
                folderBridge = folderBridge
            )
            val bytesSent = HttpResponseWriter.writeSimpleResponse(
                output = output,
                statusCode = pyResult.statusCode,
                statusText = pyResult.statusText,
                contentType = pyResult.contentType,
                body = pyResult.bodyBytes,
                corsPolicy = corsPolicy,
                sendBody = parsed.method != "HEAD",
                extraHeaders = pyResult.extraHeaders,
                keepAlive = keepAlive,
                acceptsGzip = acceptsGzip
            )
            recordHandled(matchedServer, parsed, effectiveHost, pyResult.statusCode, bytesSent, startNs, clientIp, listener.isHttps, sniHost, pyResult.contentType)
            return trackedId to keepAlive
        }

        if (parsed.method != "GET" && parsed.method != "HEAD") {
            val bodyBytes = "405 Method Not Allowed".toByteArray(Charsets.UTF_8)
            val bytesSent = HttpResponseWriter.writeSimpleResponse(
                output = output,
                statusCode = 405,
                statusText = "Method Not Allowed",
                contentType = "text/plain; charset=utf-8",
                body = bodyBytes,
                corsPolicy = corsPolicy,
                sendBody = true,
                keepAlive = keepAlive,
                acceptsGzip = acceptsGzip
            )
            emitLog(
                TrafficLog(
                    serverId = matchedServer.id,
                    serverName = matchedServer.name,
                    method = parsed.method,
                    host = effectiveHost,
                    path = parsed.path,
                    statusCode = 405,
                    bytesSent = bytesSent,
                    durationMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L),
                    clientIp = clientIp,
                    isHttps = listener.isHttps,
                    sniHost = sniHost,
                    userAgent = parsed.headers["user-agent"] ?: "",
                    mimeType = "text/plain"
                )
            )
            return trackedId to keepAlive
        }

        val sendBody = parsed.method == "GET"
        var keepConnectionAlive = keepAlive

        when (resource) {
            is ResolvedResource.Forbidden -> {
                val body = "403 Forbidden".toByteArray(Charsets.UTF_8)
                val bytesSent = HttpResponseWriter.writeSimpleResponse(
                    output, 403, "Forbidden", "text/plain; charset=utf-8",
                    body, corsPolicy, sendBody,
                    keepAlive = keepAlive, acceptsGzip = acceptsGzip
                )
                recordHandled(matchedServer, parsed, effectiveHost, 403, bytesSent, startNs, clientIp, listener.isHttps, sniHost, "text/plain")
            }

            is ResolvedResource.NotFound -> {
                val spaIndex = if (matchedServer.spaFallback &&
                    !cleanApiPath.startsWith("/api/") &&
                    !cleanApiPath.startsWith("/_api/") &&
                    !lastSegmentHasExtension(cleanApiPath)
                ) {
                    (folderSource.resolve(matchedServer, "/") as? ResolvedResource.DirectoryResource)?.indexFile
                        ?.takeIf { !isPythonFilename(it.name) }
                } else null

                if (spaIndex != null) {
                    val serveRes = serveFileResource(
                        output = output,
                        file = spaIndex,
                        requestHeaders = parsed.headers,
                        corsPolicy = corsPolicy,
                        sendBody = sendBody,
                        keepAlive = keepAlive,
                        acceptsGzip = acceptsGzip,
                        httpVersion = parsed.httpVersion
                    )
                    keepConnectionAlive = serveRes.keepAliveAfter
                    recordHandled(matchedServer, parsed, effectiveHost, serveRes.statusCode, serveRes.bytesSent, startNs, clientIp, listener.isHttps, sniHost, spaIndex.mimeType)
                } else {
                    val body = HttpResponseWriter.build404Html(matchedServer, parsed.path).toByteArray(Charsets.UTF_8)
                    val bytesSent = HttpResponseWriter.writeSimpleResponse(
                        output, 404, "Not Found", "text/html; charset=utf-8",
                        body, corsPolicy, sendBody,
                        keepAlive = keepAlive, acceptsGzip = acceptsGzip
                    )
                    recordHandled(matchedServer, parsed, effectiveHost, 404, bytesSent, startNs, clientIp, listener.isHttps, sniHost, "text/html")
                }
            }

            is ResolvedResource.DirectoryResource -> {
                if (cleanApiPath != "/" && !cleanApiPath.endsWith("/")) {
                    val querySuffix = parsed.path.substringAfter('?', "").let { if (it.isNotEmpty()) "?$it" else "" }
                    val location = "$cleanApiPath/$querySuffix"
                    val body = "Moved Permanently".toByteArray(Charsets.UTF_8)
                    val bytesSent = HttpResponseWriter.writeSimpleResponse(
                        output = output,
                        statusCode = 301,
                        statusText = "Moved Permanently",
                        contentType = "text/plain; charset=utf-8",
                        body = body,
                        corsPolicy = corsPolicy,
                        sendBody = sendBody,
                        extraHeaders = mapOf("Location" to location),
                        keepAlive = keepAlive,
                        acceptsGzip = false
                    )
                    recordHandled(matchedServer, parsed, effectiveHost, 301, bytesSent, startNs, clientIp, listener.isHttps, sniHost, "text/plain")
                    return trackedId to keepAlive
                }

                if (matchedServer.autoIndex && resource.indexFile != null) {
                    val serveRes = serveFileResource(
                        output = output,
                        file = resource.indexFile,
                        requestHeaders = parsed.headers,
                        corsPolicy = corsPolicy,
                        sendBody = sendBody,
                        keepAlive = keepAlive,
                        acceptsGzip = acceptsGzip,
                        httpVersion = parsed.httpVersion
                    )
                    keepConnectionAlive = serveRes.keepAliveAfter
                    recordHandled(matchedServer, parsed, effectiveHost, serveRes.statusCode, serveRes.bytesSent, startNs, clientIp, listener.isHttps, sniHost, resource.indexFile.mimeType)
                } else if (matchedServer.directoryListing) {
                    val html = HttpResponseWriter.buildDirectoryListingHtml(matchedServer, resource.relativePath, resource.entries)
                    val body = html.toByteArray(Charsets.UTF_8)
                    val bytesSent = HttpResponseWriter.writeSimpleResponse(
                        output, 200, "OK", "text/html; charset=utf-8",
                        body, corsPolicy, sendBody,
                        keepAlive = keepAlive, acceptsGzip = acceptsGzip
                    )
                    recordHandled(matchedServer, parsed, effectiveHost, 200, bytesSent, startNs, clientIp, listener.isHttps, sniHost, "text/html")
                } else {
                    val body = "403 Directory listing disabled".toByteArray(Charsets.UTF_8)
                    val bytesSent = HttpResponseWriter.writeSimpleResponse(
                        output, 403, "Forbidden", "text/plain; charset=utf-8",
                        body, corsPolicy, sendBody,
                        keepAlive = keepAlive, acceptsGzip = acceptsGzip
                    )
                    recordHandled(matchedServer, parsed, effectiveHost, 403, bytesSent, startNs, clientIp, listener.isHttps, sniHost, "text/plain")
                }
            }

            is ResolvedResource.FileResource -> {
                val serveRes = serveFileResource(
                    output = output,
                    file = resource,
                    requestHeaders = parsed.headers,
                    corsPolicy = corsPolicy,
                    sendBody = sendBody,
                    keepAlive = keepAlive,
                    acceptsGzip = acceptsGzip,
                    httpVersion = parsed.httpVersion
                )
                keepConnectionAlive = serveRes.keepAliveAfter
                recordHandled(matchedServer, parsed, effectiveHost, serveRes.statusCode, serveRes.bytesSent, startNs, clientIp, listener.isHttps, sniHost, resource.mimeType)
            }
        }
        return trackedId to keepConnectionAlive
    }

    private fun streamSseEvents(
        server: ServerInstance,
        socket: Socket,
        output: OutputStream,
        corsPolicy: HttpResponseWriter.CorsPolicy
    ): Long {
        var totalBytes = 0L
        val headers = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: text/event-stream; charset=utf-8\r\n")
            append("Cache-Control: no-cache\r\n")
            append("X-Accel-Buffering: no\r\n")
            if (corsPolicy.allowOrigin != null) {
                append("Access-Control-Allow-Origin: ${corsPolicy.allowOrigin}\r\n")
                if (corsPolicy.allowCredentials) append("Access-Control-Allow-Credentials: true\r\n")
            }
            if (corsPolicy.varyOrigin) append("Vary: Origin\r\n")
            append("Server: LocalHost/1.0\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(Charsets.US_ASCII)
        output.write(headers)
        totalBytes += headers.size

        val welcome = SseEventBroker.SseEvent("connected", """{"ok":true}""").format().toByteArray(Charsets.UTF_8)
        output.write(welcome)
        output.flush()
        totalBytes += welcome.size

        val sub = sseEventBroker.subscribe(server.folderUri)
        sub.use {
            val heartbeatBytes = ": ping\n\n".toByteArray(Charsets.UTF_8)
            val deadlineMs = System.currentTimeMillis() + SSE_MAX_STREAM_MS
            while (!socket.isClosed && System.currentTimeMillis() < deadlineMs && server.id in _activeServerIds.value) {
                val event = sub.poll(SSE_HEARTBEAT_MS)
                val chunk = event?.format()?.toByteArray(Charsets.UTF_8) ?: heartbeatBytes
                val ok = runCatching {
                    output.write(chunk)
                    output.flush()
                    totalBytes += chunk.size
                    true
                }.getOrDefault(false)
                if (!ok) break
            }
        }
        return totalBytes
    }

    private fun recordHandled(
        server: ServerInstance,
        parsed: ParsedRequest,
        host: String,
        status: Int,
        bytesSent: Long,
        startNs: Long,
        clientIp: String,
        isHttps: Boolean,
        sniHost: String?,
        mimeType: String
    ) {
        emitLog(
            TrafficLog(
                serverId = server.id,
                serverName = server.name,
                method = parsed.method,
                host = host,
                path = parsed.path,
                statusCode = status,
                bytesSent = bytesSent,
                durationMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L),
                clientIp = clientIp,
                isHttps = isHttps,
                sniHost = sniHost,
                userAgent = parsed.headers["user-agent"] ?: "",
                mimeType = mimeType.substringBefore(';')
            )
        )
    }

    private fun emitLog(log: TrafficLog) {
        trafficMonitor.recordRequest(log)
        onPersistLog(log)
    }

    private data class FileServeResult(
        val statusCode: Int,
        val bytesSent: Long,
        val keepAliveAfter: Boolean
    )

    private sealed class RangeParseResult {
        data object None : RangeParseResult()
        data class Valid(val start: Long, val end: Long) : RangeParseResult()
        data object Unsatisfiable : RangeParseResult()
    }

    private fun serveFileResource(
        output: OutputStream,
        file: ResolvedResource.FileResource,
        requestHeaders: Map<String, String>,
        corsPolicy: HttpResponseWriter.CorsPolicy,
        sendBody: Boolean,
        keepAlive: Boolean,
        acceptsGzip: Boolean,
        cacheControl: String = "no-cache",
        httpVersion: String = "HTTP/1.1"
    ): FileServeResult {
        val totalSize = file.sizeBytes
        val etag = "\"${totalSize}-${file.lastModified}\""
        val lastModifiedHttp = if (file.lastModified > 0L) HttpResponseWriter.formatHttpDate(file.lastModified) else null
        val connHeader = if (keepAlive) "keep-alive" else "close"

        fun StringBuilder.appendCorsHeaders() {
            if (corsPolicy.allowOrigin != null) {
                append("Access-Control-Allow-Origin: ${corsPolicy.allowOrigin}\r\n")
                if (corsPolicy.allowCredentials) {
                    append("Access-Control-Allow-Credentials: true\r\n")
                }
            }
            if (corsPolicy.varyOrigin) {
                append("Vary: Origin\r\n")
            }
        }

        val allowConditional = !cacheControl.equals("no-store", ignoreCase = true)
        val ifNoneMatch = if (allowConditional) requestHeaders["if-none-match"] else null
        val etagMatched = ifNoneMatch != null && (
            ifNoneMatch.trim() == "*" ||
                ifNoneMatch.split(',').any { token ->
                    token.trim().removePrefix("W/").trim() == etag
                }
            )
        val imsMatched = allowConditional && !etagMatched && ifNoneMatch == null && file.lastModified > 0L &&
            requestHeaders["if-modified-since"]?.let { imsRaw ->
                HttpResponseWriter.parseHttpDate(imsRaw)?.let { imsMs -> (file.lastModified / 1000L) <= (imsMs / 1000L) }
            } == true

        if (etagMatched || imsMatched) {
            val headers = buildString {
                append("HTTP/1.1 304 Not Modified\r\n")
                append("ETag: $etag\r\n")
                if (lastModifiedHttp != null) append("Last-Modified: $lastModifiedHttp\r\n")
                append("Cache-Control: $cacheControl\r\n")
                appendCorsHeaders()
                append("Server: LocalHost/1.0\r\n")
                append("Connection: $connHeader\r\n\r\n")
            }.toByteArray(Charsets.US_ASCII)
            output.write(headers)
            output.flush()
            return FileServeResult(304, headers.size.toLong(), keepAlive)
        }

        // Evaluate If-Range before honoring Range header
        val ifRangeHeader = requestHeaders["if-range"]?.trim()
        val ifRangeAllowsRange = if (ifRangeHeader.isNullOrBlank()) {
            true
        } else if (ifRangeHeader.startsWith("\"") || ifRangeHeader.startsWith("W/")) {
            ifRangeHeader.removePrefix("W/").trim() == etag
        } else {
            val imMs = HttpResponseWriter.parseHttpDate(ifRangeHeader)
            imMs != null && file.lastModified > 0L && (file.lastModified / 1000L) <= (imMs / 1000L)
        }

        val rangeResult = if (ifRangeAllowsRange) {
            parseRangeHeader(requestHeaders["range"], totalSize)
        } else {
            RangeParseResult.None
        }

        if (rangeResult is RangeParseResult.Unsatisfiable && totalSize > 0L) {
            val headers = buildString {
                append("HTTP/1.1 416 Range Not Satisfiable\r\n")
                append("Content-Range: bytes */$totalSize\r\n")
                append("Accept-Ranges: bytes\r\n")
                append("Content-Length: 0\r\n")
                appendCorsHeaders()
                append("Server: LocalHost/1.0\r\n")
                append("Connection: $connHeader\r\n\r\n")
            }.toByteArray(Charsets.US_ASCII)
            output.write(headers)
            output.flush()
            return FileServeResult(416, headers.size.toLong(), keepAlive)
        }

        val stream = file.openStream()
            ?: return FileServeResult(
                statusCode = 500,
                bytesSent = HttpResponseWriter.writeSimpleResponse(
                    output, 500, "Internal Server Error", "text/plain; charset=utf-8",
                    "Erro ao abrir ficheiro".toByteArray(Charsets.UTF_8), corsPolicy, sendBody,
                    keepAlive = keepAlive, acceptsGzip = acceptsGzip
                ),
                keepAliveAfter = keepAlive
            )

        stream.use { input ->
            if (rangeResult is RangeParseResult.Valid && totalSize > 0L) {
                val start = rangeResult.start
                val end = rangeResult.end
                val sliceLength = (end - start) + 1L
                val headers = buildString {
                    append("HTTP/1.1 206 Partial Content\r\n")
                    append("Content-Type: ${file.mimeType}\r\n")
                    append("Content-Length: $sliceLength\r\n")
                    append("Content-Range: bytes $start-$end/$totalSize\r\n")
                    append("Accept-Ranges: bytes\r\n")
                    append("ETag: $etag\r\n")
                    if (lastModifiedHttp != null) append("Last-Modified: $lastModifiedHttp\r\n")
                    append("Cache-Control: $cacheControl\r\n")
                    appendCorsHeaders()
                    append("Server: LocalHost/1.0\r\n")
                    append("Connection: $connHeader\r\n\r\n")
                }
                val headerBytes = headers.toByteArray(Charsets.US_ASCII)
                output.write(headerBytes)
                var bodyBytesSent = 0L
                if (sendBody) {
                    skipFully(input, start)
                    bodyBytesSent = copyExact(input, output, sliceLength)
                }
                output.flush()
                return FileServeResult(206, headerBytes.size.toLong() + bodyBytesSent, keepAlive)
            }

            if (acceptsGzip && sendBody && HttpResponseWriter.isCompressibleMime(file.mimeType)) {
                if (totalSize in 256..BUFFERED_GZIP_THRESHOLD_BYTES) {
                    val rawBytes = input.readBytes()
                    val compressed = HttpResponseWriter.gzipBytes(rawBytes)
                    val useGzip = compressed.size < rawBytes.size
                    val bodyOut = if (useGzip) compressed else rawBytes
                    val vary = buildList {
                        if (corsPolicy.varyOrigin) add("Origin")
                        if (useGzip) add("Accept-Encoding")
                    }
                    val headers = buildString {
                        append("HTTP/1.1 200 OK\r\n")
                        append("Content-Type: ${file.mimeType}\r\n")
                        if (useGzip) append("Content-Encoding: gzip\r\n")
                        if (vary.isNotEmpty()) append("Vary: ${vary.joinToString(", ")}\r\n")
                        append("Content-Length: ${bodyOut.size}\r\n")
                        if (!useGzip) append("Accept-Ranges: bytes\r\n")
                        append("ETag: $etag\r\n")
                        if (lastModifiedHttp != null) append("Last-Modified: $lastModifiedHttp\r\n")
                        append("Cache-Control: $cacheControl\r\n")
                        if (corsPolicy.allowOrigin != null) {
                            append("Access-Control-Allow-Origin: ${corsPolicy.allowOrigin}\r\n")
                            if (corsPolicy.allowCredentials) append("Access-Control-Allow-Credentials: true\r\n")
                        }
                        append("Server: LocalHost/1.0\r\n")
                        append("Connection: $connHeader\r\n\r\n")
                    }.toByteArray(Charsets.US_ASCII)
                    output.write(headers)
                    output.write(bodyOut)
                    output.flush()
                    return FileServeResult(200, headers.size.toLong() + bodyOut.size.toLong(), keepAlive)
                }

                // Streaming chunked GZIP for medium/large compressible files (avoids buffering up to 2 MB in RAM)
                if (totalSize in (BUFFERED_GZIP_THRESHOLD_BYTES + 1)..STREAM_GZIP_MAX_BYTES && httpVersion == "HTTP/1.1") {
                    val vary = buildList {
                        if (corsPolicy.varyOrigin) add("Origin")
                        add("Accept-Encoding")
                    }
                    val headers = buildString {
                        append("HTTP/1.1 200 OK\r\n")
                        append("Content-Type: ${file.mimeType}\r\n")
                        append("Content-Encoding: gzip\r\n")
                        append("Vary: ${vary.joinToString(", ")}\r\n")
                        append("Transfer-Encoding: chunked\r\n")
                        append("ETag: $etag\r\n")
                        if (lastModifiedHttp != null) append("Last-Modified: $lastModifiedHttp\r\n")
                        append("Cache-Control: $cacheControl\r\n")
                        if (corsPolicy.allowOrigin != null) {
                            append("Access-Control-Allow-Origin: ${corsPolicy.allowOrigin}\r\n")
                            if (corsPolicy.allowCredentials) append("Access-Control-Allow-Credentials: true\r\n")
                        }
                        append("Server: LocalHost/1.0\r\n")
                        append("Connection: $connHeader\r\n\r\n")
                    }.toByteArray(Charsets.US_ASCII)
                    output.write(headers)
                    val chunkedOut = HttpResponseWriter.ChunkedOutputStream(output)
                    GZIPOutputStream(chunkedOut).use { gz ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            gz.write(buf, 0, read)
                        }
                        gz.finish()
                    }
                    chunkedOut.finish()
                    return FileServeResult(200, headers.size.toLong() + chunkedOut.wireBytes, keepAlive)
                }
            }

            // Unknown totalSize (< 0L) omits Content-Length, so force Connection: close to signal EOF
            val effectiveKeepAlive = keepAlive && (totalSize >= 0L || !sendBody)
            val effectiveConnHeader = if (effectiveKeepAlive) "keep-alive" else "close"
            val headers = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: ${file.mimeType}\r\n")
                if (totalSize >= 0L) append("Content-Length: $totalSize\r\n")
                append("Accept-Ranges: bytes\r\n")
                append("ETag: $etag\r\n")
                if (lastModifiedHttp != null) append("Last-Modified: $lastModifiedHttp\r\n")
                append("Cache-Control: $cacheControl\r\n")
                appendCorsHeaders()
                append("Server: LocalHost/1.0\r\n")
                append("Connection: $effectiveConnHeader\r\n\r\n")
            }
            val headerBytes = headers.toByteArray(Charsets.US_ASCII)
            output.write(headerBytes)
            var bodyBytesSent = 0L
            if (sendBody) {
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    output.write(buf, 0, read)
                    bodyBytesSent += read
                }
            }
            output.flush()
            return FileServeResult(200, headerBytes.size.toLong() + bodyBytesSent, effectiveKeepAlive)
        }
    }

    private fun resolveVirtualHost(instances: List<ServerInstance>, host: String): ServerInstance? {
        if (instances.isEmpty()) return null
        val cleanHost = host.trim().lowercase().trimEnd('.')
        if (cleanHost.isBlank() || isIpOrLocalhost(cleanHost)) return instances.first()

        instances.firstOrNull { srv ->
            srv.hostnames.any { it.trim().trimEnd('.').equals(cleanHost, ignoreCase = true) }
        }?.let { return it }

        instances.firstOrNull { srv ->
            srv.hostnames.any { pattern ->
                val cleanPattern = pattern.trim().trimEnd('.').lowercase()
                cleanPattern.startsWith("*.") && cleanHost.endsWith(cleanPattern.removePrefix("*"))
            }
        }?.let { return it }

        if (publicSecureUrlProvider != null) {
            instances.firstOrNull { srv ->
                val pubUrl = publicSecureUrlProvider.invoke(srv.folderUri) ?: return@firstOrNull false
                val pubHost = pubUrl.substringAfter("://").substringBefore(':').substringBefore('/')
                pubHost.equals(cleanHost, ignoreCase = true)
            }?.let { return it }
        }

        return null
    }

    private fun stripHostPort(rawHost: String): String {
        val trimmed = rawHost.trim().lowercase()
        if (trimmed.startsWith("[")) {
            val closeIdx = trimmed.indexOf(']')
            if (closeIdx > 0) {
                return trimmed.substring(0, closeIdx + 1)
            }
        }
        return trimmed.substringBeforeLast(':').trimEnd('.')
    }

    private fun isIpOrLocalhost(host: String): Boolean {
        val clean = host.lowercase().trimEnd('.')
        return clean == "localhost" ||
            clean == "127.0.0.1" ||
            clean == "::1" ||
            clean == "[::1]" ||
            (clean.startsWith("[") && clean.endsWith("]")) ||
            clean.matches(Regex("^\\d{1,3}(\\.\\d{1,3}){3}$"))
    }

    private fun checkBasicAuth(server: ServerInstance, headers: Map<String, String>): Boolean {
        val auth = headers["authorization"] ?: return false
        if (!auth.startsWith("Basic ", ignoreCase = true)) return false
        val encoded = auth.substring(6).trim()
        val decoded = runCatching {
            String(Base64.decode(encoded, Base64.DEFAULT), Charsets.UTF_8)
        }.getOrNull() ?: return false
        val sep = decoded.indexOf(':')
        if (sep < 0) return false
        val user = decoded.substring(0, sep)
        val pass = decoded.substring(sep + 1)
        if (!user.equals(server.basicAuthUsername, ignoreCase = false)) return false
        return PasswordHasher.verifyPassword(pass, server.basicAuthSalt, server.basicAuthPasswordHash)
    }

    private fun <T> executeStreamingUpload(
        parsed: ParsedRequest,
        input: InputStream,
        output: OutputStream,
        handler: ((OutputStream, Long) -> Long) -> T
    ): Pair<T, Boolean> {
        var bodyConsumed = false
        var streamAborted = false
        val expectsContinue = parsed.headers["expect"]?.contains("100-continue", ignoreCase = true) == true

        val response = handler { targetOut, maxBytes ->
            if (expectsContinue) {
                runCatching {
                    output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.US_ASCII))
                    output.flush()
                }
            }
            val effectiveMax = minOf(maxBytes, MAX_STREAM_UPLOAD_BYTES.toLong())
            try {
                val written = if (parsed.isChunkedBody) {
                    HttpRequestParser.streamChunkedBodyTo(input, targetOut, effectiveMax)
                } else {
                    val expected = parsed.declaredContentLength ?: 0L
                    if (expected > effectiveMax) {
                        throw StreamAbortedException("too_big")
                    }
                    HttpRequestParser.streamFixedLengthBodyTo(input, targetOut, expected)
                }
                bodyConsumed = true
                written
            } catch (t: Throwable) {
                streamAborted = true
                throw t
            }
        }

        if (!bodyConsumed && !streamAborted && !expectsContinue && !parsed.isChunkedBody) {
            val remaining = parsed.declaredContentLength
            if (remaining != null && remaining in 1L..MAX_STREAM_UPLOAD_BYTES.toLong()) {
                runCatching { HttpRequestParser.drainExactBytes(input, remaining) }
            }
        }

        val keepAliveAfter = bodyConsumed && !streamAborted
        return response to keepAliveAfter
    }

    private fun parseRangeHeader(header: String?, totalSize: Long): RangeParseResult {
        if (header.isNullOrBlank() || !header.startsWith("bytes=", ignoreCase = true) || totalSize <= 0L) {
            return RangeParseResult.None
        }
        val spec = header.substringAfter('=').substringBefore(',').trim()
        val dashIdx = spec.indexOf('-')
        if (dashIdx < 0) return RangeParseResult.Unsatisfiable
        val startPart = spec.substring(0, dashIdx).trim()
        val endPart = spec.substring(dashIdx + 1).trim()
        if (startPart.isEmpty()) {
            val suffixLen = endPart.toLongOrNull() ?: return RangeParseResult.Unsatisfiable
            if (suffixLen <= 0L) return RangeParseResult.Unsatisfiable
            val start = (totalSize - suffixLen).coerceAtLeast(0L)
            return RangeParseResult.Valid(start, totalSize - 1L)
        }
        val start = startPart.toLongOrNull() ?: return RangeParseResult.Unsatisfiable
        val end = if (endPart.isEmpty()) (totalSize - 1L) else (endPart.toLongOrNull() ?: return RangeParseResult.Unsatisfiable)
        if (start < 0L || start >= totalSize || end < start) return RangeParseResult.Unsatisfiable
        return RangeParseResult.Valid(start, end.coerceAtMost(totalSize - 1L))
    }

    private fun skipFully(input: InputStream, bytesToSkip: Long) {
        var remaining = bytesToSkip
        val scratch = ByteArray(4096)
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val r = input.read(scratch, 0, minOf(remaining, scratch.size.toLong()).toInt())
                if (r <= 0) break
                remaining -= r
            }
        }
    }

    private fun copyExact(input: InputStream, output: OutputStream, length: Long): Long {
        var remaining = length
        var total = 0L
        val buf = ByteArray(16 * 1024)
        while (remaining > 0L) {
            val toRead = minOf(remaining, buf.size.toLong()).toInt()
            val r = input.read(buf, 0, toRead)
            if (r <= 0) break
            output.write(buf, 0, r)
            remaining -= r
            total += r
        }
        return total
    }

    private fun isPythonFilename(name: String): Boolean =
        name.endsWith(".py", ignoreCase = true) || name.endsWith(".pyw", ignoreCase = true)

    private fun wantsRawPython(rawPath: String): Boolean {
        val query = rawPath.substringAfter('?', "")
        return query.split('&').any { it.equals("raw=1", ignoreCase = true) || it.equals("raw=true", ignoreCase = true) }
    }

    private fun shouldKeepAlive(parsed: ParsedRequest): Boolean {
        if (!performanceConfig.httpKeepAliveEnabled) return false
        if (parsed.forceCloseConnection) return false
        val conn = parsed.headers["connection"]?.lowercase(Locale.US)
        if (conn?.contains("close") == true) return false
        return if (parsed.httpVersion == "HTTP/1.0") {
            conn?.contains("keep-alive") == true
        } else {
            true
        }
    }

    private fun findTargetHttpsServer(httpServer: ServerInstance, requestHost: String): ServerInstance? {
        val httpsServers = getActiveInstances().filter { it.sslEnabled && it.sslMode != SslMode.NONE }
        if (httpsServers.isEmpty()) return null
        return httpsServers.firstOrNull { it.folderUri == httpServer.folderUri }
            ?: httpsServers.firstOrNull { srv ->
                srv.hostnames.any { it.equals(requestHost, ignoreCase = true) }
            }
            ?: httpsServers.firstOrNull { it.port == 8443 }
            ?: httpsServers.first()
    }

    private fun lastSegmentHasExtension(cleanPath: String): Boolean {
        val trimmed = cleanPath.trimEnd('/')
        if (trimmed.isEmpty()) return false
        val last = trimmed.substringAfterLast('/')
        return last.contains('.')
    }

    private fun extractSwSource(html: String): String? {
        val exactMarker = "<script type=\"text/plain\" id=\"sw-source\">"
        val startExact = html.indexOf(exactMarker, ignoreCase = true)
        if (startExact >= 0) {
            val bodyStart = startExact + exactMarker.length
            val endTag = html.indexOf("</script>", bodyStart, ignoreCase = true)
            if (endTag > bodyStart) {
                return html.substring(bodyStart, endTag).trim()
            }
        }
        val regex = Regex(
            "<script\\b[^>]*\\bid\\s*=\\s*[\"']sw-source[\"'][^>]*>([\\s\\S]*?)</script>",
            RegexOption.IGNORE_CASE
        )
        val match = regex.find(html) ?: return null
        return match.groupValues.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun extractPushIconPng(html: String): ByteArray? {
        val tagRegex = Regex(
            "<[^>]*\\bid\\s*=\\s*[\"']app-touch-icon[\"'][^>]*>",
            RegexOption.IGNORE_CASE
        )
        val tagMatch = tagRegex.find(html)?.value ?: return null
        val hrefRegex = Regex(
            "href\\s*=\\s*[\"']data:image/png;base64,([^\"']+)[\"']",
            RegexOption.IGNORE_CASE
        )
        val b64 = hrefRegex.find(tagMatch)?.groupValues?.getOrNull(1)?.trim() ?: return null
        return runCatching {
            Base64.decode(b64, Base64.DEFAULT)
        }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    companion object {
        private const val MAX_KEEPALIVE_REQUESTS = 50
        private const val MAX_CONCURRENT_CONNECTIONS = 64
        private const val BUFFERED_GZIP_THRESHOLD_BYTES = 64 * 1024L
        private const val STREAM_GZIP_MAX_BYTES = 2L * 1024L * 1024L
        private const val SSE_HEARTBEAT_MS = 15_000L
        private const val SSE_MAX_STREAM_MS = 30L * 60L * 1000L
        const val MAX_REQUEST_BODY_BYTES = 25 * 1024 * 1024
        const val MAX_STREAM_UPLOAD_BYTES = 55 * 1024 * 1024

        fun containsProtectedDataSegment(rawPath: String): Boolean {
            val pathOnly = rawPath.substringBefore('?').substringBefore('#')
            var candidate = pathOnly
            repeat(3) {
                val segments = candidate.split('/', '\\')
                if (segments.any { it.equals(SiteDataStorage.DATA_DIR_NAME, ignoreCase = true) }) {
                    return true
                }
                val decoded = runCatching {
                    URLDecoder.decode(candidate.replace("+", "%2B"), "UTF-8")
                }.getOrElse { candidate }
                if (decoded == candidate) return false
                candidate = decoded
            }
            return candidate.split('/', '\\').any { it.equals(SiteDataStorage.DATA_DIR_NAME, ignoreCase = true) }
        }

        fun isClientIpAllowed(clientIp: String, allowlist: List<String>): Boolean {
            val entries = allowlist.map { it.trim() }.filter { it.isNotBlank() }
            if (entries.isEmpty()) return true
            val normalizedIp = clientIp.trim().removePrefix("::ffff:")
            if (normalizedIp == "127.0.0.1" || normalizedIp == "::1" || normalizedIp == "0:0:0:0:0:0:0:1") {
                return true
            }
            for (rule in entries) {
                val cleanRule = rule.removePrefix("::ffff:")
                if (cleanRule == "*" || cleanRule.equals(normalizedIp, ignoreCase = true)) return true
                if (cleanRule.endsWith(".") && normalizedIp.startsWith(cleanRule)) return true
                if (cleanRule.contains('/')) {
                    if (matchesIpv4Cidr(normalizedIp, cleanRule)) return true
                }
            }
            return false
        }

        private fun matchesIpv4Cidr(ip: String, cidr: String): Boolean {
            val network = cidr.substringBefore('/')
            val prefix = cidr.substringAfter('/').toIntOrNull() ?: return false
            if (prefix !in 0..32) return false
            val ipBytes = runCatching { InetAddress.getByName(ip).address }.getOrNull() ?: return false
            val netBytes = runCatching { InetAddress.getByName(network).address }.getOrNull() ?: return false
            if (ipBytes.size != 4 || netBytes.size != 4) return false
            val ipInt = bytesToInt(ipBytes)
            val netInt = bytesToInt(netBytes)
            val mask = if (prefix == 0) 0 else (-1 shl (32 - prefix))
            return (ipInt and mask) == (netInt and mask)
        }

        private fun bytesToInt(b: ByteArray): Int =
            ((b[0].toInt() and 0xFF) shl 24) or
                ((b[1].toInt() and 0xFF) shl 16) or
                ((b[2].toInt() and 0xFF) shl 8) or
                (b[3].toInt() and 0xFF)
    }
}
