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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import io.github.suqi8.coui.kmp.basic.ButtonDefaults as CouiButtonDefaults
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.TextButton as CouiTextButton
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.zopulus.ffc.InstalledApp
import io.github.zopulus.ffc.R
import io.github.zopulus.ffc.stats.AppStatistics
import io.github.zopulus.ffc.stats.BroadcastTime
import io.github.zopulus.ffc.stats.PushTile
import io.github.zopulus.ffc.stats.StatisticsBucket
import io.github.zopulus.ffc.stats.StatisticsChart
import io.github.zopulus.ffc.stats.CHART_COLUMNS
import io.github.zopulus.ffc.stats.ConnectionHistory
import io.github.zopulus.ffc.stats.ConnectionSpan
import io.github.zopulus.ffc.stats.StatisticsSnapshot
import io.github.zopulus.ffc.stats.chart
import io.github.zopulus.ffc.stats.compactDuration
import io.github.zopulus.ffc.stats.connectionHistory
import io.github.zopulus.ffc.stats.recentApps
import io.github.zopulus.ffc.stats.pushCount
import java.text.DateFormat
import java.text.NumberFormat
import java.text.SimpleDateFormat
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

@Composable
internal fun statisticsSummary(snapshot: StatisticsSnapshot): String {
    if (snapshot.error) return stringResource(R.string.stats_unavailable)
    if (snapshot.end == 0L) return stringResource(R.string.stats_loading)
    val summary = remember(snapshot) {
        snapshot.connectionHistory().current?.let { it.connected to snapshot.pushCount(it) }
    } ?: return stringResource(R.string.stats_summary_unknown)
    return stringResource(if (summary.first) R.string.stats_summary_connected
        else R.string.stats_summary_disconnected, summary.second)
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

@Composable
internal fun StatisticsPage(
    snapshot: StatisticsSnapshot,
    apps: List<InstalledApp>,
    style: InterfaceStyle,
    connectionSelection: MutableState<Long?>,
    page: @Composable (LazyListScope.() -> Unit) -> Unit,
) {
    val colors = if (style == InterfaceStyle.COUI) {
        val theme = COUITheme.colorScheme
        ChartColors(theme.cardBackground, theme.labelPrimary, theme.labelSecondary, theme.primary)
    } else {
        val theme = MaterialTheme.colorScheme
        ChartColors(theme.surfaceContainerHigh, theme.onSurface, theme.onSurfaceVariant, theme.primary)
    }
    var selectedConnection by connectionSelection
    var recentApp by rememberSaveable { mutableStateOf<String?>(null) }
    var showAll by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val time = remember(context) { android.text.format.DateFormat.getTimeFormat(context) }
    val history = remember(snapshot) { snapshot.connectionHistory() }
    val session = history.displayed(selectedConnection)
    val chart = remember(snapshot, session) {
        session?.takeIf { it.connected }?.let { snapshot.chart(it) }
    }
    val recentApps = remember(snapshot) { snapshot.recentApps() }
    val lookup = remember(apps) { apps.associateBy { it.packageName } }
    val available = snapshot.end != 0L && !snapshot.error

    page {
        item("statistics") {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
                    .clip(RoundedCornerShape(24.dp)).background(colors.card).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (available) {
                    DistributionChart(chart, session, selectedConnection, lookup, colors)
                    ConnectionTimeline(history, selectedConnection, colors) { selectedConnection = it?.start }
                } else {
                    StatText(stringResource(if (snapshot.error) R.string.stats_unavailable else R.string.stats_loading), colors.muted)
                }

                Spacer(Modifier.fillMaxWidth().height(1.dp).background(colors.muted.copy(alpha = 0.14f)))
                StatText(stringResource(R.string.stats_recent_apps), colors.muted, strong = true)
                if (available && recentApps.isEmpty()) {
                    StatText(stringResource(R.string.stats_no_recent_apps), colors.muted)
                }

                val recent = if (showAll) recentApps else recentApps.take(PREVIEW_APPS)
                val canExpand = !showAll && recent.size < recentApps.size
                RecentAppRows(recent, lookup, style, colors, time, onOpen = { recentApp = it })
                if (canExpand) {
                    MoreAppsButton(style) { showAll = true }
                }
            }
        }
    }
    val recent = recentApps.firstOrNull { it.packageName == recentApp }
    if (recent != null) {
        Dialog(onDismissRequest = { recentApp = null }) {
            AppInfo(recent, lookup[recent.packageName], colors)
        }
    }
}

@Composable
private fun RecentAppRows(
    records: List<AppStatistics>,
    apps: Map<String, InstalledApp>,
    style: InterfaceStyle,
    colors: ChartColors,
    time: DateFormat,
    onOpen: (String) -> Unit,
) {
    if (records.isEmpty()) return
    if (style == InterfaceStyle.COUI) {
        CardListGroup {
            records.forEach { app ->
                item {
                    val installed = apps[app.packageName]
                    val name = installed?.label ?: app.packageName
                    ArrowPreference(
                        title = name,
                        summary = stringResource(R.string.stats_app_summary, app.pushes, time.clock(app.lastPush)),
                        startAction = { AppIcon(installed?.icon, name, colors, 32.dp) },
                        onClick = { onOpen(app.packageName) },
                    )
                }
            }
        }
    } else {
        records.forEachIndexed { index, app ->
            val installed = apps[app.packageName]
            val name = installed?.label ?: app.packageName
            if (index > 0) {
                Spacer(Modifier.fillMaxWidth().height(1.dp).background(colors.muted.copy(alpha = 0.10f)))
            }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp))
                    .clickable(role = Role.Button) { onOpen(app.packageName) }.padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AppIcon(installed?.icon, name, colors, 32.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    StatText(name, colors.text, strong = true, maxLines = 1)
                    StatText(stringResource(R.string.stats_app_summary, app.pushes, time.clock(app.lastPush)), colors.muted)
                }
                StatText("›", colors.muted)
            }
        }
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

