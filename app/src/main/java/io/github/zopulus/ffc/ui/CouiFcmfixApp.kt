package io.github.zopulus.ffc.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.res.stringResource
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Home
import io.github.suqi8.coui.kmp.icon.extended.ListView
import io.github.suqi8.coui.kmp.icon.extended.More
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.icon.extended.Info
import io.github.suqi8.coui.kmp.blur.layerBackdrop
import io.github.suqi8.coui.kmp.effect.LocalMaterialBackdrop
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.layout.DialogDefaults
import io.github.suqi8.coui.kmp.menu.OverlayIconDropdownMenu
import io.github.suqi8.coui.kmp.overlay.OverlayDialog
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.theme.ColorSchemeMode
import io.github.suqi8.coui.kmp.theme.ThemeController
import androidx.compose.ui.graphics.Color
import io.github.zopulus.ffc.FcmfixConfig
import io.github.zopulus.ffc.FcmfixUiState
import io.github.zopulus.ffc.InstalledApp
import io.github.zopulus.ffc.R
import io.github.zopulus.ffc.stats.StatisticsSnapshot
import kotlinx.coroutines.launch

@Composable
internal fun FcmfixInterface(
    style: InterfaceStyle,
    initialTab: MainTab,
    onStyleChange: (InterfaceStyle) -> Unit,
    onTabChange: (MainTab) -> Unit,
    state: FcmfixUiState,
    apps: List<InstalledApp>,
    statistics: StatisticsSnapshot,
    versionName: String,
    launcherIconHidden: Boolean,
    onConfigChange: (FcmfixConfig) -> Unit,
    onLauncherIconHiddenChange: (Boolean) -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenProject: () -> Unit,
    onReloadApps: () -> Unit,
    onReconnectFcm: () -> Unit,
    onClearStatistics: () -> Unit,
) {
    val statisticsSelection = rememberSaveable { mutableStateOf<Long?>(null) }
    val clearStatsAndReset: () -> Unit = {
        statisticsSelection.value = null
        onClearStatistics()
    }
    Box(
        Modifier.fillMaxSize().resetStatisticsOnBlankTap(
            initialTab == MainTab.STATISTICS && statisticsSelection.value != null,
            statisticsSelection,
        )
    ) {
        when (style) {
            InterfaceStyle.MD3 -> FcmfixTheme {
                FcmfixApp(
                    initialTab = initialTab,
                    style = style,
                    onTabChange = onTabChange,
                    onStyleChange = onStyleChange,
                    state = state,
                    apps = apps,
                    statistics = statistics,
                    statisticsSelection = statisticsSelection,
                    versionName = versionName,
                    launcherIconHidden = launcherIconHidden,
                    onConfigChange = onConfigChange,
                    onLauncherIconHiddenChange = onLauncherIconHiddenChange,
                    onOpenDiagnostics = onOpenDiagnostics,
                    onOpenProject = onOpenProject,
                    onReloadApps = onReloadApps,
                    onReconnectFcm = onReconnectFcm,
                    onClearStatistics = clearStatsAndReset,
                )
            }
            InterfaceStyle.COUI -> COUITheme(controller = remember { ThemeController(ColorSchemeMode.System) }) {
                CouiFcmfixApp(
                    initialTab = initialTab,
                    onStyleChange = onStyleChange,
                    onTabChange = onTabChange,
                    style = style,
                    state = state,
                    apps = apps,
                    statistics = statistics,
                    statisticsSelection = statisticsSelection,
                    versionName = versionName,
                    launcherIconHidden = launcherIconHidden,
                    onConfigChange = onConfigChange,
                    onLauncherIconHiddenChange = onLauncherIconHiddenChange,
                    onOpenDiagnostics = onOpenDiagnostics,
                    onOpenProject = onOpenProject,
                    onReloadApps = onReloadApps,
                    onReconnectFcm = onReconnectFcm,
                    onClearStatistics = clearStatsAndReset,
                )
            }
        }
    }
}

