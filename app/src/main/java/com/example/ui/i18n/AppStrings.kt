package com.example.ui.i18n

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import com.example.data.settings.AppLanguage
import com.example.data.settings.AppThemePalette
import com.example.data.settings.ThemeMode
import com.example.data.settings.UiDensity
import java.util.Locale

@Immutable
interface AppStrings {
    // Navigation
    val navDashboard: String
    val navServers: String
    val navStorage: String
    val navCertificates: String
    val navSettings: String

    // Common
    val save: String
    val cancel: String
    val delete: String
    val edit: String
    val copy: String
    val close: String
    val confirm: String
    val refresh: String
    val active: String
    val inactive: String
    val offline: String
    val all: String
    val selected: String
    val copiedFormat: String
    val systemLabel: String

    // Theme enum translations
    val themeDark: String
    val themeLight: String
    val themeSystem: String
    val densityComfortable: String
    val densityCompact: String
    val paletteObsidianName: String
    val paletteObsidianSub: String
    val paletteCobaltName: String
    val paletteCobaltSub: String
    val paletteAmberName: String
    val paletteAmberSub: String
    val paletteCrimsonName: String
    val paletteCrimsonSub: String
    val paletteAmoledName: String
    val paletteAmoledSub: String

    // Dashboard
    val dashTitle: String
    val dashActiveCountFmt: String
    val dashIpCopiedFmt: String
    val dashCopyLanIpDesc: String
    val dashRefreshIpDesc: String
    val dashStart: String
    val dashStop: String
    val dashPermsFmt: String
    val dashSystemAlert: String
    val dashAlwaysActiveOk: String
    val dashCheckLocks: String
    val dashQuietPausedTitleFmt: String
    val dashQuietPausedDescFmt: String
    val dashResume: String
    val dashBgBlockingTitle: String
    val dashBgPermsTitleFmt: String
    val dashBgIncompleteTitleFmt: String
    val dashBgBlockingDesc: String
    val dashBgCompleteDesc: String
    val dashBgIncompleteDesc: String
    val dashFix: String
    val dashEnableAll: String
    val dashAlwaysActiveBanner: String
    val dashBandwidth: String
    val dashRealtime: String
    val dashRealtimeOut: String
    val dashReqSec: String
    val dashInstant: String
    val dashInstantRate: String
    val dashDataSent: String
    val dashSession: String
    val dashCurrentSession: String
    val dashRequests: String
    val dashSuccessRateFmt: String
    val dashAllServersFmt: String
    val dashThroughput60s: String
    val dashLocalTestTitle: String
    val dashPathLabel: String
    val dashTestBtn: String
    val dashCertCnFmt: String
    val dashBabyFeedPushSummaryFmt: String
    val dashBabyFeedPushDesc: String
    val dashSendTestPush: String
    val dashReqStreamTitle: String
    val dashFilterAll: String
    val dashFilterErr: String
    val dashExportLogsDesc: String
    val dashClearLogsDesc: String
    val dashSearchLogsHint: String
    val dashClearSearchDesc: String
    val dashWaitingRequests: String
    val dashWaitingRequestsHint: String
    val telemetryPeakFmt: String
    val telemetryWindow60s: String
    val telemetryNow: String

    // Servers
    val srvTitle: String
    val srvNewServerDesc: String
    val srvConfiguredActiveFmt: String
    val srvMdnsWarningFmt: String
    val srvEmptyTitle: String
    val srvEmptySubtitle: String
    val srvConfigureBtn: String
    val srvActivateFirstFmt: String
    val srvNoBrowserCopiedFmt: String
    val srvDeleteTitleFmt: String
    val srvDeleteBody: String
    val srvErrorDesc: String
    val srvDataApiBadge: String
    val srvBootBadge: String
    val srvWifiBadge: String
    val srvAndroidOnlyBadge: String
    val srvPortPrefixFmt: String
    val srvReqBytesFmt: String
    val srvQrDesc: String
    val srvViewFilesDesc: String
    val srvTestMonitorDesc: String
    val srvEditServerDesc: String
    val srvDeleteServerDesc: String
    val srvQrTitleFmt: String
    val srvQrSubtitle: String
    val srvQrLocalLabel: String

    // Server Editor
    val edTitleEdit: String
    val edTitleNew: String
    val edBackDesc: String
    val edSaveBtn: String
    val edIdentityFolderTitle: String
    val edInstanceNameLabel: String
    val edInstanceNameHint: String
    val edNoFolderSelected: String
    val edPickFolderBtn: String
    val edPortHostsTitle: String
    val edPortLabel: String
    val edPortPlaceholder: String
    val edPortHint: String
    val edPortNoneChip: String
    val edNewHostLabel: String
    val edAddHostDesc: String
    val edRemoveHostDescFmt: String
    val edQuickSuggestions: String
    val edSslTitle: String
    val edEnableHttpsTitle: String
    val edEnableHttpsSub: String
    val edAutoSanBannerFmt: String
    val edPkcs12PassLabel: String
    val edSelectP12Btn: String
    val edCertFileDefault: String
    val edKeyFileDefault: String
    val edImportPemBtn: String
    val edLetsEncryptNotice: String
    val edActiveCnFmt: String
    val edOptionsTitle: String
    val edOptAutoIndex: String
    val edOptAutoIndexSub: String
    val edOptPython: String
    val edOptPythonSub: String
    val edOptDirListing: String
    val edOptDirListingSub: String
    val edOptCors: String
    val edOptCorsSub: String
    val edOptMdns: String
    val edOptMdnsSub: String
    val edOptBabyFeedApi: String
    val edOptBabyFeedApiSub: String
    val edOptBackendApi: String
    val edOptBackendApiSub: String
    val edOptSpa: String
    val edOptSpaSub: String
    val edOptRedirectHttps: String
    val edOptRedirectHttpsSub: String
    val edOptBoot: String
    val edOptBootSub: String
    val edOptStartOnSave: String
    val edOptStartOnSaveSub: String
    val edSecurityTitle: String
    val edOptRequireAuthData: String
    val edOptRequireAuthDataSub: String
    val edCorsOriginsLabel: String
    val edCorsOriginsHint: String
    val edBasicAuthUserLabel: String
    val edBasicAuthPassLabel: String
    val edBasicAuthPassConfiguredHint: String
    val edBasicAuthClearBtn: String
    val edAllowedIpsLabel: String
    val edAllowedIpsHint: String

    // Storage
    val stTitle: String
    val stSummaryCountsFmt: String
    val stImportBackupDesc: String
    val stExportBackupDesc: String
    val stTabJsonFmt: String
    val stTabLoginsFmt: String
    val stEmptyNoServersTitle: String
    val stEmptyNoServersSub: String
    val stEmptyRecordsTitle: String
    val stEmptyRecordsSub: String
    val stEmptyUsersTitle: String
    val stEmptyUsersSub: String
    val stJsonCopied: String
    val stUpdatedAtFmt: String
    val stCreatedAtFmt: String
    val stLastLoginFmt: String
    val stNoLoginYet: String
    val stActiveSession: String
    val stSharedHttpHttps: String
    val stEditJsonDesc: String
    val stCopyJsonDesc: String
    val stDeleteDataDesc: String
    val stDeleteRecordDesc: String
    val stResetPassDesc: String
    val stRemoveAccountDesc: String
    val stNewRecordFabDesc: String
    val stNewUserFabDesc: String
    val stServerFallback: String
    val stRecordServerPrefixFmt: String
    val stAuthorPrefixFmt: String
    val stRevSharedFmt: String
    val stEditRecordTitleFmt: String
    val stEditApiDataTitle: String
    val stCurrentRevFmt: String
    val stNewRecordTitle: String
    val stCollectionLabel: String
    val stKeyOptionalLabel: String
    val stKeyAutoHint: String
    val stJsonDataLabel: String
    val stSampleNoteTitle: String
    val stSampleNoteMessage: String
    val stNewUserTitle: String
    val stModeServerApi: String
    val stModeSharedApi: String
    val stUsernameLabel: String
    val stUsernameHintShared: String
    val stUsernameHintHosted: String
    val stSharedUsernameRule: String
    val stDisplayNameLabel: String
    val stPassMin6Label: String
    val stPassMin4Label: String
    val stCreateAccountBtn: String
    val stJsonContentLabel: String
    val stFormatJsonBtn: String
    val stJsonErrEmpty: String
    val stJsonErrObject: String
    val stJsonErrSyntax: String
    val stResetPassTitle: String
    val stNewPassMinFmt: String
    val stConfirmPassLabel: String
    val stPassMismatchErr: String
    val stUpdateBtn: String

    // Certificates
    val certTitle: String
    val certSubtitle: String
    val certNoInstancesTitle: String
    val certNoInstancesSub: String
    val certNoSslDesc: String
    val certActivateAutoSsl: String
    val certConfigure: String
    val certSubjectCn: String
    val certIssuer: String
    val certValidity: String
    val certAlgorithm: String
    val certRenew: String
    val certCaTitle: String
    val certCaSubtitle: String
    val certCaIssuer: String
    val certCaValidity: String
    val certHttpStoppedFmt: String
    val certNoHttpCa: String
    val certHttpCaDesc: String
    val certStartHttp: String
    val certActivate8080: String
    val certShareCa: String
    val certQrCode: String
    val certMdnsNoteFmt: String
    val certIosGuideTitle: String
    val certIosGuideWithEndpointFmt: String
    val certIosGuideNoEndpoint: String
    val certQrCaTitle: String
    val certQrCaSubtitleActive: String
    val certQrCaSubtitleNoHttp: String
    val certImportP12TitleFmt: String
    val certImportP12Desc: String
    val certPassLabel: String
    val certChooseP12Btn: String
    val certPublicTitle: String
    val certPublicSubtitle: String
    val certDuckNameLabel: String
    val certDuckNameHint: String
    val certDuckNameInvalid: String
    val certDuckTokenLabel: String
    val certDuckTokenPlaceholder: String
    val certHideToken: String
    val certShowToken: String
    val certTargetHttpsLabel: String
    val certTargetHttpsMissing: String
    val certTosAccept: String
    val certRequestingProgress: String
    val certPublishedIp: String
    val certNotUpdatedYet: String
    val certValidityLabel: String
    val certNoCertIssued: String
    val certIssuedDomain: String
    val certPublicHttpsBadge: String
    val certLastErrorFmt: String
    val certRequestNowBtn: String
    val certSaveIpBtn: String
    val certCaShareUnavailable: String
    val certCaShareChooser: String
    val certServerExportUnavailable: String
    val certServerExportChooser: String
    val certAutoRenewCheckboxTitle: String
    val certAutoRenewCheckboxSub: String
    val certAutoRenewStatusLabel: String
    val certAutoRenewWaitingFirst: String
    val certAutoRenewInDaysFmt: String
    val certAutoRenewDueSoon: String
    val certAutoRenewRetryingFmt: String
    val certAutoRenewExhaustedFmt: String

    // Settings
    val setHeroTitle: String
    val setHeroDescWide: String
    val setHeroDescCompact: String
    val setHeroActiveFmt: String
    val setHeroPermsFmt: String
    val setLangCardTitle: String
    val setLangCardSubtitle: String
    val setLangSystemOptionLabel: String
    val setLangSystemResolvedFmt: String
    val setAppearanceTitle: String
    val setAppearanceSub: String
    val setScreenMode: String
    val setColorPalette: String
    val setDynamicColorsTitle: String
    val setDynamicColorsSub: String
    val setUiDensity: String
    val setBgTitle: String
    val setBgSubtitle: String
    val setPillBatteryFree: String
    val setPillBatteryRestricted: String
    val setPillExactAlarmsOk: String
    val setPillExactAlarmsPending: String
    val setPillDataFree: String
    val setPillDataRestricted: String
    val setPillNotifOk: String
    val setPillNotifMissing: String
    val setPillBgFree: String
    val setPillBgRestricted: String
    val setPillPowerSaveOff: String
    val setPillPowerSaveOn: String
    val setPillLimiterOff: String
    val setPillLimiterOn: String
    val setPillRecoveriesFmt: String
    val setLastBgCheckFmt: String
    val setMaxPerfTitle: String
    val setMaxPerfSub: String
    val setAggressiveAlarmTitle: String
    val setAggressiveAlarmSub: String
    val setWatchdogTitle: String
    val setWatchdogOff: String
    val setNotifStatsTitle: String
    val setNotifStatsSub: String
    val setNotifLinksTitle: String
    val setNotifLinksSub: String
    val setLockLinksTitle: String
    val setLockLinksSub: String
    val setAutoStartTitle: String
    val setAutoStartSub: String
    val setPermsWizardBtnFmt: String
    val setCheckNowBtn: String
    val setBatteryFreeBtn: String
    val setExactAlarmsBtn: String
    val setDataFreeBtn: String
    val setEnableNotifBtn: String
    val setAutoStartMgrBtn: String
    val setProcMgrBtn: String
    val setPowerSaverBtn: String
    val setWifiSettingsBtn: String
    val setSystemSettingsBtn: String
    val setQuietTitle: String
    val setQuietSubtitle: String
    val setQuietToggleTitle: String
    val setQuietToggleSub: String
    val setQuietInactive: String
    val setQuietEqualRange: String
    val setQuietPausedFmt: String
    val setQuietInsideFmt: String
    val setQuietScheduledFmt: String
    val setQuietOvernight: String
    val setQuietSameDay: String
    val setQuietStartLabel: String
    val setQuietEndLabel: String
    val setQuietQuickPresets: String
    val setQuietPausedBannerFmt: String
    val setQuietResumeAutoFmt: String
    val setQuietPickerStartTitle: String
    val setQuietPickerEndTitle: String
    val setHttpTitle: String
    val setHttpSubtitle: String
    val setTcpLowLatTitle: String
    val setTcpLowLatSub: String
    val setHttpKeepAliveTitle: String
    val setHttpKeepAliveSub: String
    val setGzipTitle: String
    val setGzipSub: String
    val setMdnsPeriodicTitle: String
    val setMdnsPeriodicSub: String
    val setSocketTimeoutTitle: String
    val setPersistLogsTitle: String
    val setPersistLogsSub: String
    val setMaxLogsTitle: String
    val setLogsCountFmt: String
    val setPushTitle: String
    val setPushSubtitle: String
    val setPushDesc: String
    val setBackupTitle: String
    val setBackupSubtitle: String
    val setBackupDesc: String
    val setExportJsonBtn: String
    val setImportJsonBtn: String
    val setClearLogsBtn: String
    val setResetDefaultsBtn: String
    val setResetConfirmTitle: String
    val setResetConfirmBody: String
    val setResetConfirmBtn: String

