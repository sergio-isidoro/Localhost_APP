package com.example.security

import android.content.Context
import android.util.Base64
import com.example.data.model.ServerInstance
import com.example.data.model.SslMode
import com.example.server.NetworkUtils
import com.example.server.WebPushManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Locale

data class AcmePublicCertState(
    val subdomain: String = "",
    val additionalSubdomains: List<String> = emptyList(),
    val hasToken: Boolean = false,
    val tosAccepted: Boolean = false,
    val targetServerId: String? = null,
    val autoRenewEnabled: Boolean = false,
    val lastPublishedIp: String? = null,
    val lastIpUpdatedAt: Long = 0L,
    val lastIssuedAt: Long = 0L,
    val certValidFrom: Long = 0L,
    val certValidUntil: Long = 0L,
    val certSubjectCn: String? = null,
    val certIssuerCn: String? = null,
    val certSanDnsNames: List<String> = emptyList(),
    val lastRenewalCheckAt: Long = 0L,
    val lastFailureAt: Long = 0L,
    val lastError: String? = null,
    val autoRenewCycleValidUntil: Long = 0L,
    val autoRenewAttemptCount: Int = 0,
    val lastAutoRenewAttemptAt: Long = 0L,
    val isRequesting: Boolean = false,
    val progressMessage: String? = null
) {
    val allSubdomains: List<String>
        get() = (listOf(subdomain) + additionalSubdomains)
            .map { it.trim().lowercase(Locale.US) }
            .filter { it.isNotBlank() }
            .distinct()

    val fullDomain: String
        get() = if (subdomain.isNotBlank()) "$subdomain.duckdns.org" else ""

    val allFullDomains: List<String>
        get() = allSubdomains.map { "$it.duckdns.org" }

    fun hasValidCert(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (fullDomain.isBlank() || certValidUntil <= nowMs) return false
        return certSubjectCn.equals(fullDomain, ignoreCase = true) ||
            certSanDnsNames.any { it.equals(fullDomain, ignoreCase = true) }
    }

    fun effectiveAutoRenewAttemptCount(): Int =
        if (certValidUntil > 0L && autoRenewCycleValidUntil == certValidUntil) {
            autoRenewAttemptCount.coerceAtLeast(0)
        } else {
            0
        }
}

sealed interface AutoRenewalOutcome {
    data class Success(
        val fqdn: String,
        val validUntilMs: Long,
        val targetServerName: String
    ) : AutoRenewalOutcome

    data class Failure(
        val fqdn: String,
        val attempt: Int,
        val maxAttempts: Int,
        val errorMessage: String
    ) : AutoRenewalOutcome
}

