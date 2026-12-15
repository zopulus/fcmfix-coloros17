package io.github.zopulus.ffc.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider as Md3HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.ButtonDefaults as CouiButtonDefaults
import io.github.suqi8.coui.kmp.basic.Card as CouiCard
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.HorizontalDivider as CouiHorizontalDivider
import io.github.suqi8.coui.kmp.basic.Text as CouiText
import io.github.suqi8.coui.kmp.basic.TextButton as CouiTextButton
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.layout.DialogDefaults
import io.github.suqi8.coui.kmp.overlay.OverlayDialog
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.PreferenceCategoryDefaults
import io.github.suqi8.coui.kmp.preference.PreferenceCategoryTitleType
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.zopulus.ffc.InstalledApp
import io.github.zopulus.ffc.R
import io.github.zopulus.ffc.stats.AppStatistics
import io.github.zopulus.ffc.stats.BroadcastTime
import io.github.zopulus.ffc.stats.StatisticsBucket
import io.github.zopulus.ffc.stats.StatisticsChart
import io.github.zopulus.ffc.stats.CHART_COLUMNS
import io.github.zopulus.ffc.stats.ConnectionHistory
import io.github.zopulus.ffc.stats.ConnectionSpan
import io.github.zopulus.ffc.stats.StatisticsSnapshot
import io.github.zopulus.ffc.stats.chart
import io.github.zopulus.ffc.stats.compactDuration
import io.github.zopulus.ffc.util.WifiHeartbeatPolicy
import io.github.zopulus.ffc.xposed.WifiHeartbeatFix
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private const val PREVIEW_APPS = 5
private val chartIconShape = RoundedCornerShape(2.dp)
private const val CHART_ROWS = 16
private const val CHART_STEPS = 5
private const val DELAY_MAX_MS = 1000
private val successBlue = Color(0xFF3484FF)
private val failureGray = Color(0xFF8F929A)
private val chartLeftGutter = 24.dp
private val clockFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)
private val preciseClockFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.ROOT)

@Composable
internal fun statisticsSummary(snapshot: StatisticsSnapshot): String {
    if (snapshot.error) return stringResource(R.string.stats_unavailable)
    if (snapshot.end == 0L) return stringResource(R.string.stats_loading)
    val current = snapshot.history.current ?: return stringResource(R.string.stats_summary_unknown)
    return pluralStringResource(
        if (current.connected) R.plurals.stats_summary_connected else R.plurals.stats_summary_disconnected,
        snapshot.currentPushCount, snapshot.currentPushCount,
    )
}

internal fun Modifier.resetStatisticsOnBlankTap(
    enabled: Boolean,
    selection: MutableState<Long?>,
): Modifier = if (!enabled) this else pointerInput(selection) {
    awaitEachGesture {
        val down = awaitFirstDown()
        val up = waitForUpOrCancellation()
        if (up != null && up.id == down.id &&
            (up.position - down.position).getDistance() <= viewConfiguration.touchSlop) {
            selection.value = null
        }
    }
}