    // Background Protection Dialog
    val bpTitleFmt: String
    val bpDesc: String
    val bpBlockingHeader: String
    val bpBgRestrictedBullet: String
    val bpOpenAppBatteryBtn: String
    val bpPowerSaveBullet: String
    val bpDisablePowerSaveBtn: String
    val bpLimiterBullet: String
    val bpFreeLimiterBtn: String
    val bpBatteryTitle: String
    val bpBatterySub: String
    val bpAllowBtn: String
    val bpNotifTitle: String
    val bpNotifSub: String
    val bpActivateBtn: String
    val bpExactAlarmTitle: String
    val bpExactAlarmSub: String
    val bpAuthorizeBtn: String
    val bpBgDataTitle: String
    val bpBgDataSub: String
    val bpFreeBtn: String
    val bpHibernationTitle: String
    val bpHibernationSub: String
    val bpAdjustBtn: String
    val bpOemSectionTitle: String
    val bpOemAutoStartBtn: String
    val bpOemProcMgrBtn: String
    val bpAppSettingsBtn: String
    val bpWifiSettingsBtn: String
    val bpChecklist: String
    val bpNextPermBtn: String
    val bpDoneBtn: String

    // Common Components
    val ccLogInspectorTitle: String
    val ccLogServer: String
    val ccLogMethodPath: String
    val ccLogVirtualHost: String
    val ccLogProtocol: String
    val ccLogClientIp: String
    val ccLogBytesSent: String
    val ccLogLatency: String
    val ccFolderTitleFmt: String
    val ccFolderEmpty: String
    val ccFolderDirDesc: String
    val ccFolderFileDesc: String
    val ccFolderTypeDir: String
    val ccQrCopyLink: String

    // Foreground Notification
    val notifOnlineCountFmt: String
    val notifLocalHostActive: String
    val notifPerfMax: String
    val notifPerfActive: String
    val notifActivePortsFmt: String
    val notifRestoring: String
    val notifThroughputFmt: String
    val notifSentDataFmt: String
    val notifLinksOnlineHeader: String
    val notifConnectingPortsFmt: String
    val notifCopyLink: String
    val notifRefresh: String
    val notifStop: String
    val acmeNotifChannelName: String
    val acmeNotifChannelDesc: String
    val acmeNotifSuccessTitle: String
    val acmeNotifSuccessBodyFmt: String
    val acmeNotifFailedRetryTitleFmt: String
    val acmeNotifFailedRetryBodyFmt: String
    val acmeNotifFailedFinalTitle: String
    val acmeNotifFailedFinalBodyFmt: String

    // ViewModel Messages
    val vmDemoCreatedFmt: String
    val vmHttpCaReadyFmt: String
    val vmQuietActiveFmt: String
    val vmQuietResumed: String
    val vmSettingsReset: String
    val vmHealthChecked: String
    val vmPushNoSubs: String
    val vmPushRemoved: String
    val vmPushNetError: String
    val vmPushTestSummaryFmt: String
    val vmPushTestErrorFmt: String
    val vmCertRegeneratedFmt: String
    val vmPkcs12ImportedFmt: String
    val vmPkcs12Error: String
    val vmDuckDnsSavedWithIpFmt: String
    val vmDuckDnsSavedDomainFmt: String
    val vmDuckDnsSaved: String
    val vmDuckDnsError: String
    val vmDuckDnsInvalid: String
    val vmHttpsInstanceRequired: String
    val vmPublicCertActiveFmt: String
    val vmPublicCertFailed: String
    val vmAccountSavedFmt: String
    val vmAccountError: String
    val vmAccountRemovedFmt: String
    val vmInvalidJsonMsg: String
    val vmRecordSavedFmt: String
    val vmRecordSaveError: String
    val vmRecordDeletedFmt: String
    val vmBfDataDeletedFmt: String
    val vmBfAccountRemovedFmt: String
    val vmBfPassUpdatedFmt: String
    val vmBfAccountCreatedFmt: String
    val vmBfAccountError: String
    val vmPassUpdatedFmt: String
    val vmPassUpdateError: String
    val vmBfDataSavedFmt: String
    val vmBfInvalidJson: String
    val vmBackupExportOpenErr: String
    val vmBackupExportOk: String
    val vmBackupExportErr: String
    val vmBackupImportReadErr: String
    val vmBackupImportOkFmt: String
    val vmBackupImportErr: String
    val vmLogsExportSaveErr: String
    val vmLogsExportOkFmt: String
    val vmLogsExportErr: String
    val vmFolderSelectedDefault: String
    val vmEdDefaultPortalName: String
    val vmEdDefaultServerNameFmt: String
    val vmEdStatusP12OkFmt: String
    val vmEdErrP12: String
    val vmEdStatusPemOkFmt: String
    val vmEdErrPem: String
    val vmEdErrMissingName: String
    val vmEdErrMissingFolder: String
    val vmEdErrInvalidPort: String
    val vmEdErrImportCert: String
    val vmEdErrSaveGeneric: String

    // Site Folder Storage & Uploaded Files (localhost-data)
    val dashSiteDataCardTitle: String
    val dashSiteDataPathFmt: String
    val dashSiteDataStatsFmt: String
    val folderWritePermWarning: String
    val folderRegrantBtn: String
    val vmFolderWriteGrantedFmt: String
    val vmFolderStillReadOnly: String
    val stTabFilesFmt: String
    val stEmptyFilesTitle: String
    val stEmptyFilesSub: String
    val stDeleteFileDesc: String
    val vmFileDeletedFmt: String

    fun themeModeLabel(mode: ThemeMode): String = when (mode) {
        ThemeMode.DARK -> themeDark
        ThemeMode.LIGHT -> themeLight
        ThemeMode.SYSTEM -> themeSystem
    }

    fun densityLabel(density: UiDensity): String = when (density) {
        UiDensity.COMFORTABLE -> densityComfortable
        UiDensity.COMPACT -> densityCompact
    }

    fun paletteLabel(palette: AppThemePalette): String = when (palette) {
        AppThemePalette.OBSIDIAN_EMERALD -> paletteObsidianName
        AppThemePalette.NORDIC_COBALT -> paletteCobaltName
        AppThemePalette.AMBER_TERMINAL -> paletteAmberName
        AppThemePalette.CRIMSON_PULSE -> paletteCrimsonName
        AppThemePalette.AMOLED_PURE -> paletteAmoledName
    }

    fun paletteSubtitle(palette: AppThemePalette): String = when (palette) {
        AppThemePalette.OBSIDIAN_EMERALD -> paletteObsidianSub
        AppThemePalette.NORDIC_COBALT -> paletteCobaltSub
        AppThemePalette.AMBER_TERMINAL -> paletteAmberSub
        AppThemePalette.CRIMSON_PULSE -> paletteCrimsonSub
        AppThemePalette.AMOLED_PURE -> paletteAmoledSub
    }
}

val LocalAppStrings = staticCompositionLocalOf<AppStrings> { PtStrings }

object AppStringsRegistry {
    fun resolveLanguage(
        appLanguage: AppLanguage,
        systemLocale: Locale = Locale.getDefault()
    ): AppLanguage = when (appLanguage) {
        AppLanguage.SYSTEM -> when (systemLocale.language.lowercase(Locale.US)) {
            "pt" -> AppLanguage.PT
            "es" -> AppLanguage.ES
            "fr" -> AppLanguage.FR
            "de" -> AppLanguage.DE
            "it" -> AppLanguage.IT
            else -> AppLanguage.EN
        }
        else -> appLanguage
    }

    fun forLanguage(
        appLanguage: AppLanguage,
        systemLocale: Locale = Locale.getDefault()
    ): AppStrings = when (resolveLanguage(appLanguage, systemLocale)) {
        AppLanguage.PT, AppLanguage.SYSTEM -> PtStrings
        AppLanguage.EN -> EnStrings
        AppLanguage.ES -> EsStrings
        AppLanguage.FR -> FrStrings
        AppLanguage.DE -> DeStrings
        AppLanguage.IT -> ItStrings
    }
}

