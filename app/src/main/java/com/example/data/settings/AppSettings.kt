package com.example.data.settings

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class ThemeMode(val label: String) {
    DARK("Escuro"),
    LIGHT("Claro"),
    SYSTEM("Sistema")
}

enum class AppLanguage(
    val code: String,
    val nativeLabel: String,
    val shortBadge: String
) {
    SYSTEM("system", "Sistema", "AUTO"),
    PT("pt", "Português", "PT"),
    EN("en", "English", "EN"),
    ES("es", "Español", "ES"),
    FR("fr", "Français", "FR"),
    DE("de", "Deutsch", "DE"),
    IT("it", "Italiano", "IT")
}

enum class AppThemePalette(
    val label: String,
    val subtitle: String,
    val primaryPreviewHex: Long,
    val secondaryPreviewHex: Long
) {
    OBSIDIAN_EMERALD(
        label = "Obsidian Esmeralda",
        subtitle = "Telemetria clássica em esmeralda e ciano",
        primaryPreviewHex = 0xFF10B981,
        secondaryPreviewHex = 0xFF06B6D4
    ),
    NORDIC_COBALT(
        label = "Cobalto Nórdico",
        subtitle = "Azul cobalto elétrico com celeste técnico",
        primaryPreviewHex = 0xFF3B82F6,
        secondaryPreviewHex = 0xFF38BDF8
    ),
    AMBER_TERMINAL(
        label = "Terminal Âmbar",
        subtitle = "Dourado âmbar de consola com cobre quente",
        primaryPreviewHex = 0xFFF59E0B,
        secondaryPreviewHex = 0xFFFB923C
    ),
    CRIMSON_PULSE(
        label = "Pulso Carmesim",
        subtitle = "Rosa coral vibrante com acento violeta",
        primaryPreviewHex = 0xFFF43F5E,
        secondaryPreviewHex = 0xFFA855F7
    ),
    AMOLED_PURE(
        label = "AMOLED Puro",
        subtitle = "Preto real #000000 OLED com menta néon",
        primaryPreviewHex = 0xFF00E599,
        secondaryPreviewHex = 0xFF00D8FF
    )
}

enum class UiDensity(val label: String) {
    COMFORTABLE("Confortável"),
    COMPACT("Compacto")
}

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.DARK,
    val themePalette: AppThemePalette = AppThemePalette.OBSIDIAN_EMERALD,
    val dynamicColors: Boolean = false,
    val uiDensity: UiDensity = UiDensity.COMFORTABLE,
    val language: AppLanguage = AppLanguage.PT,
    val maxBackgroundPerformance: Boolean = true,
    val keepAliveWatchdogSeconds: Int = 20,
    val showLinksInNotification: Boolean = true,
    val showLinksOnLockScreen: Boolean = true,
    val showStatsInNotification: Boolean = true,
    val aggressiveKeepAliveAlarm: Boolean = true,
    val autoStartOnAppLaunch: Boolean = false,
    val lowLatencyTcp: Boolean = true,
    val gzipEnabled: Boolean = true,
    val httpKeepAliveEnabled: Boolean = true,
    val socketTimeoutSeconds: Int = 20,
    val mdnsPeriodicAnnounce: Boolean = true,
    val persistTrafficLogs: Boolean = true,
    val maxLiveLogs: Int = 250,
    val scheduledOffEnabled: Boolean = false,
    val scheduledOffStartMinute: Int = 23 * 60,
    val scheduledOffEndMinute: Int = 7 * 60
)

object QuietScheduleHelper {
    const val MINUTES_PER_DAY = 24 * 60

    fun clampMinute(minute: Int): Int = minute.coerceIn(0, MINUTES_PER_DAY - 1)

    fun formatMinuteOfDay(minute: Int): String {
        val m = clampMinute(minute)
        val hour = m / 60
        val min = m % 60
        return "%02d:%02d".format(java.util.Locale.US, hour, min)
    }

