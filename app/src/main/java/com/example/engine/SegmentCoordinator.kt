package com.example.engine

import com.example.data.model.DownloadSegmentEntity
import com.example.data.model.DownloadTaskEntity
import com.example.data.model.LaneMode
import com.example.data.model.SegmentStatus
import com.example.data.repository.DownloadRepository
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

data class LiveSegmentSnapshot(
    val segmentId: Long,
    val segmentIndex: Int,
    val startByte: Long,
    val endByte: Long,
    val currentByte: Long,
    val speedBytesPerSec: Long,
    val status: SegmentStatus,
    val wasStolen: Boolean,
    val isHedged: Boolean = false,
    val isStalled: Boolean = false
) {
    val downloadedBytes: Long get() = (currentByte - startByte).coerceAtLeast(0L)
    val totalBytes: Long get() = if (endByte >= startByte) endByte - startByte + 1L else -1L
    val progress: Float
        get() = if (totalBytes > 0L) {
            (downloadedBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
        } else if (status == SegmentStatus.COMPLETED) 1f else 0f
}

internal class MutableSegmentState(
    val id: Long,
    val segmentIndex: Int,
    val startByte: Long,
    endByteInitial: Long,
    currentByteInitial: Long,
    statusInitial: SegmentStatus,
    val wasStolen: Boolean
) {
    val endByte = AtomicLong(endByteInitial)
    val currentByte = AtomicLong(currentByteInitial)
    val bytesSinceLastSample = AtomicLong(0L)
    val lastProgressAtMs = AtomicLong(System.currentTimeMillis())
    val lastSpeedBytesPerSec = AtomicLong(0L)
    val retryCount = AtomicInteger(0)
    val consecutiveStalls = AtomicInteger(0)
    val progressSinceRetryReset = AtomicLong(0L)
    val watchdogCancelled = AtomicBoolean(false)
    val newlyStolenNotified = AtomicBoolean(!wasStolen)
    val isHedged = AtomicBoolean(false)
    val activeCall = AtomicReference<Call?>(null)

    @Volatile
    var status: SegmentStatus = statusInitial
}

internal class SegmentCoordinator(
    private val task: DownloadTaskEntity,
    initialSegments: List<DownloadSegmentEntity>,
    private val repository: DownloadRepository,
    private val workStealingEnabled: Boolean,
    val maxWorkers: AtomicInteger,
    val workStealCounter: AtomicInteger
) {
    private val mutex = Mutex()
    private val segments = java.util.concurrent.CopyOnWriteArrayList<MutableSegmentState>(
        initialSegments.map {
            MutableSegmentState(
                id = it.id,
                segmentIndex = it.segmentIndex,
                startByte = it.startByte,
                endByteInitial = it.endByte,
                currentByteInitial = it.currentByte,
                statusInitial = it.statusEnum,
                wasStolen = it.wasStolen
            )
        }
    )

    val activeDurationMs = AtomicLong(task.activeDurationMs)
    val peakSpeedBytesPerSec = AtomicLong(task.peakSpeedBytesPerSec)
    val currentSpeedBytesPerSec = AtomicLong(0L)
    val currentWriteBufferBytes = AtomicInteger(64 * 1024)
    val stallRecoveryCount = AtomicInteger(0)
    val hedgeCount = AtomicInteger(0)
    val hasReceivedData = AtomicBoolean(false)
    val rampFrozen = AtomicBoolean(false)
    val safeSwitchTripped = AtomicBoolean(false)
    val forceHttp2Client = AtomicBoolean(false)
    val forceUnrangedSingleLane = AtomicBoolean(false)
    val unlockedWorkers = AtomicInteger(
        if (task.laneModeEnum == LaneMode.GRADUAL_STEP) 1 else maxWorkers.get().coerceAtLeast(1)
    )

    /**
     * Immediately aborts every in-flight OkHttp Call across all lanes without waiting for a mutex,
     * so Pause / Delete unblocks blocking socket reads in milliseconds.
     */
    fun cancelAllActiveCalls() {
        for (seg in segments) {
            runCatching { seg.activeCall.getAndSet(null)?.cancel() }
        }
    }

    @Volatile
    var needsSingleStreamRestart: Boolean = false

    @Volatile
    var linkExpiredStatusCode: Int? = null

    @Volatile
    var lastError: String? = null

    suspend fun claimOrStealNextSegment(thiefSpeedBytesPerSec: Long = 0L): MutableSegmentState? = mutex.withLock {
        val pending = segments.firstOrNull { it.status == SegmentStatus.PENDING }
        if (pending != null) {
            pending.status = SegmentStatus.ACTIVE
            pending.lastProgressAtMs.set(System.currentTimeMillis())
            return@withLock pending
        }

        if (!workStealingEnabled) return@withLock null
        val victim = segments
            .filter { it.status == SegmentStatus.ACTIVE && it.endByte.get() > 0L }
            .maxByOrNull { it.endByte.get() - it.currentByte.get() }
            ?: return@withLock null

        val victimCur = victim.currentByte.get()
        val victimEnd = victim.endByte.get()
        val remaining = victimEnd - victimCur + 1L
        val isGradualInitialSpawn = task.laneModeEnum == LaneMode.GRADUAL_STEP &&
            segments.size < maxWorkers.get()
        val minSplitThreshold = if (isGradualInitialSpawn) {
            256L * 1024L
        } else {
            SegmentPlanner.computeMinStealSplitBytes(
                totalBytes = task.totalBytes,
                currentSpeedBytesPerSec = currentSpeedBytesPerSec.get()
            )
        }
        if (remaining < minSplitThreshold) return@withLock null

        // Speed-weighted proportional splitting: if the finishing lane is faster than the victim,
        // it steals a proportionally larger tail (up to 75%) so both finish simultaneously.
        val victimSpeed = victim.lastSpeedBytesPerSec.get()
        val victimKeepFraction = if (thiefSpeedBytesPerSec > 64_000L && victimSpeed > 16_000L) {
            (victimSpeed.toDouble() / (victimSpeed + thiefSpeedBytesPerSec).toDouble())
                .coerceIn(0.25, 0.75)
        } else {
            0.5
        }
        val victimKeepBytes = (remaining * victimKeepFraction).toLong().coerceIn(64L * 1024L, remaining - 64L * 1024L)
        val splitPoint = victimCur + victimKeepBytes
        if (splitPoint <= victimCur || splitPoint >= victimEnd) return@withLock null

        victim.endByte.set(splitPoint)
        repository.updateSegmentEndByte(victim.id, splitPoint)

        val nextIndex = (segments.maxOfOrNull { it.segmentIndex } ?: -1) + 1
        val stolenEntity = DownloadSegmentEntity(
            taskId = task.id,
            segmentIndex = nextIndex,
            startByte = splitPoint + 1L,
            endByte = victimEnd,
            currentByte = splitPoint + 1L,
            status = SegmentStatus.ACTIVE.name,
            wasStolen = true
        )
        val newId = repository.insertSegment(stolenEntity)
        workStealCounter.incrementAndGet()

        val stolenState = MutableSegmentState(
            id = newId,
            segmentIndex = nextIndex,
            startByte = splitPoint + 1L,
            endByteInitial = victimEnd,
            currentByteInitial = splitPoint + 1L,
            statusInitial = SegmentStatus.ACTIVE,
            wasStolen = true
        )
        segments.add(stolenState)
        stolenState
    }

    /**
     * Finds active lanes that have stopped delivering bytes beyond [stallThresholdMs]
     * and returns them so the watchdog can cancel and recycle their sockets.
     */
    suspend fun findStalledActiveSegments(nowMs: Long, stallThresholdMs: Long): List<MutableSegmentState> =
        mutex.withLock {
            segments.filter { seg ->
                seg.status == SegmentStatus.ACTIVE &&
                    (nowMs - seg.lastProgressAtMs.get()) >= stallThresholdMs &&
                    seg.activeCall.get() != null
            }
        }

    /**
     * Identifies a slow final tail segment eligible for speculative tail hedging
     * (last remaining active span under 2 MB moving slowly or stuck near 99%).
     */
    suspend fun findSlowTailCandidate(nowMs: Long, avgTaskSpeed: Long): MutableSegmentState? =
        mutex.withLock {
            val unfinished = segments.filter { it.status != SegmentStatus.COMPLETED }
            if (unfinished.size != 1) return@withLock null
            val tail = unfinished.first()
            if (tail.status != SegmentStatus.ACTIVE || tail.isHedged.get()) return@withLock null
            val end = tail.endByte.get()
            if (end <= 0L) return@withLock null
            val remaining = end - tail.currentByte.get() + 1L
            if (remaining !in 32_768L..(2L * 1024L * 1024L)) return@withLock null

            val stalledMs = nowMs - tail.lastProgressAtMs.get()
            val tailSpeed = tail.lastSpeedBytesPerSec.get()
            val isVerySlow = avgTaskSpeed > 128_000L && tailSpeed < (avgTaskSpeed / 5L) && stalledMs > 2_500L
            if (stalledMs >= 6_000L || isVerySlow) tail else null
        }

    suspend fun releaseSegment(segment: MutableSegmentState, newStatus: SegmentStatus) = mutex.withLock {
        segment.activeCall.set(null)
        segment.status = newStatus
        repository.updateSegmentCheckpoint(segment.id, segment.currentByte.get(), newStatus.name)
    }

    suspend fun markSegmentCompleted(segment: MutableSegmentState) = mutex.withLock {
        segment.activeCall.set(null)
        segment.status = SegmentStatus.COMPLETED
        repository.updateSegmentCheckpoint(segment.id, segment.currentByte.get(), SegmentStatus.COMPLETED.name)
    }

    suspend fun flushCheckpointsToDb(markActiveAsPaused: Boolean) = mutex.withLock {
        var total = 0L
        var active = 0
        for (seg in segments) {
            if (markActiveAsPaused && seg.status == SegmentStatus.ACTIVE) {
                seg.status = SegmentStatus.PAUSED
            }
            if (seg.status == SegmentStatus.ACTIVE) active++
            val cur = seg.currentByte.get()
            total += (cur - seg.startByte).coerceAtLeast(0L)
            repository.updateSegmentCheckpoint(seg.id, cur, seg.status.name)
        }
        repository.updateTaskProgress(
            taskId = task.id,
            downloadedBytes = total,
            activeConnections = active,
            workStealCount = workStealCounter.get(),
            activeDurationMs = activeDurationMs.get(),
            peakSpeed = peakSpeedBytesPerSec.get()
        )
    }

    suspend fun snapshotSegments(elapsedMs: Long, nowMs: Long): List<LiveSegmentSnapshot> = mutex.withLock {
        segments.sortedBy { it.startByte }.map { seg ->
            val delta = seg.bytesSinceLastSample.getAndSet(0L)
            val speed = if (elapsedMs > 0L) (delta * 1000L) / elapsedMs else 0L
            seg.lastSpeedBytesPerSec.set(speed)
            val stalled = seg.status == SegmentStatus.ACTIVE && (nowMs - seg.lastProgressAtMs.get()) >= 5_000L
            LiveSegmentSnapshot(
                segmentId = seg.id,
                segmentIndex = seg.segmentIndex,
                startByte = seg.startByte,
                endByte = seg.endByte.get(),
                currentByte = seg.currentByte.get(),
                speedBytesPerSec = speed,
                status = seg.status,
                wasStolen = seg.wasStolen,
                isHedged = seg.isHedged.get(),
                isStalled = stalled
            )
        }
    }

    suspend fun totalDownloadedBytes(): Long = mutex.withLock {
        segments.sumOf { (it.currentByte.get() - it.startByte).coerceAtLeast(0L) }
    }

    suspend fun isAllComplete(): Boolean = mutex.withLock {
        segments.isNotEmpty() && segments.all { it.status == SegmentStatus.COMPLETED }
    }

    suspend fun hasSplittableWork(): Boolean = mutex.withLock {
        if (segments.any { it.status == SegmentStatus.PENDING }) return@withLock true
        if (!workStealingEnabled) return@withLock false
        val largestRemaining = segments
            .filter { it.status == SegmentStatus.ACTIVE && it.endByte.get() > 0L }
            .maxOfOrNull { it.endByte.get() - it.currentByte.get() + 1L }
            ?: 0L
        largestRemaining >= 512L * 1024L
    }

    suspend fun segmentCount(): Int = mutex.withLock { segments.size }
}