object PtStrings : AppStrings {
    override val navDashboard = "Tráfego"
    override val navServers = "Servidores"
    override val navStorage = "Dados"
    override val navCertificates = "SSL / TLS"
    override val navSettings = "Definições"
    override val save = "Guardar"
    override val cancel = "Cancelar"
    override val delete = "Eliminar"
    override val edit = "Editar"
    override val copy = "Copiar"
    override val close = "Fechar"
    override val confirm = "Confirmar"
    override val refresh = "Atualizar"
    override val active = "Ativo"
    override val inactive = "Inativo"
    override val offline = "Offline"
    override val all = "Todos"
    override val selected = "Selecionado"
    override val copiedFormat = "Copiado: %s"
    override val systemLabel = "Sistema"
    override val themeDark = "Escuro"
    override val themeLight = "Claro"
    override val themeSystem = "Sistema"
    override val densityComfortable = "Confortável"
    override val densityCompact = "Compacto"
    override val paletteObsidianName = "Obsidian Esmeralda"
    override val paletteObsidianSub = "Telemetria clássica em esmeralda e ciano"
    override val paletteCobaltName = "Cobalto Nórdico"
    override val paletteCobaltSub = "Azul cobalto elétrico com celeste técnico"
    override val paletteAmberName = "Terminal Âmbar"
    override val paletteAmberSub = "Dourado âmbar de consola com cobre quente"
    override val paletteCrimsonName = "Pulso Carmesim"
    override val paletteCrimsonSub = "Rosa coral vibrante com acento violeta"
    override val paletteAmoledName = "AMOLED Puro"
    override val paletteAmoledSub = "Preto real #000000 OLED com menta néon"
    override val dashTitle = "Monitor de Tráfego"
    override val dashActiveCountFmt = "%d Ativo(s)"
    override val dashIpCopiedFmt = "IP %s copiado"
    override val dashCopyLanIpDesc = "Copiar IP LAN"
    override val dashRefreshIpDesc = "Atualizar IP"
    override val dashStart = "Iniciar"
    override val dashStop = "Parar"
    override val dashPermsFmt = "Permissões %d/%d"
    override val dashSystemAlert = "Alerta Sistema"
    override val dashAlwaysActiveOk = "Sempre Ativo OK"
    override val dashCheckLocks = "Verificar Locks"
    override val dashQuietPausedTitleFmt = "Pausa programada ativa (%s–%s)"
    override val dashQuietPausedDescFmt = "%d servidor(es) serão retomados às %s."
    override val dashResume = "Retomar"
    override val dashBgBlockingTitle = "Bloqueio em 2.º plano ativo no sistema!"
    override val dashBgPermsTitleFmt = "Permissões de 2.º plano (%d/%d)"
    override val dashBgIncompleteTitleFmt = "Proteção em 2.º plano incompleta (%d/%d)"
    override val dashBgBlockingDesc = "Restrição da app, poupança de energia ou limitador de processos detetado — abra o assistente para corrigir."
    override val dashBgCompleteDesc = "Verifique também o arranque automático e gestores de energia do sistema para evitar cortes."
    override val dashBgIncompleteDesc = "Ative bateria sem restrições, alarmes de precisão e notificações para não perder o servidor ao bloquear."
    override val dashFix = "Corrigir"
    override val dashEnableAll = "Ativar Tudo"
    override val dashAlwaysActiveBanner = "Modo Sempre Ativo: WakeLock + Wi-Fi High-Perf + Alarme Doze ativos (telemetria no ecrã bloqueado)."
    override val dashBandwidth = "Largura de Banda"
    override val dashRealtime = "Tempo real"
    override val dashRealtimeOut = "Saída em tempo real"
    override val dashReqSec = "Req / seg"
    override val dashInstant = "Instantânea"
    override val dashInstantRate = "Taxa instantânea"
    override val dashDataSent = "Dados Enviados"
    override val dashSession = "Sessão"
    override val dashCurrentSession = "Sessão atual"
    override val dashRequests = "Requisições"
    override val dashSuccessRateFmt = "Sucesso: %d%%"
    override val dashAllServersFmt = "Todos (%d)"
    override val dashThroughput60s = "Throughput (60s)"
    override val dashLocalTestTitle = "Teste Local & Virtual Host"
    override val dashPathLabel = "Caminho"
    override val dashTestBtn = "Testar"
    override val dashCertCnFmt = "Cert: %s"
    override val dashBabyFeedPushSummaryFmt = "Notificações Baby Feed: %d inscrições, %d avisos agendados"
    override val dashBabyFeedPushDesc = "Entrega alertas mesmo com o browser fechado."
    override val dashSendTestPush = "Enviar notificação de teste"
    override val dashReqStreamTitle = "Fluxo de Requisições"
    override val dashFilterAll = "Todos"
    override val dashFilterErr = "Erros"
    override val dashExportLogsDesc = "Exportar logs JSON"
    override val dashClearLogsDesc = "Limpar logs"
    override val dashSearchLogsHint = "Pesquisar caminho, host, método ou IP..."
    override val dashClearSearchDesc = "Limpar pesquisa"
    override val dashWaitingRequests = "A aguardar requisições..."
    override val dashWaitingRequestsHint = "Use 'Testar' acima ou aceda aos endereços .local a partir de outro dispositivo na rede Wi-Fi."
    override val telemetryPeakFmt = "Pico: %s"
    override val telemetryWindow60s = "Janela: 60s"
    override val telemetryNow = "Agora"
    override val srvTitle = "Instâncias de Servidor"
    override val srvNewServerDesc = "Novo Servidor"
    override val srvConfiguredActiveFmt = "%d configurada(s) • %d ativa(s)"
    override val srvMdnsWarningFmt = "mDNS (.local) limitado neste Android (%s). No Safari do iPhone use o link \"Wi-Fi\" com o IP LAN ou o Código QR."
    override val srvEmptyTitle = "Nenhum servidor configurado"
    override val srvEmptySubtitle = "Cada instância pode servir uma pasta distinta, responder por múltiplos endereços .local e utilizar o seu próprio certificado SSL."
    override val srvConfigureBtn = "Novo Servidor"
    override val srvActivateFirstFmt = "Ative o servidor primeiro para abrir %s"
    override val srvNoBrowserCopiedFmt = "Sem navegador disponível; link copiado: %s"
    override val srvDeleteTitleFmt = "Eliminar %s?"
    override val srvDeleteBody = "Esta ação irá parar o servidor caso esteja ativo e remover a configuração e o certificado interno desta instância."
    override val srvErrorDesc = "Erro"
    override val srvDataApiBadge = "API Dados"
    override val srvBootBadge = "Boot"
    override val srvWifiBadge = "Wi-Fi"
    override val srvAndroidOnlyBadge = "Só Android"
    override val srvPortPrefixFmt = "Porta %d • %s"
    override val srvReqBytesFmt = "%d req • %s"
    override val srvQrDesc = "Código QR"
    override val srvViewFilesDesc = "Ver ficheiros"
    override val srvTestMonitorDesc = "Testar no monitor"
    override val srvEditServerDesc = "Editar servidor"
    override val srvDeleteServerDesc = "Eliminar servidor"
    override val srvQrTitleFmt = "QR Code • %s"
    override val srvQrSubtitle = "Leia com a câmara do iPhone ou outro dispositivo na mesma rede Wi-Fi."
    override val srvQrLocalLabel = "Local"
    override val edTitleEdit = "Configurar Servidor"
    override val edTitleNew = "Novo Servidor"
    override val edBackDesc = "Voltar"
    override val edSaveBtn = "Guardar"
    override val edIdentityFolderTitle = "Identidade & Pasta de Origem"
    override val edInstanceNameLabel = "Nome da Instância"
    override val edInstanceNameHint = "Ex: Portal Web"
    override val edNoFolderSelected = "Nenhuma pasta selecionada"
    override val edPickFolderBtn = "Escolher Pasta"
    override val edPortHostsTitle = "Porta & Múltiplos Endereços (.local)"
    override val edPortLabel = "Porta TCP (8080 HTTP / 8443 HTTPS)"
    override val edPortPlaceholder = "8080 (HTTP) ou 8443 (HTTPS)"
    override val edPortHint = "Recomendado: 8080 para HTTP e 8443 para HTTPS (o Android sem root bloqueia portas < 1024)."
    override val edPortNoneChip = "Sem porta (80/443)"
    override val edNewHostLabel = "Novo endereço (.local)"
    override val edAddHostDesc = "Adicionar endereço"
    override val edRemoveHostDescFmt = "Remover %s"
    override val edQuickSuggestions = "Sugestões rápidas:"
    override val edSslTitle = "Certificado SSL / HTTPS Personalizado"
    override val edEnableHttpsTitle = "Ativar HTTPS (TLS)"
    override val edEnableHttpsSub = "Cifragem dedicada por instância com SNI"
    override val edAutoSanBannerFmt = "Emitido pela autoridade \"LocalHost local CA\" (validade 397 dias para iPhone/Safari) com SANs para %s, localhost e IPs LAN."
    override val edPkcs12PassLabel = "Palavra-passe do ficheiro .p12 / .pfx"
    override val edSelectP12Btn = "Selecionar Ficheiro .P12 / .PFX"
    override val edCertFileDefault = "Cert .CRT/.PEM"
    override val edKeyFileDefault = "Chave .KEY"
    override val edImportPemBtn = "Validar & Importar Par PEM (PKCS#8)"
    override val edLetsEncryptNotice = "Certificado público Let's Encrypt (DuckDNS DNS-01) gerido na aba SSL / TLS."
    override val edActiveCnFmt = "Ativo: CN=%s"
    override val edOptionsTitle = "Opções de Serviço HTTP"
    override val edOptAutoIndex = "Servir página inicial automaticamente"
    override val edOptAutoIndexSub = "Abre index.html, index.htm ou index.py ao aceder a pastas"
    override val edOptPython = "Executar scripts Python (.py)"
    override val edOptPythonSub = "Executa ficheiros .py e index.py na pasta (suporta ?raw=1 para código fonte)"
    override val edOptDirListing = "Listagem visual de diretórios"
    override val edOptDirListingSub = "Gera página HTML navegável quando não há index.html"
    override val edOptCors = "Cabeçalhos CORS (*)"
    override val edOptCorsSub = "Permite pedidos fetch/XHR de outros hosts locais"
    override val edOptMdns = "Anunciar na rede via mDNS (.local)"
    override val edOptMdnsSub = "Regista os endereços na rede local via NsdManager"
    override val edOptBabyFeedApi = "API Baby Feed (/api/*)"
    override val edOptBabyFeedApiSub = "Contas globais partilhadas HTTP/HTTPS e sincronização /api/data"
    override val edOptBackendApi = "API de Dados & Logins (/_api/*)"
    override val edOptBackendApiSub = "Permite guardar registos JSON e autenticar utilizadores por instância"
    override val edOptSpa = "Modo SPA (fallback para index.html)"
    override val edOptSpaSub = "Responde com index.html em rotas de frontend sem extensão em vez de 404"
    override val edOptRedirectHttps = "Redirecionar HTTP → HTTPS"
    override val edOptRedirectHttpsSub = "Envia visitantes HTTP para a porta HTTPS (mantém /ca.crt e /api/ping em HTTP)"
    override val edOptBoot = "Arranque automático no boot"
    override val edOptBootSub = "Reativa este servidor automaticamente quando o telemóvel reiniciar"
    override val edOptStartOnSave = "Iniciar servidor ao guardar"
    override val edOptStartOnSaveSub = "Liga imediatamente esta instância após guardar"
    override val edSecurityTitle = "Segurança & Acesso"
    override val edOptRequireAuthData = "Exigir login em /_api/data"
    override val edOptRequireAuthDataSub = "Bloqueia leitura/escrita anónima e protege registos por utilizador"
    override val edCorsOriginsLabel = "Origens CORS permitidas"
    override val edCorsOriginsHint = "Vazio = * sem credenciais. Ex: https://app.local, https://*.meu.org"
    override val edBasicAuthUserLabel = "HTTP Basic Auth — Utilizador"
    override val edBasicAuthPassLabel = "HTTP Basic Auth — Palavra-passe"
    override val edBasicAuthPassConfiguredHint = "Deixe em branco para manter a palavra-passe atual"
    override val edBasicAuthClearBtn = "Remover Basic Auth"
    override val edAllowedIpsLabel = "IPs / CIDRs permitidos na LAN"
    override val edAllowedIpsHint = "Vazio = todos. Ex: 192.168.1.0/24, 10.0.0.5"
    override val stTitle = "Dados & Logins"
    override val stSummaryCountsFmt = "%d registo(s) • %d conta(s) • /_api e /api"
    override val stImportBackupDesc = "Importar backup JSON"
    override val stExportBackupDesc = "Exportar backup JSON"
    override val stTabJsonFmt = "Dados JSON (%d)"
    override val stTabLoginsFmt = "Logins (%d)"
    override val stEmptyNoServersTitle = "Sem servidores configurados"
    override val stEmptyNoServersSub = "Crie primeiro uma instância de servidor para ativar a base de dados local (/_api e /api) e gerir logins e dados."
    override val stEmptyRecordsTitle = "Sem registos armazenados"
    override val stEmptyRecordsSub = "Os sites hospedados podem guardar dados/configurações via /_api/data ou PUT /api/data, ou pode adicionar registos no botão +."
    override val stEmptyUsersTitle = "Sem contas de utilizador"
    override val stEmptyUsersSub = "Os visitantes podem registar-se em /_api/auth/register ou /api/register, ou pode pré-criar contas no botão +."
    override val stJsonCopied = "JSON copiado"
    override val stUpdatedAtFmt = "Atualizado %s"
    override val stCreatedAtFmt = "Criada %s"
    override val stLastLoginFmt = "Último login %s"
    override val stNoLoginYet = "Sem login ainda"
    override val stActiveSession = "Sessão ativa"
    override val stSharedHttpHttps = "Partilhado HTTP/HTTPS • API /api"
    override val stEditJsonDesc = "Editar JSON"
    override val stCopyJsonDesc = "Copiar JSON"
    override val stDeleteDataDesc = "Eliminar dados"
    override val stDeleteRecordDesc = "Eliminar registo"
    override val stResetPassDesc = "Redefinir palavra-passe"
    override val stRemoveAccountDesc = "Remover conta"
    override val stNewRecordFabDesc = "Novo registo JSON"
    override val stNewUserFabDesc = "Nova conta de login"
    override val stServerFallback = "Servidor"
    override val stRecordServerPrefixFmt = "Servidor: %s"
    override val stAuthorPrefixFmt = "Autor: @%s"
    override val stRevSharedFmt = "Revisão %d • Partilhado HTTP/HTTPS"
    override val stEditRecordTitleFmt = "Editar %s/%s"
    override val stEditApiDataTitle = "Editar dados /api"
    override val stCurrentRevFmt = "@%s • Revisão atual %d"
    override val stNewRecordTitle = "Novo Registo JSON"
    override val stCollectionLabel = "Coleção"
    override val stKeyOptionalLabel = "Chave (opcional)"
    override val stKeyAutoHint = "Gerada automaticamente"
    override val stJsonDataLabel = "Dados (JSON)"
    override val stSampleNoteTitle = "Nota"
    override val stSampleNoteMessage = "Guardado localmente"
    override val stNewUserTitle = "Nova Conta de Login"
    override val stModeServerApi = "/_api (Servidor)"
    override val stModeSharedApi = "/api (Partilhada)"
    override val stUsernameLabel = "Utilizador"
    override val stUsernameHintShared = "ex: familia.silva"
    override val stUsernameHintHosted = "ex: maria"
    override val stSharedUsernameRule = "3–32 caracteres: a-z, 0-9, ., _, -"
    override val stDisplayNameLabel = "Nome a apresentar"
    override val stPassMin6Label = "Palavra-passe (mín. 6)"
    override val stPassMin4Label = "Palavra-passe (mín. 4)"
    override val stCreateAccountBtn = "Criar Conta"
    override val stJsonContentLabel = "Conteúdo JSON"
    override val stFormatJsonBtn = "Formatar JSON"
    override val stJsonErrEmpty = "O JSON não pode estar vazio."
    override val stJsonErrObject = "Deve ser um objeto JSON válido ({ ... })."
    override val stJsonErrSyntax = "Sintaxe JSON inválida."
    override val stResetPassTitle = "Redefinir palavra-passe"
    override val stNewPassMinFmt = "Nova palavra-passe (mín. %d)"
    override val stConfirmPassLabel = "Confirmar palavra-passe"
    override val stPassMismatchErr = "As palavras-passe não coincidem."
    override val stUpdateBtn = "Atualizar"
    override val certTitle = "Gestor SSL / TLS"
    override val certSubtitle = "Autoridade local CA e certificados X.509 por instância com SNI"
    override val certNoInstancesTitle = "Sem instâncias configuradas"
    override val certNoInstancesSub = "Crie um servidor na aba Servidores para emitir um certificado HTTPS pela LocalHost local CA ou importar PKCS#12 / PEM."
    override val certNoSslDesc = "SSL desativado nesta instância. Pode ativar e gerar um certificado .local com 1 toque ou importar a sua chave privada."
    override val certActivateAutoSsl = "Ativar Auto-SSL"
    override val certConfigure = "Configurar"
    override val certSubjectCn = "Subject CN"
    override val certIssuer = "Emissor"
    override val certValidity = "Validade"
    override val certAlgorithm = "Algoritmo"
    override val certRenew = "Renovar"
    override val certCaTitle = "Autoridade Local (LocalHost local CA)"
    override val certCaSubtitle = "Emite certificados HTTPS confiáveis para iPhone / Safari • GET /ca.crt"
    override val certCaIssuer = "Emissor CA"
    override val certCaValidity = "Validade CA"
    override val certHttpStoppedFmt = "Servidor HTTP (%d) parado"
    override val certNoHttpCa = "Nenhum servidor HTTP ativo para /ca.crt"
    override val certHttpCaDesc = "O Safari do iPhone bloqueia downloads de perfil por HTTPS antes da CA ser instalada. Ative HTTP para descarregar sem erros."
    override val certStartHttp = "Iniciar HTTP"
    override val certActivate8080 = "Ativar :8080"
    override val certShareCa = "Partilhar CA"
    override val certQrCode = "QR Code"
    override val certMdnsNoteFmt = "Nota mDNS: o Android bloqueou a porta UDP 5353 (%s). No Safari do iPhone use o link com o IP Wi-Fi (%s)."
    override val certIosGuideTitle = "Passos no iPhone / iOS (HTTPS fidedigno):"
    override val certIosGuideWithEndpointFmt = "1. Abrir %s no Safari (ou tocar em Partilhar CA)\n2. Definições › Geral › VPN e gestão de dispositivos › Instalar\n3. Definições › Geral › Informações › Definições de confiança de certificados › ativar \"LocalHost local CA\""
    override val certIosGuideNoEndpoint = "1. Toque em \"Ativar :8080\" ou \"Partilhar CA\" para enviar o ficheiro ao iPhone\n2. Definições › Geral › VPN e gestão de dispositivos › Instalar\n3. Definições › Geral › Informações › Definições de confiança de certificados › ativar \"LocalHost local CA\""
    override val certQrCaTitle = "QR Code • /ca.crt"
    override val certQrCaSubtitleActive = "Aponte a câmara do iPhone para descarregar o perfil no Safari (use o IP Wi-Fi se .local não abrir)."
    override val certQrCaSubtitleNoHttp = "Recomendado ativar HTTP :8080 antes para o Safari descarregar sem aviso TLS."
    override val certImportP12TitleFmt = "Importar PKCS#12 para %s"
    override val certImportP12Desc = "Indique a palavra-passe do ficheiro .p12/.pfx (deixe vazio se não tiver senha) e escolha o ficheiro."
    override val certPassLabel = "Palavra-passe"
    override val certChooseP12Btn = "Escolher .P12"
    override val certPublicTitle = "Certificado público (DuckDNS + Let's Encrypt)"
    override val certPublicSubtitle = "HTTPS público confiável em qualquer telemóvel sem instalar CA local (ACME DNS-01)"
    override val certDuckNameLabel = "Nome DuckDNS"
    override val certDuckNameHint = "Aceita nome, subdomínio ou URL DuckDNS"
    override val certDuckNameInvalid = "Use apenas letras minúsculas, números e '-' (sem subdomínios extras)"
    override val certDuckTokenLabel = "Token DuckDNS"
    override val certDuckTokenPlaceholder = "Token do topo de duckdns.org"
    override val certHideToken = "Ocultar token"
    override val certShowToken = "Mostrar token"
    override val certTargetHttpsLabel = "Instância HTTPS de destino:"
    override val certTargetHttpsMissing = "Ative ou crie uma instância HTTPS (ex.: porta 8443) na aba Servidores para aplicar o certificado público."
    override val certTosAccept = "Aceito o acordo de subscritor do Let's Encrypt"
    override val certRequestingProgress = "A pedir certificado público Let's Encrypt..."
    override val certPublishedIp = "IP publicado"
    override val certNotUpdatedYet = "Ainda não atualizado"
    override val certValidityLabel = "Validade do certificado"
    override val certNoCertIssued = "Sem certificado emitido"
    override val certIssuedDomain = "Domínio emitido"
    override val certPublicHttpsBadge = "HTTPS Público"
    override val certLastErrorFmt = "Último erro: %s"
    override val certRequestNowBtn = "Pedir certificado agora"
    override val certSaveIpBtn = "Guardar & IP"
    override val certCaShareUnavailable = "Autoridade local indisponível para partilha"
    override val certCaShareChooser = "Partilhar certificado da autoridade"
    override val certServerExportUnavailable = "Certificado indisponível para exportação"
    override val certServerExportChooser = "Exportar Certificado .CRT"
    override val certAutoRenewCheckboxTitle = "Renovar automaticamente quando faltar 7 dias"
    override val certAutoRenewCheckboxSub = "Tenta até 5 dias seguidos em caso de falha e notifica em sucesso ou erro"
    override val certAutoRenewStatusLabel = "Renovação automática"
    override val certAutoRenewWaitingFirst = "Ativa (aguarda 1.º certificado)"
    override val certAutoRenewInDaysFmt = "Ativa (renova em ~%d dia(s))"
    override val certAutoRenewDueSoon = "Janela ativa (≤7 dias)"
    override val certAutoRenewRetryingFmt = "A tentar novamente (%d/%d dias)"
    override val certAutoRenewExhaustedFmt = "Falhou (%d/%d tentativas)"
    override val setHeroTitle = "Definições & Temas"
    override val setHeroDescWide = "Idioma, aparência, desempenho em segundo plano, notificações e rede HTTP/mDNS"
    override val setHeroDescCompact = "Escolha o idioma, personalize temas e mantenha o servidor ativo com o ecrã bloqueado."
    override val setHeroActiveFmt = "%d ativo(s) • %s"
    override val setHeroPermsFmt = "Permissões %d/%d"
    override val setLangCardTitle = "Idioma da Aplicação"
    override val setLangCardSubtitle = "Escolha o idioma da interface ou siga automaticamente o sistema"
    override val setLangSystemOptionLabel = "Sistema (Auto)"
    override val setLangSystemResolvedFmt = "A usar idioma do sistema: %s"
    override val setAppearanceTitle = "Aparência & Temas"
    override val setAppearanceSub = "Escolha o modo, paleta de cores e densidade visual"
    override val setScreenMode = "Modo de Ecrã"
    override val setColorPalette = "Paleta de Cores"
    override val setDynamicColorsTitle = "Cores Dinâmicas (Material You)"
    override val setDynamicColorsSub = "Adapta as cores do LocalHost ao fundo do sistema Android"
    override val setUiDensity = "Densidade da Interface"
    override val setBgTitle = "Segundo Plano & Ecrã Bloqueado"
    override val setBgSubtitle = "Mantém tudo sempre ativo e mostra KB/s, dados enviados e links"
    override val setPillBatteryFree = "Bateria Livre"
    override val setPillBatteryRestricted = "Bateria Restrita"
    override val setPillExactAlarmsOk = "Alarmes Exatos"
    override val setPillExactAlarmsPending = "Alarmes Pendentes"
    override val setPillDataFree = "Dados Livres"
    override val setPillDataRestricted = "Dados Restritos"
    override val setPillNotifOk = "Notificações OK"
    override val setPillNotifMissing = "Sem Notificações"
    override val setPillBgFree = "2.º Plano Livre"
    override val setPillBgRestricted = "2.º Plano Restrito"
    override val setPillPowerSaveOff = "Sem Poupança"
    override val setPillPowerSaveOn = "Poupança Ativa"
    override val setPillLimiterOff = "Limitador Off"
    override val setPillLimiterOn = "Limitador Ativo"
    override val setPillRecoveriesFmt = "Recuperações: %d"
    override val setLastBgCheckFmt = "Última verificação em 2.º plano: %s"
    override val setMaxPerfTitle = "Performance Máxima (Ecrã Bloqueado)"
    override val setMaxPerfSub = "Mantém WakeLock de CPU, Wi-Fi de baixa latência e MulticastLock sempre ativos"
    override val setAggressiveAlarmTitle = "Keep-Alive por Alarme em Doze"
    override val setAggressiveAlarmSub = "Acorda o watchdog por AlarmManager mesmo quando o sistema suspende temporizadores"
    override val setWatchdogTitle = "Watchdog Keep-Alive (auto-recuperação)"
    override val setWatchdogOff = "Desligado"
    override val setNotifStatsTitle = "Telemetria na Notificação (KB/s e Dados)"
    override val setNotifStatsSub = "Mostra throughput em KB/s, dados enviados e pedidos na barra mesmo bloqueado"
    override val setNotifLinksTitle = "Links na Notificação Minimizada"
    override val setNotifLinksSub = "Mostra os endereços online diretamente na notificação mesmo fechada/minimizada"
    override val setLockLinksTitle = "Links Visíveis no Ecrã Bloqueado"
    override val setLockLinksSub = "Exibe os URLs e telemetria na notificação do ecrã de bloqueio (VISIBILITY_PUBLIC)"
    override val setAutoStartTitle = "Iniciar Servidores ao Abrir App"
    override val setAutoStartSub = "Liga automaticamente os servidores configurados ao iniciar o LocalHost"
    override val setPermsWizardBtnFmt = "Assistente de Permissões (%d/%d)"
    override val setCheckNowBtn = "Verificar Agora"
    override val setBatteryFreeBtn = "Bateria Sem Restrições"
    override val setExactAlarmsBtn = "Alarmes de Precisão"
    override val setDataFreeBtn = "Dados Sem Restrições"
    override val setEnableNotifBtn = "Ativar Notificações"
    override val setAutoStartMgrBtn = "Gestor de Arranque"
    override val setProcMgrBtn = "Gestor de Processos"
    override val setPowerSaverBtn = "Poupança Bateria"
    override val setWifiSettingsBtn = "Definições Wi-Fi"
    override val setSystemSettingsBtn = "Definições Sistema"
    override val setQuietTitle = "Horário Desligado Automático"
    override val setQuietSubtitle = "Define um intervalo de horas em que os servidores ficam desligados"
    override val setQuietToggleTitle = "Desligar neste intervalo de horas"
    override val setQuietToggleSub = "Para os servidores automaticamente à hora de início e volta a ligá-los à hora de fim"
    override val setQuietInactive = "Inativo"
    override val setQuietEqualRange = "Início e fim iguais (sem efeito)"
    override val setQuietPausedFmt = "Em pausa (%s–%s • %d servidor)"
    override val setQuietInsideFmt = "Dentro do horário (%s–%s)"
    override val setQuietScheduledFmt = "Agendado • %s–%s"
    override val setQuietOvernight = "Noturno (atravessa meia-noite)"
    override val setQuietSameDay = "Mesmo dia"
    override val setQuietStartLabel = "Desligar às (Início)"
    override val setQuietEndLabel = "Religar às (Fim)"
    override val setQuietQuickPresets = "Atalhos rápidos"
    override val setQuietPausedBannerFmt = "%d servidor(es) em pausa programada"
    override val setQuietResumeAutoFmt = "Voltam a iniciar automaticamente às %s."
    override val setQuietPickerStartTitle = "Hora de desligar servidores"
    override val setQuietPickerEndTitle = "Hora de voltar a ligar"
    override val setHttpTitle = "Motor HTTP, Rede & Desempenho"
    override val setHttpSubtitle = "Ajustes de latência TCP, compressão GZIP, mDNS e telemetria"
    override val setTcpLowLatTitle = "TCP Baixa Latência (TCP_NODELAY)"
    override val setTcpLowLatSub = "Envia respostas HTML/JSON/API imediatamente sem atraso de buffer"
    override val setHttpKeepAliveTitle = "HTTP Keep-Alive Persistente"
    override val setHttpKeepAliveSub = "Reutiliza ligações TCP/TLS no Safari e navegadores para carregamento rápido"
    override val setGzipTitle = "Compressão GZIP Automática"
    override val setGzipSub = "Comprime HTML, CSS, JS e JSON para poupar banda no Wi-Fi"
    override val setMdnsPeriodicTitle = "Anúncios mDNS Periódicos (.local)"
    override val setMdnsPeriodicSub = "Reanuncia registos .local a cada 20s para manter cache do iPhone sempre atual"
    override val setSocketTimeoutTitle = "Timeout de Socket por Ligação"
    override val setPersistLogsTitle = "Persistir Logs de Tráfego na DB"
    override val setPersistLogsSub = "Desative para máxima velocidade de disco em cargas elevadas"
    override val setMaxLogsTitle = "Buffer Máximo de Logs em Tempo Real"
    override val setLogsCountFmt = "%d registos"
    override val setPushTitle = "Web Push (Baby Feed Care)"
    override val setPushSubtitle = "Notificações em segundo plano via VAPID ES256 (RFC 8291/8292)"
    override val setPushDesc = "Os dispositivos subscritos recebem alertas agendados mesmo com o browser fechado ou o telemóvel em repouso (requer HTTPS com CA confiada e ligação à internet para contactar Apple/Google/Mozilla Push)."
    override val setBackupTitle = "Backup & Manutenção"
    override val setBackupSubtitle = "Exporte servidores, contas /_api e /api ou reponha definições"
    override val setBackupDesc = "O ficheiro JSON inclui instâncias de servidor, contas protegidas, dados /api e registos /_api (chaves privadas SSL não são exportadas por segurança)."
    override val setExportJsonBtn = "Exportar JSON"
    override val setImportJsonBtn = "Importar JSON"
    override val setClearLogsBtn = "Limpar Logs"
    override val setResetDefaultsBtn = "Repor Padrão"
    override val setResetConfirmTitle = "Repor definições padrão?"
    override val setResetConfirmBody = "Restaura o tema Obsidian Esmeralda e as definições recomendadas de 2.º plano e rede. Os seus servidores e dados guardados não serão apagados."
    override val setResetConfirmBtn = "Repor"
    override val bpTitleFmt = "Permanência Sempre Ativa (%d/%d)"
    override val bpDesc = "Ative estas permissões do sistema para impedir que o Android ou gestores de energia suspendam o servidor HTTP/HTTPS/mDNS ao bloquear o ecrã."
    override val bpBlockingHeader = "Bloqueio Ativo Detetado no Sistema"
    override val bpBgRestrictedBullet = "• A atividade em 2.º plano desta app está marcada como Restrita pelo sistema (corta sockets ao bloquear)."
    override val bpOpenAppBatteryBtn = "Abrir Definições → Bateria → Sem restrições"
    override val bpPowerSaveBullet = "• O Modo de Poupança de Energia está ligado e pode suspender Wi-Fi e processos."
    override val bpDisablePowerSaveBtn = "Desativar Poupança de Energia"
    override val bpLimiterBullet = "• Limitador de processos em segundo plano ativo (encerra ligações após bloquear)."
    override val bpFreeLimiterBtn = "Libertar no Limitador de Processos"
    override val bpBatteryTitle = "Bateria Sem Restrições"
    override val bpBatterySub = "Evita corte de CPU e sockets em modo Doze."
    override val bpAllowBtn = "Permitir"
    override val bpNotifTitle = "Notificações & Telemetria"
    override val bpNotifSub = "Mostra KB/s, dados enviados e links mesmo bloqueado."
    override val bpActivateBtn = "Ativar"
    override val bpExactAlarmTitle = "Alarmes de Precisão (Keep-Alive)"
    override val bpExactAlarmSub = "Mantém o batimento de verificação ativo com o ecrã desligado."
    override val bpAuthorizeBtn = "Autorizar"
    override val bpBgDataTitle = "Dados em 2.º Plano Sem Restrições"
    override val bpBgDataSub = "Impede bloqueio de ligações locais em poupança de dados."
    override val bpFreeBtn = "Libertar"
    override val bpHibernationTitle = "Impedir Hibernação da App"
    override val bpHibernationSub = "Em Permissões, desative «Remover permissões se não for usada» ou «Pausar atividade da app»."
    override val bpAdjustBtn = "Ajustar"
    override val bpOemSectionTitle = "Gestores de Energia & Arranque do Sistema"
    override val bpOemAutoStartBtn = "Permitir Arranque Automático / 2.º Plano"
    override val bpOemProcMgrBtn = "Excluir do Gestor de Processos em Fundo"
    override val bpAppSettingsBtn = "Definições da App (Bateria → Sem restrições)"
    override val bpWifiSettingsBtn = "Definições Wi-Fi (Manter ativo ao suspender)"
    override val bpChecklist = "Checklist anti-desconexão:\n1. Definições da App → Bateria → Sem restrições.\n2. Gestor do sistema → Arranque Automático e Exceção no Limitador de Fundo.\n3. Apps Recentes → toque no ícone/cadeado para fixar o LocalHost.\n4. Wi-Fi → Preferências avançadas → Manter Wi-Fi ativo: Sempre."
    override val bpNextPermBtn = "Ativar Próxima"
    override val bpDoneBtn = "Concluído"
    override val ccLogInspectorTitle = "Inspetor de Requisição"
    override val ccLogServer = "Servidor"
    override val ccLogMethodPath = "Método & Caminho"
    override val ccLogVirtualHost = "Host Virtual"
    override val ccLogProtocol = "Protocolo"
    override val ccLogClientIp = "Cliente IP"
    override val ccLogBytesSent = "Bytes Enviados"
    override val ccLogLatency = "Latência"
    override val ccFolderTitleFmt = "Ficheiros em %s"
    override val ccFolderEmpty = "Nenhum ficheiro encontrado ou permissão de pasta expirada."
    override val ccFolderDirDesc = "Pasta"
    override val ccFolderFileDesc = "Ficheiro"
    override val ccFolderTypeDir = "Diretório"
    override val ccQrCopyLink = "Copiar link"
    override val notifOnlineCountFmt = "%d online"
    override val notifLocalHostActive = "LocalHost ativo"
    override val notifPerfMax = "2.º plano máx. • Wake + Wi-Fi + Multicast"
    override val notifPerfActive = "2.º plano ativo"
    override val notifActivePortsFmt = "Portas ativas: %s (%s)"
    override val notifRestoring = "A restaurar servidores..."
    override val notifThroughputFmt = "Throughput: %s (%d req/s)"
    override val notifSentDataFmt = "Dados enviados: %s • %d pedidos • %d lig."
    override val notifLinksOnlineHeader = "Links online na rede local:"
    override val notifConnectingPortsFmt = "Portas ativas: %s • A ligar rede..."
    override val notifCopyLink = "Copiar Link"
    override val notifRefresh = "Atualizar"
    override val notifStop = "Parar"
    override val acmeNotifChannelName = "Renovação de Certificado Público"
    override val acmeNotifChannelDesc = "Alertas de sucesso ou falha na renovação automática Let's Encrypt"
    override val acmeNotifSuccessTitle = "Certificado público renovado"
    override val acmeNotifSuccessBodyFmt = "%s renovado com sucesso. Válido até %s."
    override val acmeNotifFailedRetryTitleFmt = "Falha ao renovar certificado (%d/%d)"
    override val acmeNotifFailedRetryBodyFmt = "%s (tentativa %d/%d, nova tentativa em 24h): %s"
    override val acmeNotifFailedFinalTitle = "Renovação automática falhou (5/5)"
    override val acmeNotifFailedFinalBodyFmt = "%s falhou após %d dias de tentativas: %s"
    override val vmDemoCreatedFmt = "%s ativo (%s • %s)"
    override val vmHttpCaReadyFmt = "HTTP /ca.crt pronto em http://%s:%d/ca.crt"
    override val vmQuietActiveFmt = "Horário desligado ativo: os servidores serão retomados às %s."
    override val vmQuietResumed = "Servidores retomados manualmente."
    override val vmSettingsReset = "Definições repostas para os valores padrão."
    override val vmHealthChecked = "Rede, sockets e mDNS verificados e sincronizados."
    override val vmPushNoSubs = "Sem inscrições Web Push ativas."
    override val vmPushRemoved = "removida"
    override val vmPushNetError = "erro de rede"
    override val vmPushTestSummaryFmt = "Envio teste (%d): %s"
    override val vmPushTestErrorFmt = "Erro ao enviar teste Web Push: %s"
    override val vmCertRegeneratedFmt = "Certificado regenerado para %s"
    override val vmPkcs12ImportedFmt = "Certificado PKCS#12 importado: %s"
    override val vmPkcs12Error = "Erro ao importar certificado PKCS#12"
    override val vmDuckDnsSavedWithIpFmt = "DuckDNS guardado (%s → %s)"
    override val vmDuckDnsSavedDomainFmt = "Configuração DuckDNS guardada (%s)."
    override val vmDuckDnsSaved = "Configuração DuckDNS guardada."
    override val vmDuckDnsError = "Erro DuckDNS"
    override val vmDuckDnsInvalid = "Nome DuckDNS inválido."
    override val vmHttpsInstanceRequired = "Crie ou ative primeiro uma instância HTTPS (ex.: porta 8443)."
    override val vmPublicCertActiveFmt = "Certificado público ativo: https://%s%s"
    override val vmPublicCertFailed = "Falha ao emitir certificado público."
    override val vmAccountSavedFmt = "Conta '%s' guardada."
    override val vmAccountError = "Erro ao criar conta."
    override val vmAccountRemovedFmt = "Conta '%s' removida."
    override val vmInvalidJsonMsg = "JSON inválido. Utilize um objeto {...} ou lista [...]."
    override val vmRecordSavedFmt = "Registo '%s/%s' guardado."
    override val vmRecordSaveError = "Erro ao guardar registo."
    override val vmRecordDeletedFmt = "Registo '%s' eliminado."
    override val vmBfDataDeletedFmt = "Dados de '@%s' eliminados."
    override val vmBfAccountRemovedFmt = "Conta '@%s' (/api) removida."
    override val vmBfPassUpdatedFmt = "Palavra-passe de '@%s' (/api) atualizada."
    override val vmBfAccountCreatedFmt = "Conta /api '@%s' criada."
    override val vmBfAccountError = "Erro ao guardar conta /api."
    override val vmPassUpdatedFmt = "Palavra-passe de '@%s' atualizada."
    override val vmPassUpdateError = "Erro ao atualizar palavra-passe."
    override val vmBfDataSavedFmt = "Dados /api de '@%s' guardados (rev %d)."
    override val vmBfInvalidJson = "JSON inválido para dados /api."
    override val vmBackupExportOpenErr = "Não foi possível abrir o ficheiro de destino."
    override val vmBackupExportOk = "Backup JSON exportado com sucesso."
    override val vmBackupExportErr = "Erro ao exportar backup."
    override val vmBackupImportReadErr = "Não foi possível ler o ficheiro selecionado."
    override val vmBackupImportOkFmt = "Importado: %d conta(s) e %d registo(s)."
    override val vmBackupImportErr = "Ficheiro de backup JSON inválido."
    override val vmLogsExportSaveErr = "Não foi possível guardar os logs."
    override val vmLogsExportOkFmt = "Exportados %d registo(s) de tráfego."
    override val vmLogsExportErr = "Erro ao exportar logs."
    override val vmFolderSelectedDefault = "Pasta Selecionada"
    override val vmEdDefaultPortalName = "Portal Web"
    override val vmEdDefaultServerNameFmt = "Servidor %d"
    override val vmEdStatusP12OkFmt = "PKCS#12 válido: %s"
    override val vmEdErrP12 = "Senha incorreta ou ficheiro .p12 inválido"
    override val vmEdStatusPemOkFmt = "PEM importado: %s"
    override val vmEdErrPem = "Erro ao processar par PEM (.crt + .key)"
    override val vmEdErrMissingName = "Indique um nome para o servidor."
    override val vmEdErrMissingFolder = "Selecione uma pasta de origem antes de guardar."
    override val vmEdErrInvalidPort = "Indique uma porta válida entre 1 e 65535 (ou deixe vazio para 80/443)."
    override val vmEdErrImportCert = "Importe o ficheiro de certificado SSL antes de guardar."
    override val vmEdErrSaveGeneric = "Erro ao guardar configuração do servidor."
    override val dashSiteDataCardTitle = "Dados na Pasta do Site"
    override val dashSiteDataPathFmt = "Dados em %s/localhost-data"
    override val dashSiteDataStatsFmt = "%s • %d conta(s) Baby Feed"
    override val folderWritePermWarning = "Volta a escolher a pasta para dar permissão de escrita"
    override val folderRegrantBtn = "Escolher pasta"
    override val vmFolderWriteGrantedFmt = "Permissão de escrita concedida para %s."
    override val vmFolderStillReadOnly = "A pasta continua só de leitura. Volta a escolher a pasta para dar permissão de escrita."
    override val stTabFilesFmt = "Ficheiros (%d)"
    override val stEmptyFilesTitle = "Sem ficheiros enviados"
    override val stEmptyFilesSub = "Os sites podem enviar ficheiros via PUT /_api/files/<nome> (até 20 MB), guardados em localhost-data/files."
    override val stDeleteFileDesc = "Eliminar ficheiro"
    override val vmFileDeletedFmt = "Ficheiro '%s' eliminado."
}