@Composable
private fun CouiFcmfixApp(
    initialTab: MainTab,
    style: InterfaceStyle,
    onStyleChange: (InterfaceStyle) -> Unit,
    onTabChange: (MainTab) -> Unit,
    state: FcmfixUiState,
    apps: List<InstalledApp>,
    statistics: StatisticsSnapshot,
    statisticsSelection: MutableState<Long?>,
    versionName: String,
    launcherIconHidden: Boolean,
    onConfigChange: (FcmfixConfig) -> Unit,
    onLauncherIconHiddenChange: (Boolean) -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenProject: () -> Unit,
    onReloadApps: () -> Unit,
    onReconnectFcm: () -> Unit,
    onClearStatistics: () -> Unit,
) {
    CouiTabs(
        initialTab = initialTab,
        onTabChange = onTabChange,
        home = { padding, openTab ->
            var showHookDetails by remember { mutableStateOf(false) }
            var retainedFailures by remember { mutableStateOf<List<String>>(emptyList()) }
            CouiPageScaffold(
                title = "Fcmfix",
                subtitle = stringResource(R.string.home_subtitle),
                scrollBehavior = COUIScrollBehavior(),
            ) { pagePadding, behavior ->
                CouiPageList(rememberLazyListState(), pagePadding.withBottomBar(padding), behavior) {
                    couiHomeItems(
                        state, apps, statistics, versionName,
                        { openTab(MainTab.APPS) }, { openTab(MainTab.STATISTICS) },
                        onOpenDiagnostics, onOpenProject,
                        onShowHookDetails = {
                            retainedFailures = state.failedHooks
                            showHookDetails = true
                        },
                    )
                }
                if (retainedFailures.isNotEmpty()) {
                    val backdrop = dialogBackdrop()
                    OverlayDialog(
                        show = showHookDetails,
                        title = stringResource(R.string.home_hook_dialog_title),
                        summary = retainedFailures.joinToString("\n"),
                        onDismissRequest = { showHookDetails = false },
                        onDismissFinished = { retainedFailures = emptyList() },
                        backgroundModifier = backdrop ?: Modifier,
                        backgroundColor = if (backdrop == null) DialogDefaults.backgroundColor() else Color.Transparent,
                        materialStroke = backdrop != null,
                    ) {
                        DialogButtonBar(
                            negative = null,
                            positive = DialogButtonBarAction(stringResource(R.string.action_close)) {
                                showHookDetails = false
                            },
                        )
                    }
                }
            }
        },
        statistics = { padding ->
            var showClearDialog by remember { mutableStateOf(false) }
            var keepClearDialogMounted by remember { mutableStateOf(false) }
            CouiPageScaffold(
                title = stringResource(MainTab.STATISTICS.title),
                scrollBehavior = COUIScrollBehavior(),
                actions = {
                    CouiStatisticsActions(
                        hasEvents = statistics.events.isNotEmpty(),
                        onRequestClear = {
                            keepClearDialogMounted = true
                            showClearDialog = true
                        },
                    )
                },
            ) { pagePadding, behavior ->
                val listState = rememberLazyListState()
                StatisticsPage(
                    snapshot = statistics,
                    apps = apps,
                    style = style,
                    connectionSelection = statisticsSelection,
                    onReconnect = onReconnectFcm,
                ) { content ->
                    CouiPageList(listState, pagePadding.withBottomBar(padding), behavior, content = content)
                }
                if (keepClearDialogMounted) {
                    val backdrop = dialogBackdrop()
                    OverlayDialog(
                        show = showClearDialog,
                        title = stringResource(R.string.stats_clear_confirm),
                        summary = stringResource(R.string.stats_clear_confirm_hint),
                        onDismissRequest = { showClearDialog = false },
                        onDismissFinished = { keepClearDialogMounted = false },
                        backgroundModifier = backdrop ?: Modifier,
                        backgroundColor = if (backdrop == null) DialogDefaults.backgroundColor() else Color.Transparent,
                        materialStroke = backdrop != null,
                    ) {
                        DialogButtonBar(
                            negative = DialogButtonBarAction(stringResource(R.string.action_cancel)) {
                                showClearDialog = false
                            },
                            positive = DialogButtonBarAction(stringResource(R.string.action_clear)) {
                                showClearDialog = false
                                onClearStatistics()
                            },
                        )
                    }
                }
            }
        },
        apps = { search, visit, padding ->
            CouiAppsScreen(
                state, apps, onConfigChange, onReloadApps,
                search = search, visit = visit, bottomBarPadding = padding,
            )
        },
        settings = { padding ->
            CouiSettingsScreen(
                state.config, launcherIconHidden, style, onStyleChange,
                onConfigChange, onLauncherIconHiddenChange,
                bottomBarPadding = padding,
            )
        },
    )
}

