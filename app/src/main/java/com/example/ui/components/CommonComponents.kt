package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.model.FolderEntry
import com.example.data.model.ServerInstance
import com.example.data.model.TrafficLog
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CoralError
import com.example.ui.theme.CyanTelemetry
import com.example.ui.theme.EmeraldPulse
import com.example.ui.theme.JetBrainsMonoFontFamily
import java.util.Locale

@Composable
fun StatusPill(
    isActive: Boolean,
    activeLabel: String? = null,
    inactiveLabel: String? = null,
    modifier: Modifier = Modifier
) {
    val strings = LocalAppStrings.current
    val resolvedActive = activeLabel ?: strings.active
    val resolvedInactive = inactiveLabel ?: strings.inactive
    val bgColor by animateColorAsState(
        targetValue = if (isActive) EmeraldPulse.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceContainerHighest,
        label = "status_bg"
    )
    val contentColor by animateColorAsState(
        targetValue = if (isActive) EmeraldPulse else MaterialTheme.colorScheme.onSurfaceVariant,
        label = "status_fg"
    )
    Surface(
        modifier = modifier,
        color = bgColor,
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(1.dp, contentColor.copy(alpha = 0.35f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(contentColor)
            )
            Text(
                text = if (isActive) resolvedActive else resolvedInactive,
                style = MaterialTheme.typography.labelSmall,
                color = contentColor,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
fun ProtocolBadge(
    isHttps: Boolean,
    port: Int,
    modifier: Modifier = Modifier
) {
    val tint = if (isHttps) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        modifier = modifier,
        color = tint.copy(alpha = 0.14f),
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.3f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = if (isHttps) Icons.Filled.Lock else Icons.Filled.LockOpen,
                contentDescription = if (isHttps) "HTTPS" else "HTTP",
                tint = tint,
                modifier = Modifier.size(11.dp)
            )
            val isStandard = (isHttps && port == 443) || (!isHttps && port == 80)
            val label = buildString {
                append(if (isHttps) "HTTPS" else "HTTP")
                if (!isStandard) append(" :$port")
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = tint
            )
        }
    }
}

@Composable
fun HostChip(
    host: String,
    isHttps: Boolean,
    port: Int,
    onCopy: () -> Unit,
    onOpen: (() -> Unit)? = null,
    accent: Color? = null,
    path: String = "",
    badge: String? = null,
    modifier: Modifier = Modifier
) {
    val strings = LocalAppStrings.current
    val isStandard = (isHttps && port == 443) || (!isHttps && port == 80)
    val scheme = if (isHttps) "https" else "http"
    val cleanPath = when {
        path.isBlank() -> ""
        path.startsWith("/") -> path
        else -> "/$path"
    }
    val fullUrl = if (isStandard) "$scheme://$host$cleanPath" else "$scheme://$host:$port$cleanPath"

    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onOpen ?: onCopy),
        color = if (accent != null) accent.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(
            1.dp,
            accent?.copy(alpha = 0.35f) ?: MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (!badge.isNullOrBlank()) {
                Surface(
                    color = (accent ?: MaterialTheme.colorScheme.primary).copy(alpha = 0.18f),
                    shape = RoundedCornerShape(4.dp)
                ) {
                    Text(
                        text = badge,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = accent ?: MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                }
            }
            Text(
                text = fullUrl,
                style = MaterialTheme.typography.labelSmall,
                color = accent ?: MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (onOpen != null) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                    contentDescription = fullUrl,
                    tint = accent ?: MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.size(12.dp)
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .clickable(onClick = onCopy)
                    .padding(2.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.ContentCopy,
                    contentDescription = "${strings.copy} $fullUrl",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(12.dp)
                )
            }
        }
    }
}

@Composable
fun HttpStatusBadge(statusCode: Int, modifier: Modifier = Modifier) {
    val color = when (statusCode) {
        in 200..299 -> EmeraldPulse
        in 300..399 -> MaterialTheme.colorScheme.secondary
        in 400..499 -> AmberWarn
        else -> CoralError
    }
    Surface(
        modifier = modifier,
        color = color.copy(alpha = 0.16f),
        shape = RoundedCornerShape(6.dp)
    ) {
        Text(
            text = statusCode.toString(),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = color,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogInspectorSheet(
    log: TrafficLog,
    onDismiss: () -> Unit
) {
    val strings = LocalAppStrings.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = strings.ccLogInspectorTitle,
                    style = MaterialTheme.typography.titleLarge
                )
                HttpStatusBadge(statusCode = log.statusCode)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            InspectorRow(strings.ccLogServer, log.serverName)
            InspectorRow(strings.ccLogMethodPath, "${log.method} ${log.path}", monospace = true)
            InspectorRow(strings.ccLogVirtualHost, log.host, monospace = true)
            InspectorRow(strings.ccLogProtocol, if (log.isHttps) "HTTPS (TLS)" else "HTTP/1.1")
            if (!log.sniHost.isNullOrBlank()) {
                InspectorRow("TLS SNI", log.sniHost, monospace = true)
            }
            InspectorRow(strings.ccLogClientIp, log.clientIp, monospace = true)
            InspectorRow(strings.ccLogBytesSent, Formatters.formatBytes(log.bytesSent), monospace = true)
            InspectorRow(strings.ccLogLatency, "${log.durationMs} ms", monospace = true)
            if (log.mimeType.isNotBlank()) {
                InspectorRow("Content-Type", log.mimeType, monospace = true)
            }
            if (log.userAgent.isNotBlank()) {
                InspectorRow("User-Agent", log.userAgent)
            }
            InspectorRow("Timestamp", Formatters.formatTime(log.timestamp), monospace = true)
        }
    }
}

@Composable
private fun InspectorRow(
    label: String,
    value: String,
    monospace: Boolean = false
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.4f)
        )
        Text(
            text = value,
            style = if (monospace) {
                MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFontFamily)
            } else {
                MaterialTheme.typography.bodyMedium
            },
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(0.6f)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FolderContentsSheet(
    server: ServerInstance,
    entries: List<FolderEntry>,
    onDismiss: () -> Unit
) {
    val strings = LocalAppStrings.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
        ) {
            Text(
                text = String.format(Locale.US, strings.ccFolderTitleFmt, server.folderDisplayName),
                style = MaterialTheme.typography.titleLarge
            )
            Text(
                text = server.hostnames.joinToString(" • "),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.secondary
            )
            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(modifier = Modifier.height(8.dp))
            if (entries.isEmpty()) {
                Text(
                    text = strings.ccFolderEmpty,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 24.dp)
                )
            } else {
                LazyColumn(
                    modifier = Modifier.height(280.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(entries) { entry ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = if (entry.isDirectory) Icons.Filled.Folder else Icons.Filled.Description,
                                contentDescription = if (entry.isDirectory) strings.ccFolderDirDesc else strings.ccFolderFileDesc,
                                tint = if (entry.isDirectory) AmberWarn else MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = entry.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (entry.isDirectory) strings.ccFolderTypeDir else entry.mimeType,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                text = if (entry.isDirectory) "—" else Formatters.formatBytes(entry.sizeBytes),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}
