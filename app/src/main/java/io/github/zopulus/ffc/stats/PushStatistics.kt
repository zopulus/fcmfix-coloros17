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

internal fun Context.observePushStatistics(details: Boolean, refresh: () -> Unit) =
    PushEventStore.get(applicationContext).observe(details, refresh)

private fun PushEventStore.observe(details: Boolean, refresh: () -> Unit) = kotlinx.coroutines.flow.flow {
    var cachedSeq = -1L
    var cachedSession: ConnectionSpan? = null
    var cachedChart: StatisticsChart? = null
    var lastObservedNow = 0L
    var cachedEvents: List<StatisticsEvent> = emptyList()
    var cachedRecentApps: List<AppStatistics> = emptyList()
    var oldestRecentBroadcastTime = Long.MAX_VALUE
    callbackFlow {
        val observer = Runnable { trySend(Unit) }
        addObserver(observer)
        val ticker = launch {
            while (true) {
                trySend(Unit)
                refresh()
                delay(60_000L)
            }
        }
        awaitClose {
            ticker.cancel()
            removeObserver(observer)
        }
    }.conflate().collect {
        // A write after this point must invalidate the cache even if it lands past the query cutoff.
        val seq = writeSequence()
        val now = System.currentTimeMillis()
        val bootAt = now - SystemClock.elapsedRealtime()
        val snapshot = try {
            if (now < lastObservedNow) {
                cachedSeq = -1L
            }
            lastObservedNow = now
            var eventsChanged = false
            val events = if (seq == cachedSeq) {
                val cutoff = now - PushEvent.HISTORY_MS
                if (cachedEvents.lastOrNull()?.let { it.time < cutoff } == true) {
                    eventsChanged = true
                    cachedEvents.filter { it.time >= cutoff }.also { cachedEvents = it }
                } else {
                    cachedEvents
                }
            } else {
                eventsChanged = true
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
            val session = history.current?.takeIf { details && it.connected }
            if (eventsChanged || session != cachedSession) {
                cachedSession = session
                cachedChart = session?.let(base::chart)
            }
            val currentChart = cachedChart
            val currentPushes = currentChart?.buckets?.sumOf { it.pushes }
                ?: history.current?.let(base::pushCount)
                ?: 0
            val recentSince = now - RECENT_HISTORY_MS
            val recent = if (!details || (!eventsChanged && oldestRecentBroadcastTime >= recentSince)) {
                cachedRecentApps
            } else {
                var oldest = Long.MAX_VALUE
                for (event in events) {
                    if (event.kind == PushEvent.BROADCAST && event.packageName != null
                        && event.time in recentSince..now && event.time < oldest
                    ) {
                        oldest = event.time
                    }
                }
                oldestRecentBroadcastTime = oldest
                appStatistics(events, since = recentSince, until = now).sortedByDescending { it.lastPush }
                    .also { cachedRecentApps = it }
            }
            base.copy(history = history, currentPushCount = currentPushes,
                currentChart = currentChart, recentApps = recent)
        } catch (_: android.database.SQLException) {
            cachedSeq = -1L
            lastObservedNow = 0L
            cachedEvents = emptyList()
            cachedSession = null
            cachedChart = null
            cachedRecentApps = emptyList()
            oldestRecentBroadcastTime = Long.MAX_VALUE
            val link = linkStatus().toRuntimeStatus()
            StatisticsSnapshot(end = now, error = true, bootAt = bootAt, linkStatus = link)
        }
        emit(snapshot)
    }
}.flowOn(Dispatchers.IO)

internal const val CHART_COLUMNS = 30
private const val RECENT_HISTORY_MS = 6 * 60 * 60 * 1000L
private const val BOOT_CLOCK_TOLERANCE_MS = 5_000L

private val EMPTY_BROADCAST_TIME = BroadcastTime(0, null)

internal class StatisticsBucket(val start: Long, val end: Long, events: List<StatisticsEvent>) {
    val pushes = events.size
    val successes: Int
    val failures: Int
    val broadcastTime: BroadcastTime
    val apps: List<AppStatistics>

    init {
        if (events.isEmpty()) {
            successes = 0
            failures = 0
            broadcastTime = EMPTY_BROADCAST_TIME
            apps = emptyList()
        } else {
            val totals = AppAcc()
            val perApp = appStatistics(events, totals = totals)
            successes = totals.accepted
            failures = totals.failures
            broadcastTime = totals.broadcastTime()
            apps = perApp.sortedWith(
                compareByDescending<AppStatistics> { it.pushes }
                    .thenByDescending { it.lastPush }
                    .thenBy { it.packageName }
            )
        }
    }
}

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
    val grouped = List(CHART_COLUMNS) { mutableListOf<StatisticsEvent>() }
    for (event in events) {
        if (event.kind != PushEvent.BROADCAST || event.time < session.start
            || event.time >= session.end || event.time > end
        ) continue
        val index = (((event.time - session.start) * CHART_COLUMNS) / duration)
            .toInt().coerceIn(0, CHART_COLUMNS - 1)
        grouped[index].add(event)
    }
    // Push timestamps are whole milliseconds, so the first timestamp in a column rounds up.
    fun boundary(column: Int) = session.start + (duration * column + CHART_COLUMNS - 1) / CHART_COLUMNS
    return StatisticsChart(grouped.mapIndexed { column, bucketEvents ->
        StatisticsBucket(boundary(column), boundary(column + 1), bucketEvents)
    })
}

