package com.ispmanager.app.ui

import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import kotlinx.coroutines.launch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.animation.togetherWith
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ispmanager.app.data.Lang
import com.ispmanager.app.data.tr

sealed interface Screen {
    data object Extras : Screen
    data object Alerts : Screen
    data object OverviewSales : Screen
    data object Home : Screen
    data object List : Screen
    data object Network : Screen
    data object Billing : Screen
    data object Settings : Screen
    data class Detail(val id: String) : Screen
    data class Form(val id: String?) : Screen
    data class SectorDetail(val id: String) : Screen
    data class SectorForm(val id: String?) : Screen
    data object Speeds : Screen
    data object Hotspot : Screen
    data object Sales : Screen
    data object DishTools : Screen
    data object RouterSettings : Screen
    data object Activity : Screen
    data object ApiGuide : Screen
    data object AddRouter : Screen
    data object Routers : Screen
    data class RouterScript(val id: Int) : Screen
}

@Composable
private fun activityScopeKey(): String {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.remember(context) {
        com.ispmanager.app.data.Session(context).activityScope
    }
    return java.util.UUID.nameUUIDFromBytes(scope.toByteArray()).toString()
}

@Composable
fun AppRoot(vm: AppViewModel = viewModel(key = activityScopeKey()),
            destination: String? = null, onConsumed: () -> Unit = {}) {
    val language by vm.language.collectAsStateWithLifecycle()
    val themeSetting by vm.theme.collectAsStateWithLifecycle()
    val fontSetting by vm.fontSize.collectAsStateWithLifecycle()
    val lockEnabled by vm.lockEnabled.collectAsStateWithLifecycle()
    var screen by remember {
        mutableStateOf<Screen>(Screen.Home)
    }
    LaunchedEffect(destination) {
        when (destination) {
            "alerts" -> screen = Screen.Alerts
            "sales" -> screen = Screen.OverviewSales
        }
        if (destination != null) onConsumed()
    }
    var netTab by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(0) }
    var locked by remember { mutableStateOf(lockEnabled) }

    // Lock again when the app was in the background for a while.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, lockEnabled) {
        var stoppedAt = 0L
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_STOP) stoppedAt = System.currentTimeMillis()
            if (e == Lifecycle.Event.ON_START && lockEnabled && stoppedAt > 0 &&
                System.currentTimeMillis() - stoppedAt > 30_000
            ) locked = true
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    // Hide the app in the recent-apps list while the lock is on.
    val context = LocalContext.current
    DisposableEffect(lockEnabled) {
        val window = (context as? android.app.Activity)?.window
        if (lockEnabled) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { }
    }

    val dark = when (themeSetting) { 1 -> false; 2 -> true; else -> isSystemInDarkTheme() }
    val factor = when (fontSetting) { 0 -> 0.9f; 2 -> 1.15f; else -> 1f }
    val direction = if (language == Lang.AR) LayoutDirection.Rtl else LayoutDirection.Ltr
    val base = LocalDensity.current

    CompositionLocalProvider(
        LocalLang provides language,
        LocalLayoutDirection provides direction,
        LocalDensity provides Density(base.density, base.fontScale * factor)
    ) {
        // Re-create the screens when language or theme change so every text and color is read again.
        key(language, dark, fontSetting) {
            IspTheme(dark) {
                if (locked && lockEnabled) {
                    LockScreen(onUnlocked = { locked = false })
                } else if (!vm.entered) {
                    AccessGate(vm)
                } else {
                    Content(vm, screen, { screen = it }, netTab, { netTab = it })
                }
            }
        }
    }
}