private data class ChartSelection(val column: Int, val packageName: String? = null, val tileIndex: Int = 0) {
    fun matches(column: Int, tile: PushTile): Boolean =
        this.column == column && packageName == tile.app.packageName && tileIndex == tile.index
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
    BackHandler(enabled = selection != null) { selection = null }
    val clock = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    val preciseClock = remember { SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()) }
    val timeRanges = remember(chart, clock, preciseClock) {
        chart?.buckets?.map { bucket ->
            val format = if (bucket.end - bucket.start < 1000) preciseClock else clock
            format.clock(bucket.start) + "–" + format.clock(bucket.end)
        }.orEmpty()
    }
    BoxWithConstraints(
        Modifier.fillMaxWidth().padding(end = 4.dp).pointerInput(session?.start, selectedConnection) {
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
                        Box(Modifier.width(plotWidth).height(plotHeight).pointerInput(points, session.start, selectedConnection) {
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
                                        val visible = if (bucket.tiles.size > CHART_ROWS) CHART_ROWS - 1 else bucket.tiles.size
                                        val overflow = bucket.tiles.size - visible
                                        if (overflow > 0) {
                                            Box(Modifier.fillMaxWidth().height(iconSize), contentAlignment = Alignment.Center) {
                                                StatText("+$overflow", colors.muted, maxLines = 1, compact = true)
                                            }
                                        }
                                        for (index in visible - 1 downTo 0) {
                                            val tile = bucket.tiles[index]
                                            key(tile.app.packageName, tile.index) {
                                                val selected = selection?.matches(column, tile) == true
                                                ChartAppIcon(tile, apps[tile.app.packageName], colors, iconSize, selected,
                                                    onDismiss = { if (selection?.matches(column, tile) == true) selection = null },
                                                    onSelect = {
                                                        selection = ChartSelection(column, tile.app.packageName, tile.index)
                                                    })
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
                            points.forEachIndexed { column, point ->
                                if (point == null) return@forEachIndexed
                                val pointSelection = ChartSelection(column)
                                Box(
                                    Modifier.align(Alignment.TopStart).offset {
                                        val inset = 2.dp.roundToPx()
                                        IntOffset(point.x.roundToInt() - inset, point.y.roundToInt() - inset)
                                    }.size(4.dp).semantics {
                                        contentDescription = timeRanges[column]
                                        onClick {
                                            selection = pointSelection
                                            true
                                        }
                                    },
                                ) {
                                    if (selection == pointSelection) {
                                        ChartDetailsPopup(colors, onDismiss = { if (selection == pointSelection) selection = null }) {
                                            ColumnInfo(chart.buckets[column], timeRanges[column], colors)
                                        }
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
    val clock = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    val currentSelect by rememberUpdatedState(onSelect)
    val duration = (history.end - history.start).coerceAtLeast(1).toFloat()
    val segments = remember(history) {
        history.recent.map { span ->
            val left = (maxOf(history.start, span.start) - history.start) / duration
            val right = (span.end - history.start) / duration
            TimelineSegment(span, left, right)
        }
    }
    val selected = segments.firstOrNull { it.span.start == selectedStart }
    val title = stringResource(R.string.stats_connection_history)
    val connected = stringResource(R.string.stats_connected)
    val disconnected = stringResource(R.string.stats_disconnected)
    val current = stringResource(R.string.stats_current_connection)
    fun times(span: ConnectionSpan) = clock.clock(span.start) + "–" + clock.clock(span.end)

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
            clock.clock(maxOf(history.start, selected?.span?.start ?: history.start)),
            clock.clock(selected?.span?.end ?: history.end),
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
    tile: PushTile,
    installed: InstalledApp?,
    colors: ChartColors,
    iconSize: Dp,
    selected: Boolean,
    onDismiss: () -> Unit,
    onSelect: () -> Unit,
) {
    val app = tile.app
    val label = installed?.label ?: app.packageName
    val description = stringResource(R.string.stats_tile_description, label, tile.count)

    Box(
        Modifier.widthIn(max = iconSize).fillMaxWidth().aspectRatio(1f).clip(chartIconShape)
            .border(if (selected) 1.5.dp else 0.5.dp,
                if (selected) colors.bar else colors.muted.copy(alpha = 0.28f), chartIconShape)
            .selectable(selected, role = Role.Button, onClick = onSelect)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        AppIcon(installed?.icon, label, colors, iconSize, chartIconShape)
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
private fun AppInfo(app: AppStatistics, installed: InstalledApp?, colors: ChartColors) {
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
            else stringResource(R.string.stats_average, formatDelay(average), broadcastTime.samples), colors.muted)
        val unclassified = pushes - successes - failures
        if (unclassified > 0) StatText(stringResource(R.string.stats_unclassified, unclassified), colors.muted)
    }
}

@Composable
private fun AppIcon(
    bitmap: ImageBitmap?,
    label: String,
    colors: ChartColors,
    size: Dp,
    shape: Shape = CircleShape,
) {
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

@Composable
private fun formatDelay(milliseconds: Long): String {
    if (milliseconds < 1000) return stringResource(R.string.stats_delay_milliseconds, milliseconds)
    val number = remember(milliseconds) {
        NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }.format(milliseconds / 1000.0)
    }
    return stringResource(R.string.stats_delay_seconds, number)
}