private data class ChartColors(
    val card: Color,
    val text: Color,
    val muted: Color,
    val bar: Color,
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun StatisticsPage(
    snapshot: StatisticsSnapshot,
    apps: List<InstalledApp>,
    style: InterfaceStyle,
    connectionSelection: MutableState<Long?>,
    onReconnect: () -> Unit,
    page: @Composable (LazyListScope.() -> Unit) -> Unit,
) {
    val colors = if (style == InterfaceStyle.COUI) {
        val theme = COUITheme.colorScheme
        ChartColors(theme.cardBackground, theme.labelPrimary, theme.labelSecondary, theme.primary)
    } else {
        val theme = MaterialTheme.colorScheme
        ChartColors(theme.surfaceBright, theme.onSurface, theme.onSurfaceVariant, theme.primary)
    }
    var selectedConnection by connectionSelection
    var activeInfo by rememberSaveable { mutableStateOf<InfoTopic?>(null) }
    var dialogAppPkg by rememberSaveable { mutableStateOf<String?>(null) }
    var retainedDialogApp by remember { mutableStateOf<AppStatistics?>(null) }
    var showAll by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val time = remember(context) { android.text.format.DateFormat.getTimeFormat(context) }
    val history = snapshot.history
    val session = history.displayed(selectedConnection)
    val chart = when {
        session == null || !session.connected -> null
        session == history.current -> snapshot.currentChart
        else -> remember(snapshot.events, session) { snapshot.chart(session) }
    }
    val recentApps = snapshot.recentApps
    val lookup = remember(apps) { apps.associateBy { it.packageName } }
    val available = snapshot.end != 0L && !snapshot.error
    val openAppDetails: (String) -> Unit = { pkg ->
        dialogAppPkg = pkg
    }

    page {
        item(key = "statistics_chart") {
            val chartBody: @Composable () -> Unit = {
                Column(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (available) {
                        val showLatencyAxis = chart != null && session != null
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ChartSectionHeader(
                                title = stringResource(R.string.stats_chart_distribution),
                                style = style,
                                trailing = if (showLatencyAxis) {
                                    stringResource(R.string.stats_chart_latency_unit)
                                } else null,
                            )
                            DistributionChart(
                                chart = chart,
                                session = session,
                                selectedConnection = selectedConnection,
                                apps = lookup,
                                colors = colors,
                            )
                        }
                        ChartSectionDivider(style)
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            ChartSectionHeader(
                                title = stringResource(R.string.stats_connection_history),
                                style = style,
                                onInfoClick = { activeInfo = InfoTopic.CONNECTION_HISTORY },
                            )
                            ConnectionTimeline(history, selectedConnection, colors) { selectedConnection = it?.start }
                        }
                    } else {
                        StatText(
                            stringResource(if (snapshot.error) R.string.stats_unavailable else R.string.stats_loading),
                            colors.muted,
                        )
                    }
                }
            }
            if (style == InterfaceStyle.COUI) {
                CouiCard(Modifier.couiCardSpacing()) { chartBody() }
            } else {
                Surface(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.surfaceBright,
                    shape = MaterialTheme.shapes.large,
                ) { chartBody() }
            }
        }

        if (available) {
            item(key = "statistics_link_card") {
                LinkStatusCard(snapshot, style, onReconnect)
            }
        }

        val recent = if (showAll) recentApps else recentApps.take(PREVIEW_APPS)
        val canExpand = !showAll && recent.size < recentApps.size
        if (style == InterfaceStyle.COUI) {
            item(key = "recent_header") {
                PreferenceCategory(title = stringResource(R.string.stats_recent_apps))
            }
            item(key = "recent_card") {
                CouiCard(Modifier.couiCardSpacing()) {
                    if (recent.isEmpty()) {
                        BasicComponent(
                            title = stringResource(
                                if (!available && !snapshot.error) R.string.stats_loading else R.string.stats_no_recent_apps
                            ),
                        )
                    } else {
                        RecentAppRowsCoui(recent, lookup, colors, time, onOpen = openAppDetails)
                    }
                }
                if (canExpand) {
                    MoreAppsButton(style) { showAll = true }
                }
            }
        } else {
            item(key = "recent_section") {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    Text(
                        stringResource(R.string.stats_recent_apps),
                        modifier = Modifier.padding(start = 16.dp, bottom = 8.dp),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    if (recent.isEmpty()) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.surfaceBright,
                            shape = MaterialTheme.shapes.large,
                        ) {
                            ListItem(
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                content = {
                                    Text(
                                        stringResource(
                                            if (!available && !snapshot.error) R.string.stats_loading
                                            else R.string.stats_no_recent_apps
                                        ),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                },
                            )
                        }
                    } else {
                        RecentAppRowsMd3(recent, lookup, colors, time, onOpen = openAppDetails)
                    }
                    if (canExpand) {
                        Spacer(Modifier.height(4.dp))
                        MoreAppsButton(style) { showAll = true }
                    }
                }
            }
        }
    }

    val selectedStats = dialogAppPkg?.let { pkg -> recentApps.firstOrNull { it.packageName == pkg } }
    if (dialogAppPkg != null && selectedStats == null) {
        dialogAppPkg = null
    }
    if (selectedStats != null && retainedDialogApp != selectedStats) {
        retainedDialogApp = selectedStats
    }
    val dialogTarget = if (style == InterfaceStyle.COUI) retainedDialogApp else selectedStats
    if (dialogTarget != null) {
        AppStatisticsDialog(
            app = dialogTarget,
            installed = lookup[dialogTarget.packageName],
            style = style,
            colors = colors,
            couiVisible = dialogAppPkg != null && selectedStats != null,
            onDismissRequest = { dialogAppPkg = null },
            onCouiDismissFinished = {
                if (dialogAppPkg == null) retainedDialogApp = null
            },
        )
    }

    FeatureInfoDialog(
        topic = activeInfo,
        style = style,
        onDismiss = { activeInfo = null },
    )
}

