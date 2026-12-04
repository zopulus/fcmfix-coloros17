package io.github.zopulus.ffc.stats

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch

internal data class StatisticsEvent(
    val time: Long,
    val kind: Int,
    val packageName: String?,
    val result: Int,
    val broadcastMillis: Long = -1,
)

internal data class LinkRuntimeStatus(
    val transport: Int = -1,
    val heartbeatEnabled: Boolean = true,
    val heartbeatTier: Int = 0,
    val observedAt: Long = 0L,
    val connectionState: Int = 0,
)

private fun PushEventStore.LinkStatus.toRuntimeStatus() = LinkRuntimeStatus(
    transport = transport(),
    heartbeatEnabled = heartbeatEnabled(),
    heartbeatTier = heartbeatTier(),
    observedAt = observedAt(),
    connectionState = connectionState(),
)

internal data class StatisticsSnapshot(
    val end: Long = 0,
    val events: List<StatisticsEvent> = emptyList(),
    val error: Boolean = false,
    val bootAt: Long = 0L,
    val history: ConnectionHistory = ConnectionHistory(0L, 0L, emptyList(), null),
    val currentPushCount: Int = 0,
    val currentChart: StatisticsChart? = null,
    val recentApps: List<AppStatistics> = emptyList(),
    val linkStatus: LinkRuntimeStatus = LinkRuntimeStatus(),
)

internal fun Context.observePushStatistics() = PushEventStore.get(applicationContext).observe()

private fun PushEventStore.observe() = kotlinx.coroutines.flow.flow {
    var cachedSeq = -1L
    var cachedEvents: List<StatisticsEvent> = emptyList()
    callbackFlow {
        val observer = Runnable { trySend(Unit) }
        addObserver(observer)
        val ticker = launch {
            while (true) {
                trySend(Unit)
                delay(60_000L - Math.floorMod(System.currentTimeMillis(), 60_000L))
            }
        }
        awaitClose {
            ticker.cancel()
            removeObserver(observer)
        }
    }.conflate().collect {
        val now = System.currentTimeMillis()
        val bootAt = now - SystemClock.elapsedRealtime()
        try {
            val seq = writeSequence()
            val events = if (seq == cachedSeq) {
                val cutoff = now - PushEvent.HISTORY_MS
                if (cachedEvents.lastOrNull()?.let { it.time < cutoff } == true) {
                    cachedEvents.filter { it.time >= cutoff }.also { cachedEvents = it }
                } else {
                    cachedEvents
                }
            } else {
                read(now).use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) {
                            add(StatisticsEvent(cursor.getLong(0), cursor.getInt(1), cursor.getString(2),
                                cursor.getInt(3), cursor.getLong(4)))
                        }
                    }
                }.also {
                    cachedSeq = seq
                    cachedEvents = it
                }
            }
            val link = linkStatus().toRuntimeStatus()
            val base = StatisticsSnapshot(end = now, events = events, bootAt = bootAt, linkStatus = link)
            val history = base.computeConnectionHistory()
            val currentChart = history.current?.takeIf { it.connected }?.let(base::chart)
            val currentPushes = currentChart?.buckets?.sumOf { it.pushes }
                ?: history.current?.let(base::pushCount)
                ?: 0
            val recent = appStatistics(events, since = now - RECENT_HISTORY_MS, until = now)
            emit(
                base.copy(
                    history = history,
                    currentPushCount = currentPushes,
                    currentChart = currentChart,
                    recentApps = recent,
                )
            )
        } catch (_: RuntimeException) {
            cachedSeq = -1L
            cachedEvents = emptyList()
            val link = linkStatus().toRuntimeStatus()
            emit(StatisticsSnapshot(end = now, error = true, bootAt = bootAt, linkStatus = link))
        }
    }
}.flowOn(Dispatchers.IO)

internal const val CHART_COLUMNS = 30
private const val RECENT_HISTORY_MS = 6 * 60 * 60 * 1000L
private const val BOOT_CLOCK_TOLERANCE_MS = 5_000L
private const val PUSHES_PER_TILE = 5

private val EMPTY_BROADCAST_TIME = BroadcastTime(0, null)

