package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Timeline
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.service.BackgroundProtectionHelper
import com.example.service.FileServerForegroundService
import com.example.ui.i18n.AppStrings
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.navigation.NavRoutes
import com.example.ui.screens.CertificatesScreen
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.ServerEditorScreen
import com.example.ui.screens.ServersScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.StorageScreen
import com.example.ui.theme.LocalHostTheme
import com.example.ui.theme.resolveIsDarkTheme
import com.example.ui.viewmodel.MainViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val viewModel: MainViewModel = viewModel()
            val appSettings by viewModel.appSettings.collectAsStateWithLifecycle()
            val isDark = resolveIsDarkTheme(appSettings.themeMode, isSystemInDarkTheme())

            LaunchedEffect(isDark) {
                enableEdgeToEdge(
                    statusBarStyle = if (isDark) {
                        SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                    },
                    navigationBarStyle = if (isDark) {
                        SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                    }
                )
            }

            LocalHostTheme(
                themeMode = appSettings.themeMode,
                palette = appSettings.themePalette,
                dynamicColors = appSettings.dynamicColors,
                uiDensity = appSettings.uiDensity,
                language = appSettings.language
            ) {
                LocalHostApp(viewModel = viewModel)
            }
        }
    }
}

private data class TopLevelDestination(
    val route: String,
    val labelSelector: (AppStrings) -> String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

@Composable
private fun LocalHostApp(
    viewModel: MainViewModel
) {
    val strings = LocalAppStrings.current
    val context = LocalContext.current
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    val activeIds by viewModel.activeServerIds.collectAsStateWithLifecycle()
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val uiMessage by viewModel.uiMessage.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    var promptedNotificationPerm by rememberSaveable { mutableStateOf(false) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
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
    }

    LaunchedEffect(activeIds.size) {
        if (activeIds.isNotEmpty()) {
            val report = BackgroundProtectionHelper.inspect(context)
            if (!report.hasNotificationPermission &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !promptedNotificationPerm
            ) {
                promptedNotificationPerm = true
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    LaunchedEffect(uiMessage) {
        uiMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.consumeUiMessage()
        }
    }

    val destinations = remember {
        listOf(
            TopLevelDestination(
                route = NavRoutes.ROUTE_DASHBOARD,
                labelSelector = { it.navDashboard },
                selectedIcon = Icons.Filled.Timeline,
                unselectedIcon = Icons.Outlined.Timeline,
                testTag = "nav_dashboard"
            ),
            TopLevelDestination(
                route = NavRoutes.ROUTE_SERVERS,
                labelSelector = { it.navServers },
                selectedIcon = Icons.Filled.Dns,
                unselectedIcon = Icons.Outlined.Dns,
                testTag = "nav_servers"
            ),
            TopLevelDestination(
                route = NavRoutes.ROUTE_STORAGE,
                labelSelector = { it.navStorage },
                selectedIcon = Icons.Filled.Storage,
                unselectedIcon = Icons.Outlined.Storage,
                testTag = "nav_storage"
            ),
            TopLevelDestination(
                route = NavRoutes.ROUTE_CERTIFICATES,
                labelSelector = { it.navCertificates },
                selectedIcon = Icons.Filled.Security,
                unselectedIcon = Icons.Outlined.Security,
                testTag = "nav_certificates"
            ),
            TopLevelDestination(
                route = NavRoutes.ROUTE_SETTINGS,
                labelSelector = { it.navSettings },
                selectedIcon = Icons.Filled.Settings,
                unselectedIcon = Icons.Outlined.Settings,
                testTag = "nav_settings"
            )
        )
    }

    val showChrome = currentRoute in destinations.map { it.route }

    fun navigateTopLevel(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        val isWide = maxWidth >= 560.dp
        val isCompactHeight = maxHeight < 480.dp

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.06f),
                            Color.Transparent,
                            MaterialTheme.colorScheme.secondary.copy(alpha = 0.04f)
                        )
                    )
                )
        ) {
            // Full-bleed edge-to-edge Scaffold; we distribute cutouts per pane so the rail
            // extends seamlessly into the camera cutout area in landscape instead of leaving dead space.
            Scaffold(
                modifier = Modifier.fillMaxSize(),
                containerColor = Color.Transparent,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                snackbarHost = {
                    SnackbarHost(
                        hostState = snackbarHostState,
                        modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBars)
                    )
                },
                bottomBar = {
                    if (showChrome && !isWide) {
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surface,
                            windowInsets = WindowInsets.navigationBars
                        ) {
                            destinations.forEach { dest ->
                                val selected = currentRoute == dest.route
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { navigateTopLevel(dest.route) },
                                    icon = {
                                        DestinationIcon(
                                            dest = dest,
                                            label = dest.labelSelector(strings),
                                            selected = selected,
                                            activeCount = activeIds.size,
                                            serverCount = servers.size
                                        )
                                    },
                                    label = {
                                        Text(
                                            text = dest.labelSelector(strings),
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    modifier = Modifier.testTag(dest.testTag)
                                )
                            }
                        }
                    }
                }
            ) { innerPadding ->
                val startRailInsets = WindowInsets.displayCutout
                    .union(WindowInsets.systemBars)
                    .only(WindowInsetsSides.Start + WindowInsetsSides.Vertical)

                val contentInsets = if (isWide) {
                    val base = WindowInsets.systemBars
                        .only(WindowInsetsSides.Vertical + WindowInsetsSides.End)
                        .union(WindowInsets.displayCutout.only(WindowInsetsSides.End))
                    if (!showChrome) {
                        base.union(WindowInsets.displayCutout.only(WindowInsetsSides.Start))
                    } else {
                        base
                    }
                } else {
                    WindowInsets.statusBars
                        .union(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))
                }

                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    if (showChrome && isWide) {
                        NavigationRail(
                            containerColor = MaterialTheme.colorScheme.surface,
                            windowInsets = startRailInsets,
                            header = if (!isCompactHeight) {
                                {
                                    Surface(
                                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier.size(40.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = "LH",
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                }
                            } else null,
                            modifier = Modifier
                                .fillMaxHeight()
                                .widthIn(min = 72.dp)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .verticalScroll(rememberScrollState()),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                if (isCompactHeight) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                }
                                destinations.forEach { dest ->
                                    val selected = currentRoute == dest.route
                                    NavigationRailItem(
                                        selected = selected,
                                        onClick = { navigateTopLevel(dest.route) },
                                        icon = {
                                            DestinationIcon(
                                                dest = dest,
                                                label = dest.labelSelector(strings),
                                                selected = selected,
                                                activeCount = activeIds.size,
                                                serverCount = servers.size
                                            )
                                        },
                                        label = {
                                            Text(
                                                text = dest.labelSelector(strings),
                                                style = MaterialTheme.typography.labelSmall,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        },
                                        modifier = Modifier.testTag(dest.testTag)
                                    )
                                }
                                Spacer(modifier = Modifier.height(8.dp))
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .windowInsetsPadding(contentInsets)
                    ) {
                        NavHost(
                            navController = navController,
                            startDestination = NavRoutes.ROUTE_DASHBOARD,
                            modifier = Modifier.fillMaxSize()
                        ) {
                            composable(NavRoutes.ROUTE_DASHBOARD) {
                                DashboardScreen(
                                    viewModel = viewModel,
                                    isWideLayout = isWide,
                                    isCompactHeight = isCompactHeight,
                                    onCreateServer = {
                                        viewModel.prepareEditorForNew()
                                        navController.navigate(NavRoutes.editorRoute())
                                    },
                                    onOpenSettings = {
                                        navigateTopLevel(NavRoutes.ROUTE_SETTINGS)
                                    }
                                )
                            }
                            composable(NavRoutes.ROUTE_SERVERS) {
                                ServersScreen(
                                    viewModel = viewModel,
                                    isWideLayout = isWide,
                                    onCreateServer = {
                                        viewModel.prepareEditorForNew()
                                        navController.navigate(NavRoutes.editorRoute())
                                    },
                                    onEditServer = { serverId ->
                                        viewModel.prepareEditorForExisting(serverId)
                                        navController.navigate(NavRoutes.editorRoute(serverId))
                                    },
                                    onTestAndGoDashboard = {
                                        navigateTopLevel(NavRoutes.ROUTE_DASHBOARD)
                                    }
                                )
                            }
                            composable(NavRoutes.ROUTE_STORAGE) {
                                StorageScreen(
                                    viewModel = viewModel,
                                    isWideLayout = isWide
                                )
                            }
                            composable(NavRoutes.ROUTE_CERTIFICATES) {
                                CertificatesScreen(
                                    viewModel = viewModel,
                                    isWideLayout = isWide,
                                    onEditServer = { serverId ->
                                        viewModel.prepareEditorForExisting(serverId)
                                        navController.navigate(NavRoutes.editorRoute(serverId))
                                    }
                                )
                            }
                            composable(NavRoutes.ROUTE_SETTINGS) {
                                SettingsScreen(
                                    viewModel = viewModel,
                                    isWideLayout = isWide,
                                    isCompactHeight = isCompactHeight
                                )
                            }
                            composable(
                                route = NavRoutes.ROUTE_EDITOR_PATTERN,
                                arguments = listOf(
                                    navArgument(NavRoutes.ARG_SERVER_ID) {
                                        type = NavType.StringType
                                        nullable = true
                                        defaultValue = null
                                    }
                                )
                            ) {
                                ServerEditorScreen(
                                    viewModel = viewModel,
                                    isWideLayout = isWide,
                                    onNavigateBack = {
                                        if (navController.currentBackStackEntry?.destination?.route == NavRoutes.ROUTE_EDITOR_PATTERN) {
                                            navController.popBackStack()
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DestinationIcon(
    dest: TopLevelDestination,
    label: String,
    selected: Boolean,
    activeCount: Int,
    serverCount: Int
) {
    val icon = if (selected) dest.selectedIcon else dest.unselectedIcon
    if (dest.route == NavRoutes.ROUTE_SERVERS && (activeCount > 0 || serverCount > 0)) {
        BadgedBox(
            badge = {
                Badge(
                    containerColor = if (activeCount > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = if (activeCount > 0) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                ) {
                    Text(if (activeCount > 0) "$activeCount" else "$serverCount")
                }
            }
        ) {
            Icon(imageVector = icon, contentDescription = label)
        }
    } else {
        Icon(imageVector = icon, contentDescription = label)
    }
}