@Composable
private fun CouiTabs(
    initialTab: MainTab,
    onTabChange: (MainTab) -> Unit,
    home: @Composable (PaddingValues, (MainTab) -> Unit) -> Unit,
    statistics: @Composable (PaddingValues) -> Unit,
    apps: @Composable (CouiAppsSearch, Int, PaddingValues) -> Unit,
    settings: @Composable (PaddingValues) -> Unit,
) {
    val pager = rememberPagerState(initialPage = initialTab.ordinal, pageCount = { MainTab.entries.size })
    val scope = rememberCoroutineScope()
    val search = rememberCouiAppsSearch()
    val searchInProgress by remember(search) {
        derivedStateOf { search.expanded || search.motion.progress > 0f || search.motion.isResultsVisible }
    }
    BackHandler(enabled = search.expanded) { search.expanded = false }
    val openTab: (MainTab) -> Unit = { tab ->
        if (!searchInProgress && pager.targetPage != tab.ordinal) {
            scope.launch { pager.animateScrollToPage(tab.ordinal) }
        }
    }
    LaunchedEffect(pager.settledPage) { onTabChange(MainTab.entries[pager.settledPage]) }

    val backdrop = rememberPageBackdrop()
    val material = rememberMaterialBackdropProvider(backdrop)
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        bottomBar = {
            CompositionLocalProvider(LocalMaterialBackdrop provides material) {
                FloatingNavigationBar(visible = !search.expanded) {
                    MainTab.entries.forEach { tab ->
                        FloatingNavigationBarItem(
                            selected = pager.currentPage == tab.ordinal,
                            enabled = !search.expanded,
                            onClick = { openTab(tab) },
                            icon = when (tab) {
                                MainTab.HOME -> COUIIcons.Home
                                MainTab.STATISTICS -> ImageVector.vectorResource(R.drawable.ic_statistics)
                                MainTab.APPS -> COUIIcons.ListView
                                MainTab.SETTINGS -> COUIIcons.Settings
                            },
                            label = stringResource(tab.title),
                        )
                    }
                }
            }
        },
    ) { bottomBarPadding ->
        HorizontalPager(
            state = pager,
            modifier = Modifier.fillMaxSize()
                .then(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier),
            userScrollEnabled = !searchInProgress,
        ) { page ->
            when (MainTab.entries[page]) {
                MainTab.HOME -> home(bottomBarPadding, openTab)
                MainTab.STATISTICS -> statistics(bottomBarPadding)
                MainTab.APPS -> apps(search, pager.settledPage, bottomBarPadding)
                MainTab.SETTINGS -> settings(bottomBarPadding)
            }
        }
    }
}

