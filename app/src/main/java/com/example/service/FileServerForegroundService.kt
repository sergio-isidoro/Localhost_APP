package com.example.service

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.LocalHostApplication
import com.example.MainActivity
import com.example.R
import com.example.data.settings.AppLanguage
import com.example.data.settings.AppSettings
import com.example.data.settings.QuietScheduleHelper
import com.example.server.NetworkUtils
import com.example.ui.i18n.AppStringsRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class BackgroundLockStatus(
    val serviceRunning: Boolean = false,
    val wakeLockHeld: Boolean = false,
    val wifiLockHeld: Boolean = false,
    val multicastLockHeld: Boolean = false,
    val exactAlarmScheduled: Boolean = false,
    val lastHealthCheckAt: Long = 0L,
    val recoveryCount: Int = 0
)

class FileServerForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLockHighPerf: WifiManager.WifiLock? = null
    private var wifiLockLowLatency: WifiManager.WifiLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var wifiPinCallback: ConnectivityManager.NetworkCallback? = null
    private var watchdogJob: Job? = null
    private var pushSchedulerJob: Job? = null
    private var trafficObserverJob: Job? = null
    private var acmeMaintenanceJob: Job? = null
    private var lastAcmePeriodicMs: Long = 0L
    private var recoveryCounter: Int = 0
    private var receiverRegistered: Boolean = false
    private var alarmScheduled: Boolean = false
    private var stoppedExplicitlyByUser: Boolean = false
    private var lastNotificationPushMs: Long = 0L
    private var lastShownBytesPerSec: Long = -1L
    private var lastShownTotalBytes: Long = -1L
    private var lastShownRequests: Long = -1L
    private val mainHandler = Handler(Looper.getMainLooper())

    private val systemStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            if (action == Intent.ACTION_SCREEN_OFF ||
                action == Intent.ACTION_SCREEN_ON ||
                action == Intent.ACTION_USER_PRESENT ||
                action == PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED ||
                action == PowerManager.ACTION_POWER_SAVE_MODE_CHANGED ||
                action == WifiManager.WIFI_STATE_CHANGED_ACTION ||
                action == "android.net.conn.CONNECTIVITY_CHANGE"
            ) {
                val forceRebind = action == Intent.ACTION_SCREEN_OFF ||
                    action == WifiManager.WIFI_STATE_CHANGED_ACTION ||
                    action == "android.net.conn.CONNECTIVITY_CHANGE" ||
                    action == PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED
                val needsDelayedFollowUp = action == Intent.ACTION_SCREEN_OFF ||
                    action == PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED
                val pendingResult = goAsync()
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                val transitionLock = runCatching {
                    pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LocalHost:ScreenTransition")?.apply {
                        setReferenceCounted(false)
                        acquire(9_000L)
                    }
                }.getOrNull()
                scope.launch {
                    try {
                        val app = application as? LocalHostApplication ?: return@launch
                        val settings = app.runtimeManager.settingsRepository.current
                        acquireLocks(settings.maxBackgroundPerformance)
                        val recovered = runCatching {
                            app.runtimeManager.performBackgroundHealthCheck(forceMdnsRebind = forceRebind)
                        }.getOrDefault(false)
                        if (recovered) recoveryCounter++
                        NetworkUtils.sendLanGatewayKeepAlivePulse(this@FileServerForegroundService)
                        if (settings.aggressiveKeepAliveAlarm) {
                            scheduleNextKeepAliveAlarm(settings.keepAliveWatchdogSeconds)
                        }
                        publishLockState(running = true)
                        refreshNotificationNow()

                        if (needsDelayedFollowUp) {
                            // WLAN power-save / multicast filtering often engages 1–2.5s after SCREEN_OFF
                            delay(2_500L)
                            val postSettings = app.runtimeManager.settingsRepository.current
                            acquireLocks(postSettings.maxBackgroundPerformance)
                            val postRecovered = runCatching {
                                app.runtimeManager.performBackgroundHealthCheck(forceMdnsRebind = true)
                            }.getOrDefault(false)
                            if (postRecovered) recoveryCounter++
                            NetworkUtils.sendLanGatewayKeepAlivePulse(this@FileServerForegroundService)
                            publishLockState(running = true)
                            refreshNotificationNow()
                        }
                    } finally {
                        runCatching {
                            if (transitionLock?.isHeld == true) transitionLock.release()
                        }
                        runCatching { pendingResult?.finish() }
                    }
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        registerSystemStateReceiver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as? LocalHostApplication

        when (intent?.action) {
            ACTION_STOP_ALL -> {
                stoppedExplicitlyByUser = true
                setActiveServersExpected(this, false)
                app?.runtimeManager?.stopAllServersAsync()
                cancelKeepAliveAlarm()
                watchdogJob?.cancel()
                watchdogJob = null
                pushSchedulerJob?.cancel()
                pushSchedulerJob = null
                trafficObserverJob?.cancel()
                trafficObserverJob = null
                acmeMaintenanceJob?.cancel()
                acmeMaintenanceJob = null
                releaseWifiNetworkPin()
                releaseLocks()
                publishLockState(running = false)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_COPY_LINK -> {
                val activeInstances = app?.runtimeManager?.httpEngine?.getActiveInstances().orEmpty()
                val ips = app?.runtimeManager?.localIpAddresses?.value ?: NetworkUtils.getLocalIpv4Addresses()
                val url = NotificationContentFormatter.buildOrderedOnlineUrls(activeInstances, ips).firstOrNull()
                if (url != null) {
                    val strings = AppStringsRegistry.forLanguage(
                        app?.runtimeManager?.settingsRepository?.current?.language ?: AppLanguage.PT
                    )
                    mainHandler.post {
                        runCatching {
                            val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cb.setPrimaryClip(ClipData.newPlainText("LocalHost URL", url))
                            Toast.makeText(
                                applicationContext,
                                String.format(java.util.Locale.US, strings.copiedFormat, url),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            }

            ACTION_REFRESH_HEALTH -> {
                scope.launch {
                    val settings = app?.runtimeManager?.settingsRepository?.current
                    val strings = AppStringsRegistry.forLanguage(settings?.language ?: AppLanguage.PT)
                    acquireLocks(settings?.maxBackgroundPerformance ?: true)
                    val recovered = runCatching {
                        app?.runtimeManager?.performBackgroundHealthCheck(forceMdnsRebind = true) == true
                    }.getOrDefault(false)
                    if (recovered) recoveryCounter++
                    NetworkUtils.sendLanGatewayKeepAlivePulse(applicationContext)
                    if (settings?.aggressiveKeepAliveAlarm != false) {
                        scheduleNextKeepAliveAlarm(settings?.keepAliveWatchdogSeconds ?: 20)
                    } else {
                        cancelKeepAliveAlarm()
                    }
                    publishLockState(running = true)
                    refreshNotificationNow()
                    mainHandler.post {
                        Toast.makeText(applicationContext, strings.vmHealthChecked, Toast.LENGTH_SHORT).show()
                    }
                }
            }

            ACTION_KEEPALIVE_PULSE -> {
                val settings = app?.runtimeManager?.settingsRepository?.current
                acquireLocks(settings?.maxBackgroundPerformance ?: true)
                if (settings?.aggressiveKeepAliveAlarm != false) {
                    scheduleNextKeepAliveAlarm(settings?.keepAliveWatchdogSeconds ?: 20)
                } else {
                    cancelKeepAliveAlarm()
                }
                scope.launch {
                    NetworkUtils.sendLanGatewayKeepAlivePulse(applicationContext)
                    app?.runtimeManager?.let { rt ->
                        runCatching { rt.webPushManager.processDueEvents() }
                        val nextAt = runCatching { rt.webPushManager.getNextScheduledAt() }.getOrNull()
                        scheduleNextWebPushAlarm(applicationContext, nextAt)
                        val elapsed = SystemClock.elapsedRealtime()
                        if (lastAcmePeriodicMs == 0L || (elapsed - lastAcmePeriodicMs) >= DUCKDNS_INTERVAL_MS) {
                            lastAcmePeriodicMs = elapsed
                            runCatching { rt.checkDuckDnsAndAcmePeriodic(isStartup = false) }
                        }
                    }
                }
                publishLockState(running = true)
                refreshNotificationNow()
            }
        }

        stoppedExplicitlyByUser = false
        ensureNotificationChannel()
        val currentSettings = app?.runtimeManager?.settingsRepository?.current
        acquireLocks(currentSettings?.maxBackgroundPerformance ?: true)

        val notification = buildCurrentNotification(fallbackPorts = intent?.getStringExtra(EXTRA_PORTS))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        if (currentSettings?.aggressiveKeepAliveAlarm != false) {
            scheduleNextKeepAliveAlarm(currentSettings?.keepAliveWatchdogSeconds ?: 20)
        } else {
            cancelKeepAliveAlarm()
        }

        publishLockState(running = true)
        startWatchdogIfNeeded()
        startPushSchedulerIfNeeded()
        startTrafficObserverIfNeeded()
        startAcmeMaintenanceIfNeeded()

        // If restarted by Android via START_STICKY (intent == null), ensure enabled servers restore immediately
        if (intent == null || app?.runtimeManager?.httpEngine?.getActiveInstances().isNullOrEmpty()) {
            scope.launch {
                app?.runtimeManager?.restoreEnabledServersIfNeeded()
                refreshNotificationNow()
            }
        }

        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        val app = application as? LocalHostApplication ?: return
        scope.launch {
            val hasEnabledInDb = runCatching {
                app.runtimeManager.repository.getAllServers().any { it.isEnabled }
            }.getOrDefault(false)
            if (hasEnabledInDb || app.runtimeManager.httpEngine.getActiveInstances().isNotEmpty()) {
                setActiveServersExpected(this@FileServerForegroundService, true)
                scheduleImmediateRestart()
            }
        }
    }

    override fun onDestroy() {
        val shouldRestart = !stoppedExplicitlyByUser && isActiveServersExpected(this)
        watchdogJob?.cancel()
        watchdogJob = null
        pushSchedulerJob?.cancel()
        pushSchedulerJob = null
        trafficObserverJob?.cancel()
        trafficObserverJob = null
        acmeMaintenanceJob?.cancel()
        acmeMaintenanceJob = null
        unregisterSystemStateReceiver()
        releaseWifiNetworkPin()
        releaseLocks()
        publishLockState(running = false)
        if (shouldRestart) {
            scheduleImmediateRestart()
        }
        scope.cancel()
        super.onDestroy()
    }

    private fun startTrafficObserverIfNeeded() {
        if (trafficObserverJob?.isActive == true) return
        val app = application as? LocalHostApplication ?: return
        val runtime = app.runtimeManager
        trafficObserverJob = scope.launch {
            combine(
                runtime.trafficMonitor.currentBytesPerSec,
                runtime.trafficMonitor.currentRequestsPerSec,
                runtime.trafficMonitor.serverStats,
                runtime.settingsRepository.settings
            ) { bytesPerSec, reqPerSec, statsMap, settings ->
                val totalBytes = statsMap.values.sumOf { it.totalBytesSent }
                val totalReq = statsMap.values.sumOf { it.totalRequests }
                QuadStats(bytesPerSec, reqPerSec, totalBytes, totalReq, settings.showStatsInNotification)
            }.collect { snap ->
                val now = SystemClock.elapsedRealtime()
                val stateChanged = snap.bytesPerSec != lastShownBytesPerSec ||
                    snap.totalBytes != lastShownTotalBytes ||
                    snap.totalRequests != lastShownRequests
                val transitionedIdleOrActive = (lastShownBytesPerSec <= 0L && snap.bytesPerSec > 0L) ||
                    (lastShownBytesPerSec > 0L && snap.bytesPerSec == 0L)
                val elapsed = now - lastNotificationPushMs

                if (stateChanged && (transitionedIdleOrActive || elapsed >= 1400L)) {
                    lastNotificationPushMs = now
                    lastShownBytesPerSec = snap.bytesPerSec
                    lastShownTotalBytes = snap.totalBytes
                    lastShownRequests = snap.totalRequests
                    refreshNotificationNow()
                }
            }
        }
    }

    private data class QuadStats(
        val bytesPerSec: Long,
        val reqPerSec: Int,
        val totalBytes: Long,
        val totalRequests: Long,
        val showStats: Boolean
    )

    private fun startPushSchedulerIfNeeded() {
        if (pushSchedulerJob?.isActive == true) return
        pushSchedulerJob = scope.launch {
            while (isActive) {
                val app = application as? LocalHostApplication
                if (app == null) {
                    withTimeoutOrNull(30_000L) { pushWakeSignal.first() }
                    continue
                }
                val pushMgr = app.runtimeManager.webPushManager
                val nextAt = runCatching { pushMgr.getNextScheduledAt() }.getOrNull()
                scheduleNextWebPushAlarm(applicationContext, nextAt)

                if (nextAt == null) {
                    // Zero polling and zero WakeLock when no push event is scheduled
                    pushWakeSignal.first()
                    continue
                }

                val waitMs = nextAt - System.currentTimeMillis()
                if (waitMs > 0L) {
                    withTimeoutOrNull(minOf(waitMs, 60_000L)) {
                        pushWakeSignal.first()
                    }
                    continue
                }

                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                val sendLock = runCatching {
                    pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LocalHost:WebPushSend")?.apply {
                        setReferenceCounted(false)
                        acquire(12_000L)
                    }
                }.getOrNull()
                try {
                    runCatching { pushMgr.processDueEvents() }
                } finally {
                    runCatching { if (sendLock?.isHeld == true) sendLock.release() }
                }
            }
        }
    }

    private fun startAcmeMaintenanceIfNeeded() {
        if (acmeMaintenanceJob?.isActive == true) return
        acmeMaintenanceJob = scope.launch {
            val app = application as? LocalHostApplication
            if (app != null) {
                lastAcmePeriodicMs = SystemClock.elapsedRealtime()
                runCatching { app.runtimeManager.checkDuckDnsAndAcmePeriodic(isStartup = true) }
            }
            while (isActive) {
                delay(DUCKDNS_INTERVAL_MS)
                val rt = (application as? LocalHostApplication)?.runtimeManager ?: continue
                lastAcmePeriodicMs = SystemClock.elapsedRealtime()
                runCatching { rt.checkDuckDnsAndAcmePeriodic(isStartup = false) }
            }
        }
    }

    private fun startWatchdogIfNeeded() {
        if (watchdogJob?.isActive == true) return
        watchdogJob = scope.launch {
            while (isActive) {
                val app = application as? LocalHostApplication
                val settings = app?.runtimeManager?.settingsRepository?.current
                val intervalSec = settings?.keepAliveWatchdogSeconds ?: 20
                val sleepMs = if (intervalSec <= 0) 45_000L else intervalSec * 1000L
                delay(sleepMs)

                if (!isActive || app == null) break
                runCatching { app.runtimeManager.evaluateScheduledOffState(forceReapply = false) }
                val currentSettings = app.runtimeManager.settingsRepository.current
                if (app.runtimeManager.repository.getAllServers().none { it.isEnabled }) {
                    continue
                }
                if (currentSettings.keepAliveWatchdogSeconds > 0 || currentSettings.maxBackgroundPerformance) {
                    acquireLocks(currentSettings.maxBackgroundPerformance)
                    val recovered = runCatching {
                        app.runtimeManager.performBackgroundHealthCheck(forceMdnsRebind = false)
                    }.getOrDefault(false)
                    if (recovered) {
                        recoveryCounter++
                    }
                    NetworkUtils.sendLanGatewayKeepAlivePulse(applicationContext)
                    if (currentSettings.aggressiveKeepAliveAlarm) {
                        scheduleNextKeepAliveAlarm(currentSettings.keepAliveWatchdogSeconds)
                    }
                    publishLockState(running = true)
                    refreshNotificationNow()
                }
            }
        }
    }

    private fun scheduleNextKeepAliveAlarm(intervalSeconds: Int) {
        runCatching {
            val am = getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val pi = keepAliveAlarmPendingIntent()
            val effectiveSec = if (intervalSeconds <= 0) 45 else intervalSeconds.coerceAtLeast(10)
            val triggerAt = SystemClock.elapsedRealtime() + (effectiveSec * 1000L)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (am.canScheduleExactAlarms()) {
                    am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
                } else {
                    am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
                }
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            }
            alarmScheduled = true
        }
    }

    private fun cancelKeepAliveAlarm() {
        runCatching {
            val am = getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            am.cancel(keepAliveAlarmPendingIntent())
            alarmScheduled = false
        }
    }

    private fun keepAliveAlarmPendingIntent(): PendingIntent {
        val intent = Intent(applicationContext, BackgroundKeepAliveReceiver::class.java).apply {
            action = BackgroundKeepAliveReceiver.ACTION_KEEPALIVE_PULSE
        }
        return PendingIntent.getBroadcast(
            applicationContext,
            302,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun scheduleImmediateRestart() {
        runCatching {
            val restartIntent = Intent(applicationContext, FileServerForegroundService::class.java).apply {
                action = ACTION_START_OR_UPDATE
            }
            val pi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                PendingIntent.getForegroundService(
                    applicationContext,
                    201,
                    restartIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            } else {
                PendingIntent.getService(
                    applicationContext,
                    201,
                    restartIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            }
            val am = getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val triggerAt = SystemClock.elapsedRealtime() + 500L
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            }
        }
    }

    private fun registerSystemStateReceiver() {
        if (receiverRegistered) return
        runCatching {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
                addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
                addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
                addAction("android.net.conn.CONNECTIVITY_CHANGE")
            }
            ContextCompat.registerReceiver(
                this,
                systemStateReceiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED
            )
            receiverRegistered = true
        }
    }

    private fun unregisterSystemStateReceiver() {
        if (!receiverRegistered) return
        runCatching { unregisterReceiver(systemStateReceiver) }
        receiverRegistered = false
    }

    private fun ensureWifiNetworkPinned() {
        if (wifiPinCallback != null) return
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {}
                override fun onLost(network: Network) {}
            }
            cm.requestNetwork(request, callback)
            wifiPinCallback = callback
        }
    }

    private fun releaseWifiNetworkPin() {
        val cb = wifiPinCallback ?: return
        wifiPinCallback = null
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.unregisterNetworkCallback(cb)
        }
    }

    @Suppress("DEPRECATION")
    private fun acquireLocks(maxPerformance: Boolean) {
        ensureWifiNetworkPinned()

        // Renew timed partial WakeLock on every tick so PowerManagerService keeps CPU active across screen-off
        runCatching {
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LocalHost:ServerWakeLock")?.apply {
                    setReferenceCounted(false)
                }
            }
            wakeLock?.acquire(15 * 60 * 1000L)
        }

        // Critical for Android 11: WIFI_MODE_FULL_LOW_LATENCY is suspended by Android when screen is off,
        // whereas WIFI_MODE_FULL_HIGH_PERF remains active continuously in background and screen-off.
        runCatching {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (wifiLockHighPerf == null) {
                wifiLockHighPerf = wm?.createWifiLock(
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF,
                    "LocalHost:ServerWifiHighPerf"
                )?.apply {
                    setReferenceCounted(false)
                }
            }
            if (wifiLockHighPerf?.isHeld == false) {
                wifiLockHighPerf?.acquire()
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                if (maxPerformance) {
                    if (wifiLockLowLatency == null) {
                        wifiLockLowLatency = wm?.createWifiLock(
                            WifiManager.WIFI_MODE_FULL_LOW_LATENCY,
                            "LocalHost:ServerWifiLowLatency"
                        )?.apply {
                            setReferenceCounted(false)
                        }
                    }
                    if (wifiLockLowLatency?.isHeld == false) {
                        wifiLockLowLatency?.acquire()
                    }
                } else if (wifiLockLowLatency?.isHeld == true) {
                    wifiLockLowLatency?.release()
                }
            }
        }

        if (maxPerformance) {
            runCatching {
                if (multicastLock == null) {
                    val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                    multicastLock = wm?.createMulticastLock("LocalHost:ServiceMulticastLock")?.apply {
                        setReferenceCounted(false)
                    }
                }
                if (multicastLock?.isHeld == false) {
                    multicastLock?.acquire()
                }
            }
        } else {
            runCatching {
                if (multicastLock?.isHeld == true) {
                    multicastLock?.release()
                }
            }
        }
    }

    private fun releaseLocks() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null

        runCatching {
            if (wifiLockHighPerf?.isHeld == true) wifiLockHighPerf?.release()
        }
        wifiLockHighPerf = null

        runCatching {
            if (wifiLockLowLatency?.isHeld == true) wifiLockLowLatency?.release()
        }
        wifiLockLowLatency = null

        runCatching {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        }
        multicastLock = null
    }

    private fun publishLockState(running: Boolean = true) {
        val anyWifiHeld = (wifiLockHighPerf?.isHeld == true) || (wifiLockLowLatency?.isHeld == true)
        _lockStatus.value = BackgroundLockStatus(
            serviceRunning = running,
            wakeLockHeld = wakeLock?.isHeld == true,
            wifiLockHeld = anyWifiHeld,
            multicastLockHeld = multicastLock?.isHeld == true,
            exactAlarmScheduled = alarmScheduled,
            lastHealthCheckAt = System.currentTimeMillis(),
            recoveryCount = recoveryCounter
        )
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            // Remove older low-importance channel so lock screen visibility and importance upgrade cleanly
            runCatching { mgr.deleteNotificationChannel(LEGACY_CHANNEL_ID) }
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = getString(R.string.notification_channel_desc)
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            mgr.createNotificationChannel(channel)
        }
    }

    private fun refreshNotificationNow() {
        runCatching {
            val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            mgr.notify(NOTIFICATION_ID, buildCurrentNotification())
        }
    }

    private fun buildCurrentNotification(fallbackPorts: String? = null): Notification {
        val app = application as? LocalHostApplication
        val runtime = app?.runtimeManager
        val activeInstances = runtime?.httpEngine?.getActiveInstances().orEmpty()
        val localIps = runtime?.localIpAddresses?.value ?: NetworkUtils.getLocalIpv4Addresses()
        val settings = runtime?.settingsRepository?.current
        val strings = AppStringsRegistry.forLanguage(settings?.language ?: AppLanguage.PT)
        val mdnsActive = runtime?.mdnsAdvertiser?.status?.value?.isResponderRunning == true

        val statsValues = runtime?.trafficMonitor?.serverStats?.value?.values.orEmpty()
        val bytesPerSec = runtime?.trafficMonitor?.currentBytesPerSec?.value ?: 0L
        val requestsPerSec = runtime?.trafficMonitor?.currentRequestsPerSec?.value ?: 0
        val totalBytesSent = statsValues.sumOf { it.totalBytesSent }
        val totalRequests = statsValues.sumOf { it.totalRequests }
        val activeConnections = statsValues.sumOf { it.activeConnections }

        val summary = NotificationContentFormatter.format(
            activeServers = activeInstances,
            localIps = localIps,
            showLinks = settings?.showLinksInNotification ?: true,
            maxBackgroundPerformance = settings?.maxBackgroundPerformance ?: true,
            mdnsActive = mdnsActive,
            bytesPerSec = bytesPerSec,
            totalBytesSent = totalBytesSent,
            totalRequests = totalRequests,
            activeConnections = activeConnections,
            requestsPerSec = requestsPerSec,
            showStats = settings?.showStatsInNotification ?: true,
            strings = strings
        )

        val displayText = if (activeInstances.isEmpty() && !fallbackPorts.isNullOrBlank()) {
            String.format(java.util.Locale.US, strings.notifConnectingPortsFmt, fallbackPorts)
        } else {
            summary.compactText
        }

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val copyIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, FileServerForegroundService::class.java).apply {
                action = ACTION_COPY_LINK
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val refreshIntent = PendingIntent.getService(
            this,
            3,
            Intent(this, FileServerForegroundService::class.java).apply {
                action = ACTION_REFRESH_HEALTH
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, FileServerForegroundService::class.java).apply {
                action = ACTION_STOP_ALL
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val visibility = if (settings?.showLinksOnLockScreen != false) {
            NotificationCompat.VISIBILITY_PUBLIC
        } else {
            NotificationCompat.VISIBILITY_PRIVATE
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_server)
            .setContentTitle(summary.title)
            .setContentText(displayText)
            .setSubText(summary.subText)
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .setBigContentTitle(summary.title)
                    .bigText(summary.expandedText)
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setVisibility(visibility)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openIntent)

        if (summary.primaryCopyUrl != null) {
            builder.addAction(0, strings.notifCopyLink, copyIntent)
        }
        builder.addAction(0, strings.notifRefresh, refreshIntent)
        builder.addAction(0, strings.notifStop, stopIntent)

        return builder.build()
    }

    companion object {
        private const val LEGACY_CHANNEL_ID = "localhost_servers_channel"
        private const val PREFS_NAME = "localhost_fg_service_state"
        private const val KEY_ACTIVE_SERVERS_EXPECTED = "active_servers_expected"
        private const val PUSH_ALARM_REQUEST_CODE = 309
        private const val QUIET_SCHEDULE_ALARM_REQUEST_CODE = 310
        private const val ACME_RENEWAL_ALARM_REQUEST_CODE = 311
        private const val DUCKDNS_INTERVAL_MS = 10L * 60_000L
        const val CHANNEL_ID = "localhost_servers_live_v2"
        const val NOTIFICATION_ID = 4041
        const val ACTION_START_OR_UPDATE = "com.example.action.START_OR_UPDATE"
        const val ACTION_STOP_ALL = "com.example.action.STOP_ALL"
        const val ACTION_COPY_LINK = "com.example.action.COPY_LINK"
        const val ACTION_REFRESH_HEALTH = "com.example.action.REFRESH_HEALTH"
        const val ACTION_KEEPALIVE_PULSE = "com.example.action.KEEPALIVE_PULSE"
        const val EXTRA_COUNT = "extra_count"
        const val EXTRA_PORTS = "extra_ports"

        private val _lockStatus = MutableStateFlow(BackgroundLockStatus())
        val lockStatus: StateFlow<BackgroundLockStatus> = _lockStatus.asStateFlow()

        private val pushWakeSignal = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

        fun signalPushScheduler() {
            pushWakeSignal.tryEmit(Unit)
        }

        fun setActiveServersExpected(context: Context, expected: Boolean) {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_ACTIVE_SERVERS_EXPECTED, expected)
                .commit()
        }

        fun isActiveServersExpected(context: Context): Boolean {
            return context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_ACTIVE_SERVERS_EXPECTED, false)
        }

        fun scheduleNextWebPushAlarm(context: Context, nextAtMs: Long?) {
            signalPushScheduler()
            runCatching {
                val appCtx = context.applicationContext
                val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
                val intent = Intent(appCtx, BackgroundKeepAliveReceiver::class.java).apply {
                    action = BackgroundKeepAliveReceiver.ACTION_PUSH_ALARM
                }
                val pi = PendingIntent.getBroadcast(
                    appCtx,
                    PUSH_ALARM_REQUEST_CODE,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                if (nextAtMs == null || nextAtMs <= 0L) {
                    am.cancel(pi)
                    return
                }
                val triggerAt = maxOf(System.currentTimeMillis() + 500L, nextAtMs)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                } else {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                }
            }
        }

        fun scheduleQuietScheduleBoundaryAlarm(context: Context, settings: AppSettings) {
            runCatching {
                val appCtx = context.applicationContext
                val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
                val intent = Intent(appCtx, BackgroundKeepAliveReceiver::class.java).apply {
                    action = BackgroundKeepAliveReceiver.ACTION_SCHEDULE_BOUNDARY
                }
                val pi = PendingIntent.getBroadcast(
                    appCtx,
                    QUIET_SCHEDULE_ALARM_REQUEST_CODE,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val nextAtMs = QuietScheduleHelper.computeNextBoundaryEpochMs(settings)
                if (nextAtMs == null) {
                    am.cancel(pi)
                    return
                }
                val triggerAt = maxOf(System.currentTimeMillis() + 500L, nextAtMs)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                } else {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                }
            }
        }

        fun scheduleNextAcmeRenewalAlarm(
            context: Context,
            state: com.example.security.AcmePublicCertState
        ) {
            runCatching {
                val appCtx = context.applicationContext
                val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
                val intent = Intent(appCtx, BackgroundKeepAliveReceiver::class.java).apply {
                    action = BackgroundKeepAliveReceiver.ACTION_ACME_RENEWAL_CHECK
                }
                val pi = PendingIntent.getBroadcast(
                    appCtx,
                    ACME_RENEWAL_ALARM_REQUEST_CODE,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val nextAtMs = AcmeRenewalNotifier.computeNextRenewalAlarmEpochMs(state)
                if (nextAtMs == null) {
                    am.cancel(pi)
                    return
                }
                val triggerAt = maxOf(System.currentTimeMillis() + 1_000L, nextAtMs)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                } else {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                }
            }
        }
    }
}