internal class StatisticsBucket(val start: Long, val end: Long, events: List<StatisticsEvent>) {
    val pushes = events.size
    val successes: Int
    val failures: Int
    val broadcastTime: BroadcastTime
    val tiles: List<PushTile>

    init {
        if (events.isEmpty()) {
            successes = 0
            failures = 0
            broadcastTime = EMPTY_BROADCAST_TIME
            tiles = emptyList()
        } else {
            var ok = 0
            var fail = 0
            for (event in events) {
                if (event.result == 1) ok++ else if (event.result == -1) fail++
            }
            successes = ok
            failures = fail
            broadcastTime = broadcastTime(events)
            tiles = appStatistics(events, sortByLastPush = false)
                .sortedWith(compareByDescending<AppStatistics> { it.pushes }.thenBy { it.packageName })
                .flatMap { app ->
                    (0 until app.pushes step PUSHES_PER_TILE).map { index ->
                        PushTile(app, index / PUSHES_PER_TILE, minOf(PUSHES_PER_TILE, app.pushes - index))
                    }
                }
        }
    }
}

internal data class PushTile(val app: AppStatistics, val index: Int, val count: Int)

internal data class ConnectionSpan(val start: Long, val end: Long, val connected: Boolean)

internal data class ConnectionHistory(
    val start: Long,
    val end: Long,
    val recent: List<ConnectionSpan>,
    val current: ConnectionSpan?,
) {
    fun displayed(selectedStart: Long?): ConnectionSpan? =
        recent.firstOrNull { it.start == selectedStart } ?: current
}

internal data class StatisticsChart(val buckets: List<StatisticsBucket>)

internal fun StatisticsSnapshot.chart(session: ConnectionSpan): StatisticsChart {
    val duration = (session.end - session.start).coerceAtLeast(1L)
    val pushes = pushesDuring(session)
    val grouped = List(CHART_COLUMNS) { mutableListOf<StatisticsEvent>() }
    for (event in pushes) {
        val index = (((event.time - session.start) * CHART_COLUMNS) / duration)
            .toInt().coerceIn(0, CHART_COLUMNS - 1)
        grouped[index].add(event)
    }
    // Push timestamps are whole milliseconds, so the first timestamp in a column rounds up.
    fun boundary(column: Int) = session.start + (duration * column + CHART_COLUMNS - 1) / CHART_COLUMNS
    return StatisticsChart(grouped.mapIndexed { column, events ->
        StatisticsBucket(boundary(column), boundary(column + 1), events)
    })
}

internal fun StatisticsSnapshot.pushCount(session: ConnectionSpan): Int = pushesDuring(session).count()

private fun StatisticsSnapshot.pushesDuring(session: ConnectionSpan): Sequence<StatisticsEvent> =
    events.asSequence().filter {
        it.kind == PushEvent.BROADCAST && it.time >= session.start && it.time < session.end && it.time <= end
    }

private fun StatisticsSnapshot.computeConnectionHistory(): ConnectionHistory {
    var state: Boolean? = null
    var stateStart = 0L
    var confirmedUntil = 0L
    val spans = mutableListOf<ConnectionSpan>()
    val earliestBoot = bootAt - BOOT_CLOCK_TOLERANCE_MS

    fun close(until: Long) {
        val connected = state ?: return
        if (stateStart < until) spans.add(ConnectionSpan(stateStart, until, connected))
    }

    val liveObservation = linkStatus.takeIf {
        it.connectionState != 0 && it.observedAt in earliestBoot..end
    }?.let {
        sequenceOf(
            StatisticsEvent(
                time = minOf(end, it.observedAt),
                kind = PushEvent.CONNECTION_OBSERVED,
                packageName = null,
                result = it.connectionState,
            )
        )
    } ?: emptySequence()

    (events.asSequence() + liveObservation)
        .filter { it.kind in PushEvent.CONNECTION_ESTABLISHED..PushEvent.CONNECTION_BOUNDARY && it.time in earliestBoot..end }
        .sortedWith(compareBy<StatisticsEvent> { it.time }.thenByDescending { it.kind == PushEvent.CONNECTION_BOUNDARY })
        .forEach { event ->
            if (event.kind == PushEvent.CONNECTION_BOUNDARY) {
                close(confirmedUntil)
                state = null
                return@forEach
            }
            val observation = event.kind == PushEvent.CONNECTION_OBSERVED
            val nextState = if (observation) event.result == 1 else event.kind == PushEvent.CONNECTION_ESTABLISHED
            if (state != nextState) {
                close(if (observation) confirmedUntil else event.time)
                state = nextState
                stateStart = event.time
            }
            confirmedUntil = maxOf(confirmedUntil, event.time)
        }

    // A live broadcast received while connected confirms the link at least through that delivery.
    if (state == true) {
        val latestDelivery = events.firstOrNull { it.kind == PushEvent.BROADCAST && it.time in stateStart..end }?.time
        if (latestDelivery != null && latestDelivery >= confirmedUntil) {
            confirmedUntil = minOf(end, latestDelivery + 1L)
        }
    }
    if (state != null && confirmedUntil <= stateStart && stateStart < end) {
        confirmedUntil = minOf(end, stateStart + 1L)
    }
    close(confirmedUntil)

    val start = maxOf(bootAt, end - RECENT_HISTORY_MS)
    val current = state?.let { ConnectionSpan(stateStart, maxOf(stateStart + 1L, confirmedUntil), it) }
    return ConnectionHistory(start, end, spans.filter { it.end > start }, current)
}