internal fun StatisticsSnapshot.pushCount(session: ConnectionSpan): Int {
    var count = 0
    for (event in events) {
        if (event.kind == PushEvent.BROADCAST && event.time >= session.start
            && event.time < session.end && event.time <= end
        ) {
            count++
        }
    }
    return count
}

private fun StatisticsSnapshot.computeConnectionHistory(): ConnectionHistory {
    var state: Boolean? = null
    var stateStart = 0L
    var confirmedUntil = 0L
    val spans = mutableListOf<ConnectionSpan>()
    val earliestBoot = bootAt - BOOT_CLOCK_TOLERANCE_MS

    // Events are newest first. Advance once through the deliveries for all inferred ends.
    var deliveryIndex = events.lastIndex
    fun close(limit: Long, exact: Boolean = false): ConnectionSpan? {
        val connected = state ?: return null
        var until = if (exact) limit else minOf(limit, maxOf(stateStart + 1, confirmedUntil))
        if (connected && !exact) {
            while (deliveryIndex >= 0 && events[deliveryIndex].time < limit) {
                val event = events[deliveryIndex--]
                if (event.kind == PushEvent.BROADCAST && event.time >= stateStart) {
                    until = maxOf(until, event.time + 1)
                }
            }
        }
        if (until <= stateStart) return null
        return ConnectionSpan(stateStart, until, connected).also(spans::add)
    }

    val connEvents = ArrayList<StatisticsEvent>(8)
    for (i in events.lastIndex downTo 0) {
        val event = events[i]
        if (event.kind in PushEvent.CONNECTION_ESTABLISHED..PushEvent.CONNECTION_BOUNDARY
            && event.time in earliestBoot..end
        ) {
            connEvents.add(event)
        }
    }
    if (linkStatus.connectionState != 0 && linkStatus.observedAt in earliestBoot..end) {
        connEvents.add(
            StatisticsEvent(
                time = linkStatus.observedAt,
                kind = PushEvent.CONNECTION_OBSERVED,
                packageName = null,
                result = linkStatus.connectionState,
            )
        )
    }
    if (connEvents.size > 1) {
        connEvents.sortWith(
            compareBy<StatisticsEvent> { it.time }
                .thenByDescending { it.kind == PushEvent.CONNECTION_BOUNDARY }
        )
    }

    for (event in connEvents) {
        if (event.kind == PushEvent.CONNECTION_BOUNDARY) {
            close(event.time)
            state = null
            continue
        }
        val observation = event.kind == PushEvent.CONNECTION_OBSERVED
        val nextState = if (observation) event.result == 1 else event.kind == PushEvent.CONNECTION_ESTABLISHED
        if (state != nextState) {
            close(event.time, exact = !observation)
            state = nextState
            stateStart = event.time
        }
        confirmedUntil = maxOf(confirmedUntil, event.time)
    }

    val current = close(end + 1)
    val start = maxOf(bootAt, end - RECENT_HISTORY_MS)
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

    fun broadcastTime() = if (sampleCount == 0) EMPTY_BROADCAST_TIME
        else BroadcastTime(sampleCount, sampleSum / sampleCount)
}

private fun appStatistics(
    events: List<StatisticsEvent>,
    since: Long = Long.MIN_VALUE,
    until: Long = Long.MAX_VALUE,
    totals: AppAcc? = null,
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
        // Sum raw samples before averaging so high-volume apps have the correct weight.
        if (totals != null) {
            totals.accepted += acc.accepted
            totals.failures += acc.failures
            totals.sampleCount += acc.sampleCount
            totals.sampleSum += acc.sampleSum
        }
        AppStatistics(
            packageName = name,
            pushes = acc.pushes,
            accepted = acc.accepted,
            failures = acc.failures,
            lastPush = acc.lastPush,
            broadcastTime = acc.broadcastTime(),
        )
    }
}
