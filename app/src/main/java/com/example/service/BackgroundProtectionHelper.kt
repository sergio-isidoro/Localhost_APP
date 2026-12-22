package com.example.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.AlarmManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.content.PackageManagerCompat
import androidx.core.content.UnusedAppRestrictionsConstants

data class BackgroundProtectionReport(
    val isIgnoringBatteryOptimizations: Boolean,
    val hasNotificationPermission: Boolean,
    val canScheduleExactAlarms: Boolean,
    val isBackgroundDataUnrestricted: Boolean,
    val isHibernationDisabled: Boolean,
    val hasOemAutoStartManager: Boolean,
    val hasOemBackgroundProcessManager: Boolean,
    val isBackgroundRestrictedBySystem: Boolean = false,
    val isPowerSaveModeEnabled: Boolean = false,
    val isSystemProcessLimiterEnabled: Boolean? = null
) {
    val coreTotal: Int = 4
    val coreGranted: Int
        get() = listOf(
            isIgnoringBatteryOptimizations,
            hasNotificationPermission,
            canScheduleExactAlarms,
            isBackgroundDataUnrestricted
        ).count { it }

    val isFullyProtectedCore: Boolean
        get() = coreGranted == coreTotal

    val hasSystemBlockingRisk: Boolean
        get() = isBackgroundRestrictedBySystem ||
            isPowerSaveModeEnabled ||
            isSystemProcessLimiterEnabled == true
}

object BackgroundProtectionHelper {

    private val autoStartComponents = listOf(
        ComponentName("com.transsion.phonemaster", "com.cyin.himgr.widget.activity.AutoStartActivity"),
        ComponentName("com.transsion.phonemaster", "com.cyin.himgr.autostart.AutoStartActivity"),
        ComponentName("com.transsion.phonemaster", "com.transsion.phonemaster.autostart.AutoStartManagementActivity"),
        ComponentName("com.transsion.phonemaster", "com.cyin.himgr.MainActivity"),
        ComponentName("com.transsion.phonemanager", "com.itel.autobootmanager.activity.AutoBootMgrActivity"),
        ComponentName("com.transsion.systemmanager", "com.transsion.systemmanager.autostart.AutoStartActivity"),
        ComponentName("com.transsion.powercenter", "com.transsion.powercenter.autostart.AutoStartActivity"),
        ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
        ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
        ComponentName("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity"),
        ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
        ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
        ComponentName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity")
    )

    private val autoStartPackages = listOf(
        "com.transsion.phonemaster",
        "com.transsion.phonemanager",
        "com.transsion.systemmanager",
        "com.transsion.powercenter"
    )

    private val backgroundProcessManagerComponents = listOf(
        ComponentName("com.mediatek.duraspeed", "com.mediatek.duraspeed.DuraSpeedSettings"),
        ComponentName("com.mediatek.duraspeed", "com.mediatek.duraspeed.MainActivity"),
        ComponentName("com.transsion.powersaving", "com.transsion.powersaving.PowerSavingMainActivity"),
        ComponentName("com.transsion.phonemaster", "com.transsion.phonemaster.powermanager.PowerManagerActivity"),
        ComponentName("com.transsion.phonemaster", "com.cyin.himgr.MainActivity"),
        ComponentName("com.transsion.phonemanager", "com.itel.autobootmanager.activity.AutoBootMgrActivity")
    )

    private val backgroundProcessPackages = listOf(
        "com.mediatek.duraspeed",
        "com.transsion.powersaving",
        "com.transsion.phonemaster",
        "com.transsion.phonemanager"
    )

