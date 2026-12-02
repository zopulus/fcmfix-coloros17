package io.github.zopulus.ffc.stats

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal data class StatisticsEvent(
    val time: Long,
    val kind: Int,
    val packageName: String?,
    val result: Int,
    val broadcastMillis: Long = -1,
)

internal data class StatisticsSnapshot(
    val end: Long = 0,
    val events: List<StatisticsEvent> = emptyList(),
    val error: Boolean = false,
    val bootAt: Long = 0L,
)

internal fun Context.observePushStatistics() = PushEventStore.get(applicationContext).observe()

private fun PushEventStore.observe() = callbackFlow {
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
}.conflate().map {
    val now = System.currentTimeMillis()
    val bootAt = now - SystemClock.elapsedRealtime()
    try {
        val events = read(now).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(StatisticsEvent(cursor.getLong(0), cursor.getInt(1), cursor.getString(2),
                        cursor.getInt(3), cursor.getLong(4)))
                }
            }
        }
        StatisticsSnapshot(end = now, events = events, bootAt = bootAt)
    } catch (_: RuntimeException) {
        StatisticsSnapshot(end = now, error = true, bootAt = bootAt)
    }
}.flowOn(Dispatchers.IO)

internal const val CHART_COLUMNS = 30
private const val RECENT_HISTORY_MS = 6 * 60 * 60 * 1000L
private const val BOOT_CLOCK_TOLERANCE_MS = 5_000L
private const val PUSHES_PER_TILE = 5

internal class StatisticsBucket(val start: Long, val end: Long, events: List<StatisticsEvent>) {
    val pushes = events.size
    val successes = events.count { it.result == 1 }
    val failures = events.count { it.result == -1 }
    val broadcastTime = broadcastTime(events)
    val tiles = appStatistics(events)
        .sortedWith(compareByDescending<AppStatistics> { it.pushes }.thenBy { it.packageName })
        .flatMap { app ->
            (0 until app.pushes step PUSHES_PER_TILE).map { index ->
                PushTile(app, index / PUSHES_PER_TILE, minOf(PUSHES_PER_TILE, app.pushes - index))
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

internal fun StatisticsSnapshot.connectionHistory(): ConnectionHistory {
    var state: Boolean? = null
    var stateStart = 0L
    var confirmedUntil = 0L
    val spans = mutableListOf<ConnectionSpan>()
    val earliestBoot = bootAt - BOOT_CLOCK_TOLERANCE_MS

    fun close(until: Long) {
        val connected = state ?: return
        if (stateStart < until) spans.add(ConnectionSpan(stateStart, until, connected))
    }

    events.asSequence()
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

internal fun StatisticsSnapshot.recentApps(): List<AppStatistics> =
    appStatistics(events.filter { it.time in (end - RECENT_HISTORY_MS)..end })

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

internal fun appStatistics(events: List<StatisticsEvent>): List<AppStatistics> =
    events.asSequence()
        .filter { it.kind == PushEvent.BROADCAST && it.packageName != null }
        .groupBy { checkNotNull(it.packageName) }
        .map { (name, pushes) ->
            AppStatistics(name, pushes.size, pushes.count { it.result == 1 }, pushes.count { it.result == -1 },
                pushes.maxOf { it.time }, broadcastTime(pushes))
        }
        .sortedByDescending { it.lastPush }

private fun broadcastTime(events: List<StatisticsEvent>): BroadcastTime {
    val samples = events.asSequence()
        .filter { it.result == 1 && it.broadcastMillis >= 0 }
        .map { it.broadcastMillis }.toList()
    return BroadcastTime(samples.size, samples.takeIf { it.isNotEmpty() }?.average()?.toLong())
}
