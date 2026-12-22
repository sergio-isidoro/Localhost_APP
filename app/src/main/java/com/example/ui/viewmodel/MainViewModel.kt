package com.example.ui.viewmodel

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.LocalHostApplication
import com.example.data.model.BabyFeedData
import com.example.data.model.BabyFeedPushEvent
import com.example.data.model.BabyFeedPushSubscription
import com.example.data.model.BabyFeedSession
import com.example.data.model.BabyFeedUser
import com.example.data.model.CertificateMetadata
import com.example.data.model.FolderEntry
import com.example.data.model.FolderSourceType
import com.example.data.model.ServerDataRecord
import com.example.data.model.ServerInstance
import com.example.data.model.ServerRuntimeStats
import com.example.data.model.ServerSession
import com.example.data.model.ServerUser
import com.example.data.model.SslMode
import com.example.data.model.TestRequestResult
import com.example.data.model.TrafficLog
import com.example.data.model.TrafficPoint
import com.example.data.settings.AppLanguage
import com.example.data.settings.AppSettings
import com.example.data.settings.AppThemePalette
import com.example.data.settings.ThemeMode
import com.example.data.settings.UiDensity
import com.example.security.AcmeDuckDnsManager
import com.example.security.AcmePublicCertState
import com.example.server.MdnsStatus
import com.example.server.NetworkUtils
import com.example.server.QuietScheduleRuntimeState
import com.example.server.SiteStorageSummary
import com.example.server.SiteUploadedFile
import com.example.service.BackgroundLockStatus
import com.example.service.FileServerForegroundService
import com.example.ui.i18n.AppStrings
import com.example.ui.i18n.AppStringsRegistry
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID

