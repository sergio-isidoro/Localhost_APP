package com.example.service

import com.example.data.model.ServerInstance
import com.example.ui.components.Formatters
import com.example.ui.i18n.AppStrings
import com.example.ui.i18n.PtStrings
import java.util.Locale

data class NotificationLinkSummary(
    val title: String,
    val compactText: String,
    val expandedText: String,
    val subText: String,
    val primaryCopyUrl: String?,
    val orderedUrls: List<String>
)

object NotificationContentFormatter {

    fun formatThroughput(bytesPerSec: Long): String {
        val safe = bytesPerSec.coerceAtLeast(0L)
        return if (safe < 1024L * 1024L) {
            String.format(Locale.US, "%.1f KB/s", safe / 1024.0)
        } else {
            String.format(Locale.US, "%.2f MB/s", safe / (1024.0 * 1024.0))
        }
    }

    fun format(
        activeServers: List<ServerInstance>,
        localIps: List<String>,
        showLinks: Boolean,
        maxBackgroundPerformance: Boolean,
        mdnsActive: Boolean,
        bytesPerSec: Long = 0L,
        totalBytesSent: Long = 0L,
        totalRequests: Long = 0L,
        activeConnections: Int = 0,
        requestsPerSec: Int = 0,
        showStats: Boolean = true,
        strings: AppStrings = PtStrings
    ): NotificationLinkSummary {
        val primaryIp = localIps.firstOrNull { it != "127.0.0.1" } ?: "127.0.0.1"
        val portsText = activeServers.map { it.port }.distinct().sorted().joinToString(", ").ifBlank { "8080" }
        val count = activeServers.size
        val countLabel = String.format(Locale.US, strings.notifOnlineCountFmt, count)

        val orderedUrls = buildOrderedOnlineUrls(activeServers, localIps)
        val primaryCopyUrl = orderedUrls.firstOrNull()
        val mdnsHosts = activeServers
            .filter { it.mdnsEnabled }
            .flatMap { it.hostnames }
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()

        val throughputText = formatThroughput(bytesPerSec)
        val sentText = Formatters.formatBytes(totalBytesSent)
        val statsHeader = "$throughputText • ↑ $sentText • $totalRequests req"
        val perfTag = if (maxBackgroundPerformance) {
            strings.notifPerfMax
        } else {
            strings.notifPerfActive
        }

        val title = if (count > 0) {
            if (primaryIp != "127.0.0.1") {
                "LocalHost • $countLabel ($primaryIp)"
            } else {
                "LocalHost • $countLabel"
            }
        } else {
            strings.notifLocalHostActive
        }

        val subText = if (showStats) statsHeader else perfTag

        if (!showLinks || orderedUrls.isEmpty()) {
            val baseCompact = if (count > 0) {
                String.format(Locale.US, strings.notifActivePortsFmt, portsText, primaryIp)
            } else {
                strings.notifRestoring
            }
            val compact = if (showStats && count > 0) {
                "$throughputText • ↑ $sentText • $totalRequests req • $baseCompact"
            } else {
                baseCompact
            }
            val expanded = buildString {
                if (showStats) {
                    appendLine(String.format(Locale.US, strings.notifThroughputFmt, throughputText, requestsPerSec))
                    appendLine(String.format(Locale.US, strings.notifSentDataFmt, sentText, totalRequests, activeConnections))
                }
                appendLine(baseCompact)
                append(perfTag)
                if (mdnsHosts.isNotEmpty()) {
                    append("\nmDNS: ${mdnsHosts.joinToString(", ")}")
                }
            }.trimEnd()
            return NotificationLinkSummary(
                title = title,
                compactText = compact,
                expandedText = expanded,
                subText = subText,
                primaryCopyUrl = primaryCopyUrl,
                orderedUrls = orderedUrls
            )
        }

        val compactLinksOnly = buildString {
            val preview = orderedUrls.take(2)
            append(preview.joinToString(" • "))
            if (mdnsHosts.isNotEmpty()) {
                val firstMdns = mdnsHosts.first()
                if (preview.none { it.contains(firstMdns, ignoreCase = true) }) {
                    append(" • ")
                    append(firstMdns)
                }
            }
            if (orderedUrls.size > 2) {
                append(" (+${orderedUrls.size - 2})")
            }
        }

        val compactText = if (showStats) {
            "$throughputText • ↑ $sentText • $compactLinksOnly"
        } else {
            compactLinksOnly
        }

        val expanded = buildString {
            if (showStats) {
                appendLine(String.format(Locale.US, strings.notifThroughputFmt, throughputText, requestsPerSec))
                appendLine(String.format(Locale.US, strings.notifSentDataFmt, sentText, totalRequests, activeConnections))
            }
            appendLine(strings.notifLinksOnlineHeader)
            activeServers.sortedWith(compareBy<ServerInstance> { it.sslEnabled }.thenBy { it.port }).forEach { srv ->
                val lanUrl = srv.urlForHost(primaryIp)
                val hostHint = srv.hostnames.firstOrNull()?.let { " (${srv.urlForHost(it)})" } ?: ""
                appendLine("• ${srv.name}: $lanUrl$hostHint")
            }
            append(perfTag)
            if (mdnsActive && mdnsHosts.isNotEmpty()) {
                append(" • mDNS OK")
            }
        }.trimEnd()

        return NotificationLinkSummary(
            title = title,
            compactText = compactText,
            expandedText = expanded,
            subText = subText,
            primaryCopyUrl = primaryCopyUrl,
            orderedUrls = orderedUrls
        )
    }

    fun buildOrderedOnlineUrls(
        activeServers: List<ServerInstance>,
        localIps: List<String>
    ): List<String> {
        if (activeServers.isEmpty()) return emptyList()
        val preferredHost = localIps.firstOrNull { it != "127.0.0.1" } ?: "127.0.0.1"
        val sortedServers = activeServers.sortedWith(
            compareBy<ServerInstance> { it.sslEnabled }.thenBy { it.port }
        )
        val urls = linkedSetOf<String>()
        sortedServers.forEach { srv ->
            urls.add(srv.urlForHost(preferredHost))
        }
        sortedServers.forEach { srv ->
            srv.hostnames.firstOrNull()?.takeIf { it.isNotBlank() }?.let { host ->
                urls.add(srv.urlForHost(host))
            }
        }
        return urls.toList()
    }
}