@Composable
private fun ChartSectionHeader(
    title: String,
    style: InterfaceStyle,
    trailing: String? = null,
    onInfoClick: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f, fill = false),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (style == InterfaceStyle.COUI) {
                CouiText(
                    text = title,
                    modifier = Modifier.weight(1f, fill = false),
                    style = PreferenceCategoryDefaults.titleTextStyle(PreferenceCategoryTitleType.Small),
                    color = PreferenceCategoryDefaults.titleColor(PreferenceCategoryTitleType.Small),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                Text(
                    text = title,
                    modifier = Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (onInfoClick != null) {
                InfoIconButton(
                    style = style,
                    contentDescription = title,
                    onClick = onInfoClick,
                )
            }
        }
        if (trailing != null) {
            if (style == InterfaceStyle.COUI) {
                CouiText(
                    text = trailing,
                    style = COUITheme.textStyles.caption,
                    color = COUITheme.colorScheme.labelTertiary,
                    maxLines = 1,
                )
            } else {
                Text(
                    text = trailing,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun ChartSectionDivider(style: InterfaceStyle) {
    if (style == InterfaceStyle.COUI) {
        CouiHorizontalDivider()
    } else {
        Md3HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
    }
}

@Composable
private fun LinkStatusCard(
    snapshot: StatisticsSnapshot,
    style: InterfaceStyle,
    onReconnect: () -> Unit,
) {
    var reconnecting by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val triggerReconnect: () -> Unit = {
        if (!reconnecting) {
            reconnecting = true
            haptics.performHapticFeedback(HapticFeedbackType.VirtualKey)
            onReconnect()
            scope.launch {
                delay(2_500L)
                reconnecting = false
            }
        }
    }
    val titleText = stringResource(
        when (snapshot.history.current?.connected) {
            true -> R.string.stats_connected_short
            false -> R.string.stats_disconnected_short
            null -> R.string.stats_summary_unknown
        }
    )
    val status = snapshot.linkStatus
    val linkLabelRes = when (status.transport) {
        WifiHeartbeatFix.TRANSPORT_NONE -> R.string.stats_link_offline
        WifiHeartbeatFix.TRANSPORT_WIFI -> when {
            !status.heartbeatEnabled -> R.string.stats_link_wifi_disabled
            status.heartbeatTier == WifiHeartbeatPolicy.TIER_MILD -> R.string.stats_link_wifi_mild
            status.heartbeatTier == WifiHeartbeatPolicy.TIER_STANDARD -> R.string.stats_link_wifi_standard
            status.heartbeatTier == WifiHeartbeatPolicy.TIER_STRICT -> R.string.stats_link_wifi_strict
            else -> R.string.stats_link_wifi_default
        }
        WifiHeartbeatFix.TRANSPORT_CELLULAR -> R.string.stats_link_cellular
        WifiHeartbeatFix.TRANSPORT_OTHER -> R.string.stats_link_other
        else -> null
    }
    val summaryText = if (linkLabelRes != null) {
        stringResource(linkLabelRes)
    } else {
        pluralStringResource(R.plurals.stats_pushes_count, snapshot.currentPushCount, snapshot.currentPushCount)
    }
    val buttonLabel = stringResource(
        if (reconnecting) R.string.stats_reconnecting else R.string.action_reconnect
    )

    if (style == InterfaceStyle.COUI) {
        CouiCard(Modifier.couiCardSpacing()) {
            BasicComponent(
                title = titleText,
                summary = summaryText,
                startAction = { CouiRowIcon(R.drawable.ic_wifi_heartbeat) },
                endActions = {
                    CouiTextButton(
                        text = buttonLabel,
                        onClick = triggerReconnect,
                        enabled = !reconnecting,
                        modifier = Modifier.align(Alignment.CenterVertically),
                        cornerRadius = CouiButtonDefaults.CornerRadiusSmall,
                        minWidth = CouiButtonDefaults.MinWidthSmall,
                        minHeight = CouiButtonDefaults.MinHeightSmall,
                        colors = CouiButtonDefaults.textButtonColors(),
                        insideMargin = CouiButtonDefaults.InsideMarginSmall,
                        textStyle = CouiButtonDefaults.textStyleSmall(),
                        maxLines = 1,
                    )
                },
            )
        }
    } else {
        Surface(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            color = MaterialTheme.colorScheme.surfaceBright,
            shape = MaterialTheme.shapes.large,
        ) {
            ListItem(
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                verticalAlignment = Alignment.CenterVertically,
                leadingContent = {
                    Icon(
                        ImageVector.vectorResource(R.drawable.ic_wifi_heartbeat),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                },
                supportingContent = {
                    Text(summaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                trailingContent = {
                    FilledTonalButton(
                        onClick = triggerReconnect,
                        enabled = !reconnecting,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        modifier = Modifier.heightIn(min = 32.dp),
                    ) {
                        Text(
                            buttonLabel,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                        )
                    }
                },
                content = { Text(titleText, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            )
        }
    }
}

@Composable
private fun RecentAppRowsCoui(
    records: List<AppStatistics>,
    apps: Map<String, InstalledApp>,
    colors: ChartColors,
    time: DateFormat,
    onOpen: (String) -> Unit,
) {
    val iconShape = RoundedCornerShape(10.dp)
    CardListGroup {
        records.forEach { app ->
            item(key = app.packageName) {
                val installed = apps[app.packageName]
                val name = installed?.label ?: app.packageName
                ArrowPreference(
                    title = name,
                    summary = pluralStringResource(R.plurals.stats_app_summary, app.pushes, app.pushes, time.clock(app.lastPush)),
                    startAction = { AppIcon(installed, name, colors, 40.dp, iconShape) },
                    onClick = { onOpen(app.packageName) },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun RecentAppRowsMd3(
    records: List<AppStatistics>,
    apps: Map<String, InstalledApp>,
    colors: ChartColors,
    time: DateFormat,
    onOpen: (String) -> Unit,
) {
    val iconShape = RoundedCornerShape(14.dp)
    val haptics = LocalHapticFeedback.current
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        records.forEachIndexed { index, app ->
            key(app.packageName) {
                val installed = apps[app.packageName]
                val name = installed?.label ?: app.packageName
                val interactionSource = remember { MutableInteractionSource() }
                SegmentedListItem(
                    verticalAlignment = Alignment.CenterVertically,
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.VirtualKey)
                        onOpen(app.packageName)
                    },
                    shapes = ListItemDefaults.segmentedShapes(index, records.size),
                    interactionSource = interactionSource,
                    colors = expressiveSegmentedColors(),
                    leadingContent = { AppIcon(installed, name, colors, 46.dp, iconShape) },
                    supportingContent = {
                        Text(
                            pluralStringResource(R.plurals.stats_app_summary, app.pushes, app.pushes, time.clock(app.lastPush)),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    trailingContent = {
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null)
                    },
                    content = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                )
            }
        }
    }
}

@Composable
private fun AppStatisticsDialog(
    app: AppStatistics,
    installed: InstalledApp?,
    style: InterfaceStyle,
    colors: ChartColors,
    couiVisible: Boolean,
    onDismissRequest: () -> Unit,
    onCouiDismissFinished: () -> Unit,
) {
    val name = installed?.label ?: app.packageName
    val average = app.broadcastTime.averageMillis
    val delayLine = if (average == null) stringResource(R.string.stats_no_delay)
    else pluralStringResource(R.plurals.stats_average, app.broadcastTime.samples, formatDelay(average), app.broadcastTime.samples)
    val unclassified = app.pushes - app.accepted - app.failures
    val detailsText = buildString {
        if (installed != null) appendLine(app.packageName)
        appendLine(stringResource(R.string.stats_success_count, app.accepted))
        appendLine(stringResource(R.string.stats_failure_count, app.failures))
        append(delayLine)
        if (unclassified > 0) {
            appendLine()
            append(stringResource(R.string.stats_unclassified, unclassified))
        }
    }

    if (style == InterfaceStyle.COUI) {
        val backdrop = dialogBackdrop()
        OverlayDialog(
            show = couiVisible,
            title = name,
            summary = detailsText,
            onDismissRequest = onDismissRequest,
            onDismissFinished = onCouiDismissFinished,
            backgroundModifier = backdrop ?: Modifier,
            backgroundColor = if (backdrop == null) DialogDefaults.backgroundColor() else Color.Transparent,
            materialStroke = backdrop != null,
        ) {
            DialogButtonBar(
                negative = null,
                positive = DialogButtonBarAction(stringResource(R.string.action_close), onClick = onDismissRequest),
            )
        }
    } else {
        AlertDialog(
            onDismissRequest = onDismissRequest,
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    AppIcon(installed, name, colors, 36.dp, RoundedCornerShape(10.dp))
                    Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            },
            text = {
                Text(detailsText, style = MaterialTheme.typography.bodyMedium)
            },
            confirmButton = {
                TextButton(onClick = onDismissRequest) {
                    Text(stringResource(R.string.action_close))
                }
            },
        )
    }
}

@Composable
private fun MoreAppsButton(style: InterfaceStyle, onClick: () -> Unit) {
    val label = stringResource(R.string.stats_more)
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        if (style == InterfaceStyle.COUI) {
            CouiTextButton(text = label, colors = CouiButtonDefaults.textButtonColorsBorderless(), onClick = onClick)
        } else {
            TextButton(onClick = onClick) { Text(label) }
        }
    }
}

private data class ChartSelection(val column: Int, val packageName: String? = null) {
    fun matches(column: Int, app: AppStatistics): Boolean =
        this.column == column && packageName == app.packageName
}

private fun findDelayPoint(points: List<Offset?>, tap: Offset, radius: Float): Int? {
    var nearest: Int? = null
    var distanceSquared = radius * radius
    points.forEachIndexed { index, point ->
        if (point != null) {
            val distance = (point - tap).getDistanceSquared()
            if (distance <= distanceSquared) {
                distanceSquared = distance
                nearest = index
            }
        }
    }
    return nearest
}

@Composable
private fun DistributionChart(
    chart: StatisticsChart?,
    session: ConnectionSpan?,
    selectedConnection: Long?,
    apps: Map<String, InstalledApp>,
    colors: ChartColors,
) {
    var selection by remember(session?.start, selectedConnection) { mutableStateOf<ChartSelection?>(null) }
    androidx.compose.runtime.LaunchedEffect(chart) {
        val selected = selection ?: return@LaunchedEffect
        val bucket = chart?.buckets?.getOrNull(selected.column)
        val visible = if (selected.packageName == null) bucket?.broadcastTime?.averageMillis != null
        else bucket?.apps?.any { it.packageName == selected.packageName } == true
        if (!visible) selection = null
    }
    BackHandler(enabled = selection != null) { selection = null }
    BoxWithConstraints(
        Modifier.fillMaxWidth().padding(end = 4.dp).pointerInput(chart, selectedConnection) {
            detectTapGestures { selection = null }
        },
    ) {
        val plotWidth = (maxWidth - chartLeftGutter).coerceAtLeast(1.dp)
        val iconSize = plotWidth / CHART_COLUMNS
        val plotHeight = iconSize * CHART_ROWS
        val grid = colors.muted.copy(alpha = 0.17f)

        if (chart == null || session == null) {
            Box(Modifier.fillMaxWidth().height(plotHeight + 18.dp), contentAlignment = Alignment.Center) {
                StatText(
                    stringResource(if (session?.connected == false) R.string.stats_disconnected
                        else R.string.stats_connection_unavailable),
                    colors.muted,
                )
            }
        } else {
            val duration = session.end - session.start
            val density = LocalDensity.current
            val points = remember(chart, plotWidth, plotHeight, density) {
                with(density) {
                    val width = plotWidth.roundToPx().toFloat()
                    val height = plotHeight.roundToPx().toFloat()
                    val inset = 1.5.dp.toPx().coerceAtMost(height / 2)
                    chart.buckets.mapIndexed { column, bucket ->
                        bucket.broadcastTime.averageMillis?.let { millis ->
                            val y = height * millis.coerceAtMost(DELAY_MAX_MS.toLong()) / DELAY_MAX_MS
                            Offset(width * (column + 0.5f) / CHART_COLUMNS, y.coerceIn(inset, height - inset))
                        }
                    }
                }
            }
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Column(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth()) {
                        Box(Modifier.width(chartLeftGutter).height(plotHeight)) {
                            repeat(CHART_STEPS) { tick ->
                                val label = DELAY_MAX_MS * tick / CHART_STEPS
                                Box(Modifier.fillMaxWidth().offset(y = (plotHeight * tick / CHART_STEPS - 5.dp)
                                    .coerceAtLeast(0.dp)).padding(end = 4.dp),
                                    contentAlignment = Alignment.CenterEnd) {
                                    StatText(label.toString(), colors.muted, compact = true, maxLines = 1)
                                }
                            }
                        }
                        Box(Modifier.width(plotWidth).height(plotHeight).pointerInput(points, chart, selectedConnection) {
                            awaitEachGesture {
                                val down = awaitFirstDown(pass = PointerEventPass.Initial)
                                // A visible dot can overlap a tile at the bottom of the plot.
                                val direct = findDelayPoint(points, down.position, 5.dp.toPx())
                                if (direct != null) {
                                    if (down.isConsumed) return@awaitEachGesture
                                    down.consume()
                                    val up = waitForUpOrCancellation(PointerEventPass.Initial) ?: return@awaitEachGesture
                                    if (up.id == down.id && (up.position - down.position).getDistance() <= viewConfiguration.touchSlop) {
                                        up.consume()
                                        selection = ChartSelection(direct)
                                    }
                                } else {
                                    val up = waitForUpOrCancellation(PointerEventPass.Main) ?: return@awaitEachGesture
                                    if (up.id == down.id && (up.position - down.position).getDistance() <= viewConfiguration.touchSlop) {
                                        up.consume()
                                        val point = findDelayPoint(points, up.position, 10.dp.toPx())
                                        selection = point?.let { ChartSelection(it) }
                                    }
                                }
                            }
                        }.semantics {
                            val actions = buildList {
                                points.forEachIndexed { column, point ->
                                    if (point != null) {
                                        val bucket = chart.buckets[column]
                                        add(CustomAccessibilityAction(formatBucketRange(bucket)) {
                                            selection = ChartSelection(column)
                                            true
                                        })
                                    }
                                }
                            }
                            if (actions.isNotEmpty()) customActions = actions
                        }) {
                            Canvas(Modifier.matchParentSize()) {
                                for (tick in 0..CHART_STEPS) {
                                    val y = size.height * tick / CHART_STEPS
                                    drawLine(grid, Offset(0f, y), Offset(size.width, y))
                                    val x = size.width * tick / CHART_STEPS
                                    drawLine(grid, Offset(x, 0f), Offset(x, size.height))
                                }
                            }
                            Row(Modifier.matchParentSize(), verticalAlignment = Alignment.Bottom) {
                                chart.buckets.forEachIndexed { column, bucket ->
                                    Column(
                                        Modifier.weight(1f).fillMaxHeight(),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Bottom,
                                    ) {
                                        val visible = if (bucket.apps.size > CHART_ROWS) CHART_ROWS - 1 else bucket.apps.size
                                        val overflow = bucket.apps.size - visible
                                        if (overflow > 0) {
                                            Box(Modifier.fillMaxWidth().height(iconSize), contentAlignment = Alignment.Center) {
                                                StatText("+$overflow", colors.muted, maxLines = 1, compact = true)
                                            }
                                        }
                                        // bucket.apps[0] has the highest push count and is emitted last so it sits at the very bottom.
                                        for (index in visible - 1 downTo 0) {
                                            val app = bucket.apps[index]
                                            key(app.packageName) {
                                                val selected = selection?.matches(column, app) == true
                                                ChartAppIcon(
                                                    app = app,
                                                    installed = apps[app.packageName],
                                                    colors = colors,
                                                    iconSize = iconSize,
                                                    selected = selected,
                                                    onDismiss = { if (selection?.matches(column, app) == true) selection = null },
                                                    onSelect = {
                                                        selection = ChartSelection(column, app.packageName)
                                                    },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            Canvas(Modifier.matchParentSize()) {
                                var previous: Offset? = null
                                points.forEachIndexed { column, point ->
                                    if (point == null) return@forEachIndexed
                                    previous?.let { drawLine(successBlue, it, point, strokeWidth = 1.25.dp.toPx()) }
                                    val selected = selection
                                    val highlighted = selected?.column == column && selected.packageName == null
                                    if (highlighted) {
                                        drawCircle(successBlue.copy(alpha = 0.22f), radius = 5.dp.toPx(), center = point)
                                    }
                                    drawCircle(successBlue, radius = (if (highlighted) 2.5.dp else 1.5.dp).toPx(), center = point)
                                    previous = point
                                }
                            }
                            val selectedPointCol = selection?.takeIf { it.packageName == null }?.column
                            val selectedPoint = selectedPointCol?.let { points.getOrNull(it) }
                            if (selectedPointCol != null && selectedPoint != null) {
                                val bucket = chart.buckets[selectedPointCol]
                                val range = remember(bucket) { formatBucketRange(bucket) }
                                Box(
                                    Modifier.align(Alignment.TopStart).offset {
                                        val inset = 2.dp.roundToPx()
                                        IntOffset(selectedPoint.x.roundToInt() - inset, selectedPoint.y.roundToInt() - inset)
                                    }.size(4.dp),
                                ) {
                                    ChartDetailsPopup(colors, onDismiss = {
                                        if (selection?.column == selectedPointCol && selection?.packageName == null) {
                                            selection = null
                                        }
                                    }) {
                                        ColumnInfo(bucket, range, colors)
                                    }
                                }
                            }
                        }
                    }
                    Box(Modifier.padding(start = chartLeftGutter).width(plotWidth).height(18.dp)) {
                        val labelWidth = plotWidth / CHART_STEPS
                        for (tick in 0..CHART_STEPS) {
                            val offset = (plotWidth * tick / CHART_STEPS - labelWidth / 2)
                                .coerceIn(0.dp, plotWidth - labelWidth)
                            Box(Modifier.offset(x = offset).width(labelWidth).fillMaxHeight(),
                                contentAlignment = when (tick) {
                                    0 -> Alignment.CenterStart
                                    CHART_STEPS -> Alignment.CenterEnd
                                    else -> Alignment.Center
                                }) {
                                StatText(compactDuration(duration * tick / CHART_STEPS), colors.muted,
                                    maxLines = 1, compact = true)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectionTimeline(
    history: ConnectionHistory,
    selectedStart: Long?,
    colors: ChartColors,
    onSelect: (ConnectionSpan?) -> Unit,
) {
    val zone = ZoneId.systemDefault()
    val currentSelect by rememberUpdatedState(onSelect)
    val duration = (history.end - history.start).coerceAtLeast(1).toFloat()
    val segments = remember(history) {
        history.recent.map { span ->
            val left = (maxOf(history.start, span.start) - history.start) / duration
            val right = (minOf(span.end, history.end) - history.start) / duration
            TimelineSegment(span, left, right)
        }
    }
    val selected = segments.firstOrNull { it.span.start == selectedStart }
    val title = stringResource(R.string.stats_connection_history)
    val connected = stringResource(R.string.stats_connected)
    val disconnected = stringResource(R.string.stats_disconnected)
    val current = stringResource(R.string.stats_current_connection)
    fun times(span: ConnectionSpan) = clockFormatter.clock(span.start, zone) + "–" + clockFormatter.clock(span.end, zone)

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(
            Modifier.fillMaxWidth().height(32.dp)
                .pointerInput(segments) {
                    detectTapGestures { point ->
                        if (size.width == 0) return@detectTapGestures
                        val fraction = point.x / size.width
                        val minWidth = 1f / size.width
                        val exact = segments.firstOrNull { fraction >= it.left && fraction < it.right }
                        val thin = segments.lastOrNull {
                            it.right - it.left < minWidth && fraction >= it.left && fraction < it.left + minWidth
                        }
                        val touchRadius = 5.dp.toPx() / size.width
                        val nearbyThin = if (exact == null) null else segments.asSequence()
                            .filter { it.right - it.left < touchRadius }
                            .minByOrNull { kotlin.math.abs(fraction - (it.left + it.right) / 2) }
                            ?.takeIf { kotlin.math.abs(fraction - (it.left + it.right) / 2) <= touchRadius }
                        currentSelect((thin ?: nearbyThin ?: exact)?.span)
                    }
                }.semantics {
                    contentDescription = title
                    customActions = listOf(CustomAccessibilityAction(current) {
                        currentSelect(null)
                        true
                    }) + segments.takeLast(24).map { segment ->
                        val status = if (segment.span.connected) connected else disconnected
                        CustomAccessibilityAction("$status · " + times(segment.span)) {
                            currentSelect(segment.span)
                            true
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape)
                .background(colors.muted.copy(alpha = 0.13f))) {
                segments.forEach { segment ->
                    val start = segment.left * size.width
                    val width = (segment.right * size.width - start).coerceAtLeast(1f)
                    val color = if (segment.span.connected) successBlue else failureGray
                    val alpha = if (selected == null || segment == selected) 1f else 0.32f
                    drawRect(color, Offset(start, 0f), Size(width, size.height), alpha = alpha)
                }
            }
        }
        TimelineEndpoints(
            clockFormatter.clock(maxOf(history.start, selected?.span?.start ?: history.start), zone),
            clockFormatter.clock(selected?.span?.end ?: history.end, zone),
            selected?.left ?: 0f,
            selected?.right ?: 1f,
            if (selected == null) colors.muted else colors.text,
        )
    }
}

private data class TimelineSegment(val span: ConnectionSpan, val left: Float, val right: Float)

@Composable
private fun TimelineEndpoints(start: String, end: String, left: Float, right: Float, color: Color) {
    Layout(
        modifier = Modifier.fillMaxWidth(),
        content = {
            StatText(start, color, maxLines = 1)
            StatText(end, color, maxLines = 1)
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val gap = 4.dp.roundToPx().coerceAtMost(width)
        val labelConstraints = constraints.copy(minWidth = 0, minHeight = 0, maxWidth = (width - gap) / 2)
        val startLabel = measurables[0].measure(labelConstraints)
        val endLabel = measurables[1].measure(labelConstraints)
        val (leftX, rightX) = timelineLabelOffsets(width, startLabel.width, endLabel.width, left, right, gap)
        layout(width, maxOf(constraints.minHeight, startLabel.height, endLabel.height)) {
            startLabel.place(leftX, 0)
            endLabel.place(rightX, 0)
        }
    }
}

// Close endpoints share a compact label pair so short reconnects remain readable.
private fun timelineLabelOffsets(
    width: Int,
    startWidth: Int,
    endWidth: Int,
    left: Float,
    right: Float,
    gap: Int,
): Pair<Int, Int> {
    val start = (left * width - startWidth / 2f).roundToInt().coerceIn(0, width - startWidth)
    val end = (right * width - endWidth / 2f).roundToInt().coerceIn(0, width - endWidth)
    if (start + startWidth + gap <= end) return start to end

    val groupWidth = startWidth + gap + endWidth
    val groupStart = ((left + right) * width / 2f - groupWidth / 2f)
        .roundToInt().coerceIn(0, width - groupWidth)
    return groupStart to (groupStart + startWidth + gap)
}

@Composable
private fun ChartAppIcon(
    app: AppStatistics,
    installed: InstalledApp?,
    colors: ChartColors,
    iconSize: Dp,
    selected: Boolean,
    onDismiss: () -> Unit,
    onSelect: () -> Unit,
) {
    val label = installed?.label ?: app.packageName
    val description = pluralStringResource(R.plurals.stats_tile_description, app.pushes, label, app.pushes)

    Box(
        Modifier.widthIn(max = iconSize).fillMaxWidth().aspectRatio(1f).clip(chartIconShape)
            .border(if (selected) 1.5.dp else 0.5.dp,
                if (selected) colors.bar else colors.muted.copy(alpha = 0.28f), chartIconShape)
            .selectable(selected, role = Role.Button, onClick = onSelect)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        AppIcon(installed, label, colors, iconSize, chartIconShape)
        if (selected) {
            ChartDetailsPopup(colors, onDismiss) {
                AppInfo(app, installed, colors)
            }
        }
    }
}

@Composable
private fun ChartDetailsPopup(colors: ChartColors, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val position = remember(density) { AppPopupPosition(with(density) { 8.dp.roundToPx() }) }
    val popupWidth = with(density) { LocalWindowInfo.current.containerSize.width.toDp() / 2 - 24.dp }
        .coerceIn(112.dp, 184.dp)
    Popup(popupPositionProvider = position, onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = false)) {
        Box(Modifier.width(popupWidth).border(1.dp, colors.muted.copy(alpha = 0.24f), RoundedCornerShape(18.dp))) {
            content()
        }
    }
}

private class AppPopupPosition(private val gap: Int) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val right = anchorBounds.right + gap
        val left = anchorBounds.left - gap - popupContentSize.width
        val maxX = (windowSize.width - popupContentSize.width).coerceAtLeast(0)
        val x = when {
            right <= maxX -> right
            left >= 0 -> left
            windowSize.width - anchorBounds.right >= anchorBounds.left -> right
            else -> left
        }
        val maxY = (windowSize.height - popupContentSize.height).coerceAtLeast(0)
        val y = anchorBounds.center.y - popupContentSize.height / 2
        return IntOffset(x.coerceIn(0, maxX), y.coerceIn(0, maxY))
    }
}

@Composable
private fun AppInfo(
    app: AppStatistics,
    installed: InstalledApp?,
    colors: ChartColors,
) {
    val name = installed?.label ?: app.packageName
    BroadcastInfo(name, app.pushes, app.accepted, app.failures, app.broadcastTime, colors)
}

@Composable
private fun ColumnInfo(bucket: StatisticsBucket, timeRange: String, colors: ChartColors) {
    BroadcastInfo(timeRange, bucket.pushes, bucket.successes, bucket.failures, bucket.broadcastTime, colors)
}

@Composable
private fun BroadcastInfo(
    title: String,
    pushes: Int,
    successes: Int,
    failures: Int,
    broadcastTime: BroadcastTime,
    colors: ChartColors,
) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(colors.card).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        StatText(title, colors.text, strong = true)
        StatText(stringResource(R.string.stats_success_count, successes), colors.text)
        StatText(stringResource(R.string.stats_failure_count, failures), colors.text)
        val average = broadcastTime.averageMillis
        StatText(if (average == null) stringResource(R.string.stats_no_delay)
            else pluralStringResource(R.plurals.stats_average, broadcastTime.samples, formatDelay(average), broadcastTime.samples), colors.muted)
        val unclassified = pushes - successes - failures
        if (unclassified > 0) StatText(stringResource(R.string.stats_unclassified, unclassified), colors.muted)
    }
}

@Composable
private fun AppIcon(
    installed: InstalledApp?,
    label: String,
    colors: ChartColors,
    size: Dp,
    shape: Shape = CircleShape,
) {
    val bitmap = installed?.let { AppIcons.bitmap(it) }
    if (bitmap != null) {
        Image(bitmap, contentDescription = null, modifier = Modifier.size(size).clip(shape))
    } else {
        Box(Modifier.size(size).clip(shape).background(colors.bar.copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center) {
            StatText(label.take(1), colors.bar)
        }
    }
}

@Composable
private fun StatText(value: String, color: Color, strong: Boolean = false, maxLines: Int = Int.MAX_VALUE, compact: Boolean = false) {
    BasicText(value, style = TextStyle(color = color, fontSize = if (compact) 9.sp else if (strong) 15.sp else 13.sp,
        fontWeight = if (strong) FontWeight.SemiBold else FontWeight.Normal), maxLines = maxLines,
        overflow = TextOverflow.Ellipsis)
}

private fun DateFormat.clock(milliseconds: Long): String = format(Date(milliseconds))

private fun DateTimeFormatter.clock(milliseconds: Long, zone: ZoneId): String =
    format(Instant.ofEpochMilli(milliseconds).atZone(zone))

private fun formatBucketRange(bucket: StatisticsBucket, zone: ZoneId = ZoneId.systemDefault()): String {
    val formatter = if (bucket.end - bucket.start < 1000) preciseClockFormatter else clockFormatter
    return formatter.clock(bucket.start, zone) + "–" + formatter.clock(bucket.end, zone)
}

@Composable
private fun formatDelay(milliseconds: Long): String {
    if (milliseconds < 1000) return stringResource(R.string.stats_delay_milliseconds, milliseconds)
    val number = remember(milliseconds) {
        NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }.format(milliseconds / 1000.0)
    }
    return stringResource(R.string.stats_delay_seconds, number)
}