    fun minuteOfDay(
        epochMs: Long = System.currentTimeMillis(),
        timeZone: java.util.TimeZone = java.util.TimeZone.getDefault()
    ): Int {
        val cal = java.util.Calendar.getInstance(timeZone).apply { timeInMillis = epochMs }
        return cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
    }

    fun isMinuteInOffInterval(minuteOfDay: Int, startMinute: Int, endMinute: Int): Boolean {
        val m = clampMinute(minuteOfDay)
        val start = clampMinute(startMinute)
        val end = clampMinute(endMinute)
        if (start == end) return false
        return if (start < end) {
            m in start until end
        } else {
            m >= start || m < end
        }
    }

    fun isInOffInterval(
        settings: AppSettings,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: java.util.TimeZone = java.util.TimeZone.getDefault()
    ): Boolean {
        if (!settings.scheduledOffEnabled) return false
        return isMinuteInOffInterval(
            minuteOfDay = minuteOfDay(nowMs, timeZone),
            startMinute = settings.scheduledOffStartMinute,
            endMinute = settings.scheduledOffEndMinute
        )
    }

    fun activeWindowKey(
        settings: AppSettings,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: java.util.TimeZone = java.util.TimeZone.getDefault()
    ): String? {
        if (!isInOffInterval(settings, nowMs, timeZone)) return null
        val startMin = clampMinute(settings.scheduledOffStartMinute)
        val endMin = clampMinute(settings.scheduledOffEndMinute)
        val startHour = startMin / 60
        val startMinute = startMin % 60

        val candidates = (-1..0).map { dayOffset ->
            java.util.Calendar.getInstance(timeZone).apply {
                timeInMillis = nowMs
                add(java.util.Calendar.DAY_OF_YEAR, dayOffset)
                set(java.util.Calendar.HOUR_OF_DAY, startHour)
                set(java.util.Calendar.MINUTE, startMinute)
                set(java.util.Calendar.SECOND, 0)
                set(java.util.Calendar.MILLISECOND, 0)
            }.timeInMillis
        }.filter { it <= nowMs }

        val anchorStartMs = candidates.maxOrNull() ?: return null
        return "${anchorStartMs}_${startMin}_${endMin}"
    }

    fun computeNextBoundaryEpochMs(
        settings: AppSettings,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: java.util.TimeZone = java.util.TimeZone.getDefault()
    ): Long? {
        if (!settings.scheduledOffEnabled) return null
        val startMin = clampMinute(settings.scheduledOffStartMinute)
        val endMin = clampMinute(settings.scheduledOffEndMinute)
        if (startMin == endMin) return null

        val boundaryMinutes = listOf(startMin, endMin)
        val candidates = mutableListOf<Long>()
        for (dayOffset in 0..2) {
            for (min in boundaryMinutes) {
                val cal = java.util.Calendar.getInstance(timeZone).apply {
                    timeInMillis = nowMs
                    add(java.util.Calendar.DAY_OF_YEAR, dayOffset)
                    set(java.util.Calendar.HOUR_OF_DAY, min / 60)
                    set(java.util.Calendar.MINUTE, min % 60)
                    set(java.util.Calendar.SECOND, 0)
                    set(java.util.Calendar.MILLISECOND, 0)
                }
                if (cal.timeInMillis > nowMs) {
                    candidates.add(cal.timeInMillis)
                }
            }
        }
        return candidates.minOrNull()
    }
}

