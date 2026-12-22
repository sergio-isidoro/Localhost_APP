package com.example.server

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import com.example.data.local.AppDatabase
import com.example.data.local.BackupImportSummary
import com.example.data.local.ServerRepository
import com.example.data.model.BabyFeedData
import com.example.data.model.BabyFeedUser
import com.example.data.model.FolderEntry
import com.example.data.model.FolderSourceType
import com.example.data.model.ServerDataRecord
import com.example.data.model.ServerInstance
import com.example.data.model.ServerUser
import com.example.data.model.SslMode
import com.example.data.model.TestRequestResult
import com.example.data.settings.AppSettings
import com.example.data.settings.QuietScheduleHelper
import com.example.data.settings.SettingsRepository
import com.example.security.AcmeDuckDnsManager
import com.example.security.CertificateManager
import com.example.security.PasswordHasher
import com.example.service.AcmeRenewalNotifier
import com.example.service.FileServerForegroundService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

data class QuietScheduleRuntimeState(
    val isInOffWindow: Boolean = false,
    val pausedServerIds: Set<String> = emptySet(),
    val nextTransitionAtMs: Long? = null
)

class ServerRuntimeManager(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val settingsRepository = SettingsRepository(context)
    private val database = AppDatabase.getInstance(context)
    val repository = ServerRepository(
        context = context,
        serverDao = database.serverDao(),
        trafficLogDao = database.trafficLogDao(),
        backendDao = database.serverBackendDao(),
        babyFeedDao = database.babyFeedDao()
    )
    val certificateManager = CertificateManager(context)
    val trafficMonitor = TrafficMonitor()
    val folderSource = FolderSource(context)
    val mdnsAdvertiser = MdnsAdvertiser(context)
    val siteDataStorage = SiteDataStorage(context)
    val sseEventBroker = SseEventBroker()
    private val latestServers = MutableStateFlow<List<ServerInstance>>(emptyList())
    private val logWriteChannel = Channel<com.example.data.model.TrafficLog>(
        capacity = 512,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    val backendHandler = LocalBackendHandler(
        repository = repository,
        siteStorage = siteDataStorage,
        database = database,
        allServersProvider = { latestServers.value },
        onDataChanged = { folderKey, eventType, payloadJson ->
            sseEventBroker.publish(folderKey, eventType, payloadJson)
        }
    )
    val webPushManager: WebPushManager by lazy {
        WebPushManager(
            context = context,
            database = database,
            trafficMonitor = trafficMonitor,
            onScheduleUpdated = {
                FileServerForegroundService.scheduleNextWebPushAlarm(
                    context = context,
                    nextAtMs = webPushManager.getNextScheduledAt()
                )
            },
            siteStorage = siteDataStorage,
            serversProvider = { latestServers.value }
        )
    }
    lateinit var httpEngine: HttpServerEngine
        private set
    val acmeDuckDnsManager: AcmeDuckDnsManager by lazy {
        AcmeDuckDnsManager(
            context = context,
            certificateManager = certificateManager,
            onCertificateInstalled = { targetServer, stored, fqdn ->
                val latest = repository.getServerById(targetServer.id) ?: targetServer
                val updatedHosts = if (latest.hostnames.any { it.equals(fqdn, ignoreCase = true) }) {
                    latest.hostnames
                } else {
                    latest.hostnames + fqdn
                }
                val updated = latest.copy(
                    sslEnabled = true,
                    sslMode = SslMode.LETS_ENCRYPT,
                    sslKeystorePath = stored.keystorePath,
                    sslKeystorePassword = stored.password,
                    sslSubjectCn = stored.metadata.subjectCn,
                    sslFingerprintSha256 = stored.metadata.sha256Fingerprint,
                    sslExpiresAt = stored.metadata.validUntil,
                    hostnames = updatedHosts
                )
                repository.saveServer(updated)
                if (updated.isEnabled) {
                    val samePortInstances = repository.getAllServers()
                        .filter { it.isEnabled && it.port == updated.port }
                    if (samePortInstances.isNotEmpty()) {
                        httpEngine.reloadPortSslContext(updated.port, samePortInstances)
                    }
                }
            },
            onAutoRenewalOutcome = { outcome ->
                AcmeRenewalNotifier.notifyOutcome(
                    context = context,
                    outcome = outcome,
                    language = settingsRepository.current.language
                )
            },
            onStateUpdated = { st ->
                FileServerForegroundService.scheduleNextAcmeRenewalAlarm(context, st)
            }
        )
    }
    private val publicSecureUrlResolver: (String) -> String? = { folderUri ->
        acmeDuckDnsManager.resolvePublicSecureBaseUrl(folderUri, httpEngine.getActiveInstances())
    }
    val babyFeedApiHandler by lazy {
        BabyFeedApiHandler(
            database = database,
            activeServersProvider = { httpEngine.getActiveInstances() },
            webPushManager = webPushManager,
            publicSecureUrlProvider = publicSecureUrlResolver,
            siteStorage = siteDataStorage
        )
    }

    private val _localIpAddresses = MutableStateFlow(NetworkUtils.getLocalIpv4Addresses())
    val localIpAddresses: StateFlow<List<String>> = _localIpAddresses.asStateFlow()
    private val syncMutex = Mutex()
    private val quietScheduleMutex = Mutex()
    private val quietPrefs = context.applicationContext.getSharedPreferences(
        QUIET_PREFS_NAME,
        Context.MODE_PRIVATE
    )
    private val _quietScheduleState = MutableStateFlow(QuietScheduleRuntimeState())
    val quietScheduleState: StateFlow<QuietScheduleRuntimeState> = _quietScheduleState.asStateFlow()

    private var networkRefreshJob: Job? = null
    private var lastSyncedIps: List<String> = _localIpAddresses.value
    private var lastQuietTriple = Triple(
        settingsRepository.current.scheduledOffEnabled,
        settingsRepository.current.scheduledOffStartMinute,
        settingsRepository.current.scheduledOffEndMinute
    )

    init {
        httpEngine = HttpServerEngine(
            context = context,
            certificateManager = certificateManager,
            trafficMonitor = trafficMonitor,
            onPersistLog = { log ->
                if (settingsRepository.current.persistTrafficLogs) {
                    logWriteChannel.trySend(log)
                }
            },
            backendHandler = backendHandler,
            babyFeedApiHandler = babyFeedApiHandler,
            publicSecureUrlProvider = publicSecureUrlResolver,
            sseEventBroker = sseEventBroker
        )

        scope.launch {
            val batch = mutableListOf<com.example.data.model.TrafficLog>()
            while (true) {
                val first = logWriteChannel.receive()
                batch.add(first)
                val deadline = System.currentTimeMillis() + 1_200L
                while (batch.size < 25) {
                    val remaining = deadline - System.currentTimeMillis()
                    if (remaining <= 0L) break
                    val next = withTimeoutOrNull(remaining) { logWriteChannel.receive() } ?: break
                    batch.add(next)
                }
                runCatching { repository.recordLogsBatch(batch.toList()) }
                batch.clear()
            }
        }

        applySettings(settingsRepository.current)

        scope.launch {
            settingsRepository.settings.collectLatest { s ->
                applySettings(s)
                val newTriple = Triple(
                    s.scheduledOffEnabled,
                    s.scheduledOffStartMinute,
                    s.scheduledOffEndMinute
                )
                if (newTriple != lastQuietTriple) {
                    lastQuietTriple = newTriple
                    clearQuietOverrideAndWindow()
                    evaluateScheduledOffState(forceReapply = true)
                } else {
                    publishQuietStateSnapshot(s)
                }
                val active = httpEngine.getActiveInstances()
                if (active.isNotEmpty()) {
                    updateForegroundService(active)
                }
            }
        }

        scope.launch {
            runCatching {
                repository.recentLogs.collect { logs ->
                    trafficMonitor.seedInitialLogs(logs)
                    return@collect
                }
            }
        }

        scope.launch {
            repository.servers.collectLatest { servers ->
                latestServers.value = servers
                migrateConfiguredSites(servers)
                val activeList = servers.filter { it.isEnabled }
                val currentIps = NetworkUtils.getLocalIpv4Addresses()
                _localIpAddresses.value = currentIps
                applyActiveServers(activeList, currentIps, updateService = true)
            }
        }

        scope.launch {
            evaluateScheduledOffState(forceReapply = false)
            FileServerForegroundService.scheduleNextAcmeRenewalAlarm(context, acmeDuckDnsManager.state.value)
            if (settingsRepository.current.autoStartOnAppLaunch &&
                !QuietScheduleHelper.isInOffInterval(settingsRepository.current)
            ) {
                val all = repository.getAllServers()
                if (all.isNotEmpty() && all.none { it.isEnabled }) {
                    all.forEach { toggleServer(it, true) }
                }
            }
        }

        registerNetworkCallback()
    }

    private fun applySettings(s: AppSettings) {
        httpEngine.updatePerformanceConfig(
            HttpServerEngine.EnginePerformanceConfig(
                lowLatencyTcp = s.lowLatencyTcp,
                gzipEnabled = s.gzipEnabled,
                httpKeepAliveEnabled = s.httpKeepAliveEnabled,
                socketTimeoutSeconds = s.socketTimeoutSeconds
            )
        )
        mdnsAdvertiser.setPeriodicAnnounceEnabled(s.mdnsPeriodicAnnounce)
        trafficMonitor.setMaxLiveLogs(s.maxLiveLogs)
    }

    fun refreshNetworkState() {
        val currentIps = NetworkUtils.getLocalIpv4Addresses()
        _localIpAddresses.value = currentIps
        mdnsAdvertiser.rebindResponderSocket()
        val ipsChanged = currentIps != lastSyncedIps
        if (ipsChanged) {
            lastSyncedIps = currentIps
        }

        scope.launch {
            if (ipsChanged) {
                runCatching { acmeDuckDnsManager.updateDuckDnsIp(force = false) }
            }
            val activeList = repository.getAllServers().filter { it.isEnabled }
            if (activeList.isEmpty()) return@launch
            if (ipsChanged) {
                applyActiveServers(activeList, currentIps, updateService = true)
            } else {
                updateForegroundService(httpEngine.getActiveInstances().ifEmpty { activeList })
            }
        }
    }

    suspend fun checkDuckDnsAndAcmePeriodic(isStartup: Boolean) {
        runCatching {
            acmeDuckDnsManager.updateDuckDnsIp(force = isStartup)
        }
        runCatching {
            val all = repository.getAllServers()
            acmeDuckDnsManager.checkAndRenewIfNeeded(all, forceCheck = isStartup)
        }
        FileServerForegroundService.scheduleNextAcmeRenewalAlarm(context, acmeDuckDnsManager.state.value)
    }

    suspend fun performAcmeAutoRenewalCheck() {
        runCatching {
            acmeDuckDnsManager.updateDuckDnsIp(force = false)
        }
        runCatching {
            val all = repository.getAllServers()
            acmeDuckDnsManager.checkAndRenewIfNeeded(all, forceCheck = false)
        }
        FileServerForegroundService.scheduleNextAcmeRenewalAlarm(context, acmeDuckDnsManager.state.value)
    }

    suspend fun performBackgroundHealthCheck(forceMdnsRebind: Boolean = false): Boolean {
        val currentIps = NetworkUtils.getLocalIpv4Addresses()
        val ipsChanged = currentIps != _localIpAddresses.value || currentIps != lastSyncedIps
        _localIpAddresses.value = currentIps
        lastSyncedIps = currentIps

        val activeList = repository.getAllServers().filter { it.isEnabled }
        if (activeList.isEmpty()) {
            return false
        }

        var recovered = false
        if (ipsChanged || httpEngine.getActiveInstances().size != activeList.size) {
            applyActiveServers(activeList, currentIps, updateService = false)
            recovered = true
        } else if (httpEngine.ensureListenersHealthy(activeList)) {
            recovered = true
        }

        if (activeList.any { it.mdnsEnabled }) {
            if (forceMdnsRebind) {
                mdnsAdvertiser.rebindResponderSocket()
            } else {
                mdnsAdvertiser.ensureResponderAlive()
                mdnsAdvertiser.triggerReannounce()
            }
        }
        return recovered
    }

    suspend fun restoreEnabledServersIfNeeded() {
        if (QuietScheduleHelper.isInOffInterval(settingsRepository.current)) {
            evaluateScheduledOffState(forceReapply = false)
            return
        }
        val active = repository.getAllServers().filter { it.isEnabled }
        if (active.isNotEmpty()) {
            val currentIps = NetworkUtils.getLocalIpv4Addresses()
            _localIpAddresses.value = currentIps
            applyActiveServers(active, currentIps, updateService = true)
        }
    }

    private suspend fun applyActiveServers(
        activeList: List<ServerInstance>,
        currentIps: List<String>,
        updateService: Boolean
    ) {
        syncMutex.withLock {
            val resolvedActive = activeList.map { srv ->
                if (srv.sslEnabled && srv.sslMode == SslMode.SELF_SIGNED) {
                    val renewed = runCatching {
                        certificateManager.ensureValidServerCertificate(srv, currentIps)
                    }.getOrNull()
                    if (renewed != null) {
                        val updated = srv.copy(
                            sslKeystorePath = renewed.keystorePath,
                            sslKeystorePassword = renewed.password,
                            sslSubjectCn = renewed.metadata.subjectCn,
                            sslFingerprintSha256 = renewed.metadata.sha256Fingerprint,
                            sslExpiresAt = renewed.metadata.validUntil
                        )
                        runCatching { repository.saveServer(updated) }
                        updated
                    } else srv
                } else srv
            }
            runCatching { httpEngine.syncActiveServers(resolvedActive) }
            runCatching { mdnsAdvertiser.syncServers(resolvedActive) }
            if (updateService) {
                updateForegroundService(resolvedActive)
            }
        }
    }

    private fun scheduleNetworkRefresh() {
        networkRefreshJob?.cancel()
        networkRefreshJob = scope.launch {
            delay(400L)
            refreshNetworkState()
        }
    }

    private fun registerNetworkCallback() {
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                .build()
            cm.registerNetworkCallback(request, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = scheduleNetworkRefresh()
                override fun onLost(network: Network) = scheduleNetworkRefresh()
                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = scheduleNetworkRefresh()
            })
        }
    }

    suspend fun autoStartBootServers() {
        if (QuietScheduleHelper.isInOffInterval(settingsRepository.current)) {
            val bootIds = repository.getAllServers().filter { it.autoStartOnBoot }.map { it.id }.toSet()
            if (bootIds.isNotEmpty()) {
                addPausedServerIds(bootIds)
            }
            evaluateScheduledOffState(forceReapply = false)
            return
        }
        val all = repository.getAllServers()
        val toEnable = all.filter { it.autoStartOnBoot && !it.isEnabled }
        toEnable.forEach { srv ->
            toggleServer(srv, true)
        }
        val active = repository.getAllServers().filter { it.isEnabled }
        if (active.isNotEmpty()) {
            val currentIps = NetworkUtils.getLocalIpv4Addresses()
            _localIpAddresses.value = currentIps
            applyActiveServers(active, currentIps, updateService = true)
        }
    }

    suspend fun toggleServer(server: ServerInstance, enabled: Boolean) {
        if (enabled) {
            removePausedServerId(server.id)
            val windowKey = QuietScheduleHelper.activeWindowKey(settingsRepository.current)
            if (windowKey != null) {
                setManualOverrideWindow(windowKey)
            }
        } else {
            removePausedServerId(server.id)
        }
        publishQuietStateSnapshot(settingsRepository.current)
        enableOrDisableServerInternal(server, enabled)
    }

    private suspend fun enableOrDisableServerInternal(server: ServerInstance, enabled: Boolean) {
        if (enabled && server.sslEnabled && server.sslMode == SslMode.SELF_SIGNED) {
            val needsGenerate = server.sslKeystorePath.isNullOrBlank() ||
                !java.io.File(server.sslKeystorePath).exists()
            if (needsGenerate) {
                val ips = listOf("127.0.0.1") + NetworkUtils.getLocalIpv4Addresses()
                val res = certificateManager.generateSelfSignedForServer(
                    serverId = server.id,
                    commonName = server.hostnames.firstOrNull() ?: "localhost",
                    hostnames = server.hostnames,
                    ipAddresses = ips
                )
                repository.saveServer(
                    server.copy(
                        isEnabled = true,
                        sslKeystorePath = res.keystorePath,
                        sslKeystorePassword = res.password,
                        sslSubjectCn = res.metadata.subjectCn,
                        sslFingerprintSha256 = res.metadata.sha256Fingerprint,
                        sslExpiresAt = res.metadata.validUntil
                    )
                )
                return
            }
        }
        repository.setServerEnabled(server.id, enabled)
    }

    suspend fun startAllServers() {
        val windowKey = QuietScheduleHelper.activeWindowKey(settingsRepository.current)
        if (windowKey != null) {
            setManualOverrideWindow(windowKey)
        }
        clearPausedServerIds()
        publishQuietStateSnapshot(settingsRepository.current)
        val all = repository.getAllServers()
        all.forEach { srv ->
            if (!srv.isEnabled) enableOrDisableServerInternal(srv, true)
        }
    }

    suspend fun stopAllServers() {
        clearPausedServerIds()
        publishQuietStateSnapshot(settingsRepository.current)
        repository.disableAllServers()
    }

    fun stopAllServersAsync() {
        scope.launch {
            stopAllServers()
        }
    }

    suspend fun resumePausedFromQuietScheduleNow() {
        val paused = getPausedServerIds()
        val windowKey = QuietScheduleHelper.activeWindowKey(settingsRepository.current)
        if (windowKey != null) {
            setManualOverrideWindow(windowKey)
        }
        clearPausedServerIds()
        publishQuietStateSnapshot(settingsRepository.current)
        if (paused.isNotEmpty()) {
            val all = repository.getAllServers()
            all.filter { it.id in paused && !it.isEnabled }.forEach { srv ->
                enableOrDisableServerInternal(srv, true)
            }
        }
    }

    suspend fun evaluateScheduledOffState(
        forceReapply: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ) {
        quietScheduleMutex.withLock {
            val s = settingsRepository.current
            FileServerForegroundService.scheduleQuietScheduleBoundaryAlarm(context, s)

            val activeWindowKey = QuietScheduleHelper.activeWindowKey(s, nowMs)
            val currentPaused = getPausedServerIds()
            val manualOverride = quietPrefs.getString(KEY_MANUAL_OVERRIDE_WINDOW, null)
            val lastApplied = quietPrefs.getString(KEY_LAST_APPLIED_WINDOW, null)

            if (activeWindowKey != null) {
                if (!forceReapply && manualOverride == activeWindowKey) {
                    publishQuietStateSnapshot(s, nowMs)
                    return@withLock
                }
                if (forceReapply || manualOverride != activeWindowKey) {
                    quietPrefs.edit().remove(KEY_MANUAL_OVERRIDE_WINDOW).commit()
                }
                val allServers = repository.getAllServers()
                val enabledIds = allServers.filter { it.isEnabled }.map { it.id }.toSet()
                val isFirstPassForWindow = lastApplied != activeWindowKey
                if (enabledIds.isNotEmpty() && (forceReapply || isFirstPassForWindow || currentPaused.isEmpty())) {
                    val combinedPaused = currentPaused + enabledIds
                    quietPrefs.edit()
                        .putStringSet(KEY_PAUSED_SERVER_IDS, combinedPaused)
                        .putString(KEY_LAST_APPLIED_WINDOW, activeWindowKey)
                        .commit()
                    repository.disableAllServers()
                } else if (isFirstPassForWindow) {
                    quietPrefs.edit()
                        .putString(KEY_LAST_APPLIED_WINDOW, activeWindowKey)
                        .commit()
                }
            } else {
                quietPrefs.edit()
                    .remove(KEY_MANUAL_OVERRIDE_WINDOW)
                    .remove(KEY_LAST_APPLIED_WINDOW)
                    .commit()
                if (currentPaused.isNotEmpty()) {
                    clearPausedServerIds()
                    val allServers = repository.getAllServers()
                    allServers.filter { it.id in currentPaused && !it.isEnabled }.forEach { srv ->
                        enableOrDisableServerInternal(srv, true)
                    }
                }
            }
            publishQuietStateSnapshot(s, nowMs)
        }
    }

    private fun getPausedServerIds(): Set<String> =
        quietPrefs.getStringSet(KEY_PAUSED_SERVER_IDS, emptySet()).orEmpty().toSet()

    private fun addPausedServerIds(ids: Set<String>) {
        val merged = getPausedServerIds() + ids
        quietPrefs.edit().putStringSet(KEY_PAUSED_SERVER_IDS, merged).commit()
    }

    private fun removePausedServerId(id: String) {
        val current = getPausedServerIds()
        if (id in current) {
            val next = current - id
            if (next.isEmpty()) {
                clearPausedServerIds()
            } else {
                quietPrefs.edit().putStringSet(KEY_PAUSED_SERVER_IDS, next).commit()
            }
        }
    }

    private fun clearPausedServerIds() {
        quietPrefs.edit().remove(KEY_PAUSED_SERVER_IDS).commit()
    }

    private fun setManualOverrideWindow(windowKey: String) {
        quietPrefs.edit().putString(KEY_MANUAL_OVERRIDE_WINDOW, windowKey).commit()
    }

    private fun clearQuietOverrideAndWindow() {
        quietPrefs.edit()
            .remove(KEY_MANUAL_OVERRIDE_WINDOW)
            .remove(KEY_LAST_APPLIED_WINDOW)
            .commit()
    }

    private fun publishQuietStateSnapshot(
        settings: AppSettings,
        nowMs: Long = System.currentTimeMillis()
    ) {
        _quietScheduleState.value = QuietScheduleRuntimeState(
            isInOffWindow = QuietScheduleHelper.isInOffInterval(settings, nowMs),
            pausedServerIds = getPausedServerIds(),
            nextTransitionAtMs = QuietScheduleHelper.computeNextBoundaryEpochMs(settings, nowMs)
        )
    }

    suspend fun deleteServer(serverId: String) {
        removePausedServerId(serverId)
        publishQuietStateSnapshot(settingsRepository.current)
        repository.deleteServer(serverId)
        certificateManager.deleteKeystore(serverId)
    }

    suspend fun createDemoServer(): ServerInstance {
        val existing = repository.getAllServers()
        val index = existing.size + 1
        val slug = if (index == 1) "web_local" else "site_$index"
        val host = if (index == 1) "web.local" else "web$index.local"
        val title = if (index == 1) "Portal Web" else "Servidor Local $index"
        val usedHttpsPorts = existing.filter { it.sslEnabled }.map { it.port }.toSet()
        val usedHttpPorts = existing.filter { !it.sslEnabled }.map { it.port }.toSet()
        val httpsPort = generateSequence(8443) { it + 1 }.first { it !in usedHttpsPorts }
        val id = java.util.UUID.randomUUID().toString()

        val dir = repository.provisionDemoFolder(
            folderSlug = slug,
            title = title,
            hostHint = host
        )
        val hosts = if (index == 1) {
            listOf("web.local", "www.web.local", "api.web.local")
        } else {
            listOf(host, "www.$host")
        }
        val ips = listOf("127.0.0.1") + NetworkUtils.getLocalIpv4Addresses()
        val cert = certificateManager.generateSelfSignedForServer(
            serverId = id,
            commonName = hosts.first(),
            hostnames = hosts,
            ipAddresses = ips
        )
        val httpsInstance = ServerInstance(
            id = id,
            name = if (index == 1 && 8080 !in usedHttpPorts) "$title (HTTPS)" else title,
            folderUri = dir.absolutePath,
            folderDisplayName = dir.name,
            folderSourceType = FolderSourceType.LOCAL_DIR,
            port = httpsPort,
            hostnames = hosts,
            sslEnabled = true,
            sslMode = SslMode.SELF_SIGNED,
            sslKeystorePath = cert.keystorePath,
            sslKeystorePassword = cert.password,
            sslSubjectCn = cert.metadata.subjectCn,
            sslFingerprintSha256 = cert.metadata.sha256Fingerprint,
            sslExpiresAt = cert.metadata.validUntil,
            autoIndex = true,
            directoryListing = true,
            corsEnabled = true,
            mdnsEnabled = true,
            backendApiEnabled = true,
            pythonEnabled = true,
            babyFeedApiEnabled = true,
            isEnabled = true
        )

        if (index == 1 && 8080 !in usedHttpPorts) {
            val httpInstance = ServerInstance(
                id = java.util.UUID.randomUUID().toString(),
                name = "$title (HTTP)",
                folderUri = dir.absolutePath,
                folderDisplayName = dir.name,
                folderSourceType = FolderSourceType.LOCAL_DIR,
                port = 8080,
                hostnames = hosts,
                sslEnabled = false,
                sslMode = SslMode.NONE,
                autoIndex = true,
                directoryListing = true,
                corsEnabled = true,
                mdnsEnabled = true,
                backendApiEnabled = true,
                pythonEnabled = true,
                babyFeedApiEnabled = true,
                httpRedirectHttps = false,
                isEnabled = true
            )
            repository.saveServer(httpInstance)
        }

        repository.saveServer(httpsInstance)
        return httpsInstance
    }

    suspend fun ensureHttpCaCompanionServer(): ServerInstance {
        val existing = repository.getAllServers()
        val activeHttp = existing.firstOrNull { !it.sslEnabled && it.isEnabled }
        if (activeHttp != null) return activeHttp

        val stoppedHttp = existing.firstOrNull { !it.sslEnabled && !it.isEnabled }
        if (stoppedHttp != null) {
            val started = stoppedHttp.copy(isEnabled = true, httpRedirectHttps = false)
            repository.saveServer(started)
            return started
        }

        val reference = existing.firstOrNull { it.isEnabled } ?: existing.firstOrNull()
        val usedPorts = existing.map { it.port }.toSet()
        val port = if (8080 !in usedPorts) 8080 else generateSequence(8081) { it + 1 }.first { it !in usedPorts }
        val hosts = reference?.hostnames?.takeIf { it.isNotEmpty() } ?: listOf("web.local")
        val folderDir = if (reference == null) {
            repository.provisionDemoFolder(
                folderSlug = "web_local",
                title = "Portal Web",
                hostHint = hosts.first()
            )
        } else null

        val instance = ServerInstance(
            id = java.util.UUID.randomUUID().toString(),
            name = reference?.let { "${it.name.removeSuffix(" (HTTPS)")} (HTTP)" } ?: "Portal Web (HTTP)",
            folderUri = reference?.folderUri ?: folderDir!!.absolutePath,
            folderDisplayName = reference?.folderDisplayName ?: folderDir!!.name,
            folderSourceType = reference?.folderSourceType ?: FolderSourceType.LOCAL_DIR,
            port = port,
            hostnames = hosts,
            sslEnabled = false,
            sslMode = SslMode.NONE,
            autoIndex = true,
            directoryListing = true,
            corsEnabled = true,
            mdnsEnabled = true,
            backendApiEnabled = reference?.backendApiEnabled ?: true,
            pythonEnabled = reference?.pythonEnabled ?: true,
            babyFeedApiEnabled = reference?.babyFeedApiEnabled ?: true,
            httpRedirectHttps = false,
            isEnabled = true
        )
        repository.saveServer(instance)
        return instance
    }

    suspend fun listFolderContents(server: ServerInstance): List<FolderEntry> =
        withContext(Dispatchers.IO) {
            folderSource.listRootEntries(server)
        }

    suspend fun runTestRequest(server: ServerInstance, hostHeader: String, path: String = "/"): TestRequestResult =
        withContext(Dispatchers.IO) {
            httpEngine.sendRealTestRequest(server, hostHeader, path)
        }

    // --- Site Folder Data Storage & Migration Helpers ---

    fun migrateConfiguredSites(servers: List<ServerInstance>) {
        val seenFolders = hashSetOf<String>()
        var changed = false
        for (srv in servers) {
            val key = siteDataStorage.normalizeFolderKey(srv.folderUri)
            if (key.isBlank() || !seenFolders.add(key)) continue
            val group = servers.filter { siteDataStorage.normalizeFolderKey(it.folderUri) == key }
            if (group.any { it.babyFeedApiEnabled }) {
                if (runCatching { siteDataStorage.ensureBabyFeedMigrated(srv, database) }.getOrDefault(false)) {
                    changed = true
                }
            }
            if (group.any { it.backendApiEnabled }) {
                if (runCatching { siteDataStorage.ensureBackendMigrated(srv, database, servers) }.getOrDefault(false)) {
                    changed = true
                }
            }
        }
        if (changed) {
            siteDataStorage.notifyChanged()
        }
    }

    fun inspectAllSites(servers: List<ServerInstance>): Map<String, SiteStorageSummary> {
        val out = linkedMapOf<String, SiteStorageSummary>()
        val seenFolders = hashSetOf<String>()
        for (srv in servers) {
            val key = siteDataStorage.normalizeFolderKey(srv.folderUri)
            if (key.isBlank() || !seenFolders.add(key)) continue
            out[key] = siteDataStorage.inspectSiteStorage(srv)
        }
        return out
    }

    fun listAllSiteUploadedFiles(servers: List<ServerInstance>): List<SiteUploadedFile> {
        val out = mutableListOf<SiteUploadedFile>()
        val seenFolders = hashSetOf<String>()
        for (srv in servers) {
            val key = siteDataStorage.normalizeFolderKey(srv.folderUri)
            if (key.isBlank() || !seenFolders.add(key)) continue
            out.addAll(runCatching { siteDataStorage.listAllUploadedFiles(srv) }.getOrDefault(emptyList()))
        }
        return out.sortedByDescending { it.updated }
    }

    fun createOrUpdateSiteBackendUser(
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
        return runCatching {
            siteDataStorage.ensureBackendMigrated(server, database, latestServers.value.ifEmpty { listOf(server) })
            val salt = PasswordHasher.generateSalt()
            val hash = PasswordHasher.hashPassword(password, salt)
            siteDataStorage.withFolderLock(server.folderUri) {
                val usersObj = siteDataStorage.readCachedJsonObject(server, listOf("backend", "users.json"))
                val existingObj = usersObj.optJSONObject(username)
                if (existingObj != null && !overwriteIfExists) {
                    throw IllegalStateException("Utilizador '$username' já existe neste servidor.")
                }
                val now = System.currentTimeMillis()
                val user = ServerUser(
                    serverId = server.id,
                    username = username,
                    displayName = displayName.trim().ifBlank { username },
                    role = role.trim().ifBlank { "user" },
                    passwordSalt = salt,
                    passwordHash = hash,
                    createdAt = existingObj?.optLong("createdAt", now) ?: now,
                    lastLoginAt = if (existingObj != null && !existingObj.isNull("lastLoginAt")) {
                        existingObj.optLong("lastLoginAt")
                    } else null
                )
                usersObj.put(
                    username,
                    JSONObject()
                        .put("username", user.username)
                        .put("displayName", user.displayName)
                        .put("role", user.role)
                        .put("passwordSalt", user.passwordSalt)
                        .put("passwordHash", user.passwordHash)
                        .put("createdAt", user.createdAt)
                        .put("lastLoginAt", user.lastLoginAt ?: JSONObject.NULL)
                )
                siteDataStorage.writeCachedJsonObject(server, listOf("backend", "users.json"), usersObj)
                user
            }
        }
    }

    fun deleteSiteBackendUser(server: ServerInstance, username: String) {
        val clean = username.trim().lowercase(Locale.US)
        siteDataStorage.ensureBackendMigrated(server, database, latestServers.value.ifEmpty { listOf(server) })
        siteDataStorage.withFolderLock(server.folderUri) {
            val usersObj = siteDataStorage.readCachedJsonObject(server, listOf("backend", "users.json"))
            if (usersObj.has(clean)) {
                usersObj.remove(clean)
                siteDataStorage.writeCachedJsonObject(server, listOf("backend", "users.json"), usersObj)
            }
            val sessionsObj = siteDataStorage.readCachedJsonObject(server, listOf("backend", "sessions.json"))
            val toRemove = mutableListOf<String>()
            val iter = sessionsObj.keys()
            while (iter.hasNext()) {
                val tk = iter.next()
                if (sessionsObj.optJSONObject(tk)?.optString("username") == clean) {
                    toRemove.add(tk)
                }
            }
            if (toRemove.isNotEmpty()) {
                toRemove.forEach { sessionsObj.remove(it) }
                siteDataStorage.writeCachedJsonObject(server, listOf("backend", "sessions.json"), sessionsObj)
            }
        }
    }

    fun upsertSiteBackendRecord(
        server: ServerInstance,
        collection: String,
        recordKey: String?,
        payloadJson: String,
        ownerUsername: String? = "admin"
    ): ServerDataRecord {
        siteDataStorage.ensureBackendMigrated(server, database, latestServers.value.ifEmpty { listOf(server) })
        val cleanCol = collection.trim().lowercase(Locale.US).replace(Regex("[^a-z0-9_-]"), "_").ifBlank { "default" }
        val cleanKey = recordKey?.trim()?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString().take(12)
        val now = System.currentTimeMillis()
        return siteDataStorage.withFolderLock(server.folderUri) {
            val path = listOf("backend", "collections", "$cleanCol.json")
            val raw = siteDataStorage.readTextAtomic(server, path)
            val colObj = raw?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
            val existing = colObj.optJSONObject(cleanKey)
            val createdAt = existing?.optLong("createdAt", now) ?: now
            val existingOwner = if (existing != null && !existing.isNull("owner")) {
                existing.optString("owner").takeIf { it.isNotBlank() }
            } else null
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
            siteDataStorage.writeTextAtomic(server, path, colObj.toString(), "application/json")
            siteDataStorage.notifyChanged()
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

    fun deleteSiteBackendRecord(server: ServerInstance, collection: String, recordKey: String): Boolean {
        siteDataStorage.ensureBackendMigrated(server, database, latestServers.value.ifEmpty { listOf(server) })
        val cleanCol = collection.trim().lowercase(Locale.US).replace(Regex("[^a-z0-9_-]"), "_").ifBlank { "default" }
        val cleanKey = recordKey.trim()
        return siteDataStorage.withFolderLock(server.folderUri) {
            val path = listOf("backend", "collections", "$cleanCol.json")
            val raw = siteDataStorage.readTextAtomic(server, path) ?: return@withFolderLock false
            val colObj = runCatching { JSONObject(raw) }.getOrNull() ?: return@withFolderLock false
            if (!colObj.has(cleanKey)) return@withFolderLock false
            colObj.remove(cleanKey)
            if (colObj.length() == 0) {
                siteDataStorage.deleteFile(server, path)
            } else {
                siteDataStorage.writeTextAtomic(server, path, colObj.toString(), "application/json")
            }
            siteDataStorage.notifyChanged()
            true
        }
    }

    fun createOrUpdateSiteBabyFeedUser(
        server: ServerInstance,
        rawUsername: String,
        password: String,
        overwriteIfExists: Boolean = false
    ): Result<BabyFeedUser> {
        val username = rawUsername.trim().lowercase(Locale.US)
        if (!Regex("^[a-z0-9._-]{3,32}$").matches(username)) {
            return Result.failure(IllegalArgumentException("Utilizador /api inválido (3–32 caracteres: a-z, 0-9, ., _, -)."))
        }
        if (password.length !in 6..128) {
            return Result.failure(IllegalArgumentException("A palavra-passe /api deve ter entre 6 e 128 caracteres."))
        }
        return runCatching {
            siteDataStorage.ensureBabyFeedMigrated(server, database)
            val saltBytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val spec = PBEKeySpec(password.toCharArray(), saltBytes, 240_000, 32 * 8)
            val hashBytes = try {
                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            } finally {
                spec.clearPassword()
            }
            siteDataStorage.withFolderLock(server.folderUri) {
                val usersPath = listOf("babycare", "users.json")
                val usersObj = siteDataStorage.readCachedJsonObject(server, usersPath)
                val existingObj = usersObj.optJSONObject(username)
                if (existingObj != null && !overwriteIfExists) {
                    throw IllegalStateException("A conta /api '@$username' já existe.")
                }
                val rec = existingObj?.optJSONObject("recovery")
                val user = BabyFeedUser(
                    username = username,
                    salt = saltBytes.joinToString("") { "%02x".format(it) },
                    hash = hashBytes.joinToString("") { "%02x".format(it) },
                    iterations = 240_000,
                    created = existingObj?.optLong("created", System.currentTimeMillis()) ?: System.currentTimeMillis(),
                    recoverySalt = rec?.optString("salt", "") ?: "",
                    recoveryHash = rec?.optString("hash", "") ?: "",
                    recoveryIterations = rec?.optInt("iterations", 0) ?: 0
                )
                usersObj.put(username, SiteDataStorage.babyFeedUserToJson(user))
                siteDataStorage.writeCachedJsonObject(server, usersPath, usersObj)
                user
            }
        }
    }

    fun updateSiteBabyFeedData(server: ServerInstance, username: String, rawJson: String): Result<BabyFeedData> {
        val cleanUser = username.trim().lowercase(Locale.US)
        val parsed = runCatching { JSONObject(rawJson.trim()) }.getOrNull()
            ?: return Result.failure(IllegalArgumentException("Os dados /api têm de ser um objeto JSON válido ({ ... })."))
        return runCatching {
            siteDataStorage.ensureBabyFeedMigrated(server, database)
            val dataPath = listOf("babycare", "data", "${SiteDataStorage.babyFeedDataFileHash(cleanUser)}.json")
            siteDataStorage.withFolderLock(server.folderUri) {
                val existing = siteDataStorage.readTextAtomic(server, dataPath)
                    ?.let { runCatching { JSONObject(it) }.getOrNull() }
                val newRev = (existing?.optInt("rev", 0) ?: 0) + 1
                val now = System.currentTimeMillis()
                val fileObj = JSONObject()
                    .put("rev", newRev)
                    .put("updated", now)
                    .put("data", parsed)
                siteDataStorage.writeTextAtomic(server, dataPath, fileObj.toString(), "application/json")
                siteDataStorage.notifyChanged()
                BabyFeedData(cleanUser, newRev, now, parsed.toString())
            }
        }
    }

    fun deleteSiteBabyFeedData(server: ServerInstance, username: String) {
        val cleanUser = username.trim().lowercase(Locale.US)
        val dataPath = listOf("babycare", "data", "${SiteDataStorage.babyFeedDataFileHash(cleanUser)}.json")
        siteDataStorage.withFolderLock(server.folderUri) {
            if (siteDataStorage.deleteFile(server, dataPath)) {
                siteDataStorage.notifyChanged()
            }
        }
    }

    fun deleteSiteBabyFeedUser(server: ServerInstance, username: String) {
        val cleanUser = username.trim().lowercase(Locale.US)
        siteDataStorage.withFolderLock(server.folderUri) {
            val usersPath = listOf("babycare", "users.json")
            val usersObj = siteDataStorage.readCachedJsonObject(server, usersPath)
            if (usersObj.has(cleanUser)) {
                usersObj.remove(cleanUser)
                siteDataStorage.writeCachedJsonObject(server, usersPath, usersObj)
            }
            val sessionsPath = listOf("babycare", "sessions.json")
            val sessionsObj = siteDataStorage.readCachedJsonObject(server, sessionsPath)
            val toRemove = mutableListOf<String>()
            val iter = sessionsObj.keys()
            while (iter.hasNext()) {
                val k = iter.next()
                if (sessionsObj.optJSONObject(k)?.optString("user") == cleanUser) {
                    toRemove.add(k)
                }
            }
            if (toRemove.isNotEmpty()) {
                toRemove.forEach { sessionsObj.remove(it) }
                siteDataStorage.writeCachedJsonObject(server, sessionsPath, sessionsObj)
            }
            siteDataStorage.deleteFile(
                server,
                listOf("babycare", "data", "${SiteDataStorage.babyFeedDataFileHash(cleanUser)}.json")
            )
        }
        runCatching { webPushManager.deleteUserPushState(server, cleanUser) }
        siteDataStorage.notifyChanged()
    }

    fun deleteSiteUploadedFile(server: ServerInstance, owner: String, relativeName: String): Boolean {
        val segments = relativeName.split('/').filter { it.isNotBlank() }
        if (segments.isEmpty()) return false
        val fileRel = listOf("files", owner) + segments
        val metaRel = listOf("files", owner) + segments.dropLast(1) + "${segments.last()}${SiteDataStorage.META_SUFFIX}"
        return siteDataStorage.withFolderLock(server.folderUri) {
            val d1 = siteDataStorage.deleteFile(server, fileRel)
            val d2 = siteDataStorage.deleteFile(server, metaRel)
            if (d1 || d2) siteDataStorage.notifyChanged()
            d1 || d2
        }
    }

    suspend fun exportAllSitesBackupJson(): String = withContext(Dispatchers.IO) {
        val serversList = repository.getAllServers()
        val serverNameMap = serversList.associate { it.id to it.name }
        val seenFolders = hashSetOf<String>()

        val hostedUsersArr = JSONArray()
        val hostedRecordsArr = JSONArray()
        val bfUsersArr = JSONArray()
        val bfDataArr = JSONArray()
        val exportedBfUsers = hashSetOf<String>()
        val exportedBfData = hashSetOf<String>()

        for (srv in serversList) {
            val key = siteDataStorage.normalizeFolderKey(srv.folderUri)
            if (key.isBlank() || !seenFolders.add(key)) continue
            runCatching { siteDataStorage.listBackendUsers(srv) }.getOrDefault(emptyList()).forEach { u ->
                hostedUsersArr.put(
                    JSONObject()
                        .put("serverId", srv.id)
                        .put("serverName", serverNameMap[srv.id] ?: srv.name)
                        .put("username", u.username)
                        .put("displayName", u.displayName)
                        .put("role", u.role)
                        .put("passwordSalt", u.passwordSalt)
                        .put("passwordHash", u.passwordHash)
                        .put("createdAt", u.createdAt)
                        .put("lastLoginAt", u.lastLoginAt ?: JSONObject.NULL)
                )
            }
            runCatching { siteDataStorage.listBackendRecords(srv) }.getOrDefault(emptyList()).forEach { r ->
                hostedRecordsArr.put(
                    JSONObject()
                        .put("serverId", srv.id)
                        .put("serverName", serverNameMap[srv.id] ?: srv.name)
                        .put("collection", r.collection)
                        .put("recordKey", r.recordKey)
                        .put("ownerUsername", r.ownerUsername ?: JSONObject.NULL)
                        .put("payloadJson", r.payloadJson)
                        .put("createdAt", r.createdAt)
                        .put("updatedAt", r.updatedAt)
                )
            }
            runCatching { siteDataStorage.listBabyFeedUsers(srv) }.getOrDefault(emptyList()).forEach { u ->
                if (exportedBfUsers.add(u.username)) {
                    bfUsersArr.put(
                        JSONObject()
                            .put("username", u.username)
                            .put("salt", u.salt)
                            .put("hash", u.hash)
                            .put("iterations", u.iterations)
                            .put("created", u.created)
                            .put("recoverySalt", u.recoverySalt)
                            .put("recoveryHash", u.recoveryHash)
                            .put("recoveryIterations", u.recoveryIterations)
                    )
                }
            }
            runCatching { siteDataStorage.listBabyFeedData(srv) }.getOrDefault(emptyList()).forEach { d ->
                if (exportedBfData.add(d.username)) {
                    bfDataArr.put(
                        JSONObject()
                            .put("username", d.username)
                            .put("rev", d.rev)
                            .put("updated", d.updated)
                            .put("json", d.json)
                    )
                }
            }
        }

        JSONObject()
            .put("format", "localhost_backup")
            .put("version", 1)
            .put("exportedAt", System.currentTimeMillis())
            .put("hostedUsers", hostedUsersArr)
            .put("hostedRecords", hostedRecordsArr)
            .put("babyFeedUsers", bfUsersArr)
            .put("babyFeedData", bfDataArr)
            .toString(2)
    }

    suspend fun importAllSitesBackupJson(rawJson: String): Result<BackupImportSummary> = withContext(Dispatchers.IO) {
        runCatching {
            val root = JSONObject(rawJson.trim())
            val serversList = repository.getAllServers()
            val serverById = serversList.associateBy { it.id }
            val serverByName = serversList.associateBy { it.name.lowercase(Locale.US) }
            val fallbackServer = serversList.firstOrNull()
                ?: throw IllegalStateException("Nenhum servidor configurado.")

            fun resolveServer(rawId: String, rawName: String): ServerInstance {
                return serverById[rawId]
                    ?: serverByName[rawName.trim().lowercase(Locale.US)]
                    ?: fallbackServer
            }

            var huCount = 0
            root.optJSONArray("hostedUsers")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val username = obj.optString("username").trim().lowercase(Locale.US)
                    val salt = obj.optString("passwordSalt")
                    val hash = obj.optString("passwordHash")
                    if (username.isBlank() || salt.isBlank() || hash.isBlank()) continue
                    val srv = resolveServer(obj.optString("serverId"), obj.optString("serverName"))
                    siteDataStorage.withFolderLock(srv.folderUri) {
                        val usersObj = siteDataStorage.readCachedJsonObject(srv, listOf("backend", "users.json"))
                        usersObj.put(
                            username,
                            JSONObject()
                                .put("username", username)
                                .put("displayName", obj.optString("displayName").ifBlank { username })
                                .put("role", obj.optString("role").ifBlank { "user" })
                                .put("passwordSalt", salt)
                                .put("passwordHash", hash)
                                .put("createdAt", obj.optLong("createdAt", System.currentTimeMillis()))
                                .put("lastLoginAt", if (obj.isNull("lastLoginAt")) JSONObject.NULL else obj.optLong("lastLoginAt"))
                        )
                        siteDataStorage.writeCachedJsonObject(srv, listOf("backend", "users.json"), usersObj)
                    }
                    huCount++
                }
            }

            var hrCount = 0
            root.optJSONArray("hostedRecords")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val collection = obj.optString("collection")
                    val recordKey = obj.optString("recordKey").trim()
                    val payload = obj.optString("payloadJson")
                    if (recordKey.isBlank() || payload.isBlank()) continue
                    val srv = resolveServer(obj.optString("serverId"), obj.optString("serverName"))
                    val owner = if (obj.isNull("ownerUsername")) null else obj.optString("ownerUsername").takeIf { it.isNotBlank() }
                    upsertSiteBackendRecord(srv, collection, recordKey, payload, owner)
                    hrCount++
                }
            }

            val bfTargetServers = serversList.filter { it.babyFeedApiEnabled }
                .ifEmpty { listOf(fallbackServer) }
                .distinctBy { siteDataStorage.normalizeFolderKey(it.folderUri) }

            var bfuCount = 0
            root.optJSONArray("babyFeedUsers")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val username = obj.optString("username").trim().lowercase(Locale.US)
                    val salt = obj.optString("salt")
                    val hash = obj.optString("hash")
                    if (username.isBlank() || salt.isBlank() || hash.isBlank()) continue
                    val user = BabyFeedUser(
                        username = username,
                        salt = salt,
                        hash = hash,
                        iterations = obj.optInt("iterations", 240_000),
                        created = obj.optLong("created", System.currentTimeMillis()),
                        recoverySalt = obj.optString("recoverySalt", ""),
                        recoveryHash = obj.optString("recoveryHash", ""),
                        recoveryIterations = obj.optInt("recoveryIterations", 0)
                    )
                    for (srv in bfTargetServers) {
                        siteDataStorage.withFolderLock(srv.folderUri) {
                            val usersObj = siteDataStorage.readCachedJsonObject(srv, listOf("babycare", "users.json"))
                            usersObj.put(username, SiteDataStorage.babyFeedUserToJson(user))
                            siteDataStorage.writeCachedJsonObject(srv, listOf("babycare", "users.json"), usersObj)
                        }
                    }
                    bfuCount++
                }
            }

            var bfdCount = 0
            root.optJSONArray("babyFeedData")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val username = obj.optString("username").trim().lowercase(Locale.US)
                    val dataJson = obj.optString("json")
                    if (username.isBlank() || dataJson.isBlank()) continue
                    val parsedData = runCatching { JSONObject(dataJson) }.getOrNull() ?: continue
                    val fileObj = JSONObject()
                        .put("rev", obj.optInt("rev", 1))
                        .put("updated", obj.optLong("updated", System.currentTimeMillis()))
                        .put("data", parsedData)
                        .toString()
                    val dataPath = listOf("babycare", "data", "${SiteDataStorage.babyFeedDataFileHash(username)}.json")
                    for (srv in bfTargetServers) {
                        siteDataStorage.withFolderLock(srv.folderUri) {
                            siteDataStorage.writeTextAtomic(srv, dataPath, fileObj, "application/json")
                        }
                    }
                    bfdCount++
                }
            }

            siteDataStorage.notifyChanged()
            BackupImportSummary(huCount, hrCount, bfuCount, bfdCount)
        }
    }

    private fun updateForegroundService(activeServers: List<ServerInstance>) {
        val hasActive = activeServers.isNotEmpty()
        FileServerForegroundService.setActiveServersExpected(context, hasActive)
        if (!hasActive) {
            context.stopService(Intent(context, FileServerForegroundService::class.java))
            return
        }
        val ports = activeServers.map { it.port }.distinct().sorted().joinToString(", ")
        val intent = Intent(context, FileServerForegroundService::class.java).apply {
            action = FileServerForegroundService.ACTION_START_OR_UPDATE
            putExtra(FileServerForegroundService.EXTRA_COUNT, activeServers.size)
            putExtra(FileServerForegroundService.EXTRA_PORTS, ports)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    companion object {
        private const val QUIET_PREFS_NAME = "localhost_quiet_schedule_state"
        private const val KEY_PAUSED_SERVER_IDS = "paused_server_ids"
        private const val KEY_LAST_APPLIED_WINDOW = "last_applied_window"
        private const val KEY_MANUAL_OVERRIDE_WINDOW = "manual_override_window"
    }
}
