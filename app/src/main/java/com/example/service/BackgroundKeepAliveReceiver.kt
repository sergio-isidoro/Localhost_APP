package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import com.example.LocalHostApplication
import com.example.server.NetworkUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Wakes the server service via AlarmManager even while the device is locked or in Doze,
 * preventing background throttling from suspending active HTTP/HTTPS sockets, mDNS, or scheduled Web Push.
 */
class BackgroundKeepAliveReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != ACTION_KEEPALIVE_PULSE &&
            action != ACTION_PUSH_ALARM &&
            action != ACTION_SCHEDULE_BOUNDARY &&
            action != ACTION_ACME_RENEWAL_CHECK
        ) return

        val app = context.applicationContext as? LocalHostApplication ?: return
        val pendingResult = goAsync()
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeTimeoutMs = if (action == ACTION_ACME_RENEWAL_CHECK) 240_000L else 15_000L
        val pulseLock = runCatching {
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LocalHost:KeepAlivePulse")?.apply {
                setReferenceCounted(false)
                acquire(wakeTimeoutMs)
            }
        }.getOrNull()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (action == ACTION_PUSH_ALARM) {
                    runCatching { app.runtimeManager.webPushManager.processDueEvents() }
                    val nextAt = runCatching { app.runtimeManager.webPushManager.getNextScheduledAt() }.getOrNull()
                    FileServerForegroundService.scheduleNextWebPushAlarm(context, nextAt)
                    return@launch
                }

                if (action == ACTION_SCHEDULE_BOUNDARY) {
                    app.runtimeManager.evaluateScheduledOffState(forceReapply = true)
                    return@launch
                }

                if (action == ACTION_ACME_RENEWAL_CHECK) {
                    app.runtimeManager.performAcmeAutoRenewalCheck()
                    return@launch
                }

                app.runtimeManager.evaluateScheduledOffState(forceReapply = false)

                val activeInDb = app.runtimeManager.repository.getAllServers().filter { it.isEnabled }
                if (activeInDb.isNotEmpty()) {
                    val serviceWasRunning = FileServerForegroundService.lockStatus.value.serviceRunning
                    val heartbeatIntent = Intent(context, FileServerForegroundService::class.java).apply {
                        this.action = FileServerForegroundService.ACTION_KEEPALIVE_PULSE
                    }
                    runCatching {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            context.startForegroundService(heartbeatIntent)
                        } else {
                            context.startService(heartbeatIntent)
                        }
                    }
                    app.runtimeManager.performBackgroundHealthCheck(forceMdnsRebind = !serviceWasRunning)
                    NetworkUtils.sendLanGatewayKeepAlivePulse(context)
                    runCatching { app.runtimeManager.webPushManager.processDueEvents() }
                }
            } finally {
                runCatching {
                    if (pulseLock?.isHeld == true) pulseLock.release()
                }
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_KEEPALIVE_PULSE = "com.example.action.KEEPALIVE_ALARM_PULSE"
        const val ACTION_PUSH_ALARM = "com.example.action.BABYFEED_PUSH_ALARM"
        const val ACTION_SCHEDULE_BOUNDARY = "com.example.action.QUIET_SCHEDULE_BOUNDARY"
        const val ACTION_ACME_RENEWAL_CHECK = "com.example.action.ACME_RENEWAL_CHECK"
    }
}