class SettingsRepository(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(loadFromPrefs())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    val current: AppSettings
        get() = _settings.value

    fun update(transform: (AppSettings) -> AppSettings) {
        _settings.update { prev ->
            val next = sanitize(transform(prev))
            saveToPrefs(next)
            next
        }
    }

    fun resetToDefaults() {
        val defaults = AppSettings()
        saveToPrefs(defaults)
        _settings.value = defaults
    }

    private fun sanitize(s: AppSettings): AppSettings = s.copy(
        keepAliveWatchdogSeconds = s.keepAliveWatchdogSeconds.let {
            if (it in setOf(0, 10, 15, 20, 45, 90)) it else 20
        },
        socketTimeoutSeconds = s.socketTimeoutSeconds.coerceIn(5, 120),
        maxLiveLogs = s.maxLiveLogs.coerceIn(50, 1000),
        scheduledOffStartMinute = QuietScheduleHelper.clampMinute(s.scheduledOffStartMinute),
        scheduledOffEndMinute = QuietScheduleHelper.clampMinute(s.scheduledOffEndMinute)
    )

    private fun loadFromPrefs(): AppSettings {
        val themeMode = runCatching {
            ThemeMode.valueOf(prefs.getString(KEY_THEME_MODE, ThemeMode.DARK.name) ?: ThemeMode.DARK.name)
        }.getOrDefault(ThemeMode.DARK)

        val palette = runCatching {
            AppThemePalette.valueOf(
                prefs.getString(KEY_THEME_PALETTE, AppThemePalette.OBSIDIAN_EMERALD.name)
                    ?: AppThemePalette.OBSIDIAN_EMERALD.name
            )
        }.getOrDefault(AppThemePalette.OBSIDIAN_EMERALD)

        val density = runCatching {
            UiDensity.valueOf(
                prefs.getString(KEY_UI_DENSITY, UiDensity.COMFORTABLE.name)
                    ?: UiDensity.COMFORTABLE.name
            )
        }.getOrDefault(UiDensity.COMFORTABLE)

        val language = runCatching {
            AppLanguage.valueOf(
                prefs.getString(KEY_APP_LANGUAGE, AppLanguage.PT.name)
                    ?: AppLanguage.PT.name
            )
        }.getOrDefault(AppLanguage.PT)

        return sanitize(
            AppSettings(
                themeMode = themeMode,
                themePalette = palette,
                dynamicColors = prefs.getBoolean(KEY_DYNAMIC_COLORS, false),
                uiDensity = density,
                language = language,
                maxBackgroundPerformance = prefs.getBoolean(KEY_MAX_BG_PERF, true),
                keepAliveWatchdogSeconds = prefs.getInt(KEY_WATCHDOG_SEC, 20),
                showLinksInNotification = prefs.getBoolean(KEY_NOTIF_LINKS, true),
                showLinksOnLockScreen = prefs.getBoolean(KEY_LOCKSCREEN_LINKS, true),
                showStatsInNotification = prefs.getBoolean(KEY_NOTIF_STATS, true),
                aggressiveKeepAliveAlarm = prefs.getBoolean(KEY_AGGRESSIVE_ALARM, true),
                autoStartOnAppLaunch = prefs.getBoolean(KEY_AUTO_START_LAUNCH, false),
                lowLatencyTcp = prefs.getBoolean(KEY_LOW_LATENCY_TCP, true),
                gzipEnabled = prefs.getBoolean(KEY_GZIP, true),
                httpKeepAliveEnabled = prefs.getBoolean(KEY_HTTP_KEEPALIVE, true),
                socketTimeoutSeconds = prefs.getInt(KEY_SOCKET_TIMEOUT_SEC, 20),
                mdnsPeriodicAnnounce = prefs.getBoolean(KEY_MDNS_PERIODIC, true),
                persistTrafficLogs = prefs.getBoolean(KEY_PERSIST_LOGS, true),
                maxLiveLogs = prefs.getInt(KEY_MAX_LIVE_LOGS, 250),
                scheduledOffEnabled = prefs.getBoolean(KEY_SCHEDULED_OFF_ENABLED, false),
                scheduledOffStartMinute = prefs.getInt(KEY_SCHEDULED_OFF_START_MIN, 23 * 60),
                scheduledOffEndMinute = prefs.getInt(KEY_SCHEDULED_OFF_END_MIN, 7 * 60)
            )
        )
    }

    private fun saveToPrefs(s: AppSettings) {
        prefs.edit()
            .putString(KEY_THEME_MODE, s.themeMode.name)
            .putString(KEY_THEME_PALETTE, s.themePalette.name)
            .putBoolean(KEY_DYNAMIC_COLORS, s.dynamicColors)
            .putString(KEY_UI_DENSITY, s.uiDensity.name)
            .putString(KEY_APP_LANGUAGE, s.language.name)
            .putBoolean(KEY_MAX_BG_PERF, s.maxBackgroundPerformance)
            .putInt(KEY_WATCHDOG_SEC, s.keepAliveWatchdogSeconds)
            .putBoolean(KEY_NOTIF_LINKS, s.showLinksInNotification)
            .putBoolean(KEY_LOCKSCREEN_LINKS, s.showLinksOnLockScreen)
            .putBoolean(KEY_NOTIF_STATS, s.showStatsInNotification)
            .putBoolean(KEY_AGGRESSIVE_ALARM, s.aggressiveKeepAliveAlarm)
            .putBoolean(KEY_AUTO_START_LAUNCH, s.autoStartOnAppLaunch)
            .putBoolean(KEY_LOW_LATENCY_TCP, s.lowLatencyTcp)
            .putBoolean(KEY_GZIP, s.gzipEnabled)
            .putBoolean(KEY_HTTP_KEEPALIVE, s.httpKeepAliveEnabled)
            .putInt(KEY_SOCKET_TIMEOUT_SEC, s.socketTimeoutSeconds)
            .putBoolean(KEY_MDNS_PERIODIC, s.mdnsPeriodicAnnounce)
            .putBoolean(KEY_PERSIST_LOGS, s.persistTrafficLogs)
            .putInt(KEY_MAX_LIVE_LOGS, s.maxLiveLogs)
            .putBoolean(KEY_SCHEDULED_OFF_ENABLED, s.scheduledOffEnabled)
            .putInt(KEY_SCHEDULED_OFF_START_MIN, s.scheduledOffStartMinute)
            .putInt(KEY_SCHEDULED_OFF_END_MIN, s.scheduledOffEndMinute)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "localhost_app_settings"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_THEME_PALETTE = "theme_palette"
        private const val KEY_DYNAMIC_COLORS = "dynamic_colors"
        private const val KEY_UI_DENSITY = "ui_density"
        private const val KEY_APP_LANGUAGE = "app_language"
        private const val KEY_MAX_BG_PERF = "max_bg_perf"
        private const val KEY_WATCHDOG_SEC = "watchdog_sec"
        private const val KEY_NOTIF_LINKS = "notif_links"
        private const val KEY_LOCKSCREEN_LINKS = "lockscreen_links"
        private const val KEY_NOTIF_STATS = "notif_stats"
        private const val KEY_AGGRESSIVE_ALARM = "aggressive_alarm"
        private const val KEY_AUTO_START_LAUNCH = "auto_start_launch"
        private const val KEY_LOW_LATENCY_TCP = "low_latency_tcp"
        private const val KEY_GZIP = "gzip_enabled"
        private const val KEY_HTTP_KEEPALIVE = "http_keepalive"
        private const val KEY_SOCKET_TIMEOUT_SEC = "socket_timeout_sec"
        private const val KEY_MDNS_PERIODIC = "mdns_periodic"
        private const val KEY_PERSIST_LOGS = "persist_logs"
        private const val KEY_MAX_LIVE_LOGS = "max_live_logs"
        private const val KEY_SCHEDULED_OFF_ENABLED = "scheduled_off_enabled"
        private const val KEY_SCHEDULED_OFF_START_MIN = "scheduled_off_start_min"
        private const val KEY_SCHEDULED_OFF_END_MIN = "scheduled_off_end_min"
    }
}
