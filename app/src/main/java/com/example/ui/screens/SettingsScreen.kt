package com.example.ui.screens

import android.Manifest
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.SettingsApplications
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.settings.AppLanguage
import com.example.data.settings.AppThemePalette
import com.example.data.settings.QuietScheduleHelper
import com.example.data.settings.ThemeMode
import com.example.data.settings.UiDensity
import com.example.service.BackgroundProtectionHelper
import com.example.service.FileServerForegroundService
import com.example.ui.components.BackgroundProtectionDialog
import com.example.ui.components.Formatters
import com.example.ui.i18n.AppStrings
import com.example.ui.i18n.AppStringsRegistry
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CoralError
import com.example.ui.theme.EmeraldPulse
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.LocalUiDensity
import com.example.ui.viewmodel.MainViewModel
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: MainViewModel,
    isWideLayout: Boolean,
    isCompactHeight: Boolean = false,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val strings = LocalAppStrings.current
    val settings by viewModel.appSettings.collectAsStateWithLifecycle()
    val lockStatus by viewModel.backgroundLockStatus.collectAsStateWithLifecycle()
    val quietScheduleState by viewModel.quietScheduleState.collectAsStateWithLifecycle()
    val activeIds by viewModel.activeServerIds.collectAsStateWithLifecycle()
    val localIps by viewModel.localIpAddresses.collectAsStateWithLifecycle()
    val mdnsStatus by viewModel.mdnsStatus.collectAsStateWithLifecycle()
    val pushSubs by viewModel.babyFeedPushSubs.collectAsStateWithLifecycle()
    val pushEvents by viewModel.babyFeedPushEvents.collectAsStateWithLifecycle()
    val isSendingTestPush by viewModel.isSendingTestPush.collectAsStateWithLifecycle()
    val lastPushTestStatus by viewModel.lastPushTestStatus.collectAsStateWithLifecycle()
    val density = LocalUiDensity.current

    var showResetConfirm by remember { mutableStateOf(false) }
    var showProtectionDialog by remember { mutableStateOf(false) }
    var pickingTimeTarget by remember { mutableStateOf<String?>(null) } // "start" or "end"
    var protectionReport by remember {
        mutableStateOf(BackgroundProtectionHelper.inspect(context))
    }

    fun refreshProtection() {
        protectionReport = BackgroundProtectionHelper.inspect(context)
        BackgroundProtectionHelper.inspectUnusedAppRestrictionsAsync(context) { disabled ->
            protectionReport = protectionReport.copy(isHibernationDisabled = disabled)
        }
    }

    LaunchedEffect(Unit) {
        refreshProtection()
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshProtection()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val notificationPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted && activeIds.isNotEmpty()) {
            runCatching {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, FileServerForegroundService::class.java).apply {
                        action = FileServerForegroundService.ACTION_START_OR_UPDATE
                    }
                )
            }
        }
        refreshProtection()
    }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        uri?.let { viewModel.exportBackupToUri(it) }
    }

    val importBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { viewModel.importBackupFromUri(it) }
    }

    if (showProtectionDialog) {
        BackgroundProtectionDialog(
            onDismiss = {
                showProtectionDialog = false
                refreshProtection()
            },
            onRefreshServerHealth = { viewModel.triggerBackgroundHealthCheckNow() }
        )
    }

    val horizontalPad = if (density == UiDensity.COMPACT) 8.dp else 10.dp
    val gridSpacing = if (density == UiDensity.COMPACT || isCompactHeight) 6.dp else 8.dp
    val primaryIp = localIps.firstOrNull() ?: "127.0.0.1"

    LazyVerticalGrid(
        columns = GridCells.Fixed(if (isWideLayout) 2 else 1),
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = horizontalPad),
        verticalArrangement = Arrangement.spacedBy(gridSpacing),
        horizontalArrangement = Arrangement.spacedBy(gridSpacing),
        contentPadding = PaddingValues(top = 6.dp, bottom = 18.dp)
    ) {
        // Header Hero Strip
        item(span = { GridItemSpan(maxLineSpan) }) {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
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
                        .padding(if (isCompactHeight) 9.dp else 10.dp)
                ) {
                    if (isWideLayout) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = strings.setHeroTitle,
                                    style = MaterialTheme.typography.headlineMedium
                                )
                                Text(
                                    text = strings.setHeroDescWide,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                DiagnosticPill(
                                    label = String.format(Locale.US, strings.setHeroActiveFmt, activeIds.size, primaryIp),
                                    ok = activeIds.isNotEmpty()
                                )
                                DiagnosticPill(
                                    label = String.format(Locale.US, strings.setHeroPermsFmt, protectionReport.coreGranted, protectionReport.coreTotal),
                                    ok = protectionReport.isFullyProtectedCore
                                )
                            }
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text(
                                text = strings.setHeroTitle,
                                style = MaterialTheme.typography.headlineMedium
                            )
                            Text(
                                text = strings.setHeroDescCompact,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                DiagnosticPill(
                                    label = String.format(Locale.US, strings.setHeroActiveFmt, activeIds.size, primaryIp),
                                    ok = activeIds.isNotEmpty()
                                )
                                DiagnosticPill(
                                    label = String.format(Locale.US, strings.setHeroPermsFmt, protectionReport.coreGranted, protectionReport.coreTotal),
                                    ok = protectionReport.isFullyProtectedCore
                                )
                            }
                        }
                    }
                }
            }
        }

        // Card 0: App Language Selector
        item(span = { GridItemSpan(maxLineSpan) }) {
            SettingsCard(
                title = strings.setLangCardTitle,
                subtitle = strings.setLangCardSubtitle,
                icon = Icons.Filled.Language,
                accent = MaterialTheme.colorScheme.secondary
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    AppLanguage.entries.forEach { lang ->
                        val selected = settings.language == lang
                        val borderColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                        val bgColor = if (selected) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        }
                        Surface(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clip(MaterialTheme.shapes.small)
                                .clickable { viewModel.setLanguage(lang) }
                                .testTag("language_${lang.name.lowercase()}"),
                            shape = MaterialTheme.shapes.small,
                            color = bgColor,
                            border = BorderStroke(if (selected) 1.5.dp else 1.dp, borderColor)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Surface(
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainerHighest
                                    },
                                    shape = RoundedCornerShape(6.dp)
                                ) {
                                    Text(
                                        text = lang.shortBadge,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                        fontWeight = FontWeight.Bold,
                                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                                Text(
                                    text = if (lang == AppLanguage.SYSTEM) strings.setLangSystemOptionLabel else lang.nativeLabel,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                )
                                if (selected) {
                                    Icon(
                                        imageVector = Icons.Filled.Check,
                                        contentDescription = strings.selected,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
                if (settings.language == AppLanguage.SYSTEM) {
                    val resolved = AppStringsRegistry.resolveLanguage(AppLanguage.SYSTEM)
                    Text(
                        text = String.format(Locale.US, strings.setLangSystemResolvedFmt, resolved.nativeLabel),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
            }
        }

        // Card 1: Themes & Appearance
        item {
            SettingsCard(
                title = strings.setAppearanceTitle,
                subtitle = strings.setAppearanceSub,
                icon = Icons.Filled.Palette,
                accent = MaterialTheme.colorScheme.primary
            ) {
                Text(
                    text = strings.setScreenMode,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    ThemeMode.entries.forEachIndexed { idx, mode ->
                        SegmentedButton(
                            selected = settings.themeMode == mode,
                            onClick = { viewModel.setThemeMode(mode) },
                            shape = SegmentedButtonDefaults.itemShape(idx, ThemeMode.entries.size),
                            modifier = Modifier.testTag("theme_mode_${mode.name.lowercase()}")
                        ) {
                            Text(strings.themeModeLabel(mode), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        }
                    }
                }

                Spacer(Modifier.height(4.dp))
                Text(
                    text = strings.setColorPalette,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    AppThemePalette.entries.forEach { palette ->
                        val selected = settings.themePalette == palette && !settings.dynamicColors
                        PaletteOptionRow(
                            palette = palette,
                            strings = strings,
                            selected = selected,
                            enabled = !settings.dynamicColors,
                            onClick = { viewModel.setThemePalette(palette) }
                        )
                    }
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SettingsToggleRow(
                        title = strings.setDynamicColorsTitle,
                        subtitle = strings.setDynamicColorsSub,
                        checked = settings.dynamicColors,
                        testTag = "dynamic_colors_switch",
                        onCheckedChange = { viewModel.setDynamicColors(it) }
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text(
                    text = strings.setUiDensity,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    UiDensity.entries.forEachIndexed { idx, uiDensity ->
                        SegmentedButton(
                            selected = settings.uiDensity == uiDensity,
                            onClick = { viewModel.setUiDensity(uiDensity) },
                            shape = SegmentedButtonDefaults.itemShape(idx, UiDensity.entries.size),
                            modifier = Modifier.testTag("ui_density_${uiDensity.name.lowercase()}")
                        ) {
                            Text(strings.densityLabel(uiDensity), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        }
                    }
                }
            }
        }

        // Card 2: Background, Lock Screen & Notification Links
        item {
            SettingsCard(
                title = strings.setBgTitle,
                subtitle = strings.setBgSubtitle,
                icon = Icons.Filled.Shield,
                accent = MaterialTheme.colorScheme.secondary
            ) {
                if (!protectionReport.isIgnoringBatteryOptimizations || protectionReport.hasSystemBlockingRisk) {
                    val bannerTint = if (protectionReport.hasSystemBlockingRisk) CoralError else AmberWarn
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = bannerTint.copy(alpha = 0.11f),
                        border = BorderStroke(1.dp, bannerTint.copy(alpha = 0.42f))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 9.dp, vertical = 7.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Filled.BatteryChargingFull,
                                contentDescription = null,
                                tint = bannerTint,
                                modifier = Modifier.size(18.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (protectionReport.hasSystemBlockingRisk) {
                                        strings.dashBgBlockingTitle
                                    } else {
                                        String.format(
                                            Locale.US,
                                            strings.dashBgIncompleteTitleFmt,
                                            protectionReport.coreGranted,
                                            protectionReport.coreTotal
                                        )
                                    },
                                    style = MaterialTheme.typography.labelLarge
                                )
                                Text(
                                    text = if (protectionReport.hasSystemBlockingRisk) {
                                        strings.dashBgBlockingDesc
                                    } else {
                                        strings.dashBgIncompleteDesc
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            OutlinedButton(
                                onClick = {
                                    if (!protectionReport.isIgnoringBatteryOptimizations) {
                                        BackgroundProtectionHelper.requestIgnoreBatteryOptimizations(context)
                                    } else {
                                        showProtectionDialog = true
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 9.dp, vertical = 4.dp),
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("battery_optimization_button")
                            ) {
                                Text(
                                    text = if (protectionReport.hasSystemBlockingRisk) strings.dashFix else strings.setBatteryFreeBtn,
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                        }
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    DiagnosticPill("WakeLock", ok = lockStatus.wakeLockHeld)
                    DiagnosticPill("Wi-Fi Lock", ok = lockStatus.wifiLockHeld)
                    DiagnosticPill("Multicast", ok = lockStatus.multicastLockHeld || mdnsStatus.isResponderRunning)
                    DiagnosticPill("Doze Alarm", ok = lockStatus.exactAlarmScheduled)
                    DiagnosticPill(
                        label = if (protectionReport.isIgnoringBatteryOptimizations) strings.setPillBatteryFree else strings.setPillBatteryRestricted,
                        ok = protectionReport.isIgnoringBatteryOptimizations
                    )
                    DiagnosticPill(
                        label = if (protectionReport.canScheduleExactAlarms) strings.setPillExactAlarmsOk else strings.setPillExactAlarmsPending,
                        ok = protectionReport.canScheduleExactAlarms
                    )
                    DiagnosticPill(
                        label = if (protectionReport.isBackgroundDataUnrestricted) strings.setPillDataFree else strings.setPillDataRestricted,
                        ok = protectionReport.isBackgroundDataUnrestricted
                    )
                    DiagnosticPill(
                        label = if (protectionReport.hasNotificationPermission) strings.setPillNotifOk else strings.setPillNotifMissing,
                        ok = protectionReport.hasNotificationPermission
                    )
                    DiagnosticPill(
                        label = if (!protectionReport.isBackgroundRestrictedBySystem) strings.setPillBgFree else strings.setPillBgRestricted,
                        ok = !protectionReport.isBackgroundRestrictedBySystem
                    )
                    DiagnosticPill(
                        label = if (!protectionReport.isPowerSaveModeEnabled) strings.setPillPowerSaveOff else strings.setPillPowerSaveOn,
                        ok = !protectionReport.isPowerSaveModeEnabled
                    )
                    protectionReport.isSystemProcessLimiterEnabled?.let { limiterActive ->
                        DiagnosticPill(
                            label = if (!limiterActive) strings.setPillLimiterOff else strings.setPillLimiterOn,
                            ok = !limiterActive
                        )
                    }
                    if (lockStatus.recoveryCount > 0) {
                        DiagnosticPill(String.format(Locale.US, strings.setPillRecoveriesFmt, lockStatus.recoveryCount), ok = true)
                    }
                }

                if (lockStatus.lastHealthCheckAt > 0L) {
                    Text(
                        text = String.format(Locale.US, strings.setLastBgCheckFmt, Formatters.formatTime(lockStatus.lastHealthCheckAt)),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                SettingsToggleRow(
                    title = strings.setMaxPerfTitle,
                    subtitle = strings.setMaxPerfSub,
                    checked = settings.maxBackgroundPerformance,
                    testTag = "max_bg_perf_switch",
                    onCheckedChange = { checked ->
                        viewModel.updateAppSettings { it.copy(maxBackgroundPerformance = checked) }
                    }
                )

                SettingsToggleRow(
                    title = strings.setAggressiveAlarmTitle,
                    subtitle = strings.setAggressiveAlarmSub,
                    checked = settings.aggressiveKeepAliveAlarm,
                    testTag = "aggressive_alarm_switch",
                    onCheckedChange = { checked ->
                        viewModel.updateAppSettings { it.copy(aggressiveKeepAliveAlarm = checked) }
                    }
                )

                Text(
                    text = strings.setWatchdogTitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf(0 to strings.setWatchdogOff, 10 to "10s", 15 to "15s", 20 to "20s", 45 to "45s", 90 to "90s").forEach { (sec, label) ->
                        FilterChip(
                            selected = settings.keepAliveWatchdogSeconds == sec,
                            onClick = {
                                viewModel.updateAppSettings { it.copy(keepAliveWatchdogSeconds = sec) }
                            },
                            label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.secondary.copy(alpha = 0.2f),
                                selectedLabelColor = MaterialTheme.colorScheme.secondary
                            )
                        )
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                SettingsToggleRow(
                    title = strings.setNotifStatsTitle,
                    subtitle = strings.setNotifStatsSub,
                    checked = settings.showStatsInNotification,
                    testTag = "notif_stats_switch",
                    onCheckedChange = { checked ->
                        viewModel.updateAppSettings { it.copy(showStatsInNotification = checked) }
                    }
                )
                SettingsToggleRow(
                    title = strings.setNotifLinksTitle,
                    subtitle = strings.setNotifLinksSub,
                    checked = settings.showLinksInNotification,
                    testTag = "notif_links_switch",
                    onCheckedChange = { checked ->
                        viewModel.updateAppSettings { it.copy(showLinksInNotification = checked) }
                    }
                )
                SettingsToggleRow(
                    title = strings.setLockLinksTitle,
                    subtitle = strings.setLockLinksSub,
                    checked = settings.showLinksOnLockScreen,
                    testTag = "lockscreen_links_switch",
                    onCheckedChange = { checked ->
                        viewModel.updateAppSettings { it.copy(showLinksOnLockScreen = checked) }
                    }
                )
                SettingsToggleRow(
                    title = strings.setAutoStartTitle,
                    subtitle = strings.setAutoStartSub,
                    checked = settings.autoStartOnAppLaunch,
                    testTag = "auto_start_launch_switch",
                    onCheckedChange = { checked ->
                        viewModel.updateAppSettings { it.copy(autoStartOnAppLaunch = checked) }
                    }
                )

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Button(
                        onClick = { showProtectionDialog = true },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier.testTag("settings_permissions_wizard_button")
                    ) {
                        Icon(Icons.Filled.Shield, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            String.format(Locale.US, strings.setPermsWizardBtnFmt, protectionReport.coreGranted, protectionReport.coreTotal),
                            style = MaterialTheme.typography.labelMedium
                        )
                    }

                    OutlinedButton(
                        onClick = { viewModel.triggerBackgroundHealthCheckNow() },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier.testTag("sync_health_now_button")
                    ) {
                        Icon(Icons.Filled.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(strings.setCheckNowBtn, style = MaterialTheme.typography.labelMedium)
                    }

                    if (!protectionReport.isIgnoringBatteryOptimizations) {
                        OutlinedButton(
                            onClick = { BackgroundProtectionHelper.requestIgnoreBatteryOptimizations(context) },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier.testTag("settings_battery_opt_button")
                        ) {
                            Icon(Icons.Filled.BatteryChargingFull, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(strings.setBatteryFreeBtn, style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    if (!protectionReport.canScheduleExactAlarms) {
                        OutlinedButton(
                            onClick = { BackgroundProtectionHelper.requestExactAlarmPermission(context) },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Text(strings.setExactAlarmsBtn, style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    if (!protectionReport.isBackgroundDataUnrestricted) {
                        OutlinedButton(
                            onClick = { BackgroundProtectionHelper.requestUnrestrictedBackgroundData(context) },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Text(strings.setDataFreeBtn, style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    if (!protectionReport.hasNotificationPermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        OutlinedButton(
                            onClick = { notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Filled.NotificationsActive, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(strings.setEnableNotifBtn, style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    if (protectionReport.hasOemAutoStartManager) {
                        OutlinedButton(
                            onClick = { BackgroundProtectionHelper.openOemAutoStartSettings(context) },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Text(strings.setAutoStartMgrBtn, style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    if (protectionReport.hasOemBackgroundProcessManager) {
                        OutlinedButton(
                            onClick = { BackgroundProtectionHelper.openOemBackgroundProcessManager(context) },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Text(strings.setProcMgrBtn, style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    if (protectionReport.isPowerSaveModeEnabled) {
                        OutlinedButton(
                            onClick = { BackgroundProtectionHelper.openPowerSaverSettings(context) },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Text(strings.setPowerSaverBtn, style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    OutlinedButton(
                        onClick = { BackgroundProtectionHelper.openWifiSettings(context) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Text(strings.setWifiSettingsBtn, style = MaterialTheme.typography.labelMedium)
                    }

                    OutlinedButton(
                        onClick = { BackgroundProtectionHelper.openAppSystemDetails(context) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Icon(Icons.Filled.SettingsApplications, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(strings.setSystemSettingsBtn, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }

        // Card 2.5: Scheduled Off-Hours Interval
        item {
            val startText = QuietScheduleHelper.formatMinuteOfDay(settings.scheduledOffStartMinute)
            val endText = QuietScheduleHelper.formatMinuteOfDay(settings.scheduledOffEndMinute)
            val isEqualRange = settings.scheduledOffStartMinute == settings.scheduledOffEndMinute
            val isOvernight = settings.scheduledOffStartMinute > settings.scheduledOffEndMinute
            val isCurrentlyPaused = quietScheduleState.pausedServerIds.isNotEmpty()
            val cardAccent = when {
                !settings.scheduledOffEnabled -> MaterialTheme.colorScheme.secondary
                isEqualRange || quietScheduleState.isInOffWindow -> AmberWarn
                else -> EmeraldPulse
            }

            SettingsCard(
                title = strings.setQuietTitle,
                subtitle = strings.setQuietSubtitle,
                icon = Icons.Filled.Bedtime,
                accent = cardAccent
            ) {
                SettingsToggleRow(
                    title = strings.setQuietToggleTitle,
                    subtitle = strings.setQuietToggleSub,
                    checked = settings.scheduledOffEnabled,
                    testTag = "quiet_schedule_switch",
                    onCheckedChange = { checked -> viewModel.setScheduledOffEnabled(checked) }
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val statusLabel = when {
                        !settings.scheduledOffEnabled -> strings.setQuietInactive
                        isEqualRange -> strings.setQuietEqualRange
                        quietScheduleState.isInOffWindow && isCurrentlyPaused ->
                            String.format(Locale.US, strings.setQuietPausedFmt, startText, endText, quietScheduleState.pausedServerIds.size)
                        quietScheduleState.isInOffWindow -> String.format(Locale.US, strings.setQuietInsideFmt, startText, endText)
                        else -> String.format(Locale.US, strings.setQuietScheduledFmt, startText, endText)
                    }
                    DiagnosticPill(
                        label = statusLabel,
                        ok = settings.scheduledOffEnabled && !isEqualRange && !quietScheduleState.isInOffWindow
                    )
                    if (settings.scheduledOffEnabled && !isEqualRange) {
                        DiagnosticPill(
                            label = if (isOvernight) strings.setQuietOvernight else strings.setQuietSameDay,
                            ok = true
                        )
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TimeSlotPickerButton(
                        label = strings.setQuietStartLabel,
                        timeText = startText,
                        enabled = settings.scheduledOffEnabled,
                        testTag = "quiet_start_time_button",
                        onClick = { pickingTimeTarget = "start" },
                        modifier = Modifier.weight(1f)
                    )
                    TimeSlotPickerButton(
                        label = strings.setQuietEndLabel,
                        timeText = endText,
                        enabled = settings.scheduledOffEnabled,
                        testTag = "quiet_end_time_button",
                        onClick = { pickingTimeTarget = "end" },
                        modifier = Modifier.weight(1f)
                    )
                }

                Text(
                    text = strings.setQuietQuickPresets,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val presets = listOf(
                        Triple(23 * 60, 7 * 60, "23:00 – 07:00"),
                        Triple(0, 8 * 60, "00:00 – 08:00"),
                        Triple(22 * 60, 6 * 60, "22:00 – 06:00"),
                        Triple(13 * 60, 15 * 60, "13:00 – 15:00")
                    )
                    presets.forEach { (startMin, endMin, label) ->
                        val selected = settings.scheduledOffStartMinute == startMin &&
                            settings.scheduledOffEndMinute == endMin
                        FilterChip(
                            selected = selected,
                            enabled = settings.scheduledOffEnabled,
                            onClick = {
                                viewModel.setScheduledOffInterval(startMin, endMin)
                            },
                            label = {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily)
                                )
                            }
                        )
                    }
                }

                if (isCurrentlyPaused) {
                    Surface(
                        color = AmberWarn.copy(alpha = 0.12f),
                        shape = MaterialTheme.shapes.small,
                        border = BorderStroke(1.dp, AmberWarn.copy(alpha = 0.42f))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(
                                    text = String.format(Locale.US, strings.setQuietPausedBannerFmt, quietScheduleState.pausedServerIds.size),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = AmberWarn
                                )
                                Text(
                                    text = String.format(Locale.US, strings.setQuietResumeAutoFmt, endText),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            OutlinedButton(
                                onClick = { viewModel.resumePausedFromQuietScheduleNow() },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier.testTag("quiet_resume_now_button")
                            ) {
                                Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(strings.dashResume, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }

        // Card 3: Network, HTTP & Engine Performance
        item {
            SettingsCard(
                title = strings.setHttpTitle,
                subtitle = strings.setHttpSubtitle,
                icon = Icons.Filled.Speed,
                accent = MaterialTheme.colorScheme.primary
            ) {
                SettingsToggleRow(
                    title = strings.setTcpLowLatTitle,
                    subtitle = strings.setTcpLowLatSub,
                    checked = settings.lowLatencyTcp,
                    testTag = "low_latency_tcp_switch",
                    onCheckedChange = { checked ->
                        viewModel.updateAppSettings { it.copy(lowLatencyTcp = checked) }
                    }
                )
                SettingsToggleRow(
                    title = strings.setHttpKeepAliveTitle,
                    subtitle = strings.setHttpKeepAliveSub,
                    checked = settings.httpKeepAliveEnabled,
                    testTag = "http_keepalive_switch",
                    onCheckedChange = { checked ->
                        viewModel.updateAppSettings { it.copy(httpKeepAliveEnabled = checked) }
                    }
                )
                SettingsToggleRow(
                    title = strings.setGzipTitle,
                    subtitle = strings.setGzipSub,
                    checked = settings.gzipEnabled,
                    testTag = "gzip_switch",
                    onCheckedChange = { checked ->
                        viewModel.updateAppSettings { it.copy(gzipEnabled = checked) }
                    }
                )
                SettingsToggleRow(
                    title = strings.setMdnsPeriodicTitle,
                    subtitle = strings.setMdnsPeriodicSub,
                    checked = settings.mdnsPeriodicAnnounce,
                    testTag = "mdns_periodic_switch",
                    onCheckedChange = { checked ->
                        viewModel.updateAppSettings { it.copy(mdnsPeriodicAnnounce = checked) }
                    }
                )

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Text(
                    text = strings.setSocketTimeoutTitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf(10, 20, 45, 60).forEach { sec ->
                        FilterChip(
                            selected = settings.socketTimeoutSeconds == sec,
                            onClick = {
                                viewModel.updateAppSettings { it.copy(socketTimeoutSeconds = sec) }
                            },
                            label = { Text("${sec}s", style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                SettingsToggleRow(
                    title = strings.setPersistLogsTitle,
                    subtitle = strings.setPersistLogsSub,
                    checked = settings.persistTrafficLogs,
                    testTag = "persist_logs_switch",
                    onCheckedChange = { checked ->
                        viewModel.updateAppSettings { it.copy(persistTrafficLogs = checked) }
                    }
                )
                Text(
                    text = strings.setMaxLogsTitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf(100, 250, 500).forEach { limit ->
                        FilterChip(
                            selected = settings.maxLiveLogs == limit,
                            onClick = {
                                viewModel.updateAppSettings { it.copy(maxLiveLogs = limit) }
                            },
                            label = { Text(String.format(Locale.US, strings.setLogsCountFmt, limit), style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
            }
        }

        // Card 3.5: Baby Feed Web Push
        item {
            SettingsCard(
                title = strings.setPushTitle,
                subtitle = strings.setPushSubtitle,
                icon = Icons.Filled.NotificationsActive,
                accent = if (pushSubs.isNotEmpty()) EmeraldPulse else MaterialTheme.colorScheme.secondary
            ) {
                Text(
                    text = String.format(Locale.US, strings.dashBabyFeedPushSummaryFmt, pushSubs.size, pushEvents.size),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = strings.setPushDesc,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = { viewModel.sendTestWebPush() },
                    enabled = !isSendingTestPush,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    modifier = Modifier.testTag("settings_test_push_button")
                ) {
                    if (isSendingTestPush) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.width(8.dp))
                    } else {
                        Icon(Icons.Filled.NotificationsActive, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(strings.dashSendTestPush, style = MaterialTheme.typography.labelMedium)
                }
                lastPushTestStatus?.let { statusText ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                        )
                    }
                }
            }
        }

        // Card 4: Backup & Maintenance
        item {
            SettingsCard(
                title = strings.setBackupTitle,
                subtitle = strings.setBackupSubtitle,
                icon = Icons.Filled.Bolt,
                accent = MaterialTheme.colorScheme.secondary
            ) {
                Text(
                    text = strings.setBackupDesc,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { exportBackupLauncher.launch("localhost-backup.json") },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("settings_export_backup_button")
                    ) {
                        Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(strings.setExportJsonBtn, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(
                        onClick = { importBackupLauncher.launch(arrayOf("application/json", "*/*")) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("settings_import_backup_button")
                    ) {
                        Icon(Icons.Filled.Upload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(strings.setImportJsonBtn, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { viewModel.clearLogs() },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.CleaningServices, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(strings.setClearLogsBtn, maxLines = 1, style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(
                        onClick = { showResetConfirm = true },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = CoralError),
                        border = BorderStroke(1.dp, CoralError.copy(alpha = 0.45f)),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("settings_reset_defaults_button")
                    ) {
                        Icon(Icons.Filled.RestartAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(strings.setResetDefaultsBtn, maxLines = 1, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }

    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            title = { Text(strings.setResetConfirmTitle) },
            text = { Text(strings.setResetConfirmBody) },
            confirmButton = {
                Button(onClick = {
                    viewModel.resetAppSettings()
                    showResetConfirm = false
                }) {
                    Text(strings.setResetConfirmBtn)
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirm = false }) {
                    Text(strings.cancel)
                }
            }
        )
    }

    pickingTimeTarget?.let { target ->
        val isStart = target == "start"
        val currentMinute = if (isStart) settings.scheduledOffStartMinute else settings.scheduledOffEndMinute
        val pickerState = rememberTimePickerState(
            initialHour = currentMinute / 60,
            initialMinute = currentMinute % 60,
            is24Hour = true
        )
        AlertDialog(
            onDismissRequest = { pickingTimeTarget = null },
            title = {
                Text(
                    text = if (isStart) strings.setQuietPickerStartTitle else strings.setQuietPickerEndTitle,
                    style = MaterialTheme.typography.titleMedium
                )
            },
            text = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    contentAlignment = Alignment.Center
                ) {
                    TimePicker(state = pickerState)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val chosenMinute = pickerState.hour * 60 + pickerState.minute
                        if (isStart) {
                            viewModel.setScheduledOffInterval(chosenMinute, settings.scheduledOffEndMinute)
                        } else {
                            viewModel.setScheduledOffInterval(settings.scheduledOffStartMinute, chosenMinute)
                        }
                        pickingTimeTarget = null
                    },
                    modifier = Modifier.testTag("quiet_time_picker_confirm")
                ) {
                    Text(strings.confirm)
                }
            },
            dismissButton = {
                TextButton(onClick = { pickingTimeTarget = null }) {
                    Text(strings.cancel)
                }
            }
        )
    }
}

@Composable
private fun TimeSlotPickerButton(
    label: String,
    timeText: String,
    enabled: Boolean,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val borderColor = if (enabled) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }
    val containerColor = if (enabled) {
        MaterialTheme.colorScheme.surfaceContainerHigh
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }
    Surface(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clip(MaterialTheme.shapes.medium)
            .clickable(enabled = enabled, onClick = onClick)
            .testTag(testTag),
        shape = MaterialTheme.shapes.medium,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.Schedule,
                contentDescription = label,
                tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp)
            )
            Column {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = timeText,
                    style = MaterialTheme.typography.titleMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                    fontWeight = FontWeight.Bold,
                    color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SettingsCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    accent: Color,
    content: @Composable () -> Unit
) {
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    color = accent.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, accent.copy(alpha = 0.3f))
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier
                            .padding(6.dp)
                            .size(16.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            content()
        }
    }
}

@Composable
private fun PaletteOptionRow(
    palette: AppThemePalette,
    strings: AppStrings,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val primaryColor = Color(palette.primaryPreviewHex)
    val secondaryColor = Color(palette.secondaryPreviewHex)
    val borderColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
    val bgColor = if (selected) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.11f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .clip(MaterialTheme.shapes.small)
            .clickable(enabled = enabled, onClick = onClick)
            .testTag("palette_${palette.name.lowercase()}"),
        color = bgColor,
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, borderColor)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy((-4).dp)) {
                Box(
                    modifier = Modifier
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(primaryColor)
                        .border(1.dp, Color.White.copy(alpha = 0.45f), CircleShape)
                )
                Box(
                    modifier = Modifier
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(secondaryColor)
                        .border(1.dp, Color.White.copy(alpha = 0.45f), CircleShape)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = strings.paletteLabel(palette),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = strings.paletteSubtitle(palette),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (selected) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = strings.selected,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    testTag: String? = null,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 10.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = if (testTag != null) Modifier.testTag(testTag) else Modifier
        )
    }
}

@Composable
private fun DiagnosticPill(
    label: String,
    ok: Boolean
) {
    val tint = if (ok) EmeraldPulse else AmberWarn
    Surface(
        color = tint.copy(alpha = 0.14f),
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.35f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(tint)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = tint,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}
