package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.LocalHostApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val isBootOrUpdate = action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_LOCKED_BOOT_COMPLETED ||
            action == "android.intent.action.QUICKBOOT_POWERON" ||
            action == "com.htc.intent.action.QUICKBOOT_POWERON" ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED
        val isTimeChange = action == Intent.ACTION_TIME_CHANGED ||
            action == Intent.ACTION_TIMEZONE_CHANGED

        if (!isBootOrUpdate && !isTimeChange) {
            return
        }

        val app = context.applicationContext as? LocalHostApplication ?: return
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                app.runtimeManager.evaluateScheduledOffState(forceReapply = isTimeChange)
                if (isBootOrUpdate) {
                    app.runtimeManager.restoreEnabledServersIfNeeded()
                    app.runtimeManager.autoStartBootServers()
                }
                app.runtimeManager.performAcmeAutoRenewalCheck()
            } finally {
                pendingResult.finish()
            }
        }
    }
}
