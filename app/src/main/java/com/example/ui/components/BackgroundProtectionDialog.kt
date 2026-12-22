package com.example.ui.components

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DataUsage
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.SettingsApplications
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.service.BackgroundProtectionHelper
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CoralError
import com.example.ui.theme.EmeraldPulse
import java.util.Locale

@Composable
fun BackgroundProtectionDialog(
    onDismiss: () -> Unit,
    onRefreshServerHealth: () -> Unit = {}
) {
    val context = LocalContext.current
    val strings = LocalAppStrings.current
    var report by remember { mutableStateOf(BackgroundProtectionHelper.inspect(context)) }

    fun refreshProtectionReport() {
        report = BackgroundProtectionHelper.inspect(context)
        BackgroundProtectionHelper.inspectUnusedAppRestrictionsAsync(context) { disabled ->
            report = report.copy(isHibernationDisabled = disabled)
        }
    }

    LaunchedEffect(Unit) {
        refreshProtectionReport()
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshProtectionReport()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        refreshProtectionReport()
    }

    val unusedRestrictionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        refreshProtectionReport()
    }

    fun openUnusedAppRestrictions() {
        runCatching {
            val intent = BackgroundProtectionHelper.buildManageUnusedAppRestrictionsIntent(context)
            unusedRestrictionsLauncher.launch(intent)
        }.onFailure {
            BackgroundProtectionHelper.openAppSystemDetails(context)
        }
    }

    fun requestNextPendingPermission() {
        when {
            !report.hasNotificationPermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            !report.isIgnoringBatteryOptimizations -> {
                BackgroundProtectionHelper.requestIgnoreBatteryOptimizations(context)
            }
            !report.canScheduleExactAlarms -> {
                BackgroundProtectionHelper.requestExactAlarmPermission(context)
            }
            !report.isBackgroundDataUnrestricted -> {
                BackgroundProtectionHelper.requestUnrestrictedBackgroundData(context)
            }
            report.isBackgroundRestrictedBySystem -> {
                BackgroundProtectionHelper.openAppSystemDetails(context)
            }
            report.isPowerSaveModeEnabled -> {
                BackgroundProtectionHelper.openPowerSaverSettings(context)
            }
            report.isSystemProcessLimiterEnabled == true -> {
                BackgroundProtectionHelper.openOemBackgroundProcessManager(context)
            }
            !report.isHibernationDisabled -> {
                openUnusedAppRestrictions()
            }
            report.hasOemAutoStartManager -> {
                BackgroundProtectionHelper.openOemAutoStartSettings(context)
            }
            report.hasOemBackgroundProcessManager -> {
                BackgroundProtectionHelper.openOemBackgroundProcessManager(context)
            }
            else -> {
                BackgroundProtectionHelper.openAppSystemDetails(context)
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Filled.Shield,
                contentDescription = null,
                tint = when {
                    report.hasSystemBlockingRisk -> CoralError
                    report.isFullyProtectedCore -> EmeraldPulse
                    else -> AmberWarn
                }
            )
        },
        title = {
            Text(
                text = String.format(Locale.US, strings.bpTitleFmt, report.coreGranted, report.coreTotal),
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 440.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = strings.bpDesc,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (report.hasSystemBlockingRisk) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = CoralError.copy(alpha = 0.10f),
                        border = BorderStroke(1.dp, CoralError.copy(alpha = 0.45f))
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.WarningAmber,
                                    contentDescription = null,
                                    tint = CoralError,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = strings.bpBlockingHeader,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = CoralError,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            if (report.isBackgroundRestrictedBySystem) {
                                Text(
                                    text = strings.bpBgRestrictedBullet,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                OutlinedButton(
                                    onClick = { BackgroundProtectionHelper.openAppSystemDetails(context) },
                                    modifier = Modifier.fillMaxWidth(),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Text(strings.bpOpenAppBatteryBtn, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                            if (report.isPowerSaveModeEnabled) {
                                Text(
                                    text = strings.bpPowerSaveBullet,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                OutlinedButton(
                                    onClick = { BackgroundProtectionHelper.openPowerSaverSettings(context) },
                                    modifier = Modifier.fillMaxWidth(),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Icon(Icons.Filled.BatterySaver, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(strings.bpDisablePowerSaveBtn, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                            if (report.isSystemProcessLimiterEnabled == true) {
                                Text(
                                    text = strings.bpLimiterBullet,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                OutlinedButton(
                                    onClick = { BackgroundProtectionHelper.openOemBackgroundProcessManager(context) },
                                    modifier = Modifier.fillMaxWidth(),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Text(strings.bpFreeLimiterBtn, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }

                PermissionCheckRow(
                    icon = Icons.Filled.BatteryChargingFull,
                    title = strings.bpBatteryTitle,
                    subtitle = strings.bpBatterySub,
                    granted = report.isIgnoringBatteryOptimizations,
                    actionLabel = strings.bpAllowBtn,
                    activeContentDesc = strings.active,
                    onClick = { BackgroundProtectionHelper.requestIgnoreBatteryOptimizations(context) }
                )

                PermissionCheckRow(
                    icon = Icons.Filled.NotificationsActive,
                    title = strings.bpNotifTitle,
                    subtitle = strings.bpNotifSub,
                    granted = report.hasNotificationPermission,
                    actionLabel = strings.bpActivateBtn,
                    activeContentDesc = strings.active,
                    onClick = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            BackgroundProtectionHelper.openAppSystemDetails(context)
                        }
                    }
                )

                PermissionCheckRow(
                    icon = Icons.Filled.Alarm,
                    title = strings.bpExactAlarmTitle,
                    subtitle = strings.bpExactAlarmSub,
                    granted = report.canScheduleExactAlarms,
                    actionLabel = strings.bpAuthorizeBtn,
                    activeContentDesc = strings.active,
                    onClick = { BackgroundProtectionHelper.requestExactAlarmPermission(context) }
                )

                PermissionCheckRow(
                    icon = Icons.Filled.DataUsage,
                    title = strings.bpBgDataTitle,
                    subtitle = strings.bpBgDataSub,
                    granted = report.isBackgroundDataUnrestricted,
                    actionLabel = strings.bpFreeBtn,
                    activeContentDesc = strings.active,
                    onClick = { BackgroundProtectionHelper.requestUnrestrictedBackgroundData(context) }
                )

                PermissionCheckRow(
                    icon = Icons.Filled.LockOpen,
                    title = strings.bpHibernationTitle,
                    subtitle = strings.bpHibernationSub,
                    granted = report.isHibernationDisabled,
                    actionLabel = strings.bpAdjustBtn,
                    activeContentDesc = strings.active,
                    onClick = { openUnusedAppRestrictions() }
                )

                if (report.hasOemAutoStartManager || report.hasOemBackgroundProcessManager) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Text(
                        text = strings.bpOemSectionTitle,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (report.hasOemAutoStartManager) {
                        OutlinedButton(
                            onClick = { BackgroundProtectionHelper.openOemAutoStartSettings(context) },
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Filled.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(strings.bpOemAutoStartBtn, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    if (report.hasOemBackgroundProcessManager) {
                        OutlinedButton(
                            onClick = { BackgroundProtectionHelper.openOemBackgroundProcessManager(context) },
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Filled.RocketLaunch, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(strings.bpOemProcMgrBtn, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }

                OutlinedButton(
                    onClick = { BackgroundProtectionHelper.openAppSystemDetails(context) },
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Icon(Icons.Filled.SettingsApplications, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(strings.bpAppSettingsBtn, style = MaterialTheme.typography.labelMedium)
                }

                OutlinedButton(
                    onClick = { BackgroundProtectionHelper.openWifiSettings(context) },
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Icon(Icons.Filled.Wifi, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(strings.bpWifiSettingsBtn, style = MaterialTheme.typography.labelMedium)
                }

                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(
                        text = strings.bpChecklist,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }
        },
        confirmButton = {
            if (!report.isFullyProtectedCore || report.hasSystemBlockingRisk) {
                Button(
                    onClick = { requestNextPendingPermission() },
                    modifier = Modifier.testTag("activate_next_perm_button")
                ) {
                    Text(strings.bpNextPermBtn)
                }
            } else {
                Button(
                    onClick = {
                        onRefreshServerHealth()
                        onDismiss()
                    },
                    modifier = Modifier.testTag("perms_done_button")
                ) {
                    Text(strings.bpDoneBtn)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(strings.close)
            }
        }
    )
}

@Composable
private fun PermissionCheckRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    granted: Boolean,
    actionLabel: String,
    activeContentDesc: String,
    onClick: () -> Unit
) {
    val accent = if (granted) EmeraldPulse else AmberWarn
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.35f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(18.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (granted) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = activeContentDesc,
                    tint = EmeraldPulse,
                    modifier = Modifier.size(18.dp)
                )
            } else {
                OutlinedButton(
                    onClick = onClick,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.WarningAmber,
                        contentDescription = null,
                        tint = AmberWarn,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(actionLabel, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}