object EnStrings : AppStrings {
    override val navDashboard = "Traffic"
    override val navServers = "Servers"
    override val navStorage = "Data"
    override val navCertificates = "SSL / TLS"
    override val navSettings = "Settings"
    override val save = "Save"
    override val cancel = "Cancel"
    override val delete = "Delete"
    override val edit = "Edit"
    override val copy = "Copy"
    override val close = "Close"
    override val confirm = "Confirm"
    override val refresh = "Refresh"
    override val active = "Active"
    override val inactive = "Inactive"
    override val offline = "Offline"
    override val all = "All"
    override val selected = "Selected"
    override val copiedFormat = "Copied: %s"
    override val systemLabel = "System"
    override val themeDark = "Dark"
    override val themeLight = "Light"
    override val themeSystem = "System"
    override val densityComfortable = "Comfortable"
    override val densityCompact = "Compact"
    override val paletteObsidianName = "Obsidian Emerald"
    override val paletteObsidianSub = "Classic telemetry in emerald & cyan"
    override val paletteCobaltName = "Nordic Cobalt"
    override val paletteCobaltSub = "Electric cobalt blue with technical sky"
    override val paletteAmberName = "Amber Terminal"
    override val paletteAmberSub = "Console amber gold with warm copper"
    override val paletteCrimsonName = "Crimson Pulse"
    override val paletteCrimsonSub = "Vibrant coral pink with violet accent"
    override val paletteAmoledName = "AMOLED Pure"
    override val paletteAmoledSub = "True #000000 OLED black with neon mint"
    override val dashTitle = "Traffic Monitor"
    override val dashActiveCountFmt = "%d Active"
    override val dashIpCopiedFmt = "IP %s copied"
    override val dashCopyLanIpDesc = "Copy LAN IP"
    override val dashRefreshIpDesc = "Refresh IP"
    override val dashStart = "Start"
    override val dashStop = "Stop"
    override val dashPermsFmt = "Permissions %d/%d"
    override val dashSystemAlert = "System Alert"
    override val dashAlwaysActiveOk = "Always-On OK"
    override val dashCheckLocks = "Check Locks"
    override val dashQuietPausedTitleFmt = "Scheduled pause active (%s–%s)"
    override val dashQuietPausedDescFmt = "%d server(s) will resume at %s."
    override val dashResume = "Resume"
    override val dashBgBlockingTitle = "System background restriction active!"
    override val dashBgPermsTitleFmt = "Background permissions (%d/%d)"
    override val dashBgIncompleteTitleFmt = "Background protection incomplete (%d/%d)"
    override val dashBgBlockingDesc = "App restriction, battery saver, or process limiter detected — open the wizard to fix."
    override val dashBgCompleteDesc = "Also check Auto-start and system power managers to prevent disconnects."
    override val dashBgIncompleteDesc = "Enable unrestricted battery, exact alarms, and notifications to keep servers online when locked."
    override val dashFix = "Fix"
    override val dashEnableAll = "Enable All"
    override val dashAlwaysActiveBanner = "Always-On Mode: WakeLock + Wi-Fi High-Perf + Doze Alarm active (lock-screen telemetry)."
    override val dashBandwidth = "Bandwidth"
    override val dashRealtime = "Real-time"
    override val dashRealtimeOut = "Real-time output"
    override val dashReqSec = "Req / sec"
    override val dashInstant = "Instant"
    override val dashInstantRate = "Instant rate"
    override val dashDataSent = "Data Sent"
    override val dashSession = "Session"
    override val dashCurrentSession = "Current session"
    override val dashRequests = "Requests"
    override val dashSuccessRateFmt = "Success: %d%%"
    override val dashAllServersFmt = "All (%d)"
    override val dashThroughput60s = "Throughput (60s)"
    override val dashLocalTestTitle = "Local & Virtual Host Test"
    override val dashPathLabel = "Path"
    override val dashTestBtn = "Test"
    override val dashCertCnFmt = "Cert: %s"
    override val dashBabyFeedPushSummaryFmt = "Baby Feed Push: %d subscriptions, %d scheduled"
    override val dashBabyFeedPushDesc = "Delivers alerts even when the browser is closed."
    override val dashSendTestPush = "Send test notification"
    override val dashReqStreamTitle = "Request Stream"
    override val dashFilterAll = "All"
    override val dashFilterErr = "Errors"
    override val dashExportLogsDesc = "Export JSON logs"
    override val dashClearLogsDesc = "Clear logs"
    override val dashSearchLogsHint = "Search path, host, method or IP..."
    override val dashClearSearchDesc = "Clear search"
    override val dashWaitingRequests = "Waiting for requests..."
    override val dashWaitingRequestsHint = "Tap 'Test' above or visit .local addresses from another device on Wi-Fi."
    override val telemetryPeakFmt = "Peak: %s"
    override val telemetryWindow60s = "Window: 60s"
    override val telemetryNow = "Now"
    override val srvTitle = "Server Instances"
    override val srvNewServerDesc = "New Server"
    override val srvConfiguredActiveFmt = "%d configured • %d active"
    override val srvMdnsWarningFmt = "mDNS (.local) is limited on this Android (%s). In iPhone Safari use the \"Wi-Fi\" LAN IP link or QR Code."
    override val srvEmptyTitle = "No servers configured"
    override val srvEmptySubtitle = "Each instance can serve a different folder, respond on multiple .local hostnames, and use its own SSL certificate."
    override val srvConfigureBtn = "New Server"
    override val srvActivateFirstFmt = "Start the server first to open %s"
    override val srvNoBrowserCopiedFmt = "No browser available; link copied: %s"
    override val srvDeleteTitleFmt = "Delete %s?"
    override val srvDeleteBody = "This will stop the server if running and remove this instance's configuration and internal certificate."
    override val srvErrorDesc = "Error"
    override val srvDataApiBadge = "Data API"
    override val srvBootBadge = "Boot"
    override val srvWifiBadge = "Wi-Fi"
    override val srvAndroidOnlyBadge = "Android Only"
    override val srvPortPrefixFmt = "Port %d • %s"
    override val srvReqBytesFmt = "%d req • %s"
    override val srvQrDesc = "QR Code"
    override val srvViewFilesDesc = "Browse files"
    override val srvTestMonitorDesc = "Test in monitor"
    override val srvEditServerDesc = "Edit server"
    override val srvDeleteServerDesc = "Delete server"
    override val srvQrTitleFmt = "QR Code • %s"
    override val srvQrSubtitle = "Scan with iPhone camera or another device on the same Wi-Fi network."
    override val srvQrLocalLabel = "Local"
    override val edTitleEdit = "Configure Server"
    override val edTitleNew = "New Server"
    override val edBackDesc = "Back"
    override val edSaveBtn = "Save"
    override val edIdentityFolderTitle = "Identity & Source Folder"
    override val edInstanceNameLabel = "Instance Name"
    override val edInstanceNameHint = "e.g. Web Portal"
    override val edNoFolderSelected = "No folder selected"
    override val edPickFolderBtn = "Choose Folder"
    override val edPortHostsTitle = "Port & Virtual Hosts (.local)"
    override val edPortLabel = "TCP Port (8080 HTTP / 8443 HTTPS)"
    override val edPortPlaceholder = "8080 (HTTP) or 8443 (HTTPS)"
    override val edPortHint = "Recommended: 8080 for HTTP and 8443 for HTTPS (unrooted Android blocks ports < 1024)."
    override val edPortNoneChip = "Default (80/443)"
    override val edNewHostLabel = "New hostname (.local)"
    override val edAddHostDesc = "Add hostname"
    override val edRemoveHostDescFmt = "Remove %s"
    override val edQuickSuggestions = "Quick suggestions:"
    override val edSslTitle = "Custom SSL / HTTPS Certificate"
    override val edEnableHttpsTitle = "Enable HTTPS (TLS)"
    override val edEnableHttpsSub = "Dedicated per-instance encryption with SNI"
    override val edAutoSanBannerFmt = "Issued by \"LocalHost local CA\" (397-day validity for iPhone/Safari) with SANs for %s, localhost & LAN IPs."
    override val edPkcs12PassLabel = ".p12 / .pfx file password"
    override val edSelectP12Btn = "Select .P12 / .PFX File"
    override val edCertFileDefault = "Cert .CRT/.PEM"
    override val edKeyFileDefault = "Key .KEY"
    override val edImportPemBtn = "Validate & Import PEM Pair (PKCS#8)"
    override val edLetsEncryptNotice = "Public Let's Encrypt certificate (DuckDNS DNS-01) managed in the SSL / TLS tab."
    override val edActiveCnFmt = "Active: CN=%s"
    override val edOptionsTitle = "HTTP Service Options"
    override val edOptAutoIndex = "Auto-serve index file"
    override val edOptAutoIndexSub = "Opens index.html, index.htm or index.py when accessing directories"
    override val edOptPython = "Run Python scripts (.py)"
    override val edOptPythonSub = "Executes .py and index.py files (supports ?raw=1 for source)"
    override val edOptDirListing = "Directory listing page"
    override val edOptDirListingSub = "Generates a browsable HTML directory index if no index.html exists"
    override val edOptCors = "CORS Headers (*)"
    override val edOptCorsSub = "Allows fetch/XHR requests from other local origins"
    override val edOptMdns = "Announce via mDNS (.local)"
    override val edOptMdnsSub = "Registers hostnames on the local network via NsdManager"
    override val edOptBabyFeedApi = "Baby Feed API (/api/*)"
    override val edOptBabyFeedApiSub = "Shared HTTP/HTTPS global accounts & /api/data sync"
    override val edOptBackendApi = "Data & Auth API (/_api/*)"
    override val edOptBackendApiSub = "Stores JSON records and authenticates users per instance"
    override val edOptSpa = "SPA Mode (fallback to index.html)"
    override val edOptSpaSub = "Serves index.html on extensionless frontend routes instead of 404"
    override val edOptRedirectHttps = "Redirect HTTP → HTTPS"
    override val edOptRedirectHttpsSub = "Redirects HTTP visitors to HTTPS port (keeps /ca.crt and /api/ping on HTTP)"
    override val edOptBoot = "Auto-start on boot"
    override val edOptBootSub = "Automatically restarts this server when device reboots"
    override val edOptStartOnSave = "Start server on save"
    override val edOptStartOnSaveSub = "Immediately turns on this instance after saving"
    override val edSecurityTitle = "Security & Access"
    override val edOptRequireAuthData = "Require login for /_api/data"
    override val edOptRequireAuthDataSub = "Blocks anonymous reads/writes and protects records per owner"
    override val edCorsOriginsLabel = "Allowed CORS origins"
    override val edCorsOriginsHint = "Empty = * without credentials. E.g. https://app.local, https://*.example.com"
    override val edBasicAuthUserLabel = "HTTP Basic Auth — Username"
    override val edBasicAuthPassLabel = "HTTP Basic Auth — Password"
    override val edBasicAuthPassConfiguredHint = "Leave blank to keep existing password"
    override val edBasicAuthClearBtn = "Clear Basic Auth"
    override val edAllowedIpsLabel = "Allowed LAN IPs / CIDRs"
    override val edAllowedIpsHint = "Empty = allow all. E.g. 192.168.1.0/24, 10.0.0.5"
    override val stTitle = "Data & Logins"
    override val stSummaryCountsFmt = "%d record(s) • %d account(s) • /_api & /api"
    override val stImportBackupDesc = "Import JSON backup"
    override val stExportBackupDesc = "Export JSON backup"
    override val stTabJsonFmt = "JSON Data (%d)"
    override val stTabLoginsFmt = "Logins (%d)"
    override val stEmptyNoServersTitle = "No servers configured"
    override val stEmptyNoServersSub = "Create a server instance first to enable local database storage (/_api & /api)."
    override val stEmptyRecordsTitle = "No stored records"
    override val stEmptyRecordsSub = "Hosted sites can store data via /_api/data or PUT /api/data, or tap + to add one."
    override val stEmptyUsersTitle = "No user accounts"
    override val stEmptyUsersSub = "Visitors can register via /_api/auth/register or /api/register, or tap + to create accounts."
    override val stJsonCopied = "JSON copied"
    override val stUpdatedAtFmt = "Updated %s"
    override val stCreatedAtFmt = "Created %s"
    override val stLastLoginFmt = "Last login %s"
    override val stNoLoginYet = "No login yet"
    override val stActiveSession = "Active session"
    override val stSharedHttpHttps = "Shared HTTP/HTTPS • API /api"
    override val stEditJsonDesc = "Edit JSON"
    override val stCopyJsonDesc = "Copy JSON"
    override val stDeleteDataDesc = "Delete data"
    override val stDeleteRecordDesc = "Delete record"
    override val stResetPassDesc = "Reset password"
    override val stRemoveAccountDesc = "Remove account"
    override val stNewRecordFabDesc = "New JSON record"
    override val stNewUserFabDesc = "New login account"
    override val stServerFallback = "Server"
    override val stRecordServerPrefixFmt = "Server: %s"
    override val stAuthorPrefixFmt = "Author: @%s"
    override val stRevSharedFmt = "Revision %d • Shared HTTP/HTTPS"
    override val stEditRecordTitleFmt = "Edit %s/%s"
    override val stEditApiDataTitle = "Edit /api data"
    override val stCurrentRevFmt = "@%s • Current rev %d"
    override val stNewRecordTitle = "New JSON Record"
    override val stCollectionLabel = "Collection"
    override val stKeyOptionalLabel = "Key (optional)"
    override val stKeyAutoHint = "Auto-generated"
    override val stJsonDataLabel = "Data (JSON)"
    override val stSampleNoteTitle = "Note"
    override val stSampleNoteMessage = "Stored locally"
    override val stNewUserTitle = "New Login Account"
    override val stModeServerApi = "/_api (Server)"
    override val stModeSharedApi = "/api (Shared)"
    override val stUsernameLabel = "Username"
    override val stUsernameHintShared = "e.g. family.smith"
    override val stUsernameHintHosted = "e.g. maria"
    override val stSharedUsernameRule = "3–32 chars: a-z, 0-9, ., _, -"
    override val stDisplayNameLabel = "Display name"
    override val stPassMin6Label = "Password (min. 6)"
    override val stPassMin4Label = "Password (min. 4)"
    override val stCreateAccountBtn = "Create Account"
    override val stJsonContentLabel = "JSON Content"
    override val stFormatJsonBtn = "Format JSON"
    override val stJsonErrEmpty = "JSON cannot be empty."
    override val stJsonErrObject = "Must be a valid JSON object ({ ... })."
    override val stJsonErrSyntax = "Invalid JSON syntax."
    override val stResetPassTitle = "Reset Password"
    override val stNewPassMinFmt = "New password (min. %d)"
    override val stConfirmPassLabel = "Confirm password"
    override val stPassMismatchErr = "Passwords do not match."
    override val stUpdateBtn = "Update"
    override val certTitle = "SSL / TLS Manager"
    override val certSubtitle = "Local CA authority and per-instance X.509 certificates with SNI"
    override val certNoInstancesTitle = "No instances configured"
    override val certNoInstancesSub = "Create a server on the Servers tab to issue an HTTPS certificate via LocalHost local CA or import PKCS#12 / PEM."
    override val certNoSslDesc = "SSL is disabled on this instance. Enable and generate a .local certificate in 1 tap or import your key."
    override val certActivateAutoSsl = "Enable Auto-SSL"
    override val certConfigure = "Configure"
    override val certSubjectCn = "Subject CN"
    override val certIssuer = "Issuer"
    override val certValidity = "Validity"
    override val certAlgorithm = "Algorithm"
    override val certRenew = "Renew"
    override val certCaTitle = "Local Authority (LocalHost local CA)"
    override val certCaSubtitle = "Issues trusted HTTPS certificates for iPhone / Safari • GET /ca.crt"
    override val certCaIssuer = "CA Issuer"
    override val certCaValidity = "CA Validity"
    override val certHttpStoppedFmt = "HTTP Server (%d) stopped"
    override val certNoHttpCa = "No active HTTP server for /ca.crt"
    override val certHttpCaDesc = "iPhone Safari blocks profile downloads over HTTPS before CA is trusted. Start HTTP to download cleanly."
    override val certStartHttp = "Start HTTP"
    override val certActivate8080 = "Enable :8080"
    override val certShareCa = "Share CA"
    override val certQrCode = "QR Code"
    override val certMdnsNoteFmt = "mDNS note: Android blocked UDP 5353 (%s). In iPhone Safari use the Wi-Fi IP link (%s)."
    override val certIosGuideTitle = "Steps on iPhone / iOS (Trusted HTTPS):"
    override val certIosGuideWithEndpointFmt = "1. Open %s in Safari (or tap Share CA)\n2. Settings › General › VPN & Device Management › Install\n3. Settings › General › About › Certificate Trust Settings › enable \"LocalHost local CA\""
    override val certIosGuideNoEndpoint = "1. Tap \"Enable :8080\" or \"Share CA\" to send the file to iPhone\n2. Settings › General › VPN & Device Management › Install\n3. Settings › General › About › Certificate Trust Settings › enable \"LocalHost local CA\""
    override val certQrCaTitle = "QR Code • /ca.crt"
    override val certQrCaSubtitleActive = "Scan with iPhone camera to download the profile in Safari (use Wi-Fi IP if .local fails)."
    override val certQrCaSubtitleNoHttp = "Recommended to enable HTTP :8080 first so Safari downloads without TLS warning."
    override val certImportP12TitleFmt = "Import PKCS#12 for %s"
    override val certImportP12Desc = "Enter the .p12/.pfx password (leave empty if none) and pick the file."
    override val certPassLabel = "Password"
    override val certChooseP12Btn = "Choose .P12"
    override val certPublicTitle = "Public Certificate (DuckDNS + Let's Encrypt)"
    override val certPublicSubtitle = "Publicly trusted HTTPS on any phone without installing local CA (ACME DNS-01)"
    override val certDuckNameLabel = "DuckDNS Name"
    override val certDuckNameHint = "Accepts name, subdomain or DuckDNS URL"
    override val certDuckNameInvalid = "Use lowercase letters, numbers and '-' only"
    override val certDuckTokenLabel = "DuckDNS Token"
    override val certDuckTokenPlaceholder = "Token from top of duckdns.org"
    override val certHideToken = "Hide token"
    override val certShowToken = "Show token"
    override val certTargetHttpsLabel = "Target HTTPS instance:"
    override val certTargetHttpsMissing = "Enable or create an HTTPS instance (e.g. port 8443) in Servers to apply public certificate."
    override val certTosAccept = "I accept the Let's Encrypt Subscriber Agreement"
    override val certRequestingProgress = "Requesting public Let's Encrypt certificate..."
    override val certPublishedIp = "Published IP"
    override val certNotUpdatedYet = "Not updated yet"
    override val certValidityLabel = "Certificate validity"
    override val certNoCertIssued = "No certificate issued"
    override val certIssuedDomain = "Issued domain"
    override val certPublicHttpsBadge = "Public HTTPS"
    override val certLastErrorFmt = "Last error: %s"
    override val certRequestNowBtn = "Request Certificate"
    override val certSaveIpBtn = "Save & IP"
    override val certCaShareUnavailable = "Local authority unavailable for sharing"
    override val certCaShareChooser = "Share CA certificate"
    override val certServerExportUnavailable = "Certificate unavailable for export"
    override val certServerExportChooser = "Export .CRT Certificate"
    override val certAutoRenewCheckboxTitle = "Auto-renew when 7 days remain"
    override val certAutoRenewCheckboxSub = "Retries up to 5 days on failure and notifies on success or error"
    override val certAutoRenewStatusLabel = "Auto-renewal"
    override val certAutoRenewWaitingFirst = "Enabled (awaiting 1st cert)"
    override val certAutoRenewInDaysFmt = "Enabled (renews in ~%d day(s))"
    override val certAutoRenewDueSoon = "Window active (≤7d)"
    override val certAutoRenewRetryingFmt = "Retrying (%d/%d days)"
    override val certAutoRenewExhaustedFmt = "Failed (%d/%d attempts)"
    override val setHeroTitle = "Settings & Themes"
    override val setHeroDescWide = "Language, appearance, background engine, notifications & HTTP/mDNS tuning"
    override val setHeroDescCompact = "Choose app language, customize themes, and keep servers online when screen is locked."
    override val setHeroActiveFmt = "%d active • %s"
    override val setHeroPermsFmt = "Permissions %d/%d"
    override val setLangCardTitle = "App Language"
    override val setLangCardSubtitle = "Choose the interface language or follow system locale automatically"
    override val setLangSystemOptionLabel = "System (Auto)"
    override val setLangSystemResolvedFmt = "Following system language: %s"
    override val setAppearanceTitle = "Appearance & Themes"
    override val setAppearanceSub = "Select screen mode, color palette & UI density"
    override val setScreenMode = "Screen Mode"
    override val setColorPalette = "Color Palette"
    override val setDynamicColorsTitle = "Dynamic Colors (Material You)"
    override val setDynamicColorsSub = "Adapts LocalHost colors to your Android wallpaper"
    override val setUiDensity = "Interface Density"
    override val setBgTitle = "Background & Lock Screen"
    override val setBgSubtitle = "Keep everything active and show KB/s, sent bytes & links"
    override val setPillBatteryFree = "Battery Free"
    override val setPillBatteryRestricted = "Battery Restricted"
    override val setPillExactAlarmsOk = "Exact Alarms OK"
    override val setPillExactAlarmsPending = "Alarms Pending"
    override val setPillDataFree = "Data Unrestricted"
    override val setPillDataRestricted = "Data Restricted"
    override val setPillNotifOk = "Notifications OK"
    override val setPillNotifMissing = "No Notifications"
    override val setPillBgFree = "Bg Unrestricted"
    override val setPillBgRestricted = "Bg Restricted"
    override val setPillPowerSaveOff = "Battery Saver Off"
    override val setPillPowerSaveOn = "Battery Saver On"
    override val setPillLimiterOff = "Limiter Off"
    override val setPillLimiterOn = "Limiter Active"
    override val setPillRecoveriesFmt = "Recoveries: %d"
    override val setLastBgCheckFmt = "Last background check: %s"
    override val setMaxPerfTitle = "Max Performance (Screen Locked)"
    override val setMaxPerfSub = "Holds CPU WakeLock, high-perf Wi-Fi Lock & MulticastLock active"
    override val setAggressiveAlarmTitle = "Doze Alarm Keep-Alive"
    override val setAggressiveAlarmSub = "Wakes watchdog via AlarmManager even during system Doze suspension"
    override val setWatchdogTitle = "Keep-Alive Watchdog (auto-recovery)"
    override val setWatchdogOff = "Off"
    override val setNotifStatsTitle = "Notification Telemetry (KB/s & Data)"
    override val setNotifStatsSub = "Shows KB/s throughput, sent bytes & requests in status bar even when locked"
    override val setNotifLinksTitle = "Links in Minimized Notification"
    override val setNotifLinksSub = "Shows online URLs directly in the ongoing notification"
    override val setLockLinksTitle = "Visible Links on Lock Screen"
    override val setLockLinksSub = "Shows URLs & telemetry on lock screen notification (VISIBILITY_PUBLIC)"
    override val setAutoStartTitle = "Auto-Start on App Launch"
    override val setAutoStartSub = "Automatically starts configured servers when opening LocalHost"
    override val setPermsWizardBtnFmt = "Permissions Wizard (%d/%d)"
    override val setCheckNowBtn = "Verify Now"
    override val setBatteryFreeBtn = "Unrestricted Battery"
    override val setExactAlarmsBtn = "Exact Alarms"
    override val setDataFreeBtn = "Unrestricted Data"
    override val setEnableNotifBtn = "Enable Notifications"
    override val setAutoStartMgrBtn = "Auto-Start Manager"
    override val setProcMgrBtn = "Process Manager"
    override val setPowerSaverBtn = "Battery Saver"
    override val setWifiSettingsBtn = "Wi-Fi Settings"
    override val setSystemSettingsBtn = "System Settings"
    override val setQuietTitle = "Scheduled Off-Hours"
    override val setQuietSubtitle = "Set a time interval when servers stay automatically off"
    override val setQuietToggleTitle = "Turn off during this time range"
    override val setQuietToggleSub = "Automatically stops active servers at start time and restarts them at end time"
    override val setQuietInactive = "Inactive"
    override val setQuietEqualRange = "Start & end match (no effect)"
    override val setQuietPausedFmt = "Paused (%s–%s • %d server)"
    override val setQuietInsideFmt = "Inside off window (%s–%s)"
    override val setQuietScheduledFmt = "Scheduled • %s–%s"
    override val setQuietOvernight = "Overnight (crosses midnight)"
    override val setQuietSameDay = "Same day"
    override val setQuietStartLabel = "Turn Off At (Start)"
    override val setQuietEndLabel = "Resume At (End)"
    override val setQuietQuickPresets = "Quick presets"
    override val setQuietPausedBannerFmt = "%d server(s) in scheduled pause"
    override val setQuietResumeAutoFmt = "Will automatically restart at %s."
    override val setQuietPickerStartTitle = "Stop servers at"
    override val setQuietPickerEndTitle = "Resume servers at"
    override val setHttpTitle = "HTTP Engine, Network & Performance"
    override val setHttpSubtitle = "TCP latency, GZIP compression, mDNS & telemetry tuning"
    override val setTcpLowLatTitle = "Low-Latency TCP (TCP_NODELAY)"
    override val setTcpLowLatSub = "Flushes HTML/JSON/API responses immediately without buffering delay"
    override val setHttpKeepAliveTitle = "Persistent HTTP Keep-Alive"
    override val setHttpKeepAliveSub = "Reuses TCP/TLS connections in Safari and browsers for faster loads"
    override val setGzipTitle = "Automatic GZIP Compression"
    override val setGzipSub = "Compresses HTML, CSS, JS & JSON to save Wi-Fi bandwidth"
    override val setMdnsPeriodicTitle = "Periodic mDNS Announce (.local)"
    override val setMdnsPeriodicSub = "Re-announces .local records every 20s to keep iPhone cache fresh"
    override val setSocketTimeoutTitle = "Per-Connection Socket Timeout"
    override val setPersistLogsTitle = "Persist Traffic Logs to DB"
    override val setPersistLogsSub = "Disable for maximum disk speed under heavy load"
    override val setMaxLogsTitle = "Max Live Log Buffer"
    override val setLogsCountFmt = "%d entries"
    override val setPushTitle = "Web Push (Baby Feed Care)"
    override val setPushSubtitle = "Background notifications via VAPID ES256 (RFC 8291/8292)"
    override val setPushDesc = "Subscribed devices receive scheduled alerts even with the browser closed or phone asleep (requires trusted HTTPS CA and internet access)."
    override val setBackupTitle = "Backup & Maintenance"
    override val setBackupSubtitle = "Export servers, /_api & /api accounts, or reset settings"
    override val setBackupDesc = "JSON backup includes server instances, protected accounts, /api data and /_api records (SSL private keys are omitted for security)."
    override val setExportJsonBtn = "Export JSON"
    override val setImportJsonBtn = "Import JSON"
    override val setClearLogsBtn = "Clear Logs"
    override val setResetDefaultsBtn = "Reset Defaults"
    override val setResetConfirmTitle = "Reset default settings?"
    override val setResetConfirmBody = "Restores Obsidian Emerald theme and recommended background/network settings. Servers and stored data are preserved."
    override val setResetConfirmBtn = "Reset"
    override val bpTitleFmt = "Always-On Protection (%d/%d)"
    override val bpDesc = "Grant these system permissions so Android or OEM power managers do not suspend HTTP/HTTPS/mDNS servers when locked."
    override val bpBlockingHeader = "Active System Blocking Detected"
    override val bpBgRestrictedBullet = "• Background activity is Restricted by the system (cuts sockets on lock)."
    override val bpOpenAppBatteryBtn = "Open Settings → Battery → Unrestricted"
    override val bpPowerSaveBullet = "• Battery Saver is enabled and may suspend Wi-Fi and background processes."
    override val bpDisablePowerSaveBtn = "Disable Battery Saver"
    override val bpLimiterBullet = "• Background process limiter active (kills connections after screen lock)."
    override val bpFreeLimiterBtn = "Allow in Process Limiter"
    override val bpBatteryTitle = "Unrestricted Battery"
    override val bpBatterySub = "Prevents CPU & socket suspension in Doze mode."
    override val bpAllowBtn = "Allow"
    override val bpNotifTitle = "Notifications & Telemetry"
    override val bpNotifSub = "Shows KB/s, sent bytes & links even when locked."
    override val bpActivateBtn = "Enable"
    override val bpExactAlarmTitle = "Exact Alarms (Keep-Alive)"
    override val bpExactAlarmSub = "Keeps watchdog heartbeat active while screen is off."
    override val bpAuthorizeBtn = "Authorize"
    override val bpBgDataTitle = "Unrestricted Background Data"
    override val bpBgDataSub = "Prevents blocking local traffic under Data Saver."
    override val bpFreeBtn = "Allow"
    override val bpHibernationTitle = "Prevent App Hibernation"
    override val bpHibernationSub = "Under Permissions, disable «Remove permissions if unused» or «Pause app activity»."
    override val bpAdjustBtn = "Adjust"
    override val bpOemSectionTitle = "System Power & Auto-Start Managers"
    override val bpOemAutoStartBtn = "Allow Auto-Start / Background"
    override val bpOemProcMgrBtn = "Exclude from Background Process Manager"
    override val bpAppSettingsBtn = "App Settings (Battery → Unrestricted)"
    override val bpWifiSettingsBtn = "Wi-Fi Settings (Keep active on sleep)"
    override val bpChecklist = "Anti-disconnect checklist:\n1. App Settings → Battery → Unrestricted.\n2. System Manager → Auto-start & Process Limiter exception.\n3. Recents → tap icon/lock to pin LocalHost.\n4. Wi-Fi → Advanced → Keep Wi-Fi on during sleep: Always."
    override val bpNextPermBtn = "Enable Next"
    override val bpDoneBtn = "Done"
    override val ccLogInspectorTitle = "Request Inspector"
    override val ccLogServer = "Server"
    override val ccLogMethodPath = "Method & Path"
    override val ccLogVirtualHost = "Virtual Host"
    override val ccLogProtocol = "Protocol"
    override val ccLogClientIp = "Client IP"
    override val ccLogBytesSent = "Bytes Sent"
    override val ccLogLatency = "Latency"
    override val ccFolderTitleFmt = "Files in %s"
    override val ccFolderEmpty = "No files found or folder permission expired."
    override val ccFolderDirDesc = "Folder"
    override val ccFolderFileDesc = "File"
    override val ccFolderTypeDir = "Directory"
    override val ccQrCopyLink = "Copy link"
    override val notifOnlineCountFmt = "%d online"
    override val notifLocalHostActive = "LocalHost active"
    override val notifPerfMax = "Max bg perf • Wake + Wi-Fi + Multicast"
    override val notifPerfActive = "Background active"
    override val notifActivePortsFmt = "Active ports: %s (%s)"
    override val notifRestoring = "Restoring servers..."
    override val notifThroughputFmt = "Throughput: %s (%d req/s)"
    override val notifSentDataFmt = "Data sent: %s • %d req • %d conn."
    override val notifLinksOnlineHeader = "Local network links online:"
    override val notifConnectingPortsFmt = "Active ports: %s • Connecting network..."
    override val notifCopyLink = "Copy Link"
    override val notifRefresh = "Refresh"
    override val notifStop = "Stop"
    override val acmeNotifChannelName = "Public Certificate Renewal"
    override val acmeNotifChannelDesc = "Success and failure alerts for Let's Encrypt auto-renewal"
    override val acmeNotifSuccessTitle = "Public certificate renewed"
    override val acmeNotifSuccessBodyFmt = "%s renewed successfully. Valid until %s."
    override val acmeNotifFailedRetryTitleFmt = "Certificate renewal failed (%d/%d)"
    override val acmeNotifFailedRetryBodyFmt = "%s (attempt %d/%d, retrying in 24h): %s"
    override val acmeNotifFailedFinalTitle = "Auto-renewal failed (5/5)"
    override val acmeNotifFailedFinalBodyFmt = "%s failed after %d daily attempts: %s"
    override val vmDemoCreatedFmt = "%s active (%s • %s)"
    override val vmHttpCaReadyFmt = "HTTP /ca.crt ready at http://%s:%d/ca.crt"
    override val vmQuietActiveFmt = "Off-hours schedule active: servers will resume at %s."
    override val vmQuietResumed = "Servers resumed manually."
    override val vmSettingsReset = "Settings reset to defaults."
    override val vmHealthChecked = "Network, sockets and mDNS verified and synced."
    override val vmPushNoSubs = "No active Web Push subscriptions."
    override val vmPushRemoved = "removed"
    override val vmPushNetError = "network error"
    override val vmPushTestSummaryFmt = "Test push (%d): %s"
    override val vmPushTestErrorFmt = "Web Push test error: %s"
    override val vmCertRegeneratedFmt = "Certificate regenerated for %s"
    override val vmPkcs12ImportedFmt = "PKCS#12 certificate imported: %s"
    override val vmPkcs12Error = "Error importing PKCS#12 certificate"
    override val vmDuckDnsSavedWithIpFmt = "DuckDNS saved (%s → %s)"
    override val vmDuckDnsSavedDomainFmt = "DuckDNS config saved (%s)."
    override val vmDuckDnsSaved = "DuckDNS configuration saved."
    override val vmDuckDnsError = "DuckDNS error"
    override val vmDuckDnsInvalid = "Invalid DuckDNS name."
    override val vmHttpsInstanceRequired = "Create or start an HTTPS instance first (e.g. port 8443)."
    override val vmPublicCertActiveFmt = "Public certificate active: https://%s%s"
    override val vmPublicCertFailed = "Failed to issue public certificate."
    override val vmAccountSavedFmt = "Account '%s' saved."
    override val vmAccountError = "Failed to create account."
    override val vmAccountRemovedFmt = "Account '%s' removed."
    override val vmInvalidJsonMsg = "Invalid JSON. Use an object {...} or array [...]."
    override val vmRecordSavedFmt = "Record '%s/%s' saved."
    override val vmRecordSaveError = "Error saving record."
    override val vmRecordDeletedFmt = "Record '%s' deleted."
    override val vmBfDataDeletedFmt = "Data for '@%s' deleted."
    override val vmBfAccountRemovedFmt = "Account '@%s' (/api) removed."
    override val vmBfPassUpdatedFmt = "Password for '@%s' (/api) updated."
    override val vmBfAccountCreatedFmt = "/api account '@%s' created."
    override val vmBfAccountError = "Error saving /api account."
    override val vmPassUpdatedFmt = "Password for '@%s' updated."
    override val vmPassUpdateError = "Error updating password."
    override val vmBfDataSavedFmt = "/api data for '@%s' saved (rev %d)."
    override val vmBfInvalidJson = "Invalid JSON for /api data."
    override val vmBackupExportOpenErr = "Could not open destination file."
    override val vmBackupExportOk = "JSON backup exported successfully."
    override val vmBackupExportErr = "Error exporting backup."
    override val vmBackupImportReadErr = "Could not read selected file."
    override val vmBackupImportOkFmt = "Imported: %d account(s) and %d record(s)."
    override val vmBackupImportErr = "Invalid JSON backup file."
    override val vmLogsExportSaveErr = "Could not save logs."
    override val vmLogsExportOkFmt = "Exported %d traffic log(s)."
    override val vmLogsExportErr = "Error exporting logs."
    override val vmFolderSelectedDefault = "Selected Folder"
    override val vmEdDefaultPortalName = "Web Portal"
    override val vmEdDefaultServerNameFmt = "Server %d"
    override val vmEdStatusP12OkFmt = "Valid PKCS#12: %s"
    override val vmEdErrP12 = "Wrong password or invalid .p12 file"
    override val vmEdStatusPemOkFmt = "PEM imported: %s"
    override val vmEdErrPem = "Error processing PEM pair (.crt + .key)"
    override val vmEdErrMissingName = "Enter a server name."
    override val vmEdErrMissingFolder = "Select a source folder before saving."
    override val vmEdErrInvalidPort = "Enter a valid port between 1 and 65535 (or leave blank for 80/443)."
    override val vmEdErrImportCert = "Import the SSL certificate file before saving."
    override val vmEdErrSaveGeneric = "Error saving server configuration."
    override val dashSiteDataCardTitle = "Site Folder Data"
    override val dashSiteDataPathFmt = "Data in %s/localhost-data"
    override val dashSiteDataStatsFmt = "%s • %d Baby Feed account(s)"
    override val folderWritePermWarning = "Pick the folder again to grant write permission"
    override val folderRegrantBtn = "Pick folder"
    override val vmFolderWriteGrantedFmt = "Write permission granted for %s."
    override val vmFolderStillReadOnly = "Folder is still read-only. Pick the folder again to grant write permission."
    override val stTabFilesFmt = "Files (%d)"
    override val stEmptyFilesTitle = "No uploaded files"
    override val stEmptyFilesSub = "Hosted sites can upload files via PUT /_api/files/<name> (up to 20 MB), stored in localhost-data/files."
    override val stDeleteFileDesc = "Delete file"
    override val vmFileDeletedFmt = "File '%s' deleted."
}