internal fun compactDuration(milliseconds: Long): String {
    if (milliseconds <= 0) return "0"
    val seconds = milliseconds / 1000
    if (seconds == 0L) return "${milliseconds}ms"
    fun format(first: Long, firstUnit: String, second: Long, secondUnit: String) =
        "$first$firstUnit" + if (second > 0) "$second$secondUnit" else ""
    return when {
        seconds >= 86_400 -> format(seconds / 86_400, "d", seconds / 3600 % 24, "h")
        seconds >= 3600 -> format(seconds / 3600, "h", seconds / 60 % 60, "m")
        seconds >= 60 -> format(seconds / 60, "m", seconds % 60, "s")
        else -> "${seconds}s"
    }
}

internal data class AppStatistics(
    val packageName: String,
    val pushes: Int,
    val accepted: Int,
    val failures: Int,
    val lastPush: Long,
    val broadcastTime: BroadcastTime,
)

internal data class BroadcastTime(val samples: Int, val averageMillis: Long?)

private class AppAcc {
    var pushes = 0
    var accepted = 0
    var failures = 0
    var lastPush = Long.MIN_VALUE
    var sampleCount = 0
    var sampleSum = 0L
}

internal fun appStatistics(
    events: List<StatisticsEvent>,
    since: Long = Long.MIN_VALUE,
    until: Long = Long.MAX_VALUE,
    sortByLastPush: Boolean = true,
): List<AppStatistics> {
    if (events.isEmpty()) return emptyList()
    val byApp = LinkedHashMap<String, AppAcc>()
    for (event in events) {
        if (event.kind != PushEvent.BROADCAST) continue
        val name = event.packageName ?: continue
        if (event.time < since || event.time > until) continue
        val acc = byApp.getOrPut(name, ::AppAcc)
        acc.pushes++
        if (event.result == 1) {
            acc.accepted++
            if (event.broadcastMillis >= 0) {
                acc.sampleCount++
                acc.sampleSum += event.broadcastMillis
            }
        } else if (event.result == -1) {
            acc.failures++
        }
        if (event.time > acc.lastPush) acc.lastPush = event.time
    }
    return byApp.entries.map { (name, acc) ->
        AppStatistics(
            packageName = name,
            pushes = acc.pushes,
            accepted = acc.accepted,
            failures = acc.failures,
            lastPush = acc.lastPush,
            broadcastTime = BroadcastTime(
                acc.sampleCount,
                if (acc.sampleCount > 0) acc.sampleSum / acc.sampleCount else null,
            ),
        )
    }.let { list -> if (sortByLastPush) list.sortedByDescending { it.lastPush } else list }
}

private fun broadcastTime(events: List<StatisticsEvent>): BroadcastTime {
    var count = 0
    var sum = 0L
    for (event in events) {
        if (event.result == 1 && event.broadcastMillis >= 0) {
            count++
            sum += event.broadcastMillis
        }
    }
    return BroadcastTime(count, if (count > 0) sum / count else null)
}
