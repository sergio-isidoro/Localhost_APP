package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.ServerInstance
import com.example.data.model.ServerRuntimeStats
import com.example.data.model.SslMode
import com.example.ui.components.FolderContentsSheet
import com.example.ui.components.Formatters
import com.example.ui.components.HostChip
import com.example.ui.components.ProtocolBadge
import com.example.ui.components.QrCodeDialog
import com.example.ui.components.QrTargetOption
import com.example.ui.components.StatusPill
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import com.example.data.settings.UiDensity
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CoralError
import com.example.ui.theme.LocalUiDensity
import com.example.ui.viewmodel.MainViewModel
import java.util.Locale

@Composable
fun ServersScreen(
    viewModel: MainViewModel,
    isWideLayout: Boolean,
    onCreateServer: () -> Unit,
    onEditServer: (String) -> Unit,
    onTestAndGoDashboard: (ServerInstance) -> Unit,
    modifier: Modifier = Modifier
) {
    val strings = LocalAppStrings.current
    val context = LocalContext.current
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val activeIds by viewModel.activeServerIds.collectAsStateWithLifecycle()
    val errorsMap by viewModel.serverErrors.collectAsStateWithLifecycle()
    val statsMap by viewModel.serverStats.collectAsStateWithLifecycle()
    val previewEntries by viewModel.previewEntries.collectAsStateWithLifecycle()
    val localIps by viewModel.localIpAddresses.collectAsStateWithLifecycle()
    val mdnsStatus by viewModel.mdnsStatus.collectAsStateWithLifecycle()

    var pendingDeleteServer by remember { mutableStateOf<ServerInstance?>(null) }
    var previewServer by remember { mutableStateOf<ServerInstance?>(null) }
    var qrServer by remember { mutableStateOf<ServerInstance?>(null) }

    fun copyUrl(url: String) {
        val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cb.setPrimaryClip(ClipData.newPlainText("LocalHost URL", url))
        Toast.makeText(context, String.format(Locale.US, strings.copiedFormat, url), Toast.LENGTH_SHORT).show()
    }

    fun openUrl(server: ServerInstance, url: String) {
        if (server.id !in activeIds) {
            Toast.makeText(context, String.format(Locale.US, strings.srvActivateFirstFmt, url), Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.onFailure {
            copyUrl(url)
            Toast.makeText(context, String.format(Locale.US, strings.srvNoBrowserCopiedFmt, url), Toast.LENGTH_SHORT).show()
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        floatingActionButton = {
            FloatingActionButton(
                onClick = onCreateServer,
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.testTag("create_server_fab")
            ) {
                Icon(Icons.Filled.Add, contentDescription = strings.srvNewServerDesc)
            }
        }
    ) { innerPadding ->
        val density = LocalUiDensity.current
        val hPad = if (density == UiDensity.COMPACT) 8.dp else 10.dp
        val cardGap = if (density == UiDensity.COMPACT) 6.dp else 7.dp
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = hPad)
        ) {
            Spacer(modifier = Modifier.height(if (density == UiDensity.COMPACT) 4.dp else 6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = strings.srvTitle,
                        style = MaterialTheme.typography.headlineMedium
                    )
                    Text(
                        text = String.format(Locale.US, strings.srvConfiguredActiveFmt, servers.size, activeIds.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(modifier = Modifier.height(6.dp))

            val hasActiveMdns = servers.any { it.id in activeIds && it.mdnsEnabled }
            if (hasActiveMdns && !mdnsStatus.isResponderRunning && mdnsStatus.errorMessage != null) {
                Surface(
                    color = AmberWarn.copy(alpha = 0.12f),
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(1.dp, AmberWarn.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Warning,
                            contentDescription = "mDNS",
                            tint = AmberWarn,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = String.format(Locale.US, strings.srvMdnsWarningFmt, mdnsStatus.errorMessage.orEmpty()),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            if (servers.isEmpty()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.FolderOpen,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(34.dp)
                        )
                        Text(
                            text = strings.srvEmptyTitle,
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = strings.srvEmptySubtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(
                            onClick = onCreateServer,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize()
                                .testTag("servers_create_custom_button")
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(strings.srvConfigureBtn, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(if (isWideLayout) 2 else 1),
                    verticalArrangement = Arrangement.spacedBy(cardGap),
                    horizontalArrangement = Arrangement.spacedBy(cardGap),
                    contentPadding = PaddingValues(bottom = 76.dp)
                ) {
                    items(servers, key = { it.id }) { server ->
                        ServerInstanceCard(
                            server = server,
                            isRunning = server.id in activeIds,
                            errorMessage = errorsMap[server.id],
                            stats = statsMap[server.id] ?: ServerRuntimeStats(server.id),
                            localIps = localIps,
                            onToggle = { enabled -> viewModel.toggleServer(server, enabled) },
                            onEdit = { onEditServer(server.id) },
                            onDelete = { pendingDeleteServer = server },
                            onPreviewFolder = {
                                viewModel.loadFolderPreview(server)
                                previewServer = server
                            },
                            onTest = {
                                val host = server.hostnames.firstOrNull() ?: "localhost"
                                viewModel.selectDashboardServer(server.id)
                                viewModel.runDiagnosticRequest(server, host, "/")
                                onTestAndGoDashboard(server)
                            },
                            onCopyUrl = { host ->
                                copyUrl(server.urlForHost(host))
                            },
                            onOpenUrl = { host ->
                                openUrl(server, server.urlForHost(host))
                            },
                            onShowQr = { qrServer = server }
                        )
                    }
                }
            }
        }
    }

    pendingDeleteServer?.let { srv ->
        AlertDialog(
            onDismissRequest = { pendingDeleteServer = null },
            title = { Text(String.format(Locale.US, strings.srvDeleteTitleFmt, srv.name)) },
            text = {
                Text(strings.srvDeleteBody)
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteServer(srv.id)
                        pendingDeleteServer = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CoralError)
                ) {
                    Text(strings.delete)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteServer = null }) {
                    Text(strings.cancel)
                }
            }
        )
    }

    previewServer?.let { srv ->
        FolderContentsSheet(
            server = srv,
            entries = previewEntries,
            onDismiss = { previewServer = null }
        )
    }

    qrServer?.let { srv ->
        val qrOptions = buildList {
            localIps.firstOrNull()?.let { ip ->
                add(QrTargetOption("IP LAN ($ip)", srv.urlForHost(ip)))
            }
            srv.hostnames.forEach { host ->
                add(QrTargetOption(host, srv.urlForHost(host)))
            }
            if (isEmpty()) {
                add(QrTargetOption(strings.srvQrLocalLabel, srv.urlForHost("127.0.0.1")))
            }
        }
        QrCodeDialog(
            title = String.format(Locale.US, strings.srvQrTitleFmt, srv.name),
            subtitle = strings.srvQrSubtitle,
            options = qrOptions,
            onCopyUrl = { copyUrl(it) },
            onDismiss = { qrServer = null }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ServerInstanceCard(
    server: ServerInstance,
    isRunning: Boolean,
    errorMessage: String?,
    stats: ServerRuntimeStats,
    localIps: List<String>,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onPreviewFolder: () -> Unit,
    onTest: () -> Unit,
    onCopyUrl: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    onShowQr: () -> Unit
) {
    val strings = LocalAppStrings.current
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(
            1.dp,
            if (isRunning) MaterialTheme.colorScheme.primary.copy(alpha = 0.50f) else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (isRunning) {
                        Modifier.background(
                            Brush.horizontalGradient(
                                colors = listOf(
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.08f),
                                    Color.Transparent
                                )
                            )
                        )
                    } else Modifier
                )
        ) {
        Column(
            modifier = Modifier.padding(9.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            // Top Row: Name + Switch
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = server.name,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        StatusPill(isActive = isRunning)
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.FolderOpen,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = server.folderDisplayName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Switch(
                    checked = server.isEnabled,
                    onCheckedChange = onToggle,
                    modifier = Modifier.testTag("server_toggle_${server.id}")
                )
            }

            if (!errorMessage.isNullOrBlank()) {
                Surface(
                    color = CoralError.copy(alpha = 0.14f),
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(1.dp, CoralError.copy(alpha = 0.4f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Warning,
                            contentDescription = strings.srvErrorDesc,
                            tint = CoralError,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = CoralError
                        )
                    }
                }
            }

            // Protocol, SSL, mDNS badges
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                ProtocolBadge(isHttps = server.sslEnabled, port = server.port)
                if (server.sslEnabled) {
                    val sslLabel = when (server.sslMode) {
                        SslMode.SELF_SIGNED -> "SSL Auto-SAN"
                        SslMode.CUSTOM_PKCS12 -> "SSL PKCS#12"
                        SslMode.CUSTOM_PEM -> "SSL PEM"
                        SslMode.LETS_ENCRYPT -> "SSL Let's Encrypt"
                        SslMode.NONE -> "HTTP"
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.VerifiedUser,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(11.dp)
                            )
                            Text(
                                text = sslLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
                if (server.mdnsEnabled) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Public,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(11.dp)
                            )
                            Text(
                                text = "mDNS",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                if (server.backendApiEnabled) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Storage,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(11.dp)
                            )
                            Text(
                                text = strings.srvDataApiBadge,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                if (server.pythonEnabled) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Code,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(11.dp)
                            )
                            Text(
                                text = "Python",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                if (server.babyFeedApiEnabled) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Sync,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(11.dp)
                            )
                            Text(
                                text = "API /api",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                if (server.spaFallback) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = "SPA",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                        )
                    }
                }
                if (!server.sslEnabled && server.httpRedirectHttps) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = "→ HTTPS",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                        )
                    }
                }
                if (server.autoStartOnBoot) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = strings.srvBootBadge,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                        )
                    }
                }
            }

            // Multi-address Wi-Fi LAN + .local + loopback chips
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                localIps.firstOrNull()?.let { lanIp ->
                    HostChip(
                        host = lanIp,
                        isHttps = server.sslEnabled,
                        port = server.port,
                        accent = MaterialTheme.colorScheme.secondary,
                        badge = strings.srvWifiBadge,
                        onCopy = { onCopyUrl(lanIp) },
                        onOpen = { onOpenUrl(lanIp) }
                    )
                }
                server.hostnames.forEach { host ->
                    HostChip(
                        host = host,
                        isHttps = server.sslEnabled,
                        port = server.port,
                        badge = if (host.endsWith(".local", ignoreCase = true)) "mDNS" else null,
                        onCopy = { onCopyUrl(host) },
                        onOpen = { onOpenUrl(host) }
                    )
                }
                HostChip(
                    host = "127.0.0.1",
                    isHttps = server.sslEnabled,
                    port = server.port,
                    accent = MaterialTheme.colorScheme.primary,
                    badge = strings.srvAndroidOnlyBadge,
                    onCopy = { onCopyUrl("127.0.0.1") },
                    onOpen = { onOpenUrl("127.0.0.1") }
                )
            }

            // Per-server traffic counters
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = String.format(Locale.US, strings.srvReqBytesFmt, stats.totalRequests, Formatters.formatBytes(stats.totalBytesSent)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                    IconButton(
                        onClick = onShowQr,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("qr_server_${server.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.QrCode2,
                            contentDescription = strings.srvQrDesc,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    IconButton(
                        onClick = onPreviewFolder,
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Icon(
                            imageVector = Icons.Filled.FolderOpen,
                            contentDescription = strings.srvViewFilesDesc,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    if (isRunning) {
                        IconButton(
                            onClick = onTest,
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Send,
                                contentDescription = strings.srvTestMonitorDesc,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                    IconButton(
                        onClick = onEdit,
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Edit,
                            contentDescription = strings.srvEditServerDesc,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DeleteOutline,
                            contentDescription = strings.srvDeleteServerDesc,
                            tint = CoralError,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }
        }
        }
    }
}