data class EditorUiState(
    val isEditing: Boolean = false,
    val serverId: String = UUID.randomUUID().toString(),
    val name: String = "",
    val folderUri: String = "",
    val folderDisplayName: String = "",
    val folderSourceType: FolderSourceType = FolderSourceType.SAF_TREE,
    val folderWritePermissionMissing: Boolean = false,
    val portText: String = "8080",
    val hostnames: List<String> = listOf("web.local"),
    val hostInput: String = "",
    val sslEnabled: Boolean = false,
    val sslMode: SslMode = SslMode.SELF_SIGNED,
    val sslKeystorePath: String? = null,
    val sslKeystorePassword: String = "localhost123",
    val sslSubjectCn: String? = null,
    val sslFingerprintSha256: String? = null,
    val sslExpiresAt: Long? = null,
    val autoIndex: Boolean = true,
    val directoryListing: Boolean = true,
    val corsEnabled: Boolean = true,
    val mdnsEnabled: Boolean = true,
    val backendApiEnabled: Boolean = true,
    val pythonEnabled: Boolean = true,
    val babyFeedApiEnabled: Boolean = true,
    val spaFallback: Boolean = false,
    val httpRedirectHttps: Boolean = false,
    val autoStartOnBoot: Boolean = false,
    val isEnabledOnSave: Boolean = true,
    val pemCertUri: Uri? = null,
    val pemCertName: String = "",
    val pemKeyUri: Uri? = null,
    val pemKeyName: String = "",
    val corsAllowedOriginsText: String = "",
    val requireAuthForDataApi: Boolean = false,
    val basicAuthUsername: String = "",
    val basicAuthPasswordInput: String = "",
    val existingBasicAuthHash: String = "",
    val existingBasicAuthSalt: String = "",
    val allowedClientIpsText: String = "",
    val isBusy: Boolean = false,
    val errorMessage: String? = null,
    val statusMessage: String? = null
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val runtime = (application as LocalHostApplication).runtimeManager
    private val repo = runtime.repository
    private val certManager = runtime.certificateManager

    val servers: StateFlow<List<ServerInstance>> = repo.servers.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    val activeServerIds: StateFlow<Set<String>> = runtime.httpEngine.activeServerIds
    val serverErrors: StateFlow<Map<String, String>> = runtime.httpEngine.serverErrors
    val serverStats: StateFlow<Map<String, ServerRuntimeStats>> = runtime.trafficMonitor.serverStats
    val currentBytesPerSec: StateFlow<Long> = runtime.trafficMonitor.currentBytesPerSec
    val currentRequestsPerSec: StateFlow<Int> = runtime.trafficMonitor.currentRequestsPerSec
    val timelineAll: StateFlow<List<TrafficPoint>> = runtime.trafficMonitor.timelineAll
    val timelineByServer: StateFlow<Map<String, List<TrafficPoint>>> = runtime.trafficMonitor.timelineByServer
    val liveLogs: StateFlow<List<TrafficLog>> = runtime.trafficMonitor.liveLogs

    private data class SiteDataSnapshot(
        val summaries: Map<String, SiteStorageSummary> = emptyMap(),
        val uploadedFiles: List<SiteUploadedFile> = emptyList(),
        val hostedUsers: List<ServerUser> = emptyList(),
        val hostedRecords: List<ServerDataRecord> = emptyList(),
        val activeSessions: List<ServerSession> = emptyList(),
        val bfUsers: List<BabyFeedUser> = emptyList(),
        val bfData: List<BabyFeedData> = emptyList(),
        val bfSessions: List<BabyFeedSession> = emptyList(),
        val bfUserFolders: Map<String, Set<String>> = emptyMap(),
        val bfPushSubs: List<BabyFeedPushSubscription> = emptyList(),
        val bfPushEvents: List<BabyFeedPushEvent> = emptyList()
    )

    @OptIn(FlowPreview::class)
    private val siteDataSnapshot: StateFlow<SiteDataSnapshot> = combine(
        servers,
        runtime.siteDataStorage.changeVersion,
        runtime.siteDataStorage.unwritableFolders
    ) { serversList, _, _ ->
        Triple(serversList, System.currentTimeMillis(), Unit)
    }.debounce(180L).map { (serversList, _, _) ->
        val storage = runtime.siteDataStorage
        val summaries = linkedMapOf<String, SiteStorageSummary>()
        val uploadedFiles = mutableListOf<SiteUploadedFile>()
        val hostedUsers = mutableListOf<ServerUser>()
        val hostedRecords = mutableListOf<ServerDataRecord>()
        val activeSessions = mutableListOf<ServerSession>()
        val bfUsersByName = linkedMapOf<String, BabyFeedUser>()
        val bfDataByName = linkedMapOf<String, BabyFeedData>()
        val bfSessions = mutableListOf<BabyFeedSession>()
        val bfUserFolders = linkedMapOf<String, MutableSet<String>>()
        val seenFolders = hashSetOf<String>()

        for (srv in serversList) {
            val key = storage.normalizeFolderKey(srv.folderUri)
            if (key.isBlank() || !seenFolders.add(key)) continue
            summaries[key] = runCatching { storage.inspectSiteStorage(srv) }.getOrElse {
                SiteStorageSummary(
                    folderUri = srv.folderUri,
                    folderDisplayName = srv.folderDisplayName.ifBlank { srv.name },
                    totalBytes = 0L,
                    babyFeedUserCount = 0,
                    backendUserCount = 0,
                    backendRecordCount = 0,
                    uploadedFileCount = 0,
                    uploadedFilesBytes = 0L,
                    writePermissionMissing = !storage.hasWritePermission(srv)
                )
            }
            uploadedFiles += runCatching { storage.listAllUploadedFiles(srv) }.getOrDefault(emptyList())
            hostedUsers += runCatching { storage.listBackendUsers(srv) }.getOrDefault(emptyList())
            hostedRecords += runCatching { storage.listBackendRecords(srv) }.getOrDefault(emptyList())
            activeSessions += runCatching { storage.listBackendSessions(srv) }.getOrDefault(emptyList())

            runCatching { storage.listBabyFeedUsers(srv) }.getOrDefault(emptyList()).forEach { u ->
                bfUserFolders.getOrPut(u.username) { linkedSetOf() }.add(key)
                if (!bfUsersByName.containsKey(u.username)) {
                    bfUsersByName[u.username] = u
                }
            }
            runCatching { storage.listBabyFeedData(srv) }.getOrDefault(emptyList()).forEach { d ->
                bfUserFolders.getOrPut(d.username) { linkedSetOf() }.add(key)
                val existing = bfDataByName[d.username]
                if (existing == null || d.updated >= existing.updated) {
                    bfDataByName[d.username] = d
                }
            }
            bfSessions += runCatching { storage.listBabyFeedSessions(srv) }.getOrDefault(emptyList())
        }

        val bfPushSubs = runCatching { runtime.webPushManager.getAllSitePushSubs(serversList) }.getOrDefault(emptyList())
        val bfPushEvents = runCatching { runtime.webPushManager.getAllSitePushEvents(serversList) }.getOrDefault(emptyList())

        SiteDataSnapshot(
            summaries = summaries,
            uploadedFiles = uploadedFiles.sortedByDescending { it.updated },
            hostedUsers = hostedUsers.sortedByDescending { it.createdAt },
            hostedRecords = hostedRecords.sortedByDescending { it.updatedAt },
            activeSessions = activeSessions.sortedByDescending { it.createdAt },
            bfUsers = bfUsersByName.values.sortedByDescending { it.created },
            bfData = bfDataByName.values.sortedByDescending { it.updated },
            bfSessions = bfSessions.sortedByDescending { it.seen },
            bfUserFolders = bfUserFolders.mapValues { it.value.toSet() },
            bfPushSubs = bfPushSubs,
            bfPushEvents = bfPushEvents
        )
    }.flowOn(Dispatchers.IO).stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = SiteDataSnapshot()
    )

    val siteStorageSummaries: StateFlow<Map<String, SiteStorageSummary>> = siteDataSnapshot
        .map { it.summaries }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val siteUploadedFiles: StateFlow<List<SiteUploadedFile>> = siteDataSnapshot
        .map { it.uploadedFiles }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val babyFeedUserFolders: StateFlow<Map<String, Set<String>>> = siteDataSnapshot
        .map { it.bfUserFolders }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val hostedUsers: StateFlow<List<ServerUser>> = siteDataSnapshot
        .map { it.hostedUsers }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val hostedRecords: StateFlow<List<ServerDataRecord>> = siteDataSnapshot
        .map { it.hostedRecords }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val activeSessions: StateFlow<List<ServerSession>> = siteDataSnapshot
        .map { it.activeSessions }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val babyFeedUsers: StateFlow<List<BabyFeedUser>> = siteDataSnapshot
        .map { it.bfUsers }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val babyFeedData: StateFlow<List<BabyFeedData>> = siteDataSnapshot
        .map { it.bfData }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val babyFeedSessions: StateFlow<List<BabyFeedSession>> = siteDataSnapshot
        .map { it.bfSessions }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val babyFeedPushSubs: StateFlow<List<BabyFeedPushSubscription>> = siteDataSnapshot
        .map { it.bfPushSubs }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val babyFeedPushEvents: StateFlow<List<BabyFeedPushEvent>> = siteDataSnapshot
        .map { it.bfPushEvents }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun normalizeFolderKey(uri: String): String = runtime.siteDataStorage.normalizeFolderKey(uri)

    private val _selectedDashboardServerId = MutableStateFlow<String?>(null)
    val selectedDashboardServerId: StateFlow<String?> = _selectedDashboardServerId.asStateFlow()

    val activeTimeline: StateFlow<List<TrafficPoint>> = combine(
        _selectedDashboardServerId,
        timelineAll,
        timelineByServer
    ) { selectedId, all, byServer ->
        if (selectedId == null) all else byServer[selectedId] ?: all.map { it.copy(bytesPerSec = 0L, requestsPerSec = 0) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val localIpAddresses: StateFlow<List<String>> = runtime.localIpAddresses
    val mdnsStatus: StateFlow<MdnsStatus> = runtime.mdnsAdvertiser.status
    val appSettings: StateFlow<AppSettings> = runtime.settingsRepository.settings
    val backgroundLockStatus: StateFlow<BackgroundLockStatus> = FileServerForegroundService.lockStatus
    val quietScheduleState: StateFlow<QuietScheduleRuntimeState> = runtime.quietScheduleState
    val acmePublicCertState: StateFlow<AcmePublicCertState> = runtime.acmeDuckDnsManager.state

    private val _editorState = MutableStateFlow(EditorUiState())
    val editorState: StateFlow<EditorUiState> = _editorState.asStateFlow()

    private val _testResult = MutableStateFlow<TestRequestResult?>(null)
    val testResult: StateFlow<TestRequestResult?> = _testResult.asStateFlow()

    private val _isTesting = MutableStateFlow(false)
    val isTesting: StateFlow<Boolean> = _isTesting.asStateFlow()

    private val _previewEntries = MutableStateFlow<List<FolderEntry>>(emptyList())
    val previewEntries: StateFlow<List<FolderEntry>> = _previewEntries.asStateFlow()

    private val _certMetadataMap = MutableStateFlow<Map<String, CertificateMetadata>>(emptyMap())
    val certMetadataMap: StateFlow<Map<String, CertificateMetadata>> = _certMetadataMap.asStateFlow()

    private val _localCaMetadata = MutableStateFlow<CertificateMetadata?>(null)
    val localCaMetadata: StateFlow<CertificateMetadata?> = _localCaMetadata.asStateFlow()

    private val _uiMessage = MutableStateFlow<String?>(null)
    val uiMessage: StateFlow<String?> = _uiMessage.asStateFlow()

    private val _isSendingTestPush = MutableStateFlow(false)
    val isSendingTestPush: StateFlow<Boolean> = _isSendingTestPush.asStateFlow()

    private val _lastPushTestStatus = MutableStateFlow<String?>(null)
    val lastPushTestStatus: StateFlow<String?> = _lastPushTestStatus.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            _localCaMetadata.value = runCatching { certManager.inspectLocalCaMetadata() }.getOrNull()
        }
        viewModelScope.launch {
            servers.collect { list ->
                val map = withContext(Dispatchers.IO) {
                    buildMap {
                        list.forEach { srv ->
                            if (srv.sslEnabled) {
                                certManager.inspectServerCertificate(srv)?.let { put(srv.id, it) }
                            }
                        }
                    }
                }
                _certMetadataMap.value = map
            }
        }
    }

    fun refreshLocalIps() {
        runtime.refreshNetworkState()
    }

    fun selectDashboardServer(serverId: String?) {
        _selectedDashboardServerId.value = serverId
    }

    fun consumeUiMessage() {
        _uiMessage.value = null
    }

    fun clearTestResult() {
        _testResult.value = null
    }

    fun toggleServer(server: ServerInstance, enabled: Boolean) {
        viewModelScope.launch {
            runtime.toggleServer(server, enabled)
        }
    }

    fun startAllServers() {
        viewModelScope.launch {
            runtime.startAllServers()
        }
    }

    fun stopAllServers() {
        viewModelScope.launch {
            runtime.stopAllServers()
        }
    }

    fun deleteServer(serverId: String) {
        viewModelScope.launch {
            runtime.deleteServer(serverId)
            if (_selectedDashboardServerId.value == serverId) {
                _selectedDashboardServerId.value = null
            }
        }
    }

    private fun strings(): AppStrings =
        AppStringsRegistry.forLanguage(runtime.settingsRepository.current.language)

    fun createDemoServer() {
        viewModelScope.launch(Dispatchers.IO) {
            val created = runtime.createDemoServer()
            val lanIp = NetworkUtils.getPrimaryLocalIp()
            _uiMessage.value = String.format(
                Locale.US,
                strings().vmDemoCreatedFmt,
                created.name,
                lanIp,
                created.hostnames.firstOrNull().orEmpty()
            )
        }
    }

    fun ensureHttpCaCompanionServer() {
        viewModelScope.launch(Dispatchers.IO) {
            val srv = runtime.ensureHttpCaCompanionServer()
            val lanIp = NetworkUtils.getPrimaryLocalIp()
            _uiMessage.value = String.format(
                Locale.US,
                strings().vmHttpCaReadyFmt,
                lanIp,
                srv.port
            )
        }
    }

    fun clearLogs() {
        viewModelScope.launch(Dispatchers.IO) {
            runtime.trafficMonitor.clearLogs()
            repo.clearLogs()
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        runtime.settingsRepository.update { it.copy(themeMode = mode) }
    }

    fun setThemePalette(palette: AppThemePalette) {
        runtime.settingsRepository.update { it.copy(themePalette = palette) }
    }

    fun setDynamicColors(enabled: Boolean) {
        runtime.settingsRepository.update { it.copy(dynamicColors = enabled) }
    }

    fun setUiDensity(density: UiDensity) {
        runtime.settingsRepository.update { it.copy(uiDensity = density) }
    }

    fun setLanguage(language: AppLanguage) {
        runtime.settingsRepository.update { it.copy(language = language) }
        if (activeServerIds.value.isNotEmpty()) {
            val app = getApplication<Application>()
            runCatching {
                ContextCompat.startForegroundService(
                    app,
                    Intent(app, FileServerForegroundService::class.java).apply {
                        action = FileServerForegroundService.ACTION_START_OR_UPDATE
                    }
                )
            }
        }
    }

    fun updateAppSettings(transform: (AppSettings) -> AppSettings) {
        runtime.settingsRepository.update(transform)
    }

    fun setScheduledOffEnabled(enabled: Boolean) {
        runtime.settingsRepository.update { it.copy(scheduledOffEnabled = enabled) }
        val s = runtime.settingsRepository.current
        if (enabled && com.example.data.settings.QuietScheduleHelper.isInOffInterval(s)) {
            val endText = com.example.data.settings.QuietScheduleHelper.formatMinuteOfDay(s.scheduledOffEndMinute)
            _uiMessage.value = String.format(Locale.US, strings().vmQuietActiveFmt, endText)
        }
    }

    fun setScheduledOffInterval(startMinute: Int, endMinute: Int) {
        runtime.settingsRepository.update {
            it.copy(
                scheduledOffStartMinute = startMinute,
                scheduledOffEndMinute = endMinute
            )
        }
    }

    fun resumePausedFromQuietScheduleNow() {
        viewModelScope.launch {
            runtime.resumePausedFromQuietScheduleNow()
            _uiMessage.value = strings().vmQuietResumed
        }
    }

    fun resetAppSettings() {
        runtime.settingsRepository.resetToDefaults()
        _uiMessage.value = strings().vmSettingsReset
    }

    fun triggerBackgroundHealthCheckNow() {
        viewModelScope.launch(Dispatchers.IO) {
            runtime.performBackgroundHealthCheck(forceMdnsRebind = true)
            NetworkUtils.sendLanGatewayKeepAlivePulse(getApplication())
            _uiMessage.value = strings().vmHealthChecked
        }
    }

    fun sendTestWebPush() {
        if (_isSendingTestPush.value) return
        viewModelScope.launch(Dispatchers.IO) {
            _isSendingTestPush.value = true
            val st = strings()
            try {
                val outcomes = runtime.webPushManager.sendTestToAllSubscriptions()
                val summary = if (outcomes.isEmpty()) {
                    st.vmPushNoSubs
                } else {
                    val codes = outcomes.joinToString(", ") { o ->
                        when {
                            o.removedDeadSub -> "HTTP ${o.httpCode} (${st.vmPushRemoved})"
                            o.httpCode == 0 -> "HTTP 0 (${o.responseBody.take(40).ifBlank { st.vmPushNetError }})"
                            else -> "HTTP ${o.httpCode}"
                        }
                    }
                    String.format(Locale.US, st.vmPushTestSummaryFmt, outcomes.size, codes)
                }
                _lastPushTestStatus.value = summary
                _uiMessage.value = summary
            } catch (err: Throwable) {
                val msg = String.format(
                    Locale.US,
                    st.vmPushTestErrorFmt,
                    err.message ?: err.javaClass.simpleName
                )
                _lastPushTestStatus.value = msg
                _uiMessage.value = msg
            } finally {
                _isSendingTestPush.value = false
            }
        }
    }

    fun loadFolderPreview(server: ServerInstance) {
        viewModelScope.launch {
            _previewEntries.value = runtime.listFolderContents(server)
        }
    }

    fun runDiagnosticRequest(server: ServerInstance, host: String, path: String = "/") {
        viewModelScope.launch {
            _isTesting.value = true
            _testResult.value = runtime.runTestRequest(server, host, path)
            _isTesting.value = false
        }
    }

    fun regenerateCertificate(server: ServerInstance) {
        viewModelScope.launch(Dispatchers.IO) {
            val ips = listOf("127.0.0.1") + NetworkUtils.getLocalIpv4Addresses()
            val cn = server.hostnames.firstOrNull() ?: "localhost"
            val result = certManager.generateSelfSignedForServer(
                serverId = server.id,
                commonName = cn,
                hostnames = server.hostnames,
                ipAddresses = ips
            )
            repo.saveServer(
                server.copy(
                    sslEnabled = true,
                    sslMode = SslMode.SELF_SIGNED,
                    sslKeystorePath = result.keystorePath,
                    sslKeystorePassword = result.password,
                    sslSubjectCn = result.metadata.subjectCn,
                    sslFingerprintSha256 = result.metadata.sha256Fingerprint,
                    sslExpiresAt = result.metadata.validUntil
                )
            )
            _uiMessage.value = String.format(
                Locale.US,
                strings().vmCertRegeneratedFmt,
                server.hostnames.joinToString(", ")
            )
        }
    }

    fun exportCertificateFile(server: ServerInstance): File? {
        return certManager.exportPublicCertPem(server)
    }

    fun exportLocalCaFile(): File? {
        return runCatching { certManager.exportLocalCaCertFile() }.getOrNull()
    }

    fun importPkcs12ForExistingServer(server: ServerInstance, uri: Uri, password: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val st = strings()
            runCatching {
                certManager.importPkcs12FromUri(server.id, uri, password)
            }.onSuccess { res ->
                repo.saveServer(
                    server.copy(
                        sslEnabled = true,
                        sslMode = SslMode.CUSTOM_PKCS12,
                        sslKeystorePath = res.keystorePath,
                        sslKeystorePassword = res.password,
                        sslSubjectCn = res.metadata.subjectCn,
                        sslFingerprintSha256 = res.metadata.sha256Fingerprint,
                        sslExpiresAt = res.metadata.validUntil
                    )
                )
                _uiMessage.value = String.format(Locale.US, st.vmPkcs12ImportedFmt, res.metadata.subjectCn)
            }.onFailure { err ->
                _uiMessage.value = err.message ?: st.vmPkcs12Error
            }
        }
    }

    fun getDuckDnsToken(): String = runtime.acmeDuckDnsManager.getCurrentToken()

    fun resolveDefaultPublicCertServerId(list: List<ServerInstance> = servers.value): String? =
        runtime.acmeDuckDnsManager.resolveTargetHttpsServer(list)?.id

    fun setDuckDnsAutoRenewEnabled(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            runtime.acmeDuckDnsManager.setAutoRenewEnabled(enabled)
        }
    }

    fun saveDuckDnsConfiguration(
        rawSubdomain: String,
        token: String,
        tosAccepted: Boolean,
        targetServerId: String?,
        autoRenewEnabled: Boolean = runtime.acmeDuckDnsManager.state.value.autoRenewEnabled
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val strings = strings()
            val saved = runtime.acmeDuckDnsManager.saveConfiguration(
                rawSubdomain = rawSubdomain,
                token = token,
                tosAccepted = tosAccepted,
                targetServerId = targetServerId,
                autoRenewEnabled = autoRenewEnabled
            )
            saved.onSuccess { st ->
                if (st.subdomain.isNotBlank() && st.hasToken) {
                    val ipRes = runtime.acmeDuckDnsManager.updateDuckDnsIp(force = true)
                    ipRes.onSuccess { ip ->
                        _uiMessage.value = if (ip != null) {
                            String.format(Locale.US, strings.vmDuckDnsSavedWithIpFmt, st.fullDomain, ip)
                        } else {
                            String.format(Locale.US, strings.vmDuckDnsSavedDomainFmt, st.fullDomain)
                        }
                    }.onFailure { err ->
                        _uiMessage.value = err.message ?: strings.vmDuckDnsError
                    }
                } else {
                    _uiMessage.value = strings.vmDuckDnsSaved
                }
            }.onFailure { err ->
                _uiMessage.value = err.message ?: strings.vmDuckDnsInvalid
            }
        }
    }

    fun requestPublicCertificateNow(
        rawSubdomain: String,
        token: String,
        tosAccepted: Boolean,
        targetServerId: String?,
        autoRenewEnabled: Boolean = runtime.acmeDuckDnsManager.state.value.autoRenewEnabled
    ) {
        if (acmePublicCertState.value.isRequesting) return
        viewModelScope.launch(Dispatchers.IO) {
            val st = strings()
            val saved = runtime.acmeDuckDnsManager.saveConfiguration(
                rawSubdomain = rawSubdomain,
                token = token,
                tosAccepted = tosAccepted,
                targetServerId = targetServerId,
                autoRenewEnabled = autoRenewEnabled
            )
            if (saved.isFailure) {
                _uiMessage.value = saved.exceptionOrNull()?.message ?: st.vmDuckDnsInvalid
                return@launch
            }
            val allServers = repo.getAllServers()
            val target = runtime.acmeDuckDnsManager.resolveTargetHttpsServer(allServers, targetServerId)
            if (target == null) {
                _uiMessage.value = st.vmHttpsInstanceRequired
                return@launch
            }
            val result = runtime.acmeDuckDnsManager.requestCertificateNow(target)
            result.onSuccess {
                val fqdn = runtime.acmeDuckDnsManager.state.value.fullDomain
                val portSuffix = if (target.port == 443) "" else ":${target.port}"
                _uiMessage.value = String.format(Locale.US, st.vmPublicCertActiveFmt, fqdn, portSuffix)
            }.onFailure { err ->
                _uiMessage.value = err.message ?: st.vmPublicCertFailed
            }
        }
    }

    // --- Editor Operations ---

    fun prepareEditorForNew() {
        val currentServers = servers.value
        val usedHttpPorts = currentServers.filter { !it.sslEnabled }.map { it.port }.toSet()
        val nextPort = if (8080 !in usedHttpPorts) 8080 else (currentServers.maxOf { it.port } + 1)
        val idx = currentServers.size + 1
        val st = strings()
        _editorState.value = EditorUiState(
            isEditing = false,
            serverId = UUID.randomUUID().toString(),
            name = if (idx == 1) st.vmEdDefaultPortalName else String.format(Locale.US, st.vmEdDefaultServerNameFmt, idx),
            portText = nextPort.toString(),
            hostnames = if (idx == 1) listOf("web.local") else listOf("web$idx.local")
        )
    }

    fun prepareEditorForExisting(serverId: String) {
        viewModelScope.launch {
            val existing = repo.getServerById(serverId) ?: return@launch
            val writeMissing = withContext(Dispatchers.IO) {
                !runtime.siteDataStorage.hasWritePermission(existing)
            }
            _editorState.value = EditorUiState(
                isEditing = true,
                serverId = existing.id,
                name = existing.name,
                folderUri = existing.folderUri,
                folderDisplayName = existing.folderDisplayName,
                folderSourceType = existing.folderSourceType,
                folderWritePermissionMissing = writeMissing,
                portText = existing.port.toString(),
                hostnames = existing.hostnames,
                sslEnabled = existing.sslEnabled,
                sslMode = if (existing.sslMode == SslMode.NONE) SslMode.SELF_SIGNED else existing.sslMode,
                sslKeystorePath = existing.sslKeystorePath,
                sslKeystorePassword = existing.sslKeystorePassword,
                sslSubjectCn = existing.sslSubjectCn,
                sslFingerprintSha256 = existing.sslFingerprintSha256,
                sslExpiresAt = existing.sslExpiresAt,
                autoIndex = existing.autoIndex,
                directoryListing = existing.directoryListing,
                corsEnabled = existing.corsEnabled,
                mdnsEnabled = existing.mdnsEnabled,
                backendApiEnabled = existing.backendApiEnabled,
                pythonEnabled = existing.pythonEnabled,
                babyFeedApiEnabled = existing.babyFeedApiEnabled,
                spaFallback = existing.spaFallback,
                httpRedirectHttps = existing.httpRedirectHttps,
                autoStartOnBoot = existing.autoStartOnBoot,
                isEnabledOnSave = existing.isEnabled,
                corsAllowedOriginsText = existing.corsAllowedOrigins.joinToString(", "),
                requireAuthForDataApi = existing.requireAuthForDataApi,
                basicAuthUsername = existing.basicAuthUsername,
                basicAuthPasswordInput = "",
                existingBasicAuthHash = existing.basicAuthPasswordHash,
                existingBasicAuthSalt = existing.basicAuthSalt,
                allowedClientIpsText = existing.allowedClientIps.joinToString(", ")
            )
        }
    }

    // --- Hosted Storage & Logins Operations (backed by <site>/localhost-data/) ---

    private suspend fun resolveServerByIdOrFirst(serverId: String?): ServerInstance? {
        val all = repo.getAllServers()
        return serverId?.let { id -> all.firstOrNull { it.id == id } } ?: all.firstOrNull()
    }

    fun createHostedUser(
        serverId: String,
        username: String,
        password: String,
        displayName: String,
        role: String = "user"
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val st = strings()
            val srv = resolveServerByIdOrFirst(serverId)
            if (srv == null) {
                _uiMessage.value = st.vmAccountError
                return@launch
            }
            runtime.createOrUpdateSiteBackendUser(
                server = srv,
                rawUsername = username,
                password = password,
                displayName = displayName,
                role = role,
                overwriteIfExists = false
            ).onSuccess {
                _uiMessage.value = String.format(Locale.US, st.vmAccountSavedFmt, it.username)
            }.onFailure { err ->
                _uiMessage.value = err.message ?: st.vmAccountError
            }
        }
    }

    fun deleteHostedUser(serverId: String, username: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val st = strings()
            val srv = resolveServerByIdOrFirst(serverId) ?: return@launch
            runCatching {
                runtime.deleteSiteBackendUser(srv, username)
            }.onSuccess {
                _uiMessage.value = String.format(Locale.US, st.vmAccountRemovedFmt, username)
            }.onFailure { err ->
                _uiMessage.value = err.message ?: st.vmAccountError
            }
        }
    }

    fun saveHostedRecord(
        serverId: String,
        collection: String,
        recordKey: String?,
        payloadJson: String
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val st = strings()
            val cleanCol = collection.trim().ifBlank { "default" }
            val cleanPayload = payloadJson.trim().ifBlank { "{}" }
            val isValidJson = (cleanPayload.startsWith("{") && runCatching { JSONObject(cleanPayload) }.isSuccess) ||
                (cleanPayload.startsWith("[") && runCatching { JSONArray(cleanPayload) }.isSuccess)
            if (!isValidJson) {
                _uiMessage.value = st.vmInvalidJsonMsg
                return@launch
            }
            val srv = resolveServerByIdOrFirst(serverId)
            if (srv == null) {
                _uiMessage.value = st.vmRecordSaveError
                return@launch
            }
            runCatching {
                runtime.upsertSiteBackendRecord(
                    server = srv,
                    collection = cleanCol,
                    recordKey = recordKey?.trim()?.takeIf { it.isNotBlank() },
                    payloadJson = cleanPayload,
                    ownerUsername = "admin"
                )
            }.onSuccess { saved ->
                _uiMessage.value = String.format(Locale.US, st.vmRecordSavedFmt, saved.collection, saved.recordKey)
            }.onFailure { err ->
                _uiMessage.value = err.message ?: st.vmRecordSaveError
            }
        }
    }

    fun deleteHostedRecord(serverId: String, collection: String, recordKey: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val st = strings()
            val srv = resolveServerByIdOrFirst(serverId) ?: return@launch
            runCatching {
                runtime.deleteSiteBackendRecord(srv, collection, recordKey)
            }.onSuccess {
                _uiMessage.value = String.format(Locale.US, st.vmRecordDeletedFmt, recordKey)
            }.onFailure { err ->
                _uiMessage.value = err.message ?: st.vmRecordSaveError
            }
        }
    }

    fun deleteBabyFeedData(username: String, targetServerId: String? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            val st = strings()
            val targets = resolveDistinctBabyFeedSites(targetServerId)
            runCatching {
                targets.forEach { srv -> runtime.deleteSiteBabyFeedData(srv, username) }
            }.onSuccess {
                _uiMessage.value = String.format(Locale.US, st.vmBfDataDeletedFmt, username)
            }.onFailure { err ->
                _uiMessage.value = err.message ?: st.vmBfAccountError
            }
        }
    }

    fun deleteBabyFeedUser(username: String, targetServerId: String? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            val st = strings()
            val targets = resolveDistinctBabyFeedSites(targetServerId)
            runCatching {
                targets.forEach { srv -> runtime.deleteSiteBabyFeedUser(srv, username) }
            }.onSuccess {
                _uiMessage.value = String.format(Locale.US, st.vmBfAccountRemovedFmt, username)
            }.onFailure { err ->
                _uiMessage.value = err.message ?: st.vmBfAccountError
            }
        }
    }

    fun createOrUpdateBabyFeedUser(
        username: String,
        password: String,
        overwrite: Boolean = false,
        targetServerId: String? = null
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val st = strings()
            val all = repo.getAllServers()
            val target = targetServerId?.let { id -> all.firstOrNull { it.id == id } }
                ?: all.firstOrNull { it.babyFeedApiEnabled }
                ?: all.firstOrNull()
            if (target == null) {
                _uiMessage.value = st.vmBfAccountError
                return@launch
            }
            val sitesToUpdate = if (overwrite) {
                val matching = all.distinctBy { runtime.siteDataStorage.normalizeFolderKey(it.folderUri) }
                    .filter { srv ->
                        runCatching {
                            runtime.siteDataStorage.listBabyFeedUsers(srv)
                                .any { it.username.equals(username.trim(), ignoreCase = true) }
                        }.getOrDefault(false)
                    }
                matching.ifEmpty { listOf(target) }
            } else {
                listOf(target)
            }

            var lastResult: Result<BabyFeedUser>? = null
            for (srv in sitesToUpdate) {
                val res = runtime.createOrUpdateSiteBabyFeedUser(srv, username, password, overwriteIfExists = overwrite)
                lastResult = res
                if (res.isFailure) break
            }
            lastResult?.onSuccess {
                _uiMessage.value = if (overwrite) {
                    String.format(Locale.US, st.vmBfPassUpdatedFmt, it.username)
                } else {
                    String.format(Locale.US, st.vmBfAccountCreatedFmt, it.username)
                }
            }?.onFailure { err ->
                _uiMessage.value = err.message ?: st.vmBfAccountError
            }
        }
    }

    fun resetHostedUserPassword(serverId: String, username: String, displayName: String, role: String, newPassword: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val st = strings()
            val srv = resolveServerByIdOrFirst(serverId)
            if (srv == null) {
                _uiMessage.value = st.vmPassUpdateError
                return@launch
            }
            runtime.createOrUpdateSiteBackendUser(
                server = srv,
                rawUsername = username,
                password = newPassword,
                displayName = displayName,
                role = role,
                overwriteIfExists = true
            ).onSuccess {
                _uiMessage.value = String.format(Locale.US, st.vmPassUpdatedFmt, it.username)
            }.onFailure { err ->
                _uiMessage.value = err.message ?: st.vmPassUpdateError
            }
        }
    }

    fun updateBabyFeedData(username: String, rawJson: String, targetServerId: String? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            val st = strings()
            val all = repo.getAllServers()
            val target = targetServerId?.let { id -> all.firstOrNull { it.id == id } }
                ?: all.distinctBy { runtime.siteDataStorage.normalizeFolderKey(it.folderUri) }
                    .firstOrNull { srv ->
                        runCatching {
                            runtime.siteDataStorage.listBabyFeedUsers(srv)
                                .any { it.username.equals(username.trim(), ignoreCase = true) }
                        }.getOrDefault(false)
                    }
                ?: all.firstOrNull { it.babyFeedApiEnabled }
                ?: all.firstOrNull()
            if (target == null) {
                _uiMessage.value = st.vmBfInvalidJson
                return@launch
            }
            runtime.updateSiteBabyFeedData(target, username, rawJson)
                .onSuccess {
                    _uiMessage.value = String.format(Locale.US, st.vmBfDataSavedFmt, it.username, it.rev)
                }
                .onFailure { err ->
                    _uiMessage.value = err.message ?: st.vmBfInvalidJson
                }
        }
    }

    fun deleteSiteUploadedFile(siteFolderUri: String, owner: String, relativeName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val st = strings()
            val targetKey = runtime.siteDataStorage.normalizeFolderKey(siteFolderUri)
            val srv = repo.getAllServers().firstOrNull {
                runtime.siteDataStorage.normalizeFolderKey(it.folderUri) == targetKey
            } ?: return@launch
            runCatching {
                runtime.deleteSiteUploadedFile(srv, owner, relativeName)
            }.onSuccess {
                _uiMessage.value = String.format(Locale.US, st.vmFileDeletedFmt, relativeName)
            }.onFailure { err ->
                _uiMessage.value = err.message ?: st.vmRecordSaveError
            }
        }
    }

    private suspend fun resolveDistinctBabyFeedSites(targetServerId: String?): List<ServerInstance> {
        val all = repo.getAllServers()
        if (targetServerId != null) {
            val match = all.firstOrNull { it.id == targetServerId }
            if (match != null) return listOf(match)
        }
        return all.distinctBy { runtime.siteDataStorage.normalizeFolderKey(it.folderUri) }
    }

    fun exportBackupToUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val st = strings()
            runCatching {
                val json = runtime.exportAllSitesBackupJson()
                getApplication<Application>().contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(json.toByteArray(Charsets.UTF_8))
                } ?: throw IllegalStateException(st.vmBackupExportOpenErr)
            }.onSuccess {
                _uiMessage.value = st.vmBackupExportOk
            }.onFailure { err ->
                _uiMessage.value = err.message ?: st.vmBackupExportErr
            }
        }
    }

    fun importBackupFromUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val st = strings()
            runCatching {
                val raw = getApplication<Application>().contentResolver.openInputStream(uri)?.use { inp ->
                    inp.readBytes().toString(Charsets.UTF_8)
                } ?: throw IllegalStateException(st.vmBackupImportReadErr)
                runtime.importAllSitesBackupJson(raw).getOrThrow()
            }.onSuccess { sum ->
                val users = sum.hostedUsersImported + sum.babyFeedUsersImported
                val records = sum.hostedRecordsImported + sum.babyFeedDataImported
                _uiMessage.value = String.format(Locale.US, st.vmBackupImportOkFmt, users, records)
            }.onFailure { err ->
                _uiMessage.value = err.message ?: st.vmBackupImportErr
            }
        }
    }

    fun exportTrafficLogsToUri(uri: Uri, logs: List<TrafficLog>) {
        viewModelScope.launch(Dispatchers.IO) {
            val st = strings()
            runCatching {
                val arr = JSONArray()
                logs.forEach { l ->
                    arr.put(
                        JSONObject()
                            .put("timestamp", l.timestamp)
                            .put("serverId", l.serverId)
                            .put("serverName", l.serverName)
                            .put("method", l.method)
                            .put("host", l.host)
                            .put("path", l.path)
                            .put("statusCode", l.statusCode)
                            .put("bytesSent", l.bytesSent)
                            .put("durationMs", l.durationMs)
                            .put("clientIp", l.clientIp)
                            .put("isHttps", l.isHttps)
                            .put("sniHost", l.sniHost ?: JSONObject.NULL)
                            .put("mimeType", l.mimeType)
                            .put("userAgent", l.userAgent)
                    )
                }
                val root = JSONObject()
                    .put("exportedAt", System.currentTimeMillis())
                    .put("count", logs.size)
                    .put("logs", arr)
                getApplication<Application>().contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(root.toString(2).toByteArray(Charsets.UTF_8))
                } ?: throw IllegalStateException(st.vmLogsExportSaveErr)
            }.onSuccess {
                _uiMessage.value = String.format(Locale.US, st.vmLogsExportOkFmt, logs.size)
            }.onFailure { err ->
                _uiMessage.value = err.message ?: st.vmLogsExportErr
            }
        }
    }

    fun updateEditorName(value: String) {
        _editorState.update { it.copy(name = value, errorMessage = null) }
    }

    fun updateEditorPort(value: String) {
        val digitsOnly = value.filter { it.isDigit() }.take(5)
        _editorState.update { it.copy(portText = digitsOnly, errorMessage = null) }
    }

    fun updateEditorHostInput(value: String) {
        _editorState.update { it.copy(hostInput = value, errorMessage = null) }
    }

    fun addEditorHost(rawHost: String? = null) {
        val candidate = (rawHost ?: _editorState.value.hostInput)
            .trim()
            .lowercase()
            .removePrefix("http://")
            .removePrefix("https://")
            .substringBefore("/")
            .substringBefore(":")

        if (candidate.isBlank()) return
        val normalized = if (!candidate.contains(".")) "$candidate.local" else candidate
        val current = _editorState.value.hostnames
        if (current.any { it.equals(normalized, ignoreCase = true) }) {
            _editorState.update { it.copy(hostInput = "") }
            return
        }
        _editorState.update {
            it.copy(
                hostnames = current + normalized,
                hostInput = "",
                errorMessage = null
            )
        }
    }

    fun removeEditorHost(host: String) {
        _editorState.update {
            it.copy(hostnames = it.hostnames.filterNot { item -> item == host })
        }
    }

    fun onFolderPickedFromSaf(treeUri: Uri) {
        val app = getApplication<Application>()
        val rwGranted = runCatching {
            app.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
            true
        }.getOrElse {
            runCatching {
                app.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            false
        }
        val uriString = treeUri.toString()
        if (rwGranted) {
            runtime.siteDataStorage.markFolderWritable(uriString)
        }
        val hasWrite = rwGranted || runtime.siteDataStorage.hasWritePermission(uriString, FolderSourceType.SAF_TREE)
        val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: ""
        val display = docId.substringAfterLast(':').substringAfterLast('/').ifBlank {
            treeUri.lastPathSegment ?: strings().vmFolderSelectedDefault
        }
        _editorState.update {
            it.copy(
                folderUri = uriString,
                folderDisplayName = display,
                folderSourceType = FolderSourceType.SAF_TREE,
                folderWritePermissionMissing = !hasWrite,
                errorMessage = null
            )
        }
    }

    fun regrantFolderWritePermission(server: ServerInstance, treeUri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            val st = strings()
            val rwGranted = runCatching {
                app.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
                true
            }.getOrElse {
                runCatching {
                    app.contentResolver.takePersistableUriPermission(
                        treeUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                false
            }
            val newUri = treeUri.toString()
            if (rwGranted) {
                runtime.siteDataStorage.markFolderWritable(server.folderUri)
                runtime.siteDataStorage.markFolderWritable(newUri)
            }
            val hasWrite = rwGranted || runtime.siteDataStorage.hasWritePermission(newUri, FolderSourceType.SAF_TREE)
            val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: ""
            val display = docId.substringAfterLast(':').substringAfterLast('/').ifBlank {
                treeUri.lastPathSegment ?: server.folderDisplayName.ifBlank { st.vmFolderSelectedDefault }
            }
            if (hasWrite) {
                val oldKey = runtime.siteDataStorage.normalizeFolderKey(server.folderUri)
                val all = repo.getAllServers()
                val targets = all.filter { runtime.siteDataStorage.normalizeFolderKey(it.folderUri) == oldKey }
                    .ifEmpty { listOf(server) }
                targets.forEach { srv ->
                    repo.saveServer(
                        srv.copy(
                            folderUri = newUri,
                            folderDisplayName = display,
                            folderSourceType = FolderSourceType.SAF_TREE
                        )
                    )
                }
                runtime.webPushManager.clearCachedKeyForFolder(server.folderUri)
                runtime.webPushManager.clearCachedKeyForFolder(newUri)
                runtime.migrateConfiguredSites(repo.getAllServers())
                _uiMessage.value = String.format(Locale.US, st.vmFolderWriteGrantedFmt, display)
            } else {
                runtime.siteDataStorage.markFolderUnwritable(server.folderUri)
                _uiMessage.value = st.vmFolderStillReadOnly
            }
        }
    }

    fun assignDemoFolderInEditor() {
        val st = _editorState.value
        val slug = st.serverId.take(8)
        val primaryHost = st.hostnames.firstOrNull() ?: "web.local"
        val title = st.name.ifBlank { "Servidor Local" }
        val dir = repo.provisionDemoFolder(
            folderSlug = "site_$slug",
            title = title,
            hostHint = primaryHost
        )
        _editorState.update {
            it.copy(
                folderUri = dir.absolutePath,
                folderDisplayName = dir.name,
                folderSourceType = FolderSourceType.LOCAL_DIR,
                folderWritePermissionMissing = false,
                errorMessage = null,
                statusMessage = "Pasta demo criada com index.html, style.css, api-status.json e hello.py"
            )
        }
    }

    fun updateEditorSslEnabled(enabled: Boolean) {
        _editorState.update { state ->
            val updatedPort = when {
                enabled && state.portText in setOf("", "80", "8080") -> "8443"
                !enabled && state.portText in setOf("8443", "443") -> "8080"
                else -> state.portText
            }
            state.copy(
                sslEnabled = enabled,
                portText = updatedPort,
                sslMode = if (enabled && state.sslMode == SslMode.NONE) SslMode.SELF_SIGNED else state.sslMode,
                errorMessage = null
            )
        }
    }

    fun updateEditorSslMode(mode: SslMode) {
        _editorState.update { it.copy(sslMode = mode, errorMessage = null, statusMessage = null) }
    }

    fun updateEditorKeystorePassword(password: String) {
        _editorState.update { it.copy(sslKeystorePassword = password, errorMessage = null) }
    }

    fun importPkcs12InEditor(uri: Uri) {
        val st = _editorState.value
        val strings = strings()
        viewModelScope.launch(Dispatchers.IO) {
            _editorState.update { it.copy(isBusy = true, errorMessage = null, statusMessage = null) }
            runCatching {
                certManager.importPkcs12FromUri(st.serverId, uri, st.sslKeystorePassword)
            }.onSuccess { res ->
                _editorState.update {
                    it.copy(
                        isBusy = false,
                        sslEnabled = true,
                        sslMode = SslMode.CUSTOM_PKCS12,
                        sslKeystorePath = res.keystorePath,
                        sslSubjectCn = res.metadata.subjectCn,
                        sslFingerprintSha256 = res.metadata.sha256Fingerprint,
                        sslExpiresAt = res.metadata.validUntil,
                        statusMessage = String.format(Locale.US, strings.vmEdStatusP12OkFmt, res.metadata.subjectCn)
                    )
                }
            }.onFailure { err ->
                _editorState.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = err.message ?: strings.vmEdErrP12
                    )
                }
            }
        }
    }

    fun setPemCertUri(uri: Uri) {
        _editorState.update {
            it.copy(pemCertUri = uri, pemCertName = uri.lastPathSegment ?: "certificado.crt", errorMessage = null)
        }
    }

    fun setPemKeyUri(uri: Uri) {
        _editorState.update {
            it.copy(pemKeyUri = uri, pemKeyName = uri.lastPathSegment ?: "chave.key", errorMessage = null)
        }
    }

    fun importPemPairInEditor() {
        val st = _editorState.value
        val cUri = st.pemCertUri ?: return
        val kUri = st.pemKeyUri ?: return
        val strings = strings()
        viewModelScope.launch(Dispatchers.IO) {
            _editorState.update { it.copy(isBusy = true, errorMessage = null, statusMessage = null) }
            runCatching {
                certManager.importPemFromUris(st.serverId, cUri, kUri)
            }.onSuccess { res ->
                _editorState.update {
                    it.copy(
                        isBusy = false,
                        sslEnabled = true,
                        sslMode = SslMode.CUSTOM_PEM,
                        sslKeystorePath = res.keystorePath,
                        sslKeystorePassword = res.password,
                        sslSubjectCn = res.metadata.subjectCn,
                        sslFingerprintSha256 = res.metadata.sha256Fingerprint,
                        sslExpiresAt = res.metadata.validUntil,
                        statusMessage = String.format(Locale.US, strings.vmEdStatusPemOkFmt, res.metadata.subjectCn)
                    )
                }
            }.onFailure { err ->
                _editorState.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = err.message ?: strings.vmEdErrPem
                    )
                }
            }
        }
    }

    fun updateEditorOptions(
        autoIndex: Boolean? = null,
        directoryListing: Boolean? = null,
        corsEnabled: Boolean? = null,
        mdnsEnabled: Boolean? = null,
        backendApiEnabled: Boolean? = null,
        pythonEnabled: Boolean? = null,
        babyFeedApiEnabled: Boolean? = null,
        spaFallback: Boolean? = null,
        httpRedirectHttps: Boolean? = null,
        autoStartOnBoot: Boolean? = null,
        isEnabledOnSave: Boolean? = null,
        requireAuthForDataApi: Boolean? = null
    ) {
        _editorState.update {
            it.copy(
                autoIndex = autoIndex ?: it.autoIndex,
                directoryListing = directoryListing ?: it.directoryListing,
                corsEnabled = corsEnabled ?: it.corsEnabled,
                mdnsEnabled = mdnsEnabled ?: it.mdnsEnabled,
                backendApiEnabled = backendApiEnabled ?: it.backendApiEnabled,
                pythonEnabled = pythonEnabled ?: it.pythonEnabled,
                babyFeedApiEnabled = babyFeedApiEnabled ?: it.babyFeedApiEnabled,
                spaFallback = spaFallback ?: it.spaFallback,
                httpRedirectHttps = httpRedirectHttps ?: it.httpRedirectHttps,
                autoStartOnBoot = autoStartOnBoot ?: it.autoStartOnBoot,
                isEnabledOnSave = isEnabledOnSave ?: it.isEnabledOnSave,
                requireAuthForDataApi = requireAuthForDataApi ?: it.requireAuthForDataApi
            )
        }
    }

    fun updateEditorSecurityFields(
        corsAllowedOriginsText: String? = null,
        basicAuthUsername: String? = null,
        basicAuthPasswordInput: String? = null,
        allowedClientIpsText: String? = null
    ) {
        _editorState.update {
            it.copy(
                corsAllowedOriginsText = corsAllowedOriginsText ?: it.corsAllowedOriginsText,
                basicAuthUsername = basicAuthUsername ?: it.basicAuthUsername,
                basicAuthPasswordInput = basicAuthPasswordInput ?: it.basicAuthPasswordInput,
                allowedClientIpsText = allowedClientIpsText ?: it.allowedClientIpsText,
                errorMessage = null
            )
        }
    }

    fun clearEditorBasicAuth() {
        _editorState.update {
            it.copy(
                basicAuthUsername = "",
                basicAuthPasswordInput = "",
                existingBasicAuthHash = "",
                existingBasicAuthSalt = ""
            )
        }
    }

    fun saveEditorServer(onSaved: () -> Unit) {
        val st = _editorState.value
        if (st.isBusy) return
        val strings = strings()
        val cleanName = st.name.trim()
        val port = if (st.portText.isBlank()) {
            if (st.sslEnabled) 443 else 80
        } else {
            st.portText.toIntOrNull()
        }
        if (cleanName.isBlank()) {
            _editorState.update { it.copy(errorMessage = strings.vmEdErrMissingName) }
            return
        }
        if (st.folderUri.isBlank()) {
            _editorState.update { it.copy(errorMessage = strings.vmEdErrMissingFolder) }
            return
        }
        if (port == null || port !in 1..65535) {
            _editorState.update {
                it.copy(errorMessage = strings.vmEdErrInvalidPort)
            }
            return
        }
        val hosts = st.hostnames.ifEmpty { listOf("web.local") }

        _editorState.update { it.copy(isBusy = true, errorMessage = null) }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                var ksPath = st.sslKeystorePath
                var ksPass = st.sslKeystorePassword
                var subjectCn = st.sslSubjectCn
                var fingerprint = st.sslFingerprintSha256
                var expiresAt = st.sslExpiresAt
                val effectiveSslMode = if (!st.sslEnabled) SslMode.NONE else st.sslMode

                if (st.sslEnabled && effectiveSslMode == SslMode.SELF_SIGNED) {
                    val ips = listOf("127.0.0.1") + NetworkUtils.getLocalIpv4Addresses()
                    val generated = certManager.generateSelfSignedForServer(
                        serverId = st.serverId,
                        commonName = hosts.first(),
                        hostnames = hosts,
                        ipAddresses = ips
                    )
                    ksPath = generated.keystorePath
                    ksPass = generated.password
                    subjectCn = generated.metadata.subjectCn
                    fingerprint = generated.metadata.sha256Fingerprint
                    expiresAt = generated.metadata.validUntil
                } else if (st.sslEnabled && (ksPath.isNullOrBlank() || !File(ksPath).exists())) {
                    throw IllegalStateException(strings.vmEdErrImportCert)
                }

                val parsedOrigins = st.corsAllowedOriginsText
                    .split(',', '\n', ';')
                    .map { it.trim().trimEnd('/') }
                    .filter { it.isNotBlank() }
                    .distinct()
                val parsedAllowedIps = st.allowedClientIpsText
                    .split(',', '\n', ';')
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                    .distinct()
                val cleanBasicUser = st.basicAuthUsername.trim()
                val (finalBasicHash, finalBasicSalt) = when {
                    cleanBasicUser.isBlank() -> "" to ""
                    st.basicAuthPasswordInput.isNotBlank() -> {
                        val salt = com.example.security.PasswordHasher.generateSalt()
                        val hash = com.example.security.PasswordHasher.hashPassword(st.basicAuthPasswordInput, salt)
                        hash to salt
                    }
                    else -> st.existingBasicAuthHash to st.existingBasicAuthSalt
                }

                val instance = ServerInstance(
                    id = st.serverId,
                    name = cleanName,
                    folderUri = st.folderUri,
                    folderDisplayName = st.folderDisplayName,
                    folderSourceType = st.folderSourceType,
                    port = port,
                    hostnames = hosts,
                    sslEnabled = st.sslEnabled,
                    sslMode = effectiveSslMode,
                    sslKeystorePath = ksPath,
                    sslKeystorePassword = ksPass,
                    sslSubjectCn = subjectCn,
                    sslFingerprintSha256 = fingerprint,
                    sslExpiresAt = expiresAt,
                    autoIndex = st.autoIndex,
                    directoryListing = st.directoryListing,
                    corsEnabled = st.corsEnabled,
                    mdnsEnabled = st.mdnsEnabled,
                    backendApiEnabled = st.backendApiEnabled,
                    pythonEnabled = st.pythonEnabled,
                    babyFeedApiEnabled = st.babyFeedApiEnabled,
                    spaFallback = st.spaFallback,
                    httpRedirectHttps = st.httpRedirectHttps,
                    autoStartOnBoot = st.autoStartOnBoot,
                    isEnabled = st.isEnabledOnSave,
                    corsAllowedOrigins = parsedOrigins,
                    requireAuthForDataApi = st.requireAuthForDataApi,
                    basicAuthUsername = cleanBasicUser,
                    basicAuthPasswordHash = finalBasicHash,
                    basicAuthSalt = finalBasicSalt,
                    allowedClientIps = parsedAllowedIps
                )
                repo.saveServer(instance)
            }.onSuccess {
                _editorState.update { it.copy(isBusy = false) }
                withContext(Dispatchers.Main) {
                    onSaved()
                }
            }.onFailure { err ->
                _editorState.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = err.message ?: strings.vmEdErrSaveGeneric
                    )
                }
            }
        }
    }
}