    fun inspect(context: Context): BackgroundProtectionReport {
        val ignoringBattery = BatteryOptimizationHelper.isIgnoringBatteryOptimizations(context)

        val hasNotif = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED

        val exactAlarms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
                am?.canScheduleExactAlarms() == true
            }.getOrDefault(false)
        } else {
            true
        }

        val bgDataOk = runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.restrictBackgroundStatus != ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
        }.getOrDefault(true)

        val hibernationDisabled = isAutoRevokeWhitelistedFallback(context)

        val backgroundRestrictedBySystem = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                am?.isBackgroundRestricted == true
            }.getOrDefault(false)
        } else {
            false
        }

        val powerSaveModeEnabled = runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isPowerSaveMode == true
        }.getOrDefault(false)

        val systemProcessLimiterEnabled = readProcessLimiterFlag(context)

        val hasAutoStart = findFirstResolvableIntent(context, autoStartComponents, autoStartPackages) != null
        val hasProcessMgr = findFirstResolvableIntent(
            context,
            backgroundProcessManagerComponents,
            backgroundProcessPackages
        ) != null

        return BackgroundProtectionReport(
            isIgnoringBatteryOptimizations = ignoringBattery,
            hasNotificationPermission = hasNotif,
            canScheduleExactAlarms = exactAlarms,
            isBackgroundDataUnrestricted = bgDataOk,
            isHibernationDisabled = hibernationDisabled,
            hasOemAutoStartManager = hasAutoStart,
            hasOemBackgroundProcessManager = hasProcessMgr,
            isBackgroundRestrictedBySystem = backgroundRestrictedBySystem,
            isPowerSaveModeEnabled = powerSaveModeEnabled,
            isSystemProcessLimiterEnabled = systemProcessLimiterEnabled
        )
    }

    private fun readProcessLimiterFlag(context: Context): Boolean? {
        val keys = listOf("setting.duraspeed.enabled", "duraspeed_enabled")
        for (key in keys) {
            val globalVal = runCatching {
                Settings.Global.getInt(context.contentResolver, key, -1)
            }.getOrDefault(-1)
            if (globalVal == 1) return true
            if (globalVal == 0) return false

            val systemVal = runCatching {
                Settings.System.getInt(context.contentResolver, key, -1)
            }.getOrDefault(-1)
            if (systemVal == 1) return true
            if (systemVal == 0) return false
        }
        return null
    }

    fun isDeviceInDozeOrPowerSave(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return pm.isPowerSaveMode || pm.isDeviceIdleMode
    }

    fun requestIgnoreBatteryOptimizations(context: Context) {
        BatteryOptimizationHelper.requestIgnoreBatteryOptimizations(context)
    }

    fun requestExactAlarmPermission(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (launchSafely(context, intent)) return
        }
        openAppSystemDetails(context)
    }

    fun requestUnrestrictedBackgroundData(context: Context) {
        val intent = Intent(Settings.ACTION_IGNORE_BACKGROUND_DATA_RESTRICTIONS_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (launchSafely(context, intent)) return
        openAppSystemDetails(context)
    }

    private fun isAutoRevokeWhitelistedFallback(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { context.packageManager.isAutoRevokeWhitelisted }.getOrDefault(true)
        } else {
            true
        }
    }

    fun inspectUnusedAppRestrictionsAsync(
        context: Context,
        onResult: (hibernationDisabled: Boolean) -> Unit
    ) {
        runCatching {
            val future = PackageManagerCompat.getUnusedAppRestrictionsStatus(context)
            future.addListener({
                val status = runCatching { future.get() }.getOrNull()
                val disabled = when (status) {
                    UnusedAppRestrictionsConstants.FEATURE_NOT_AVAILABLE,
                    UnusedAppRestrictionsConstants.DISABLED -> true
                    UnusedAppRestrictionsConstants.API_30,
                    UnusedAppRestrictionsConstants.API_30_BACKPORT,
                    UnusedAppRestrictionsConstants.API_31 -> false
                    else -> isAutoRevokeWhitelistedFallback(context)
                }
                onResult(disabled)
            }, ContextCompat.getMainExecutor(context))
        }.onFailure {
            onResult(isAutoRevokeWhitelistedFallback(context))
        }
    }

    /**
     * Builds an Activity-result-compatible Intent (WITHOUT FLAG_ACTIVITY_NEW_TASK so Android 11's
     * PermissionController sees getCallingPackage() cleanly and exposes the hibernation toggle).
     */
    @SuppressLint("InlinedApi")
    fun buildManageUnusedAppRestrictionsIntent(context: Context): Intent {
        val compatIntent = runCatching {
            IntentCompat.createManageUnusedAppRestrictionsIntent(context, context.packageName)
        }.getOrNull()
        if (compatIntent != null) {
            compatIntent.removeFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return compatIntent
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val direct = Intent(Intent.ACTION_AUTO_REVOKE_PERMISSIONS).apply {
                data = Uri.fromParts("package", context.packageName, null)
            }
            if (runCatching { direct.resolveActivity(context.packageManager) != null }.getOrDefault(false)) {
                return direct
            }
        }
        return Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
        }
    }

    @SuppressLint("InlinedApi")
    fun openHibernationAndPermissionsSettings(context: Context) {
        val activity = context as? android.app.Activity
        if (activity != null) {
            val intent = buildManageUnusedAppRestrictionsIntent(activity)
            val launched = runCatching {
                activity.startActivityForResult(intent, 4042)
                true
            }.getOrDefault(false)
            if (launched) return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val intent = Intent(Intent.ACTION_AUTO_REVOKE_PERMISSIONS).apply {
                data = Uri.fromParts("package", context.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (launchSafely(context, intent)) return
        }
        openAppSystemDetails(context)
    }

    fun openOemAutoStartSettings(context: Context): Boolean {
        val resolved = findFirstResolvableIntent(context, autoStartComponents, autoStartPackages)
        if (resolved != null && launchSafely(context, resolved)) {
            return true
        }
        openAppSystemDetails(context)
        return false
    }

    fun openOemBackgroundProcessManager(context: Context): Boolean {
        val resolved = findFirstResolvableIntent(
            context,
            backgroundProcessManagerComponents,
            backgroundProcessPackages
        )
        if (resolved != null && launchSafely(context, resolved)) {
            return true
        }
        val batteryList = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (launchSafely(context, batteryList)) return false
        openAppSystemDetails(context)
        return false
    }

    fun openPowerSaverSettings(context: Context) {
        val intent = Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (launchSafely(context, intent)) return
        val fallback = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (!launchSafely(context, fallback)) {
            openAppSystemDetails(context)
        }
    }

    fun openWifiSettings(context: Context) {
        val intent = Intent(Settings.ACTION_WIFI_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (!launchSafely(context, intent)) {
            openAppSystemDetails(context)
        }
    }

    fun openAppSystemDetails(context: Context) {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        launchSafely(context, intent)
    }

    private fun findFirstResolvableIntent(
        context: Context,
        components: List<ComponentName>,
        packages: List<String>
    ): Intent? {
        val pm = context.packageManager
        for (cn in components) {
            val candidate = Intent().apply {
                component = cn
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val match = runCatching { pm.resolveActivity(candidate, PackageManager.MATCH_DEFAULT_ONLY) }.getOrNull()
            if (match != null) return candidate
        }
        for (pkg in packages) {
            val launch = runCatching { pm.getLaunchIntentForPackage(pkg) }.getOrNull()
            if (launch != null) {
                return launch.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            }
        }
        return null
    }

    private fun launchSafely(context: Context, intent: Intent): Boolean {
        return runCatching {
            if (intent.resolveActivity(context.packageManager) != null) {
                context.startActivity(intent)
                true
            } else {
                false
            }
        }.getOrDefault(false)
    }
}
