package com.example.server

import com.example.data.model.ServerRuntimeStats
import com.example.data.model.TrafficLog
import com.example.data.model.TrafficPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class TrafficMonitor {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val perSecondAll = ConcurrentHashMap<Long, Pair<AtomicLong, AtomicInteger>>()
    private val perSecondByServer = ConcurrentHashMap<String, ConcurrentHashMap<Long, Pair<AtomicLong, AtomicInteger>>>()
    private val serverStatsMap = ConcurrentHashMap<String, ServerStatsAccumulator>()

    private val _timelineAll = MutableStateFlow<List<TrafficPoint>>(buildEmptyWindow())
    val timelineAll: StateFlow<List<TrafficPoint>> = _timelineAll.asStateFlow()

    private val _timelineByServer = MutableStateFlow<Map<String, List<TrafficPoint>>>(emptyMap())
    val timelineByServer: StateFlow<Map<String, List<TrafficPoint>>> = _timelineByServer.asStateFlow()

    private val _serverStats = MutableStateFlow<Map<String, ServerRuntimeStats>>(emptyMap())
    val serverStats: StateFlow<Map<String, ServerRuntimeStats>> = _serverStats.asStateFlow()

    private val _currentBytesPerSec = MutableStateFlow(0L)
    val currentBytesPerSec: StateFlow<Long> = _currentBytesPerSec.asStateFlow()

    private val _currentRequestsPerSec = MutableStateFlow(0)
    val currentRequestsPerSec: StateFlow<Int> = _currentRequestsPerSec.asStateFlow()

    private val _liveLogs = MutableStateFlow<List<TrafficLog>>(emptyList())
    val liveLogs: StateFlow<List<TrafficLog>> = _liveLogs.asStateFlow()

    @Volatile
    private var maxLiveLogs: Int = 250
    private val snapshotDirty = AtomicBoolean(false)

    init {
        scope.launch {
            var lastPublishMs = 0L
            while (isActive) {
                val now = System.currentTimeMillis()
                if (snapshotDirty.compareAndSet(true, false) || (now - lastPublishMs) >= 1000L) {
                    lastPublishMs = now
                    publishSnapshot()
                }
                delay(250L)
            }
        }
    }

    fun setMaxLiveLogs(limit: Int) {
        val clamped = limit.coerceIn(50, 1000)
        maxLiveLogs = clamped
        _liveLogs.update { current ->
            if (current.size > clamped) current.take(clamped) else current
        }
    }

    fun seedInitialLogs(logs: List<TrafficLog>) {
        if (logs.isEmpty()) return
        _liveLogs.update { current ->
            if (current.isEmpty()) logs.take(maxLiveLogs) else current
        }
    }

    fun onConnectionOpened(serverId: String) {
        serverStatsMap.getOrPut(serverId) { ServerStatsAccumulator() }.activeConnections.incrementAndGet()
        publishStatsOnly()
    }

    fun onConnectionClosed(serverId: String) {
        serverStatsMap[serverId]?.activeConnections?.updateAndGet { (it - 1).coerceAtLeast(0) }
        publishStatsOnly()
    }

    fun recordRequest(log: TrafficLog) {
        val sec = log.timestamp / 1000L
        val allBucket = perSecondAll.getOrPut(sec) { AtomicLong(0L) to AtomicInteger(0) }
        allBucket.first.addAndGet(log.bytesSent)
        allBucket.second.incrementAndGet()

        val srvMap = perSecondByServer.getOrPut(log.serverId) { ConcurrentHashMap() }
        val srvBucket = srvMap.getOrPut(sec) { AtomicLong(0L) to AtomicInteger(0) }
        srvBucket.first.addAndGet(log.bytesSent)
        srvBucket.second.incrementAndGet()

        val acc = serverStatsMap.getOrPut(log.serverId) { ServerStatsAccumulator() }
        acc.totalRequests.incrementAndGet()
        acc.totalBytes.addAndGet(log.bytesSent)
        if (log.statusCode >= 400) {
            acc.errorRequests.incrementAndGet()
        }
        acc.lastRequestAt.set(log.timestamp)

        _liveLogs.update { current ->
            (listOf(log) + current).take(maxLiveLogs)
        }
        snapshotDirty.set(true)
    }

    fun clearLogs() {
        _liveLogs.value = emptyList()
    }

    private fun publishStatsOnly() {
        _serverStats.value = serverStatsMap.mapValues { (id, acc) -> acc.snapshot(id) }
    }

    private fun publishSnapshot() {
        val nowSec = System.currentTimeMillis() / 1000L
        val minSec = nowSec - WINDOW_SECONDS + 1

        // Prune buckets older than 90s
        val pruneThreshold = nowSec - 90L
        perSecondAll.keys.filter { it < pruneThreshold }.forEach { perSecondAll.remove(it) }
        perSecondByServer.values.forEach { map ->
            map.keys.filter { it < pruneThreshold }.forEach { map.remove(it) }
        }

        val allPoints = (minSec..nowSec).map { sec ->
            val bucket = perSecondAll[sec]
            TrafficPoint(
                epochSecond = sec,
                bytesPerSec = bucket?.first?.get() ?: 0L,
                requestsPerSec = bucket?.second?.get() ?: 0
            )
        }
        _timelineAll.value = allPoints

        val perSrv = perSecondByServer.mapValues { (_, map) ->
            (minSec..nowSec).map { sec ->
                val bucket = map[sec]
                TrafficPoint(
                    epochSecond = sec,
                    bytesPerSec = bucket?.first?.get() ?: 0L,
                    requestsPerSec = bucket?.second?.get() ?: 0
                )
            }
        }
        _timelineByServer.value = perSrv

        val latest = allPoints.lastOrNull()
        _currentBytesPerSec.value = latest?.bytesPerSec ?: 0L
        _currentRequestsPerSec.value = latest?.requestsPerSec ?: 0
        publishStatsOnly()
    }

    private fun buildEmptyWindow(): List<TrafficPoint> {
        val nowSec = System.currentTimeMillis() / 1000L
        val minSec = nowSec - WINDOW_SECONDS + 1
        return (minSec..nowSec).map { TrafficPoint(it, 0L, 0) }
    }

    private class ServerStatsAccumulator {
        val totalRequests = AtomicLong(0L)
        val totalBytes = AtomicLong(0L)
        val errorRequests = AtomicLong(0L)
        val activeConnections = AtomicInteger(0)
        val lastRequestAt = AtomicLong(0L)

        fun snapshot(serverId: String): ServerRuntimeStats = ServerRuntimeStats(
            serverId = serverId,
            totalRequests = totalRequests.get(),
            totalBytesSent = totalBytes.get(),
            errorRequests = errorRequests.get(),
            activeConnections = activeConnections.get(),
            lastRequestAt = lastRequestAt.get().takeIf { it > 0L }
        )
    }

    companion object {
        const val WINDOW_SECONDS = 60
    }
}
