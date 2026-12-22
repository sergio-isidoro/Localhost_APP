package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.data.settings.AppLanguage
import com.example.security.AcmeDuckDnsManager
import com.example.security.AcmePublicCertState
import com.example.security.AutoRenewalOutcome
import com.example.ui.components.Formatters
import com.example.ui.i18n.AppStrings
import com.example.ui.i18n.AppStringsRegistry
import java.util.Locale

object AcmeRenewalNotifier {
    const val CHANNEL_ID = "localhost_acme_renewal_v1"
    const val NOTIFICATION_ID = 4042

    fun computeNextRenewalAlarmEpochMs(
        state: AcmePublicCertState,
        nowMs: Long = System.currentTimeMillis()
    ): Long? {
        if (!state.autoRenewEnabled ||
            !AcmeDuckDnsManager.isValidDuckDnsSubdomain(state.subdomain) ||
            !state.hasToken ||
            !state.tosAccepted ||
            state.certValidUntil <= 0L
        ) {
            return null
        }

        val thresholdStartMs = state.certValidUntil - AcmeDuckDnsManager.RENEWAL_THRESHOLD_MS
        if (nowMs < thresholdStartMs) {
            return thresholdStartMs + 60_000L
        }

        val attempts = state.effectiveAutoRenewAttemptCount()
        if (attempts >= AcmeDuckDnsManager.MAX_AUTO_RENEW_ATTEMPTS) {
            return null
        }
        if (attempts == 0 || state.lastAutoRenewAttemptAt <= 0L) {
            return nowMs + 5_000L
        }
        return maxOf(
            nowMs + 5_000L,
            state.lastAutoRenewAttemptAt + AcmeDuckDnsManager.AUTO_RENEW_RETRY_INTERVAL_MS
        )
    }

    fun notifyOutcome(
        context: Context,
        outcome: AutoRenewalOutcome,
        language: AppLanguage = AppLanguage.PT
    ) {
        val strings = AppStringsRegistry.forLanguage(language)
        ensureChannel(context, strings)

        val (title, body) = formatTitleAndBody(outcome, strings)
        val openIntent = PendingIntent.getActivity(
            context,
            4042,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_server)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .setBigContentTitle(title)
                    .bigText(body)
            )
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(openIntent)
            .build()

        runCatching {
            val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            mgr.notify(NOTIFICATION_ID, notification)
        }
    }

    internal fun formatTitleAndBody(
        outcome: AutoRenewalOutcome,
        strings: AppStrings
    ): Pair<String, String> = when (outcome) {
        is AutoRenewalOutcome.Success -> {
            val expiryFormatted = Formatters.formatDate(outcome.validUntilMs)
            strings.acmeNotifSuccessTitle to String.format(
                Locale.US,
                strings.acmeNotifSuccessBodyFmt,
                outcome.fqdn,
                expiryFormatted
            )
        }

        is AutoRenewalOutcome.Failure -> {
            if (outcome.attempt >= outcome.maxAttempts) {
                strings.acmeNotifFailedFinalTitle to String.format(
                    Locale.US,
                    strings.acmeNotifFailedFinalBodyFmt,
                    outcome.fqdn,
                    outcome.maxAttempts,
                    outcome.errorMessage
                )
            } else {
                String.format(
                    Locale.US,
                    strings.acmeNotifFailedRetryTitleFmt,
                    outcome.attempt,
                    outcome.maxAttempts
                ) to String.format(
                    Locale.US,
                    strings.acmeNotifFailedRetryBodyFmt,
                    outcome.fqdn,
                    outcome.attempt,
                    outcome.maxAttempts,
                    outcome.errorMessage
                )
            }
        }
    }

    private fun ensureChannel(context: Context, strings: AppStrings) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                strings.acmeNotifChannelName,
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = strings.acmeNotifChannelDesc
                setShowBadge(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            mgr.createNotificationChannel(channel)
        }
    }
}