@Composable
private fun CouiStatisticsActions(
    hasEvents: Boolean,
    onRequestClear: () -> Unit,
) {
    OverlayIconDropdownMenu(
        entries = listOf(
            DropdownEntry(listOf(
                DropdownItem(
                    text = stringResource(R.string.stats_clear),
                    enabled = hasEvents,
                    onClick = onRequestClear,
                ),
            )),
        ),
        collapseOnSelection = true,
    ) {
        Icon(COUIIcons.More, contentDescription = stringResource(R.string.stats_options))
    }
}

private fun LazyListScope.couiHomeItems(
    state: FcmfixUiState,
    apps: List<InstalledApp>,
    statistics: StatisticsSnapshot,
    versionName: String,
    openApps: () -> Unit,
    openStatistics: () -> Unit,
    openDiagnostics: () -> Unit,
    openProject: () -> Unit,
    onShowHookDetails: () -> Unit,
) {
    item(key = "status") {
        val colors = COUITheme.colorScheme
        Card(Modifier.couiCardSpacing()) {
            BasicComponent(
                title = stringResource(if (state.xposedConnected) R.string.home_active else R.string.home_inactive),
                summary = stringResource(R.string.home_version, versionName),
                startAction = {
                    if (state.xposedConnected) {
                        CouiRowIcon(R.drawable.ic_status_complete, tint = CompleteStateDefaults.SuccessColor)
                    } else {
                        CouiRowIcon(R.drawable.ic_status_highlight_off, tint = colors.error)
                    }
                },
                endActions = {
                    TagView(
                        text = stringResource(R.string.home_module_api),
                        colors = TagViewDefaults.tagViewColors(
                            containerColor = colors.fillSolid,
                            contentColor = colors.labelPrimary,
                        ),
                    )
                },
            )
        }
    }
    if (state.xposedConnected && state.failedHooks.isNotEmpty()) {
        item(key = "hook_health") {
            TopTips(
                text = stringResource(R.string.home_hook_degraded, state.failedHooks.size),
                actionText = stringResource(R.string.home_hook_details),
                onAction = onShowHookDetails,
                modifier = Modifier.couiCardSpacing(),
            )
        }
    }
    item(key = "system") {
        val sys = rememberSystemSummary()
        Card(Modifier.couiCardSpacing()) {
            CardListGroup {
                item { BasicComponent(title = stringResource(R.string.home_system), summary = sys.systemVersion) }
                item { BasicComponent(title = stringResource(R.string.home_device), summary = sys.device) }
                item { BasicComponent(title = stringResource(R.string.home_architecture), summary = sys.architecture) }
            }
        }
    }
    item(key = "overview") {
        val allowed = rememberAllowedCount(apps, state.config.allowedPackages)
        Card(Modifier.couiCardSpacing()) {
            CardListGroup {
                item {
                    ArrowPreference(
                        title = stringResource(R.string.home_fcm),
                        summary = when {
                            apps.isEmpty() && state.appsLoading -> stringResource(R.string.apps_loading)
                            apps.isEmpty() && state.appsLoadFailed -> stringResource(R.string.apps_load_failed)
                            else -> stringResource(R.string.apps_count, allowed, apps.size)
                        },
                        startAction = { CouiRowIcon(R.drawable.ic_notifications) },
                        onClick = openApps,
                    )
                }
                item {
                    ArrowPreference(
                        title = stringResource(R.string.stats_title),
                        summary = statisticsSummary(statistics),
                        startAction = { CouiRowIcon(R.drawable.ic_statistics) },
                        onClick = openStatistics,
                    )
                }
            }
        }
    }
    item(key = "links") {
        Card(Modifier.couiCardSpacing()) {
            CardListGroup {
                item {
                    ArrowPreference(title = stringResource(R.string.home_diagnostics),
                        startAction = { CouiRowIcon(R.drawable.ic_troubleshoot) }, onClick = openDiagnostics)
                }
                item {
                    ArrowPreference(title = stringResource(R.string.home_project),
                        startAction = { CouiRowIcon(COUIIcons.Info) }, onClick = openProject)
                }
            }
        }
    }
}
