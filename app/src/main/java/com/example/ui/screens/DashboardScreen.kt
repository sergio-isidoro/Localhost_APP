package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DataUsage
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.ServerInstance
import com.example.data.model.TrafficLog
import com.example.data.settings.QuietScheduleHelper
import com.example.data.settings.UiDensity
import com.example.ui.components.ChartMetricMode
import com.example.ui.components.Formatters
import com.example.ui.components.HttpStatusBadge
import com.example.ui.components.LogInspectorSheet
import com.example.ui.components.StatusPill
import com.example.ui.components.TelemetryChart
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CoralError
import com.example.ui.theme.EmeraldPulse
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.LocalUiDensity
import com.example.ui.viewmodel.MainViewModel
import java.util.Locale

@Composable
fun DashboardScreen(
    viewModel: MainViewModel,
    isWideLayout: Boolean,
    isCompactHeight: Boolean = false,
    onCreateServer: () -> Unit,
    onOpenSettings: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val strings = LocalAppStrings.current
    val context = LocalContext.current
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val activeIds by viewModel.activeServerIds.collectAsStateWithLifecycle()
    val statsMap by viewModel.serverStats.collectAsStateWithLifecycle()
    val currentBytesPerSec by viewModel.currentBytesPerSec.collectAsStateWithLifecycle()
    val currentReqPerSec by viewModel.currentRequestsPerSec.collectAsStateWithLifecycle()
    val timeline by viewModel.activeTimeline.collectAsStateWithLifecycle()
    val selectedServerId by viewModel.selectedDashboardServerId.collectAsStateWithLifecycle()
    val liveLogs by viewModel.liveLogs.collectAsStateWithLifecycle()
    val localIps by viewModel.localIpAddresses.collectAsStateWithLifecycle()
    val testResult by viewModel.testResult.collectAsStateWithLifecycle()
    val isTesting by viewModel.isTesting.collectAsStateWithLifecycle()
    val appSettings by viewModel.appSettings.collectAsStateWithLifecycle()
    val quietScheduleState by viewModel.quietScheduleState.collectAsStateWithLifecycle()
    val pushSubs by viewModel.babyFeedPushSubs.collectAsStateWithLifecycle()
    val pushEvents by viewModel.babyFeedPushEvents.collectAsStateWithLifecycle()
    val siteSummaries by viewModel.siteStorageSummaries.collectAsStateWithLifecycle()
    val isSendingTestPush by viewModel.isSendingTestPush.collectAsStateWithLifecycle()
    val lastPushTestStatus by viewModel.lastPushTestStatus.collectAsStateWithLifecycle()
    val density = LocalUiDensity.current

    var chartMode by remember { mutableStateOf(ChartMetricMode.BYTES) }
    var statusFilter by remember { mutableStateOf("ALL") } // ALL, 2XX, ERR
    var logSearchQuery by remember { mutableStateOf("") }
    var inspectedLog by remember { mutableStateOf<TrafficLog?>(null) }
    var regrantTargetServer by remember { mutableStateOf<ServerInstance?>(null) }
    val regrantFolderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        val target = regrantTargetServer
        regrantTargetServer = null
        if (uri != null && target != null) {
            viewModel.regrantFolderWritePermission(target, uri)
        }
    }

    val activeServers = remember(servers, activeIds) {
        servers.filter { it.id in activeIds }
    }

    val filteredStats = remember(statsMap, selectedServerId) {
        if (selectedServerId == null) statsMap.values.toList()
        else listOfNotNull(statsMap[selectedServerId])
    }

    val totalBytes = filteredStats.sumOf { it.totalBytesSent }
    val totalRequests = filteredStats.sumOf { it.totalRequests }
    val totalErrors = filteredStats.sumOf { it.errorRequests }
    val successRate = if (totalRequests == 0L) 100 else (((totalRequests - totalErrors) * 100) / totalRequests).toInt()

    val filteredLogs = remember(liveLogs, selectedServerId, statusFilter, logSearchQuery) {
        val q = logSearchQuery.trim().lowercase()
        liveLogs.filter { log ->
            val serverMatches = selectedServerId == null || log.serverId == selectedServerId
            val statusMatches = when (statusFilter) {
                "2XX" -> log.statusCode in 200..399
                "ERR" -> log.statusCode >= 400 || log.statusCode == 0
                else -> true
            }
            val queryMatches = q.isEmpty() ||
                log.path.lowercase().contains(q) ||
                log.host.lowercase().contains(q) ||
                log.method.lowercase().contains(q) ||
                log.clientIp.lowercase().contains(q) ||
                log.statusCode.toString().contains(q)
            serverMatches && statusMatches && queryMatches
        }
    }

    val exportLogsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        uri?.let { viewModel.exportTrafficLogsToUri(it, filteredLogs) }
    }

    val primaryIp = localIps.firstOrNull() ?: "127.0.0.1"
    val isCompactMode = isCompactHeight || density == UiDensity.COMPACT
    val itemSpacing = if (isCompactMode) 5.dp else 7.dp
    val hPad = if (density == UiDensity.COMPACT) 8.dp else 10.dp

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = hPad, vertical = if (isCompactMode) 6.dp else 8.dp),
        verticalArrangement = Arrangement.spacedBy(itemSpacing)
    ) {
        // Hero Header Bar
        item {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.28f))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                                    MaterialTheme.colorScheme.secondary.copy(alpha = 0.08f),
                                    Color.Transparent
                                )
                            )
                        )
                        .padding(horizontal = 10.dp, vertical = if (isCompactMode) 7.dp else 9.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(
                                text = strings.dashTitle,
                                style = MaterialTheme.typography.headlineMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.horizontalScroll(rememberScrollState())
                            ) {
                                StatusPill(
                                    isActive = activeServers.isNotEmpty(),
                                    activeLabel = String.format(Locale.US, strings.dashActiveCountFmt, activeServers.size),
                                    inactiveLabel = strings.offline
                                )
                                Surface(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable {
                                            copyText(context, primaryIp, String.format(Locale.US, strings.dashIpCopiedFmt, primaryIp))
                                        },
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    shape = RoundedCornerShape(6.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Text(
                                            text = "LAN: $primaryIp",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.secondary
                                        )
                                        Icon(
                                            imageVector = Icons.Filled.ContentCopy,
                                            contentDescription = strings.dashCopyLanIpDesc,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(10.dp)
                                        )
                                    }
                                }
                            }
                        }

                        if (servers.isNotEmpty()) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(
                                    onClick = { viewModel.refreshLocalIps() },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("refresh_ip_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Refresh,
                                        contentDescription = strings.dashRefreshIpDesc,
                                        modifier = Modifier.size(19.dp)
                                    )
                                }
                                if (activeServers.isEmpty()) {
                                    Button(
                                        onClick = { viewModel.startAllServers() },
                                        modifier = Modifier.testTag("start_all_button"),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                    ) {
                                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(strings.dashStart, style = MaterialTheme.typography.labelLarge)
                                    }
                                } else {
                                    OutlinedButton(
                                        onClick = { viewModel.stopAllServers() },
                                        modifier = Modifier.testTag("stop_all_button"),
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = CoralError),
                                        border = BorderStroke(1.dp, CoralError.copy(alpha = 0.5f)),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                    ) {
                                        Icon(Icons.Filled.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(strings.dashStop, style = MaterialTheme.typography.labelLarge)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (appSettings.scheduledOffEnabled &&
            quietScheduleState.isInOffWindow &&
            quietScheduleState.pausedServerIds.isNotEmpty() &&
            activeServers.isEmpty()
        ) {
            item {
                val startTxt = QuietScheduleHelper.formatMinuteOfDay(appSettings.scheduledOffStartMinute)
                val endTxt = QuietScheduleHelper.formatMinuteOfDay(appSettings.scheduledOffEndMinute)
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = AmberWarn.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, AmberWarn.copy(alpha = 0.42f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Lock,
                            contentDescription = null,
                            tint = AmberWarn,
                            modifier = Modifier.size(18.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = String.format(Locale.US, strings.dashQuietPausedTitleFmt, startTxt, endTxt),
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = String.format(Locale.US, strings.dashQuietPausedDescFmt, quietScheduleState.pausedServerIds.size, endTxt),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        OutlinedButton(
                            onClick = { viewModel.resumePausedFromQuietScheduleNow() },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier.testTag("dashboard_quiet_resume_button")
                        ) {
                            Text(strings.dashResume, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }

        // KPI Bento Grid
        item {
            val successLabel = String.format(Locale.US, strings.dashSuccessRateFmt, successRate)
            if (isWideLayout) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    KpiCard(
                        title = strings.dashBandwidth,
                        value = Formatters.formatBandwidth(currentBytesPerSec),
                        subtitle = strings.dashRealtime,
                        icon = Icons.Filled.Speed,
                        accent = MaterialTheme.colorScheme.primary,
                        compact = isCompactMode,
                        modifier = Modifier.weight(1f)
                    )
                    KpiCard(
                        title = strings.dashReqSec,
                        value = "$currentReqPerSec",
                        subtitle = strings.dashInstant,
                        icon = Icons.Filled.SwapVert,
                        accent = MaterialTheme.colorScheme.secondary,
                        compact = isCompactMode,
                        modifier = Modifier.weight(1f)
                    )
                    KpiCard(
                        title = strings.dashDataSent,
                        value = Formatters.formatBytes(totalBytes),
                        subtitle = strings.dashSession,
                        icon = Icons.Filled.DataUsage,
                        accent = MaterialTheme.colorScheme.primary,
                        compact = isCompactMode,
                        modifier = Modifier.weight(1f)
                    )
                    KpiCard(
                        title = strings.dashRequests,
                        value = "$totalRequests",
                        subtitle = successLabel,
                        icon = Icons.Filled.Dns,
                        accent = if (successRate >= 90) MaterialTheme.colorScheme.secondary else AmberWarn,
                        compact = isCompactMode,
                        modifier = Modifier.weight(1f)
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        KpiCard(
                            title = strings.dashBandwidth,
                            value = Formatters.formatBandwidth(currentBytesPerSec),
                            subtitle = strings.dashRealtimeOut,
                            icon = Icons.Filled.Speed,
                            accent = MaterialTheme.colorScheme.primary,
                            compact = isCompactMode,
                            modifier = Modifier.weight(1f)
                        )
                        KpiCard(
                            title = strings.dashReqSec,
                            value = "$currentReqPerSec",
                            subtitle = strings.dashInstantRate,
                            icon = Icons.Filled.SwapVert,
                            accent = MaterialTheme.colorScheme.secondary,
                            compact = isCompactMode,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        KpiCard(
                            title = strings.dashDataSent,
                            value = Formatters.formatBytes(totalBytes),
                            subtitle = strings.dashCurrentSession,
                            icon = Icons.Filled.DataUsage,
                            accent = MaterialTheme.colorScheme.primary,
                            compact = isCompactMode,
                            modifier = Modifier.weight(1f)
                        )
                        KpiCard(
                            title = strings.dashRequests,
                            value = "$totalRequests",
                            subtitle = successLabel,
                            icon = Icons.Filled.Dns,
                            accent = if (successRate >= 90) MaterialTheme.colorScheme.secondary else AmberWarn,
                            compact = isCompactMode,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        // Server Filter Chips
        if (servers.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = selectedServerId == null,
                        onClick = { viewModel.selectDashboardServer(null) },
                        label = {
                            Text(
                                String.format(Locale.US, strings.dashAllServersFmt, servers.size),
                                style = MaterialTheme.typography.labelSmall
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.2f),
                            selectedLabelColor = MaterialTheme.colorScheme.primary
                        )
                    )
                    servers.forEach { srv ->
                        val running = srv.id in activeIds
                        FilterChip(
                            selected = selectedServerId == srv.id,
                            onClick = { viewModel.selectDashboardServer(srv.id) },
                            label = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(srv.name, style = MaterialTheme.typography.labelSmall)
                                    if (running && !srv.usesStandardPort) {
                                        Text(
                                            text = ":${srv.port}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.secondary
                                        )
                                    }
                                }
                            }
                        )
                    }
                }
            }
        }

        // Real-Time Chart + Quick Diagnostic Panel
        item {
            val chartHeight = if (isCompactHeight) 72.dp else 86.dp
            if (isWideLayout && activeServers.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    ChartCard(
                        timeline = timeline,
                        chartMode = chartMode,
                        chartHeight = chartHeight,
                        onModeChange = { chartMode = it },
                        modifier = Modifier.weight(1.25f)
                    )
                    DiagnosticTestCard(
                        activeServers = activeServers,
                        selectedServerId = selectedServerId,
                        isTesting = isTesting,
                        testResult = testResult,
                        onRunTest = { srv, host, path -> viewModel.runDiagnosticRequest(srv, host, path) },
                        modifier = Modifier.weight(1f)
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    ChartCard(
                        timeline = timeline,
                        chartMode = chartMode,
                        chartHeight = chartHeight,
                        onModeChange = { chartMode = it },
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (activeServers.isNotEmpty()) {
                        DiagnosticTestCard(
                            activeServers = activeServers,
                            selectedServerId = selectedServerId,
                            isTesting = isTesting,
                            testResult = testResult,
                            onRunTest = { srv, host, path -> viewModel.runDiagnosticRequest(srv, host, path) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }

        // Baby Feed Web Push Status & Test Panel
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier.padding(9.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.NotificationsActive,
                                contentDescription = null,
                                tint = if (pushSubs.isNotEmpty()) EmeraldPulse else MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = String.format(Locale.US, strings.dashBabyFeedPushSummaryFmt, pushSubs.size, pushEvents.size),
                                style = MaterialTheme.typography.titleSmall
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = strings.dashBabyFeedPushDesc,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = { viewModel.sendTestWebPush() },
                            enabled = !isSendingTestPush,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.testTag("dashboard_test_push_button")
                        ) {
                            if (isSendingTestPush) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp
                                )
                                Spacer(Modifier.width(6.dp))
                            }
                            Text(strings.dashSendTestPush, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    lastPushTestStatus?.let { statusText ->
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                }
            }
        }

        // Per-site localhost-data storage summary & SAF write-permission status
        if (servers.isNotEmpty()) {
            item {
                val siteGroups = remember(servers) {
                    servers
                        .filter { it.folderUri.isNotBlank() }
                        .groupBy { viewModel.normalizeFolderKey(it.folderUri) }
                        .entries
                        .toList()
                }
                if (siteGroups.isNotEmpty()) {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("dashboard_site_data_card"),
                        shape = MaterialTheme.shapes.large,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Column(
                            modifier = Modifier.padding(9.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Folder,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = strings.dashSiteDataCardTitle,
                                    style = MaterialTheme.typography.titleSmall
                                )
                            }
                            siteGroups.forEach { (folderKey, groupServers) ->
                                val primarySrv = groupServers.first()
                                val summary = siteSummaries[folderKey]
                                val folderLabel = summary?.folderDisplayName?.ifBlank { primarySrv.folderDisplayName }
                                    ?: primarySrv.folderDisplayName.ifBlank { primarySrv.name }
                                val totalBytesStr = Formatters.formatBytes(summary?.totalBytes ?: 0L)
                                val bfAccountsCount = summary?.babyFeedUserCount ?: 0
                                val writeMissing = summary?.writePermissionMissing == true

                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    shape = MaterialTheme.shapes.small,
                                    border = BorderStroke(
                                        1.dp,
                                        if (writeMissing) AmberWarn.copy(alpha = 0.55f) else MaterialTheme.colorScheme.outlineVariant
                                    )
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text(
                                            text = groupServers.joinToString(" · ") { it.name },
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = String.format(Locale.US, strings.dashSiteDataPathFmt, folderLabel),
                                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                            color = MaterialTheme.colorScheme.secondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = String.format(
                                                Locale.US,
                                                strings.dashSiteDataStatsFmt,
                                                totalBytesStr,
                                                bfAccountsCount
                                            ),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        if (writeMissing) {
                                            Spacer(modifier = Modifier.height(2.dp))
                                            Surface(
                                                color = AmberWarn.copy(alpha = 0.14f),
                                                shape = MaterialTheme.shapes.small,
                                                border = BorderStroke(1.dp, AmberWarn.copy(alpha = 0.45f))
                                            ) {
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Filled.Warning,
                                                        contentDescription = null,
                                                        tint = AmberWarn,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                    Text(
                                                        text = strings.folderWritePermWarning,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurface,
                                                        modifier = Modifier.weight(1f)
                                                    )
                                                    OutlinedButton(
                                                        onClick = {
                                                            regrantTargetServer = primarySrv
                                                            regrantFolderPicker.launch(null)
                                                        },
                                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                        modifier = Modifier
                                                            .minimumInteractiveComponentSize()
                                                            .testTag("dashboard_regrant_folder_${primarySrv.id}")
                                                    ) {
                                                        Text(
                                                            text = strings.folderRegrantBtn,
                                                            style = MaterialTheme.typography.labelSmall
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Live Request Stream Header + Search
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = strings.dashReqStreamTitle,
                        style = MaterialTheme.typography.titleMedium
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        listOf("ALL" to strings.dashFilterAll, "2XX" to "2xx", "ERR" to strings.dashFilterErr).forEach { (key, label) ->
                            FilterChip(
                                selected = statusFilter == key,
                                onClick = { statusFilter = key },
                                label = { Text(label, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                        if (liveLogs.isNotEmpty()) {
                            IconButton(
                                onClick = { exportLogsLauncher.launch("localhost-logs.json") },
                                modifier = Modifier.testTag("export_logs_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Download,
                                    contentDescription = strings.dashExportLogsDesc,
                                    tint = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            IconButton(
                                onClick = { viewModel.clearLogs() },
                                modifier = Modifier.testTag("clear_logs_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.CleaningServices,
                                    contentDescription = strings.dashClearLogsDesc,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
                if (liveLogs.isNotEmpty()) {
                    OutlinedTextField(
                        value = logSearchQuery,
                        onValueChange = { logSearchQuery = it },
                        placeholder = { Text(strings.dashSearchLogsHint, style = MaterialTheme.typography.bodySmall) },
                        leadingIcon = {
                            Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                        },
                        trailingIcon = {
                            if (logSearchQuery.isNotEmpty()) {
                                IconButton(onClick = { logSearchQuery = "" }) {
                                    Icon(Icons.Filled.Close, contentDescription = strings.dashClearSearchDesc, modifier = Modifier.size(16.dp))
                                }
                            }
                        },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("logs_search_input")
                    )
                }
            }
        }

        if (filteredLogs.isEmpty()) {
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            text = strings.dashWaitingRequests,
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = strings.dashWaitingRequestsHint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else if (isWideLayout) {
            val pairedLogs = filteredLogs.take(60).chunked(2)
            itemsIndexed(
                items = pairedLogs,
                key = { rowIndex, pair ->
                    val first = pair.first()
                    "row_${rowIndex}_${first.id}_${first.timestamp}_${pair.size}"
                }
            ) { _, pair ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TrafficLogRow(
                        log = pair[0],
                        onClick = { inspectedLog = pair[0] },
                        modifier = Modifier.weight(1f)
                    )
                    if (pair.size > 1) {
                        TrafficLogRow(
                            log = pair[1],
                            onClick = { inspectedLog = pair[1] },
                            modifier = Modifier.weight(1f)
                        )
                    } else {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        } else {
            itemsIndexed(
                items = filteredLogs.take(60),
                key = { index, it -> "${it.id}_${it.timestamp}_${it.path}_$index" }
            ) { _, log ->
                TrafficLogRow(
                    log = log,
                    onClick = { inspectedLog = log }
                )
            }
        }
    }

    inspectedLog?.let { log ->
        LogInspectorSheet(
            log = log,
            onDismiss = { inspectedLog = null }
        )
    }
}

@Composable
private fun KpiCard(
    title: String,
    value: String,
    subtitle: String,
    icon: ImageVector,
    accent: Color,
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    Card(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(if (compact) 6.dp else 8.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 1.dp else 2.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(13.dp)
                )
            }
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge.copy(
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold
                ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun ChartCard(
    timeline: List<com.example.data.model.TrafficPoint>,
    chartMode: ChartMetricMode,
    chartHeight: androidx.compose.ui.unit.Dp,
    onModeChange: (ChartMetricMode) -> Unit,
    modifier: Modifier = Modifier
) {
    val strings = LocalAppStrings.current
    Card(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(9.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = strings.dashThroughput60s,
                    style = MaterialTheme.typography.titleSmall
                )
                SingleChoiceSegmentedButtonRow {
                    SegmentedButton(
                        selected = chartMode == ChartMetricMode.BYTES,
                        onClick = { onModeChange(ChartMetricMode.BYTES) },
                        shape = SegmentedButtonDefaults.itemShape(0, 2)
                    ) {
                        Text("KB/s", style = MaterialTheme.typography.labelSmall)
                    }
                    SegmentedButton(
                        selected = chartMode == ChartMetricMode.REQUESTS,
                        onClick = { onModeChange(ChartMetricMode.REQUESTS) },
                        shape = SegmentedButtonDefaults.itemShape(1, 2)
                    ) {
                        Text("Req/s", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            TelemetryChart(
                points = timeline,
                mode = chartMode,
                chartHeight = chartHeight,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun DiagnosticTestCard(
    activeServers: List<ServerInstance>,
    selectedServerId: String?,
    isTesting: Boolean,
    testResult: com.example.data.model.TestRequestResult?,
    onRunTest: (ServerInstance, String, String) -> Unit,
    modifier: Modifier = Modifier
) {
    val strings = LocalAppStrings.current
    val targetServer = remember(activeServers, selectedServerId) {
        activeServers.firstOrNull { it.id == selectedServerId } ?: activeServers.first()
    }
    var selectedHost by remember(targetServer.id, targetServer.hostnames) {
        mutableStateOf(targetServer.hostnames.firstOrNull() ?: "localhost")
    }
    var pathInput by remember { mutableStateOf("/") }

    LaunchedEffect(targetServer.id) {
        selectedHost = targetServer.hostnames.firstOrNull() ?: "localhost"
    }

    Card(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(9.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = strings.dashLocalTestTitle,
                    style = MaterialTheme.typography.titleSmall
                )
                Text(
                    text = if (targetServer.usesStandardPort) {
                        targetServer.scheme.uppercase()
                    } else {
                        "${targetServer.scheme.uppercase()} :${targetServer.port}"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (targetServer.sslEnabled) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary
                )
            }

            // Hostname selector pills
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                targetServer.hostnames.forEach { host ->
                    FilterChip(
                        selected = selectedHost == host,
                        onClick = { selectedHost = host },
                        label = {
                            Text(
                                text = host,
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = pathInput,
                    onValueChange = { pathInput = it },
                    label = { Text(strings.dashPathLabel) },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = { onRunTest(targetServer, selectedHost, pathInput) },
                    enabled = !isTesting,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("send_test_request_button")
                ) {
                    if (isTesting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(strings.dashTestBtn)
                    }
                }
            }

            testResult?.let { res ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(
                        1.dp,
                        if (res.success) EmeraldPulse.copy(alpha = 0.4f) else CoralError.copy(alpha = 0.4f)
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = res.url,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.secondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(Modifier.width(8.dp))
                            HttpStatusBadge(statusCode = res.statusCode)
                        }
                        Text(
                            text = buildString {
                                append("${res.durationMs}ms • ${Formatters.formatBytes(res.bytesReceived)}")
                                if (res.tlsProtocol != null) append(" • ${res.tlsProtocol}")
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (!res.peerCertCn.isNullOrBlank()) {
                            Text(
                                text = String.format(Locale.US, strings.dashCertCnFmt, res.peerCertCn),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (!res.errorMessage.isNullOrBlank()) {
                            Text(
                                text = res.errorMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = CoralError
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TrafficLogRow(
    log: TrafficLog,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .clickable(onClick = onClick),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            HttpStatusBadge(statusCode = log.statusCode)

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(
                        text = log.method,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = log.host,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (log.isHttps) {
                        Icon(
                            imageVector = Icons.Filled.Lock,
                            contentDescription = "HTTPS",
                            tint = EmeraldPulse,
                            modifier = Modifier.size(11.dp)
                        )
                    }
                }
                Text(
                    text = "${log.path} • ${log.serverName}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = Formatters.formatBytes(log.bytesSent),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "${log.durationMs}ms • ${Formatters.formatTime(log.timestamp)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private fun copyText(context: Context, text: String, toastMessage: String) {
    val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cb.setPrimaryClip(ClipData.newPlainText("LocalHost", text))
    Toast.makeText(context, toastMessage, Toast.LENGTH_SHORT).show()
}