@Composable
private fun Content(vm: AppViewModel, screen: Screen, go: (Screen) -> Unit, netTab: Int, setNetTab: (Int) -> Unit) {
    val snackbar = remember { SnackbarHostState() }
    var initialFilter by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(Filter.All) }
    val broadband = listOf(Screen.List, Screen.Speeds, Screen.Billing, Screen.Sales, Screen.Network)
    var lastBroadband by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(0) }
    var settingsFrom by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(-1) }
    var detailFrom by remember { mutableStateOf<Screen>(Screen.List) }
    var sectorFrom by remember { mutableStateOf<Screen>(Screen.Network) }
    val roots = broadband + listOf(Screen.Home, Screen.Hotspot, Screen.Extras, Screen.Alerts)
    val settingsBack = roots.getOrNull(settingsFrom) ?: Screen.Home
    fun settings() { settingsFrom = roots.indexOf(screen); go(Screen.Settings) }
    fun openClient(id: String) { detailFrom = screen; go(Screen.Detail(id)) }
    fun openSector(id: String) { sectorFrom = screen; go(Screen.SectorDetail(id)) }
    LaunchedEffect(screen) {
        if (screen in broadband) lastBroadband = broadband.indexOf(screen)
        if (screen == Screen.Alerts) vm.refreshEvents()
    }
    val message by vm.message.collectAsStateWithLifecycle()
    val sectors by vm.sectors.collectAsStateWithLifecycle()
    val dishes by vm.dishes.collectAsStateWithLifecycle()

    // The snackbar runs in its own scope: clearing the message must not cancel the one being shown.
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    LaunchedEffect(message) {
        message?.let {
            val canUndo = vm.undo.value != null
            vm.message.value = null
            scope.launch {
                val result = snackbar.showSnackbar(
                    it,
                    actionLabel = if (canUndo) tr("Undo") else null,
                    duration = if (canUndo) SnackbarDuration.Long else SnackbarDuration.Short
                )
                if (result == SnackbarResult.ActionPerformed) vm.undoLast() else vm.dismissUndo()
            }
        }
    }

    val isTab = screen in roots
    val subs by vm.subscribers.collectAsStateWithLifecycle()
    val down = sectors.filter { it.isDown }.map { it.num }.toSet()
    val byUser = subs.associateBy { it.username }
    val incidents = sectors.count { it.isDown } + dishes.count {
        it.isDown && byUser[it.user]?.info?.sector.let { id -> id == null || id !in down }
    }

    BackHandler(enabled = screen !is Screen.Home) {
        go(
            when (val s = screen) {
                is Screen.Form -> if (s.id != null) Screen.Detail(s.id) else Screen.List
                is Screen.SectorForm -> if (s.id != null) Screen.SectorDetail(s.id) else Screen.Network
                is Screen.SectorDetail -> sectorFrom
                Screen.DishTools -> Screen.Network
                is Screen.Detail -> detailFrom
                Screen.Settings -> settingsBack
                is Screen.RouterScript, Screen.AddRouter -> Screen.Routers
                Screen.RouterSettings, Screen.Activity, Screen.ApiGuide, Screen.Routers -> Screen.Settings
                else -> Screen.Home
            }
        )
    }

    Scaffold(
        containerColor = Ui.Page,
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (isTab) {
                NavigationBar(
                    containerColor = Ui.Card,
                    tonalElevation = 0.dp
                ) {
                    TabItem(screen == Screen.Home, Icons.Filled.Home, "Home") { go(Screen.Home) }
                    TabItem(screen in broadband, Icons.Filled.People, "Broadband") { go(broadband[lastBroadband]) }
                    TabItem(screen == Screen.Hotspot, Icons.Filled.Wifi, "Hotspot") { go(Screen.Hotspot) }
                    TabItem(screen == Screen.Extras, Icons.Filled.Extension, "Add-ons") { go(Screen.Extras) }
                    TabItem(screen == Screen.Alerts, Icons.Filled.Notifications, "Notifications", incidents) { go(Screen.Alerts) }
                }
            }
        }
    ) { padding ->
        val holder = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (vm.external) {
                Text("VPN · Router only", fontSize = 12.sp, color = Ui.Good, modifier = Modifier.padding(horizontal = 18.dp))
            }
            if (isTab && screen != Screen.Home) {
                val title = when (screen) {
                    Screen.Hotspot -> "Hotspot"
                    Screen.Extras -> "Add-ons"
                    Screen.Alerts -> "Notifications"
                    else -> "Broadband"
                }
                Bar(title, actions = {
                    if (screen == Screen.Alerts) {
                        androidx.compose.material3.TextButton(onClick = { vm.refreshEvents(); vm.refresh() }) { Text("Refresh") }
                    }
                    IconButton(onClick = { settings() }) {
                        Icon(Icons.Filled.Settings, contentDescription = tr("Settings"), tint = Ui.Primary)
                    }
                })
                if (screen in broadband) SectionTabs(
                    listOf("Clients", "Speeds", "Payments", "Sales", "Network"),
                    broadband.indexOf(screen)
                ) { go(broadband[it]) }
            }
            androidx.compose.animation.AnimatedContent(
                targetState = screen,
                modifier = Modifier.weight(1f),
                transitionSpec = {
                    androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(180)).togetherWith(
                        androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(120))
                    )
                },
                label = "screen"
            ) { target ->
              // Each screen keeps its scroll position and typed text while you visit another one.
              holder.SaveableStateProvider(target.toString()) {
                key(LocalAccess.current.flags) {
                Feature(target.permission()) {
                when (val s = target) {
                    Screen.Home -> DashboardScreen(
                        vm,
                        onOpenClients = { initialFilter = Filter.All; go(Screen.List) },
                        onFilteredClients = { initialFilter = it; go(Screen.List) },
                        onPayments = { go(Screen.Billing) },
                        onOpenSub = { openClient(it) },
                        onOpenSector = { openSector(it) },
                        onAdd = { go(Screen.Form(null)) },
                        onOpenAlerts = { go(Screen.Alerts) },
                        onOpenSettings = { settings() },
                        onOpenHotspot = { go(Screen.Hotspot) },
                        onOpenSales = { go(Screen.OverviewSales) }
                    )
                    Screen.List -> SubscribersScreen(
                        vm,
                        initialFilter = initialFilter,
                        onOpen = { openClient(it) },
                        onAdd = { go(Screen.Form(null)) }
                    )
                    Screen.Network -> NetworkScreen(
                        vm, netTab, setNetTab,
                        onOpenSector = { openSector(it) },
                        onOpenSub = { openClient(it) },
                        onAddSector = { go(Screen.SectorForm(null)) },
                        onOpenDishTools = { go(Screen.DishTools) }
                    )
                    Screen.DishTools -> DishToolsScreen(
                        vm, onBack = { go(Screen.Network) },
                        onOpenSector = { openSector(it) }
                    )
                    Screen.Billing -> PaymentsScreen(vm, onOpenSub = { openClient(it) })
                    Screen.Settings -> SettingsScreen(
                        vm,
                        onRouter = { go(Screen.RouterSettings) },
                        onBack = { go(settingsBack) },
                        onActivity = { go(Screen.Activity) },
                        onApiGuide = { go(Screen.ApiGuide) },
                        onAddRouter = { go(Screen.AddRouter) },
                        onRouters = { go(Screen.Routers) },
                        onChangeAccess = { go(Screen.Home); vm.leave() }
                    )
                    is Screen.Detail -> DetailScreen(
                        vm, s.id,
                        onBack = { go(detailFrom) },
                        onEdit = { go(Screen.Form(s.id)) }
                    )
                    is Screen.Form -> FormScreen(
                        vm, s.id,
                        onBack = { go(if (s.id != null) Screen.Detail(s.id) else Screen.List) },
                        onSaved = { go(if (s.id != null) Screen.Detail(s.id) else Screen.List) },
                        presetSector = null
                    )
                    is Screen.SectorDetail -> SectorDetailScreen(
                        vm, s.id,
                        onBack = { go(sectorFrom) },
                        onEdit = { go(Screen.SectorForm(s.id)) },
                        onOpenSub = { openClient(it) }
                    )
                    is Screen.SectorForm -> SectorFormScreen(
                        vm, s.id,
                        onBack = { go(if (s.id != null) Screen.SectorDetail(s.id) else Screen.Network) },
                        onSaved = { go(if (s.id != null) Screen.SectorDetail(s.id) else Screen.Network) }
                    )
                    Screen.Speeds -> SpeedsScreen(vm)
                    Screen.Hotspot -> HotspotScreen(vm)
                    Screen.Sales -> SalesScreen(vm, kind = com.ispmanager.app.data.SaleEntry.BROADBAND)
                    Screen.OverviewSales -> SalesScreen(vm, onBack = { go(Screen.Home) })
                    Screen.Extras -> ExtrasScreen(vm)
                    Screen.Alerts -> AlertsScreen(vm, { openSector(it) }, { openClient(it) }, { settings() }, embedded = true)
                    Screen.RouterSettings -> RouterScreen(
                        vm,
                        onConnected = { go(Screen.Home) },
                        onBack = { go(Screen.Settings) }
                    )
                    Screen.Activity -> ActivityScreen(vm, onBack = { go(Screen.Settings) })
                    Screen.ApiGuide -> ApiGuideScreen(onBack = { go(Screen.Settings) })
                    Screen.AddRouter -> AddRouterScreen(onDone = { go(Screen.Routers) })
                    Screen.Routers -> RoutersScreen(
                        onBack = { go(Screen.Settings) },
                        onAdd = { go(Screen.AddRouter) },
                        onScript = { go(Screen.RouterScript(it)) }
                    )
                    is Screen.RouterScript -> RouterScriptScreen(s.id, onBack = { go(Screen.Routers) })
                }
                }
                }
              }
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.TabItem(
    selected: Boolean,
    icon: ImageVector,
    label: String,
    badge: Int = 0,
    onClick: () -> Unit
) {
    NavigationBarItem(
        selected = selected,
        onClick = onClick,
        icon = {
            if (badge > 0) BadgedBox(badge = { Badge { androidx.compose.material3.Text(badge.toString()) } }) { Icon(icon, contentDescription = null) }
            else Icon(icon, contentDescription = null)
        },
        label = { Text(label, fontSize = 11.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
        colors = NavigationBarItemDefaults.colors(
            selectedIconColor = Ui.Primary,
            selectedTextColor = Ui.Primary,
            indicatorColor = if (Ui.dark) Color(0xFF1A3A80) else Color(0xFFE6EEFF),
            unselectedIconColor = Ui.Muted,
            unselectedTextColor = Ui.Muted
        )
    )
}