class AcmeDuckDnsManager(
    private val context: Context,
    private val certificateManager: CertificateManager,
    private val duckDnsBaseUrl: String = DEFAULT_DUCKDNS_BASE_URL,
    private val acmeDirectoryUrl: String = DEFAULT_LETS_ENCRYPT_DIRECTORY_URL,
    private val challengePropagationMs: Long = DEFAULT_CHALLENGE_PROPAGATION_MS,
    private val pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
    private val challengeTimeoutMs: Long = DEFAULT_CHALLENGE_TIMEOUT_MS,
    private val httpTransport: AcmeHttpTransport = DefaultAcmeHttpTransport(),
    private val localIpProvider: () -> String? = {
        NetworkUtils.getLocalIpv4Addresses().firstOrNull { !it.startsWith("127.") }
    },
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val onCertificateInstalled: (suspend (targetServer: ServerInstance, result: CertificateManager.StoredCertificateResult, fqdn: String) -> Unit)? = null,
    private val onAutoRenewalOutcome: (suspend (AutoRenewalOutcome) -> Unit)? = null,
    private val onStateUpdated: ((AcmePublicCertState) -> Unit)? = null
) {

    interface AcmeHttpTransport {
        fun execute(
            method: String,
            url: String,
            headers: Map<String, String> = emptyMap(),
            body: ByteArray? = null
        ): HttpResult
    }

    data class HttpResult(
        val statusCode: Int,
        val headers: Map<String, String>,
        val body: String
    )

    class DefaultAcmeHttpTransport : AcmeHttpTransport {
        override fun execute(
            method: String,
            url: String,
            headers: Map<String, String>,
            body: ByteArray?
        ): HttpResult {
            var conn: HttpURLConnection? = null
            return try {
                conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = method
                    connectTimeout = HTTP_TIMEOUT_MS
                    readTimeout = HTTP_TIMEOUT_MS
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", "LocalHost-ACME/1.0")
                    headers.forEach { (k, v) -> setRequestProperty(k, v) }
                    if (body != null) {
                        doOutput = true
                        setFixedLengthStreamingMode(body.size)
                    }
                }
                if (body != null) {
                    conn.outputStream.use { it.write(body) }
                }
                val code = conn.responseCode
                val stream = if (code >= 400) conn.errorStream else conn.inputStream
                val respBody = stream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
                val normalizedHeaders = mutableMapOf<String, String>()
                conn.headerFields.forEach { (rawKey, values) ->
                    if (rawKey != null && !values.isNullOrEmpty()) {
                        normalizedHeaders[rawKey.lowercase(Locale.US)] = values.first()
                    }
                }
                HttpResult(statusCode = code, headers = normalizedHeaders, body = respBody)
            } finally {
                runCatching { conn?.disconnect() }
            }
        }
    }

    private data class AcmeDirectory(
        val newNonceUrl: String,
        val newAccountUrl: String,
        val newOrderUrl: String
    )

    private val acmeDir: File
        get() = File(context.filesDir, "acme").apply { mkdirs() }

    private val configFile: File
        get() = File(acmeDir, "config.json")

    private val accountPrivateKeyFile: File
        get() = File(acmeDir, "account.pk8")

    private val accountPublicKeyFile: File
        get() = File(acmeDir, "account.pub")

    private val accountMetaFile: File
        get() = File(acmeDir, "account.meta.json")

    private val serverPrivateKeyFile: File
        get() = File(acmeDir, "server.pk8")

    private val fullChainPemFile: File
        get() = File(acmeDir, "fullchain.pem")

    private val random = SecureRandom()
    private val secretStore = SecureSecretStore(context)
    private val configLock = Any()
    private val acmeMutex = Mutex()
    private val renewalCheckMutex = Mutex()
    private val duckDnsMutex = Mutex()

    @Volatile
    private var storedToken: String = ""

    @Volatile
    private var currentNonce: String? = null

    private val _state = MutableStateFlow(AcmePublicCertState())
    val state: StateFlow<AcmePublicCertState> = _state.asStateFlow()

    init {
        loadFromDisk()
    }

    fun getCurrentToken(): String = synchronized(configLock) { storedToken }

    fun setAutoRenewEnabled(enabled: Boolean): Result<AcmePublicCertState> = runCatching {
        val updated = synchronized(configLock) {
            val next = _state.value.copy(autoRenewEnabled = enabled)
            persistConfigLocked(next, storedToken)
            _state.value = next
            next
        }
        onStateUpdated?.invoke(updated)
        updated
    }

    fun saveConfiguration(
        rawSubdomain: String,
        token: String,
        tosAccepted: Boolean,
        targetServerId: String?,
        autoRenewEnabled: Boolean = _state.value.autoRenewEnabled
    ): Result<AcmePublicCertState> = runCatching {
        val parsedDomains = if (rawSubdomain.isBlank()) {
            emptyList()
        } else {
            normalizeDuckDnsDomains(rawSubdomain)
        }
        val invalid = parsedDomains.firstOrNull { !isValidDuckDnsSubdomain(it) }
        if (invalid != null) {
            throw IllegalArgumentException(
                "Nome DuckDNS inválido ('$invalid'). Utilize apenas letras minúsculas, números e hífen (ex.: babycare-silva)."
            )
        }
        val primary = parsedDomains.firstOrNull().orEmpty()
        val extras = parsedDomains.drop(1)
        val cleanToken = token.trim()
        val updated = synchronized(configLock) {
            storedToken = cleanToken
            val prev = _state.value
            val domainChanged = prev.allSubdomains != parsedDomains
            val next = prev.copy(
                subdomain = primary,
                additionalSubdomains = extras,
                hasToken = cleanToken.isNotBlank(),
                tosAccepted = tosAccepted,
                targetServerId = targetServerId?.takeIf { it.isNotBlank() },
                autoRenewEnabled = autoRenewEnabled,
                lastPublishedIp = if (domainChanged) null else prev.lastPublishedIp,
                lastError = null
            )
            persistConfigLocked(next, cleanToken)
            _state.value = next
            next
        }
        onStateUpdated?.invoke(updated)
        updated
    }

    suspend fun updateDuckDnsIp(force: Boolean = false): Result<String?> = withContext(Dispatchers.IO) {
        duckDnsMutex.withLock {
            val (cfg, token) = synchronized(configLock) { _state.value to storedToken }
            val domains = cfg.allSubdomains
            if (domains.isEmpty() || token.isBlank() || domains.any { !isValidDuckDnsSubdomain(it) }) {
                return@withContext Result.success(null)
            }
            val currentIp = localIpProvider()?.trim()?.takeIf { it.isNotBlank() && it != "127.0.0.1" }
                ?: return@withContext Result.success(null)

            if (!force && currentIp == cfg.lastPublishedIp) {
                return@withContext Result.success(currentIp)
            }

            runCatching {
                val domainsParam = domains.joinToString(",")
                val url = "${duckDnsBaseUrl.trimEnd('/')}/update" +
                    "?domains=${urlEncode(domainsParam)}" +
                    "&token=${urlEncode(token)}" +
                    "&ip=${urlEncode(currentIp)}"
                val res = executeDuckDnsGet(url, token)
                val firstLine = res.body.trim().lineSequence().firstOrNull()?.trim().orEmpty()
                if (res.statusCode !in 200..299 || !firstLine.startsWith("OK", ignoreCase = true)) {
                    throw IllegalStateException("nome ou token errados")
                }
                val now = clock()
                synchronized(configLock) {
                    val next = _state.value.copy(
                        lastPublishedIp = currentIp,
                        lastIpUpdatedAt = now,
                        lastError = null
                    )
                    persistConfigLocked(next, storedToken)
                    _state.value = next
                }
                currentIp
            }.onFailure { err ->
                val cleanErr = sanitizeErrorMessage(err.message, token).ifBlank { "Falha ao atualizar IP DuckDNS" }
                synchronized(configLock) {
                    val next = _state.value.copy(lastError = cleanErr)
                    persistConfigLocked(next, storedToken)
                    _state.value = next
                }
            }
        }
    }

    suspend fun requestCertificateNow(
        targetServer: ServerInstance
    ): Result<CertificateManager.StoredCertificateResult> = withContext(Dispatchers.IO) {
        acmeMutex.withLock {
            val (cfg, token) = synchronized(configLock) { _state.value to storedToken }
            try {
                if (!isValidDuckDnsSubdomain(cfg.subdomain)) {
                    throw IllegalArgumentException("Defina um nome DuckDNS válido antes de pedir o certificado.")
                }
                if (token.isBlank()) {
                    throw IllegalArgumentException("Indique o Token DuckDNS antes de pedir o certificado.")
                }
                if (!cfg.tosAccepted) {
                    throw IllegalArgumentException("Aceite o acordo de subscritor do Let's Encrypt para continuar.")
                }
                if (!targetServer.sslEnabled || targetServer.sslMode == SslMode.NONE) {
                    throw IllegalArgumentException("Selecione uma instância HTTPS válida.")
                }

                updateProgress(isRequesting = true, progress = "A atualizar IP no DuckDNS...", clearError = true)
                val ipResult = updateDuckDnsIp(force = true)
                if (ipResult.isFailure) {
                    throw ipResult.exceptionOrNull()!!
                }

                val allSubdomains = cfg.allSubdomains
                val allFqdns = cfg.allFullDomains
                val fqdn = allFqdns.first()
                updateProgress(isRequesting = true, progress = "A ligar à conta ACME Let's Encrypt...")
                val accountKeyPair = getOrCreateAccountKeyPair()
                val ecPub = accountKeyPair.public as ECPublicKey
                val (canonicalJwk, thumbprint) = computeJwkAndThumbprint(ecPub)
                val directory = fetchDirectory()
                val kid = ensureAccountKid(directory, accountKeyPair, canonicalJwk)

                updateProgress(isRequesting = true, progress = "A criar encomenda para ${allFqdns.joinToString(", ")}...")
                val identifiersArr = JSONArray()
                allFqdns.forEach { domain ->
                    identifiersArr.put(
                        JSONObject()
                            .put("type", "dns")
                            .put("value", domain)
                    )
                }
                val orderPayload = JSONObject()
                    .put("identifiers", identifiersArr)
                    .toString()

                val orderResponse = postSignedJws(
                    directory = directory,
                    url = directory.newOrderUrl,
                    payloadJson = orderPayload,
                    accountKeyPair = accountKeyPair,
                    canonicalJwk = canonicalJwk,
                    useJwk = false,
                    kid = kid
                )
                if (orderResponse.statusCode !in 200..299) {
                    throw IllegalStateException(extractAcmeError(orderResponse.body, "Falha ao criar encomenda ACME"))
                }

                val orderJson = JSONObject(orderResponse.body)
                val orderUrl = orderResponse.headers["location"]?.takeIf { it.isNotBlank() }
                    ?: throw IllegalStateException("Cabeçalho Location ausente na encomenda ACME.")
                val finalizeUrl = orderJson.getString("finalize")
                val authUrls = mutableListOf<String>()
                val authArr = orderJson.optJSONArray("authorizations") ?: JSONArray()
                for (i in 0 until authArr.length()) {
                    authUrls.add(authArr.getString(i))
                }

                var currentOrderJson = orderJson
                val pemChain: String
                val serverKeyPair: KeyPair
                try {
                    for (authUrl in authUrls) {
                        val authResp = postAsGetWithKid(directory, authUrl, accountKeyPair, canonicalJwk, kid)
                        if (authResp.statusCode !in 200..299) {
                            throw IllegalStateException(extractAcmeError(authResp.body, "Falha ao ler autorização ACME"))
                        }
                        val authObj = JSONObject(authResp.body)
                        val authStatus = authObj.optString("status")
                        if (authStatus == "valid") continue
                        if (authStatus == "invalid") {
                            throw IllegalStateException("Autorização DNS inválida para $fqdn.")
                        }

                        val dnsChallenge = findDns01Challenge(authObj)
                            ?: throw IllegalStateException("Desafio dns-01 não disponível na autorização ACME.")
                        val challToken = dnsChallenge.getString("token")
                        val challUrl = dnsChallenge.getString("url")

                        val keyAuthDigest = MessageDigest.getInstance("SHA-256")
                            .digest("$challToken.$thumbprint".toByteArray(Charsets.UTF_8))
                        val txtValue = WebPushManager.base64UrlNoPad(keyAuthDigest)

                        updateProgress(isRequesting = true, progress = "A publicar registo TXT DNS-01 no DuckDNS...")
                        val authSubdomain = authObj.optJSONObject("identifier")
                            ?.optString("value")
                            ?.let { normalizeDuckDnsDomain(it) }
                            ?.takeIf { isValidDuckDnsSubdomain(it) }
                            ?: cfg.subdomain
                        setTxtRecord(authSubdomain, token, txtValue)

                        if (challengePropagationMs > 0L) {
                            val secs = (challengePropagationMs / 1000L).coerceAtLeast(1L)
                            updateProgress(isRequesting = true, progress = "A aguardar propagação DNS (${secs}s)...")
                            delay(challengePropagationMs)
                        }

                        updateProgress(isRequesting = true, progress = "A validar desafio DNS-01 no Let's Encrypt...")
                        val challTriggerResp = postSignedJws(
                            directory = directory,
                            url = challUrl,
                            payloadJson = "{}",
                            accountKeyPair = accountKeyPair,
                            canonicalJwk = canonicalJwk,
                            useJwk = false,
                            kid = kid
                        )
                        if (challTriggerResp.statusCode !in 200..299) {
                            throw IllegalStateException(extractAcmeError(challTriggerResp.body, "Falha ao submeter desafio DNS-01"))
                        }

                        pollAuthorizationValid(
                            directory = directory,
                            authUrl = authUrl,
                            accountKeyPair = accountKeyPair,
                            canonicalJwk = canonicalJwk,
                            kid = kid
                        )
                    }

                    updateProgress(isRequesting = true, progress = "A gerar chave EC P-256 e CSR PKCS#10...")
                    serverKeyPair = generateEcP256KeyPair()
                    val csrDer = X509SelfSignedGenerator.generateEcP256Pkcs10CsrDer(serverKeyPair, fqdn, allFqdns)
                    val csrB64 = WebPushManager.base64UrlNoPad(csrDer)

                    currentOrderJson = pollOrderStatus(
                        directory = directory,
                        orderUrl = orderUrl,
                        initialOrder = currentOrderJson,
                        desiredStatuses = setOf("ready", "valid"),
                        accountKeyPair = accountKeyPair,
                        canonicalJwk = canonicalJwk,
                        kid = kid
                    )

                    if (currentOrderJson.optString("status") == "ready") {
                        updateProgress(isRequesting = true, progress = "A finalizar encomenda do certificado...")
                        val finPayload = JSONObject().put("csr", csrB64).toString()
                        val finResp = postSignedJws(
                            directory = directory,
                            url = finalizeUrl,
                            payloadJson = finPayload,
                            accountKeyPair = accountKeyPair,
                            canonicalJwk = canonicalJwk,
                            useJwk = false,
                            kid = kid
                        )
                        if (finResp.statusCode !in 200..299) {
                            throw IllegalStateException(extractAcmeError(finResp.body, "Falha ao finalizar encomenda ACME"))
                        }
                        val finBodyJson = runCatching { JSONObject(finResp.body) }.getOrDefault(currentOrderJson)
                        currentOrderJson = pollOrderStatus(
                            directory = directory,
                            orderUrl = orderUrl,
                            initialOrder = finBodyJson,
                            desiredStatuses = setOf("valid"),
                            accountKeyPair = accountKeyPair,
                            canonicalJwk = canonicalJwk,
                            kid = kid
                        )
                    }

                    val certUrl = currentOrderJson.optString("certificate").takeIf { it.isNotBlank() }
                        ?: throw IllegalStateException("URL do certificado não devolvida pela encomenda ACME.")

                    updateProgress(isRequesting = true, progress = "A descarregar cadeia PEM completa...")
                    val certResp = postAsGetWithKid(
                        directory = directory,
                        url = certUrl,
                        accountKeyPair = accountKeyPair,
                        canonicalJwk = canonicalJwk,
                        kid = kid,
                        extraHeaders = mapOf("Accept" to "application/pem-certificate-chain")
                    )
                    if (certResp.statusCode !in 200..299 || !certResp.body.contains("BEGIN CERTIFICATE")) {
                        throw IllegalStateException(extractAcmeError(certResp.body, "Falha ao descarregar cadeia PEM"))
                    }
                    pemChain = certResp.body
                } finally {
                    // Always clear TXT record(s) even if challenge or finalize failed
                    runCatching { clearTxtRecord(allSubdomains.joinToString(","), token) }
                }

                updateProgress(isRequesting = true, progress = "A instalar certificado e recarregar TLS...")
                serverPrivateKeyFile.writeBytes(serverKeyPair.private.encoded)
                fullChainPemFile.writeText(pemChain, Charsets.UTF_8)

                val stored = certificateManager.storePemChainAndPrivateKey(
                    serverId = targetServer.id,
                    pemChain = pemChain,
                    privateKey = serverKeyPair.private,
                    password = targetServer.sslKeystorePassword.ifBlank { CertificateManager.DEFAULT_PASSWORD }
                )

                val now = clock()
                val updatedState = synchronized(configLock) {
                    val updated = _state.value.copy(
                        targetServerId = targetServer.id,
                        lastIssuedAt = now,
                        certValidFrom = stored.metadata.validFrom,
                        certValidUntil = stored.metadata.validUntil,
                        certSubjectCn = stored.metadata.subjectCn,
                        certIssuerCn = stored.metadata.issuerCn,
                        certSanDnsNames = stored.metadata.sanDnsNames,
                        lastRenewalCheckAt = now,
                        lastFailureAt = 0L,
                        lastError = null,
                        autoRenewCycleValidUntil = stored.metadata.validUntil,
                        autoRenewAttemptCount = 0,
                        lastAutoRenewAttemptAt = 0L,
                        isRequesting = false,
                        progressMessage = null
                    )
                    persistConfigLocked(updated, storedToken)
                    _state.value = updated
                    updated
                }

                onCertificateInstalled?.invoke(targetServer, stored, fqdn)
                onStateUpdated?.invoke(updatedState)
                Result.success(stored)
            } catch (err: Throwable) {
                val cleanErr = sanitizeErrorMessage(err.message, token)
                    .ifBlank { "Erro ao emitir certificado público." }
                val now = clock()
                val failedState = synchronized(configLock) {
                    val failed = _state.value.copy(
                        lastRenewalCheckAt = now,
                        lastFailureAt = now,
                        lastError = cleanErr,
                        isRequesting = false,
                        progressMessage = null
                    )
                    persistConfigLocked(failed, storedToken)
                    _state.value = failed
                    failed
                }
                onStateUpdated?.invoke(failedState)
                Result.failure(IllegalStateException(cleanErr))
            }
        }
    }

    suspend fun checkAndRenewIfNeeded(
        availableServers: List<ServerInstance>,
        @Suppress("UNUSED_PARAMETER") forceCheck: Boolean = false
    ): Boolean = withContext(Dispatchers.IO) {
        renewalCheckMutex.withLock {
            val (cfg, token) = synchronized(configLock) { _state.value to storedToken }
            if (!cfg.autoRenewEnabled) {
                return@withContext false
            }
            if (!isValidDuckDnsSubdomain(cfg.subdomain) || token.isBlank() || !cfg.tosAccepted) {
                return@withContext false
            }
            if (cfg.certValidUntil <= 0L) {
                return@withContext false
            }

            val now = clock()
            val remainingMs = cfg.certValidUntil - now
            val needsRenewal = remainingMs <= RENEWAL_THRESHOLD_MS || !fullChainPemFile.exists()

            val checkedState = synchronized(configLock) {
                val checked = _state.value.copy(lastRenewalCheckAt = now)
                persistConfigLocked(checked, storedToken)
                _state.value = checked
                checked
            }

            if (!needsRenewal) {
                onStateUpdated?.invoke(checkedState)
                return@withContext false
            }

            val cycleMatches = cfg.autoRenewCycleValidUntil == cfg.certValidUntil
            val currentAttempts = if (cycleMatches) cfg.autoRenewAttemptCount.coerceAtLeast(0) else 0
            val lastAttemptAt = if (cycleMatches) cfg.lastAutoRenewAttemptAt else 0L

            if (currentAttempts >= MAX_AUTO_RENEW_ATTEMPTS) {
                onStateUpdated?.invoke(checkedState)
                return@withContext false
            }
            if (currentAttempts > 0 && lastAttemptAt > 0L && (now - lastAttemptAt) < AUTO_RENEW_RETRY_INTERVAL_MS) {
                return@withContext false
            }

            val target = resolveTargetHttpsServer(availableServers, cfg.targetServerId)
                ?: return@withContext false

            val result = requestCertificateNow(target)
            if (result.isSuccess) {
                val afterState = _state.value
                onAutoRenewalOutcome?.invoke(
                    AutoRenewalOutcome.Success(
                        fqdn = afterState.fullDomain.ifBlank { cfg.fullDomain },
                        validUntilMs = afterState.certValidUntil,
                        targetServerName = target.name
                    )
                )
                return@withContext true
            }

            val attemptTimestamp = clock()
            val cleanErr = sanitizeErrorMessage(result.exceptionOrNull()?.message, token)
                .ifBlank { "Erro ao renovar certificado público." }
            val nextAttempt = (currentAttempts + 1).coerceAtMost(MAX_AUTO_RENEW_ATTEMPTS)
            val updatedFailed = synchronized(configLock) {
                val next = _state.value.copy(
                    autoRenewCycleValidUntil = cfg.certValidUntil,
                    autoRenewAttemptCount = nextAttempt,
                    lastAutoRenewAttemptAt = attemptTimestamp,
                    lastRenewalCheckAt = attemptTimestamp
                )
                persistConfigLocked(next, storedToken)
                _state.value = next
                next
            }
            onStateUpdated?.invoke(updatedFailed)
            onAutoRenewalOutcome?.invoke(
                AutoRenewalOutcome.Failure(
                    fqdn = cfg.fullDomain,
                    attempt = nextAttempt,
                    maxAttempts = MAX_AUTO_RENEW_ATTEMPTS,
                    errorMessage = cleanErr
                )
            )
            false
        }
    }

    fun resolveTargetHttpsServer(
        servers: List<ServerInstance>,
        preferredId: String? = _state.value.targetServerId
    ): ServerInstance? {
        val sslServers = servers.filter { it.sslEnabled && it.sslMode != SslMode.NONE }
        if (sslServers.isEmpty()) return null
        if (!preferredId.isNullOrBlank()) {
            sslServers.firstOrNull { it.id == preferredId }?.let { return it }
        }
        return sslServers.firstOrNull { it.port == 8443 && it.babyFeedApiEnabled }
            ?: sslServers.firstOrNull { it.port == 8443 }
            ?: sslServers.firstOrNull { it.babyFeedApiEnabled }
            ?: sslServers.first()
    }

    /**
     * Resolves the public DuckDNS HTTPS base URL (without trailing slash, omitting `:443`)
     * for [folderUri] if and only if an active HTTPS server serving that folder currently holds
     * a valid DuckDNS public certificate matching the configured `<nome>.duckdns.org` domain.
     */
    fun resolvePublicSecureBaseUrl(
        folderUri: String,
        activeServers: List<ServerInstance>,
        nowMs: Long = clock()
    ): String? {
        val st = _state.value
        val fqdn = st.fullDomain
        if (fqdn.isBlank() || !st.hasValidCert(nowMs)) return null
        val targetFolder = normalizeFolder(folderUri)

        val matchingActiveHttps = activeServers.firstOrNull { srv ->
            srv.sslEnabled &&
                srv.sslMode == SslMode.LETS_ENCRYPT &&
                normalizeFolder(srv.folderUri) == targetFolder &&
                (srv.sslExpiresAt == null || srv.sslExpiresAt > nowMs)
        } ?: return null

        val portPart = if (matchingActiveHttps.port == 443) "" else ":${matchingActiveHttps.port}"
        return "https://$fqdn$portPart"
    }

    private fun setTxtRecord(subdomain: String, token: String, txtValue: String) {
        val url = "${duckDnsBaseUrl.trimEnd('/')}/update" +
            "?domains=${urlEncode(subdomain)}" +
            "&token=${urlEncode(token)}" +
            "&txt=${urlEncode(txtValue)}" +
            "&verbose=true"
        val res = executeDuckDnsGet(url, token)
        val firstLine = res.body.trim().lineSequence().firstOrNull()?.trim().orEmpty()
        if (res.statusCode !in 200..299 || !firstLine.startsWith("OK", ignoreCase = true)) {
            throw IllegalStateException("nome ou token errados")
        }
    }

    private fun clearTxtRecord(subdomain: String, token: String) {
        val url = "${duckDnsBaseUrl.trimEnd('/')}/update" +
            "?domains=${urlEncode(subdomain)}" +
            "&token=${urlEncode(token)}" +
            "&txt=removed&clear=true"
        val res = executeDuckDnsGet(url, token)
        val firstLine = res.body.trim().lineSequence().firstOrNull()?.trim().orEmpty()
        if (res.statusCode !in 200..299 || !firstLine.startsWith("OK", ignoreCase = true)) {
            throw IllegalStateException("nome ou token errados")
        }
    }

    private fun executeDuckDnsGet(url: String, token: String): HttpResult {
        return try {
            httpTransport.execute("GET", url)
        } catch (err: Throwable) {
            val cleanMsg = sanitizeErrorMessage(err.message, token).ifBlank { "Falha de ligação ao DuckDNS" }
            throw IllegalStateException(cleanMsg)
        }
    }

    private fun fetchDirectory(): AcmeDirectory {
        val resp = httpTransport.execute("GET", acmeDirectoryUrl)
        if (resp.statusCode !in 200..299) {
            throw IllegalStateException("Diretório ACME indisponível (HTTP ${resp.statusCode}).")
        }
        val json = JSONObject(resp.body)
        return AcmeDirectory(
            newNonceUrl = json.getString("newNonce"),
            newAccountUrl = json.getString("newAccount"),
            newOrderUrl = json.getString("newOrder")
        )
    }

    private fun ensureNonce(directory: AcmeDirectory, forceRefresh: Boolean = false): String {
        if (!forceRefresh) {
            currentNonce?.takeIf { it.isNotBlank() }?.let { return it }
        }
        val resp = httpTransport.execute("HEAD", directory.newNonceUrl)
        val fresh = resp.headers["replay-nonce"]?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Cabeçalho Replay-Nonce ausente em newNonce.")
        currentNonce = fresh
        return fresh
    }

    private fun ensureAccountKid(
        directory: AcmeDirectory,
        accountKeyPair: KeyPair,
        canonicalJwk: String
    ): String {
        val cached = readCachedKid()
        if (!cached.isNullOrBlank()) return cached

        val payload = JSONObject().put("termsOfServiceAgreed", true).toString()
        val resp = postSignedJws(
            directory = directory,
            url = directory.newAccountUrl,
            payloadJson = payload,
            accountKeyPair = accountKeyPair,
            canonicalJwk = canonicalJwk,
            useJwk = true,
            kid = null
        )
        if (resp.statusCode !in 200..299) {
            throw IllegalStateException(extractAcmeError(resp.body, "Falha ao registar conta ACME"))
        }
        val kid = resp.headers["location"]?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Cabeçalho Location (kid) ausente na conta ACME.")
        saveCachedKid(kid)
        return kid
    }

    private fun postAsGetWithKid(
        directory: AcmeDirectory,
        url: String,
        accountKeyPair: KeyPair,
        canonicalJwk: String,
        kid: String,
        extraHeaders: Map<String, String> = emptyMap()
    ): HttpResult {
        return postSignedJws(
            directory = directory,
            url = url,
            payloadJson = null,
            accountKeyPair = accountKeyPair,
            canonicalJwk = canonicalJwk,
            useJwk = false,
            kid = kid,
            extraHeaders = extraHeaders
        )
    }

    private fun postSignedJws(
        directory: AcmeDirectory,
        url: String,
        payloadJson: String?,
        accountKeyPair: KeyPair,
        canonicalJwk: String,
        useJwk: Boolean,
        kid: String?,
        extraHeaders: Map<String, String> = emptyMap(),
        retriesRemaining: Int = 1
    ): HttpResult {
        val nonce = ensureNonce(directory, forceRefresh = false)
        val protectedObj = JSONObject()
            .put("alg", "ES256")
            .put("nonce", nonce)
            .put("url", url)
        if (useJwk) {
            protectedObj.put("jwk", JSONObject(canonicalJwk))
        } else {
            protectedObj.put("kid", kid ?: throw IllegalStateException("ACME kid em falta."))
        }

        val protected64 = WebPushManager.base64UrlNoPad(protectedObj.toString().toByteArray(Charsets.UTF_8))
        val payload64 = if (payloadJson == null) {
            ""
        } else {
            WebPushManager.base64UrlNoPad(payloadJson.toByteArray(Charsets.UTF_8))
        }

        val signingInput = "$protected64.$payload64".toByteArray(Charsets.US_ASCII)
        val derSig = Signature.getInstance("SHA256withECDSA").apply {
            initSign(accountKeyPair.private, random)
            update(signingInput)
        }.sign()
        val raw64 = WebPushManager.derEcdsaToRaw64(derSig)
        val sig64 = WebPushManager.base64UrlNoPad(raw64)

        val jwsBody = JSONObject()
            .put("protected", protected64)
            .put("payload", payload64)
            .put("signature", sig64)
            .toString()
            .toByteArray(Charsets.UTF_8)

        val headers = LinkedHashMap<String, String>().apply {
            put("Content-Type", "application/jose+json")
            putAll(extraHeaders)
        }
        val resp = httpTransport.execute("POST", url, headers = headers, body = jwsBody)
        resp.headers["replay-nonce"]?.takeIf { it.isNotBlank() }?.let { freshNonce ->
            currentNonce = freshNonce
        } ?: run {
            currentNonce = null
        }

        if (retriesRemaining > 0 && isBadNonceError(resp)) {
            if (currentNonce.isNullOrBlank()) {
                ensureNonce(directory, forceRefresh = true)
            }
            return postSignedJws(
                directory = directory,
                url = url,
                payloadJson = payloadJson,
                accountKeyPair = accountKeyPair,
                canonicalJwk = canonicalJwk,
                useJwk = useJwk,
                kid = kid,
                extraHeaders = extraHeaders,
                retriesRemaining = retriesRemaining - 1
            )
        }

        if (!useJwk && retriesRemaining > 0 && isAccountNotFoundError(resp)) {
            clearCachedKid()
            val newKid = ensureAccountKid(directory, accountKeyPair, canonicalJwk)
            return postSignedJws(
                directory = directory,
                url = url,
                payloadJson = payloadJson,
                accountKeyPair = accountKeyPair,
                canonicalJwk = canonicalJwk,
                useJwk = false,
                kid = newKid,
                extraHeaders = extraHeaders,
                retriesRemaining = retriesRemaining - 1
            )
        }

        return resp
    }

    private suspend fun pollAuthorizationValid(
        directory: AcmeDirectory,
        authUrl: String,
        accountKeyPair: KeyPair,
        canonicalJwk: String,
        kid: String
    ) {
        val deadline = clock() + challengeTimeoutMs
        while (true) {
            val resp = postAsGetWithKid(directory, authUrl, accountKeyPair, canonicalJwk, kid)
            if (resp.statusCode !in 200..299) {
                throw IllegalStateException(extractAcmeError(resp.body, "Falha ao consultar autorização ACME"))
            }
            val json = JSONObject(resp.body)
            when (val status = json.optString("status")) {
                "valid" -> return
                "invalid", "revoked", "deactivated", "expired" -> {
                    val detail = findChallengeErrorDetail(json) ?: "Autorização ACME terminou com estado '$status'."
                    throw IllegalStateException(detail)
                }
            }
            if (clock() >= deadline) {
                throw IllegalStateException("Tempo limite (3 min) excedido na validação DNS-01.")
            }
            delay(pollIntervalMs)
        }
    }

    private suspend fun pollOrderStatus(
        directory: AcmeDirectory,
        orderUrl: String,
        initialOrder: JSONObject,
        desiredStatuses: Set<String>,
        accountKeyPair: KeyPair,
        canonicalJwk: String,
        kid: String
    ): JSONObject {
        var current = initialOrder
        val deadline = clock() + challengeTimeoutMs
        while (true) {
            val status = current.optString("status")
            if (status in desiredStatuses) return current
            if (status == "invalid") {
                throw IllegalStateException(extractAcmeError(current.toString(), "Encomenda ACME marcada como inválida"))
            }
            if (clock() >= deadline) {
                throw IllegalStateException("Tempo limite excedido ao aguardar estado '$desiredStatuses' da encomenda ACME.")
            }
            delay(pollIntervalMs)
            val resp = postAsGetWithKid(directory, orderUrl, accountKeyPair, canonicalJwk, kid)
            if (resp.statusCode !in 200..299) {
                throw IllegalStateException(extractAcmeError(resp.body, "Falha ao consultar encomenda ACME"))
            }
            current = JSONObject(resp.body)
        }
    }

    private fun findDns01Challenge(authJson: JSONObject): JSONObject? {
        val arr = authJson.optJSONArray("challenges") ?: return null
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            if (item.optString("type") == "dns-01") return item
        }
        return null
    }

    private fun findChallengeErrorDetail(authJson: JSONObject): String? {
        val chall = findDns01Challenge(authJson) ?: return null
        val errObj = chall.optJSONObject("error") ?: return null
        return errObj.optString("detail").takeIf { it.isNotBlank() }
            ?: errObj.optString("type").takeIf { it.isNotBlank() }
    }

    private fun isBadNonceError(resp: HttpResult): Boolean {
        if (resp.statusCode != 400 && resp.statusCode != 409) return false
        return runCatching {
            JSONObject(resp.body).optString("type").contains("badNonce", ignoreCase = true)
        }.getOrDefault(false)
    }

    private fun isAccountNotFoundError(resp: HttpResult): Boolean {
        if (resp.statusCode !in 400..404) return false
        return runCatching {
            JSONObject(resp.body).optString("type").contains("accountDoesNotExist", ignoreCase = true)
        }.getOrDefault(false)
    }

    private fun extractAcmeError(body: String, fallback: String): String {
        val parsed = runCatching {
            val json = JSONObject(body)
            val detail = json.optString("detail").takeIf { it.isNotBlank() }
            val type = json.optString("type").takeIf { it.isNotBlank() }
            val errDetail = json.optJSONObject("error")?.optString("detail")?.takeIf { it.isNotBlank() }
            detail ?: errDetail ?: type
        }.getOrNull()
        return parsed ?: fallback
    }

    fun getOrCreateAccountKeyPair(): KeyPair {
        val pkFile = accountPrivateKeyFile
        val pubFile = accountPublicKeyFile
        if (pkFile.exists() && pubFile.exists()) {
            val loaded = runCatching {
                val kf = KeyFactory.getInstance("EC")
                val priv = kf.generatePrivate(PKCS8EncodedKeySpec(pkFile.readBytes()))
                val pub = kf.generatePublic(X509EncodedKeySpec(pubFile.readBytes()))
                KeyPair(pub, priv)
            }.getOrNull()
            if (loaded != null) return loaded
        }
        val kp = generateEcP256KeyPair()
        pkFile.writeBytes(kp.private.encoded)
        pubFile.writeBytes(kp.public.encoded)
        return kp
    }

    private fun generateEcP256KeyPair(): KeyPair {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"), random)
        return kpg.generateKeyPair()
    }

    private fun readCachedKid(): String? {
        if (!accountMetaFile.exists()) return null
        return runCatching {
            val json = JSONObject(accountMetaFile.readText(Charsets.UTF_8))
            if (json.optString("directoryUrl") != acmeDirectoryUrl) return null
            json.optString("kid").takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    private fun saveCachedKid(kid: String) {
        val obj = JSONObject()
            .put("kid", kid)
            .put("directoryUrl", acmeDirectoryUrl)
        accountMetaFile.writeText(obj.toString(), Charsets.UTF_8)
    }

    private fun clearCachedKid() {
        accountMetaFile.delete()
    }

    private fun updateProgress(isRequesting: Boolean, progress: String?, clearError: Boolean = false) {
        synchronized(configLock) {
            val next = _state.value.copy(
                isRequesting = isRequesting,
                progressMessage = progress,
                lastError = if (clearError) null else _state.value.lastError
            )
            _state.value = next
        }
    }

    private fun loadFromDisk() {
        synchronized(configLock) {
            val cfgJson = if (configFile.exists()) {
                runCatching { JSONObject(configFile.readText(Charsets.UTF_8)) }.getOrNull()
            } else null

            val legacyPlainToken = cfgJson?.optString("token", "")?.trim().orEmpty()
            val encryptedToken = secretStore.getSecret(SecureSecretStore.KEY_DUCKDNS_TOKEN)?.trim().orEmpty()
            val token = encryptedToken.ifBlank { legacyPlainToken }
            storedToken = token

            val extras = buildList {
                val arr = cfgJson?.optJSONArray("additionalSubdomains")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        arr.optString(i).trim().lowercase(Locale.US)
                            .takeIf { it.isNotBlank() }?.let { add(it) }
                    }
                }
            }

            var validFrom = cfgJson?.optLong("certValidFrom", 0L) ?: 0L
            var validUntil = cfgJson?.optLong("certValidUntil", 0L) ?: 0L
            var subjectCn = cfgJson?.optString("certSubjectCn", "")?.takeIf { it.isNotBlank() }
            var issuerCn = cfgJson?.optString("certIssuerCn", "")?.takeIf { it.isNotBlank() }
            var sanDns = buildList {
                val arr = cfgJson?.optJSONArray("certSanDnsNames")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        arr.optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
                    }
                }
            }

            if (fullChainPemFile.exists()) {
                runCatching {
                    val cf = CertificateFactory.getInstance("X.509")
                    val certs = cf.generateCertificates(
                        ByteArrayInputStream(fullChainPemFile.readBytes())
                    ).filterIsInstance<X509Certificate>()
                    certs.firstOrNull()?.let { leaf ->
                        val meta = certificateManager.extractMetadata(leaf)
                        validFrom = meta.validFrom
                        validUntil = meta.validUntil
                        subjectCn = meta.subjectCn
                        issuerCn = meta.issuerCn
                        sanDns = meta.sanDnsNames
                    }
                }
            }

            val loadedState = AcmePublicCertState(
                subdomain = cfgJson?.optString("subdomain", "")?.trim().orEmpty(),
                additionalSubdomains = extras,
                hasToken = token.isNotBlank(),
                tosAccepted = cfgJson?.optBoolean("tosAccepted", false) ?: false,
                targetServerId = cfgJson?.optString("targetServerId", "")?.takeIf { it.isNotBlank() },
                autoRenewEnabled = cfgJson?.optBoolean("autoRenewEnabled", false) ?: false,
                lastPublishedIp = cfgJson?.optString("lastPublishedIp", "")?.takeIf { it.isNotBlank() },
                lastIpUpdatedAt = cfgJson?.optLong("lastIpUpdatedAt", 0L) ?: 0L,
                lastIssuedAt = cfgJson?.optLong("lastIssuedAt", 0L) ?: 0L,
                certValidFrom = validFrom,
                certValidUntil = validUntil,
                certSubjectCn = subjectCn,
                certIssuerCn = issuerCn,
                certSanDnsNames = sanDns,
                lastRenewalCheckAt = cfgJson?.optLong("lastRenewalCheckAt", 0L) ?: 0L,
                lastFailureAt = cfgJson?.optLong("lastFailureAt", 0L) ?: 0L,
                lastError = cfgJson?.optString("lastError", "")?.takeIf { it.isNotBlank() },
                autoRenewCycleValidUntil = cfgJson?.optLong("autoRenewCycleValidUntil", 0L) ?: 0L,
                autoRenewAttemptCount = cfgJson?.optInt("autoRenewAttemptCount", 0) ?: 0,
                lastAutoRenewAttemptAt = cfgJson?.optLong("lastAutoRenewAttemptAt", 0L) ?: 0L,
                isRequesting = false,
                progressMessage = null
            )
            _state.value = loadedState

            // Migrate legacy plaintext token out of config.json into SecureSecretStore
            if (legacyPlainToken.isNotBlank()) {
                persistConfigLocked(loadedState, token)
            }
        }
    }

    private fun persistConfigLocked(state: AcmePublicCertState, token: String) {
        if (token.isNotBlank()) {
            secretStore.putSecret(SecureSecretStore.KEY_DUCKDNS_TOKEN, token)
        } else {
            secretStore.removeSecret(SecureSecretStore.KEY_DUCKDNS_TOKEN)
        }
        val sanArr = JSONArray()
        state.certSanDnsNames.forEach { sanArr.put(it) }
        val extraArr = JSONArray()
        state.additionalSubdomains.forEach { extraArr.put(it) }
        val json = JSONObject()
            .put("subdomain", state.subdomain)
            .put("additionalSubdomains", extraArr)
            .put("tosAccepted", state.tosAccepted)
            .put("targetServerId", state.targetServerId ?: "")
            .put("autoRenewEnabled", state.autoRenewEnabled)
            .put("lastPublishedIp", state.lastPublishedIp ?: "")
            .put("lastIpUpdatedAt", state.lastIpUpdatedAt)
            .put("lastIssuedAt", state.lastIssuedAt)
            .put("certValidFrom", state.certValidFrom)
            .put("certValidUntil", state.certValidUntil)
            .put("certSubjectCn", state.certSubjectCn ?: "")
            .put("certIssuerCn", state.certIssuerCn ?: "")
            .put("certSanDnsNames", sanArr)
            .put("lastRenewalCheckAt", state.lastRenewalCheckAt)
            .put("lastFailureAt", state.lastFailureAt)
            .put("lastError", state.lastError ?: "")
            .put("autoRenewCycleValidUntil", state.autoRenewCycleValidUntil)
            .put("autoRenewAttemptCount", state.autoRenewAttemptCount)
            .put("lastAutoRenewAttemptAt", state.lastAutoRenewAttemptAt)
        configFile.writeText(json.toString(), Charsets.UTF_8)
    }

    private fun normalizeFolder(uriOrPath: String): String = uriOrPath.trim().trimEnd('/')

    private fun urlEncode(raw: String): String = URLEncoder.encode(raw, "UTF-8")

    companion object {
        const val DEFAULT_DUCKDNS_BASE_URL = "https://www.duckdns.org"
        const val DEFAULT_LETS_ENCRYPT_DIRECTORY_URL = "https://acme-v02.api.letsencrypt.org/directory"
        const val LETS_ENCRYPT_TOS_URL = "https://letsencrypt.org/repository/"
        const val HTTP_TIMEOUT_MS = 20_000
        const val DEFAULT_CHALLENGE_PROPAGATION_MS = 60_000L
        const val DEFAULT_POLL_INTERVAL_MS = 3_000L
        const val DEFAULT_CHALLENGE_TIMEOUT_MS = 180_000L
        const val RENEWAL_THRESHOLD_MS = 7L * 86_400_000L
        const val DAILY_CHECK_INTERVAL_MS = 24L * 3_600_000L
        const val AUTO_RENEW_RETRY_INTERVAL_MS = DAILY_CHECK_INTERVAL_MS
        const val MAX_AUTO_RENEW_ATTEMPTS = 5
        const val FAILURE_BACKOFF_MS = 3_600_000L

        private val SUBDOMAIN_REGEX = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$")

        fun normalizeDuckDnsDomain(raw: String): String {
            var value = raw.trim().lowercase(Locale.US)
            value = value.removePrefix("https://").removePrefix("http://")
            value = value.substringBefore('/')
                .substringBefore('?')
                .substringBefore('#')
                .substringBefore(':')
                .trimEnd('.')
            if (value.endsWith(".duckdns.org")) {
                value = value.removeSuffix(".duckdns.org").trimEnd('.')
            }
            return value
        }

        fun normalizeDuckDnsDomains(raw: String): List<String> {
            return raw.split(',', ';', '\n', ' ')
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .map { normalizeDuckDnsDomain(it) }
                .filter { it.isNotBlank() }
                .distinct()
        }

        fun isValidDuckDnsSubdomain(subdomain: String): Boolean {
            return SUBDOMAIN_REGEX.matches(subdomain)
        }

        /**
         * Builds the canonical RFC 7638 EC P-256 JWK JSON (strict key order, no whitespace)
         * and returns `Pair(canonicalJwkJson, base64UrlSha256Thumbprint)`.
         */
        fun computeJwkAndThumbprint(ecPublicKey: ECPublicKey): Pair<String, String> {
            val xBytes = WebPushManager.toFixed32Bytes(ecPublicKey.w.affineX)
            val yBytes = WebPushManager.toFixed32Bytes(ecPublicKey.w.affineY)
            val xB64 = WebPushManager.base64UrlNoPad(xBytes)
            val yB64 = WebPushManager.base64UrlNoPad(yBytes)
            val canonicalJwk = """{"crv":"P-256","kty":"EC","x":"$xB64","y":"$yB64"}"""
            val digest = MessageDigest.getInstance("SHA-256").digest(canonicalJwk.toByteArray(Charsets.UTF_8))
            val thumbprint = WebPushManager.base64UrlNoPad(digest)
            return canonicalJwk to thumbprint
        }

        fun sanitizeErrorMessage(raw: String?, token: String): String {
            var cleaned = raw ?: return ""
            cleaned = cleaned.replace(Regex("token=[^&\\s\"']+", RegexOption.IGNORE_CASE), "token=***")
            val trimmedToken = token.trim()
            if (trimmedToken.length >= 4) {
                cleaned = cleaned.replace(trimmedToken, "***")
            }
            return cleaned
        }
    }
}
