package com.example.engine

import android.content.Context
import com.example.data.model.ChecksumStatus
import com.example.data.model.DownloadSegmentEntity
import com.example.data.model.DownloadStatus
import com.example.data.model.DownloadTaskEntity
import com.example.data.model.Formatters
import com.example.data.model.SegmentStatus
import com.example.data.prefs.AppPreferences
import com.example.data.prefs.PreferencesRepository
import com.example.data.repository.DownloadRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URI
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

data class TaskTelemetry(
    val taskId: Long,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val speedBytesPerSec: Long = 0L,
    val smoothedSpeedBytesPerSec: Long = 0L,
    val peakSpeedBytesPerSec: Long = 0L,
    val remainingSeconds: Long = -1L,
    val activeDurationMs: Long = 0L,
    val activeWorkers: Int = 0,
    val workStealCount: Int = 0,
    val writeBufferBytes: Int = 64 * 1024,
    val stallRecoveries: Int = 0,
    val hedgedCompletions: Int = 0,
    val activeSourceHost: String = "",
    val speedHistory: List<Long> = emptyList(),
    val liveSegments: List<LiveSegmentSnapshot> = emptyList()
)

sealed interface EngineEvent {
    data class HostThrottled(val host: String, val newCap: Int, val statusCode: Int, val retryAfterSec: Long = 0L) : EngineEvent
    data class HostRecovered(val host: String, val newCap: Int) : EngineEvent
    data class WorkStolen(val taskId: Long, val newSegmentIndex: Int) : EngineEvent
    data class MirrorSwitched(val fileName: String, val newHost: String) : EngineEvent
    data class LinkExpired(val taskId: Long, val fileName: String, val statusCode: Int) : EngineEvent
    data class ResumeInvalidated(val fileName: String) : EngineEvent
    data class ChecksumMismatch(val fileName: String) : EngineEvent
    data class DownloadCompleted(val taskId: Long, val fileName: String, val checksumStatus: ChecksumStatus) : EngineEvent
    data class DownloadFailed(val taskId: Long, val fileName: String, val reason: String) : EngineEvent
    data class InfoNotice(val message: String) : EngineEvent
}

class SlipstreamEngine(
    private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val multiSocketClient: OkHttpClient,
    private val probeClient: HttpProbeClient,
    private val repository: DownloadRepository,
    private val hostLimitsGuard: HostLimitsGuard,
    private val preferencesRepository: PreferencesRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<Long, Job>()
    private val activeHostsByTask = ConcurrentHashMap<Long, String>()
    private val schedulerMutex = Mutex()
    private val bandwidthLimiter = BandwidthLimiter()

    val networkPowerMonitor = NetworkPowerMonitor(
        context = context,
        onEnvironmentChanged = { env ->
            scope.launch { handleEnvironmentTransition(env) }
        },
        onNetworkHandoff = {
            evictAllConnections()
        }
    )

    fun evictAllConnections() {
        runCatching { okHttpClient.connectionPool.evictAll() }
        runCatching { multiSocketClient.connectionPool.evictAll() }
    }

    private val _telemetry = MutableStateFlow<Map<Long, TaskTelemetry>>(emptyMap())
    val telemetry: StateFlow<Map<Long, TaskTelemetry>> = _telemetry.asStateFlow()

    private val _events = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 48)
    val events: SharedFlow<EngineEvent> = _events.asSharedFlow()

    val activeTaskCount: Int get() = activeJobs.size

    init {
        scope.launch {
            preferencesRepository.preferencesFlow.collect { prefs ->
                bandwidthLimiter.updateLimitKBps(prefs.speedLimitKBps)
                evaluateActiveEnvironment(prefs)
            }
        }
        // Periodic schedule & charging re-check every 60s
        scope.launch {
            while (isActive) {
                delay(60_000L)
                val prefs = preferencesRepository.preferencesFlow.first()
                networkPowerMonitor.refresh()
                evaluateActiveEnvironment(prefs)
            }
        }
    }

    fun startOrResume(taskId: Long) {
        scope.launch {
            val task = repository.getTaskById(taskId) ?: return@launch
            if (activeJobs.containsKey(taskId)) return@launch
            val prefs = preferencesRepository.preferencesFlow.first()
            val blocked = networkPowerMonitor.evaluateBlockingReason(prefs)
            if (blocked != null) {
                repository.updateTaskStatus(
                    taskId = taskId,
                    status = DownloadStatus.PAUSED.name,
                    errorMessage = blocked,
                    activeConnections = 0,
                    autoPausedReason = blocked
                )
                _events.tryEmit(EngineEvent.InfoNotice("${task.fileName}: $blocked"))
                return@launch
            }
            if (activeJobs.size >= prefs.maxConcurrentDownloads) {
                repository.updateTaskStatus(
                    taskId = taskId,
                    status = DownloadStatus.QUEUED.name,
                    errorMessage = null,
                    activeConnections = 0,
                    autoPausedReason = null
                )
                pumpQueue()
            } else {
                launchTaskJob(taskId, task.host)
            }
        }
    }

    fun enqueueAndSchedule(taskId: Long) {
        scope.launch {
            repository.updateTaskStatus(
                taskId = taskId,
                status = DownloadStatus.QUEUED.name,
                errorMessage = null,
                activeConnections = 0,
                autoPausedReason = null
            )
            pumpQueue()
        }
    }

    fun pause(taskId: Long, autoReason: String? = null) {
        scope.launch {
            activeJobs.remove(taskId)?.cancel()
            activeHostsByTask.remove(taskId)
            val task = repository.getTaskById(taskId) ?: return@launch
            if (task.statusEnum in setOf(
                    DownloadStatus.DOWNLOADING,
                    DownloadStatus.QUEUED,
                    DownloadStatus.PROBING
                )
            ) {
                repository.updateTaskStatus(
                    taskId = taskId,
                    status = DownloadStatus.PAUSED.name,
                    errorMessage = autoReason,
                    activeConnections = 0,
                    autoPausedReason = autoReason
                )
            }
            _telemetry.update { it - taskId }
            DownloadForegroundService.syncServiceState(context, activeJobs.size)
            if (autoReason == null) {
                pumpQueue()
            }
        }
    }

    fun pauseAll() {
        val ids = activeJobs.keys.toList()
        ids.forEach { pause(it) }
    }

    fun refreshUrlAndResume(taskId: Long, newUrl: String) {
        scope.launch {
            val trimmed = newUrl.trim()
            if (!trimmed.startsWith("http://", ignoreCase = true) &&
                !trimmed.startsWith("https://", ignoreCase = true)
            ) {
                _events.tryEmit(EngineEvent.InfoNotice("Refreshed URL must start with http:// or https://"))
                return@launch
            }
            val newHost = runCatching { URI(trimmed).host.orEmpty() }.getOrDefault("unknown")
            repository.refreshTaskUrl(taskId, trimmed, newHost)
            repository.updateTaskStatus(taskId, DownloadStatus.QUEUED.name, errorMessage = null, activeConnections = 0)
            _events.tryEmit(EngineEvent.InfoNotice("Updated URL for task — resuming from saved checkpoints"))
            pumpQueue()
        }
    }

    fun deleteTask(taskId: Long, deleteLocalFile: Boolean = false) {
        scope.launch {
            activeJobs.remove(taskId)?.cancel()
            activeHostsByTask.remove(taskId)
            val task = repository.getTaskById(taskId)
            if (deleteLocalFile && task != null) {
                if (task.stagingPath.isNotBlank()) {
                    runCatching { File(task.stagingPath).delete() }
                }
                if (!task.exportedUri.isNullOrBlank()) {
                    StorageExporter.deleteExportedFile(context, task.exportedUri)
                }
            }
            repository.deleteTaskById(taskId)
            _telemetry.update { it - taskId }
            DownloadForegroundService.syncServiceState(context, activeJobs.size)
            pumpQueue()
        }
    }

    /**
     * Per-host fairness + priority queue scheduler.
     */
    suspend fun pumpQueue() = schedulerMutex.withLock {
        val prefs = preferencesRepository.preferencesFlow.first()
        val blocked = networkPowerMonitor.evaluateBlockingReason(prefs)
        if (blocked != null) return@withLock

        val availableSlots = (prefs.maxConcurrentDownloads - activeJobs.size).coerceAtLeast(0)
        if (availableSlots <= 0) return@withLock

        val queued = repository.getQueuedTasksOrdered().filterNot { activeJobs.containsKey(it.id) }
        if (queued.isEmpty()) return@withLock

        val busyHosts = activeHostsByTask.values.toMutableSet()
        val selected = mutableListOf<DownloadTaskEntity>()

        if (prefs.perHostFairnessEnabled) {
            // Pass 1: Prefer highest-priority tasks on hosts that are NOT currently active
            for (candidate in queued) {
                if (selected.size >= availableSlots) break
                if (candidate.host !in busyHosts) {
                    selected.add(candidate)
                    busyHosts.add(candidate.host)
                }
            }
        }
        // Pass 2: Fill any remaining slots with highest-priority remaining queued tasks
        for (candidate in queued) {
            if (selected.size >= availableSlots) break
            if (selected.none { it.id == candidate.id }) {
                selected.add(candidate)
            }
        }

        selected.forEach { task ->
            launchTaskJob(task.id, task.host)
        }
    }

    private fun launchTaskJob(taskId: Long, host: String) {
        if (activeJobs.containsKey(taskId)) return
        activeHostsByTask[taskId] = host
        val job = scope.launch {
            try {
                runDownloadTask(taskId)
            } finally {
                activeJobs.remove(taskId)
                activeHostsByTask.remove(taskId)
                _telemetry.update { it - taskId }
                DownloadForegroundService.syncServiceState(context, activeJobs.size)
                pumpQueue()
            }
        }
        activeJobs[taskId] = job
        DownloadForegroundService.startService(context)
    }

    private suspend fun handleEnvironmentTransition(env: DeviceEnvironmentState) {
        val prefs = preferencesRepository.preferencesFlow.first()
        evaluateActiveEnvironment(prefs)
    }

    private suspend fun evaluateActiveEnvironment(prefs: AppPreferences) {
        val blocked = networkPowerMonitor.evaluateBlockingReason(prefs)
        if (blocked != null) {
            val runningIds = activeJobs.keys.toList()
            if (runningIds.isNotEmpty()) {
                runningIds.forEach { pause(it, autoReason = blocked) }
                _events.tryEmit(EngineEvent.InfoNotice("Auto-paused ${runningIds.size} transfer(s): $blocked"))
            }
        } else {
            val autoPaused = repository.getAutoPausedTasks()
            if (autoPaused.isNotEmpty()) {
                autoPaused.forEach { task ->
                    repository.updateTaskStatus(
                        taskId = task.id,
                        status = DownloadStatus.QUEUED.name,
                        errorMessage = null,
                        activeConnections = 0,
                        autoPausedReason = null
                    )
                }
                _events.tryEmit(EngineEvent.InfoNotice("Conditions restored — resuming ${autoPaused.size} transfer(s)"))
                pumpQueue()
            } else {
                pumpQueue()
            }
        }
    }

    private suspend fun runDownloadTask(taskId: Long) {
        val prefs = preferencesRepository.preferencesFlow.first()
        var task = repository.getTaskById(taskId) ?: return

        val blocked = networkPowerMonitor.evaluateBlockingReason(prefs)
        if (blocked != null) {
            repository.updateTaskStatus(
                taskId = taskId,
                status = DownloadStatus.PAUSED.name,
                errorMessage = blocked,
                activeConnections = 0,
                autoPausedReason = blocked
            )
            return
        }

        val stagingFile = if (task.stagingPath.isNotBlank()) {
            File(task.stagingPath).also { it.parentFile?.mkdirs() }
        } else {
            StorageExporter.createStagingFile(context, task.fileName).also { created ->
                task = task.copy(stagingPath = created.absolutePath)
                repository.updateTask(task)
            }
        }

        // Pre-flight storage space guard
        val existingFileBytes = if (stagingFile.exists()) stagingFile.length() else 0L
        val storageCheck = StorageGuard.checkPreflightSpace(context, task.totalBytes, existingFileBytes)
        if (!storageCheck.hasEnoughSpace) {
            val err = "Insufficient storage: need ${Formatters.formatBytes(storageCheck.requiredWithHeadroomBytes)}, only ${Formatters.formatBytes(storageCheck.availableBytes)} free"
            repository.updateTaskStatus(taskId, DownloadStatus.FAILED.name, errorMessage = err, activeConnections = 0)
            _events.tryEmit(EngineEvent.DownloadFailed(taskId, task.fileName, err))
            return
        }

        // Size-aware segment planning + learned HostLimits cap
        val hostCap = hostLimitsGuard.getEffectiveConnections(task.host, task.requestedConnections)
        val effectiveConnections = SegmentPlanner.computeOptimalLanes(
            totalBytes = task.totalBytes,
            requestedConnections = hostCap,
            supportsRanges = task.supportsRanges
        )

        var segments = repository.getSegmentsForTask(taskId)
        val existingFileValid = stagingFile.exists() && segments.isNotEmpty()
        if (!existingFileValid) {
            repository.deleteSegmentsForTask(taskId)
            segments = createInitialSegments(task, effectiveConnections)
            val ids = repository.insertSegments(segments)
            segments = segments.mapIndexed { idx, seg -> seg.copy(id = ids[idx]) }
        } else {
            segments = segments.map { seg ->
                if (!seg.isComplete && seg.statusEnum != SegmentStatus.COMPLETED) {
                    seg.copy(status = SegmentStatus.PENDING.name)
                } else seg
            }
        }

        repository.updateTaskStatus(
            taskId = taskId,
            status = DownloadStatus.DOWNLOADING.name,
            errorMessage = null,
            activeConnections = effectiveConnections,
            autoPausedReason = null
        )

        val raf = RandomAccessFile(stagingFile, "rw")
        var didPreAllocate = task.preAllocated
        if (task.totalBytes > 0L && raf.length() != task.totalBytes) {
            raf.setLength(task.totalBytes)
            didPreAllocate = true
        }
        if (didPreAllocate && !task.preAllocated) {
            task = task.copy(preAllocated = true)
            repository.updateTask(task)
        }

        val activeSourceRef = AtomicReference(task.activeSourceUrl?.takeIf { it.isNotBlank() } ?: task.url)
        val coordinator = SegmentCoordinator(
            task = task,
            initialSegments = segments,
            repository = repository,
            workStealingEnabled = prefs.workStealingEnabled && task.supportsRanges && task.totalBytes > 0L,
            maxWorkers = AtomicInteger(effectiveConnections),
            workStealCounter = AtomicInteger(task.workStealCount)
        )

        try {
            raf.use { randomAccess ->
                val channel = randomAccess.channel
                runWorkersAndTelemetry(task, coordinator, channel, effectiveConnections, prefs, activeSourceRef)
            }

            if (coordinator.linkExpiredStatusCode != null) {
                val code = coordinator.linkExpiredStatusCode ?: 403
                val msg = "Link expired (HTTP $code) — tap Refresh URL to resume from exact checkpoint"
                coordinator.flushCheckpointsToDb(markActiveAsPaused = true)
                repository.updateTaskStatus(taskId, DownloadStatus.EXPIRED.name, errorMessage = msg, activeConnections = 0)
                _events.tryEmit(EngineEvent.LinkExpired(taskId, task.fileName, code))
                return
            }

            if (coordinator.needsSingleStreamRestart) {
                _events.tryEmit(EngineEvent.ResumeInvalidated(task.fileName))
                repository.deleteSegmentsForTask(taskId)
                val singleSeg = DownloadSegmentEntity(
                    taskId = taskId,
                    segmentIndex = 0,
                    startByte = 0L,
                    endByte = if (task.totalBytes > 0L) task.totalBytes - 1L else -1L,
                    currentByte = 0L,
                    status = SegmentStatus.PENDING.name
                )
                val newId = repository.insertSegment(singleSeg)
                val updatedTask = task.copy(supportsRanges = false, requestedConnections = 1, downloadedBytes = 0L)
                repository.updateTask(updatedTask)
                RandomAccessFile(stagingFile, "rw").use { freshRaf ->
                    freshRaf.setLength(0L)
                    val fallbackCoord = SegmentCoordinator(
                        task = updatedTask,
                        initialSegments = listOf(singleSeg.copy(id = newId)),
                        repository = repository,
                        workStealingEnabled = false,
                        maxWorkers = AtomicInteger(1),
                        workStealCounter = AtomicInteger(0)
                    )
                    runWorkersAndTelemetry(updatedTask, fallbackCoord, freshRaf.channel, 1, prefs, activeSourceRef)
                    if (!fallbackCoord.isAllComplete()) {
                        throw IOException(fallbackCoord.lastError ?: "Restarted transfer failed")
                    }
                    coordinator.activeDurationMs.set(fallbackCoord.activeDurationMs.get())
                }
            }

            if (coordinator.isAllComplete() || coordinator.needsSingleStreamRestart) {
                repository.updateTaskStatus(taskId, DownloadStatus.FINALIZING.name, activeConnections = 0)
                val finalSize = stagingFile.length().coerceAtLeast(coordinator.totalDownloadedBytes())

                // End-to-end SHA-256 & MD5 checksum verification before publishing
                val shouldComputeChecksum = prefs.autoChecksumEnabled ||
                    !task.expectedChecksum.isNullOrBlank() ||
                    !task.serverDigestHeader.isNullOrBlank()
                val checksumReport = if (shouldComputeChecksum) {
                    ChecksumVerifier.computeAndVerify(
                        file = stagingFile,
                        expectedChecksum = task.expectedChecksum,
                        serverDigestHeader = task.serverDigestHeader
                    )
                } else null

                if (checksumReport?.status == ChecksumStatus.MISMATCH) {
                    _events.tryEmit(EngineEvent.ChecksumMismatch(task.fileName))
                }

                val exportedUri = StorageExporter.publishCompletedFile(
                    context = context,
                    stagingFile = stagingFile,
                    fileName = task.fileName,
                    mimeType = task.mimeType
                )
                val finalStatus = checksumReport?.status ?: ChecksumStatus.NONE
                repository.markTaskCompleted(
                    taskId = taskId,
                    finalSize = finalSize,
                    activeDurationMs = coordinator.activeDurationMs.get(),
                    exportedUri = exportedUri,
                    sha256 = checksumReport?.sha256,
                    md5 = checksumReport?.md5,
                    checksumStatus = finalStatus.name
                )

                // Automatic host-limit recovery on clean completion
                val recoveredHost = hostLimitsGuard.recordHealthyCompletion(
                    host = task.host,
                    autoRecoverEnabled = prefs.autoRecoverHostLimits
                )
                if (recoveredHost != null && recoveredHost.consecutiveHealthyRuns == 0) {
                    _events.tryEmit(EngineEvent.HostRecovered(task.host, recoveredHost.maxAllowedConnections))
                }

                networkPowerMonitor.refresh()
                _events.tryEmit(EngineEvent.DownloadCompleted(taskId, task.fileName, finalStatus))
            } else {
                val errMsg = coordinator.lastError ?: "Transfer interrupted before completion"
                repository.updateTaskStatus(taskId, DownloadStatus.FAILED.name, errorMessage = errMsg, activeConnections = 0)
                _events.tryEmit(EngineEvent.DownloadFailed(taskId, task.fileName, errMsg))
            }
        } catch (ce: CancellationException) {
            coordinator.flushCheckpointsToDb(markActiveAsPaused = true)
            throw ce
        } catch (e: Exception) {
            coordinator.flushCheckpointsToDb(markActiveAsPaused = false)
            val msg = e.message ?: "Network error"
            repository.updateTaskStatus(taskId, DownloadStatus.FAILED.name, errorMessage = msg, activeConnections = 0)
            _events.tryEmit(EngineEvent.DownloadFailed(taskId, task.fileName, msg))
        }
    }

    private suspend fun runWorkersAndTelemetry(
        task: DownloadTaskEntity,
        coordinator: SegmentCoordinator,
        channel: FileChannel,
        workerSlots: Int,
        prefs: AppPreferences,
        activeSourceRef: AtomicReference<String>
    ) = coroutineScope {
        val activeWorkerCount = AtomicInteger(0)
        val baseActiveMs = coordinator.activeDurationMs.get()
        val sessionStartMs = System.currentTimeMillis()
        val mirrorCandidates = (listOf(task.url) + task.parsedMirrors()).distinct()
        val mirrorIndex = AtomicInteger(mirrorCandidates.indexOf(activeSourceRef.get()).coerceAtLeast(0))
        // Pinned final CDN URL after redirects so subsequent lanes/retries hit the same fast edge node
        val resolvedCdnUrlRef = AtomicReference<String?>(null)

        val telemetryJob = launch {
            var prevBytes = coordinator.totalDownloadedBytes()
            var prevTime = sessionStartMs
            var emaSpeed = 0L
            val history = ArrayDeque<Long>(48)
            var tick = 0

            while (isActive) {
                delay(400L)
                val now = System.currentTimeMillis()
                val currentBytes = coordinator.totalDownloadedBytes()
                val elapsedMs = (now - prevTime).coerceAtLeast(1L)
                val deltaBytes = (currentBytes - prevBytes).coerceAtLeast(0L)
                val speed = (deltaBytes * 1000L) / elapsedMs
                prevBytes = currentBytes
                prevTime = now

                emaSpeed = when {
                    emaSpeed == 0L -> speed
                    speed == 0L -> (emaSpeed * 0.75).toLong()
                    else -> (emaSpeed * 0.65 + speed * 0.35).toLong()
                }
                val effectiveSpeed = if (emaSpeed > 0L) emaSpeed else speed
                coordinator.currentSpeedBytesPerSec.set(effectiveSpeed)
                if (speed > coordinator.peakSpeedBytesPerSec.get()) {
                    coordinator.peakSpeedBytesPerSec.set(speed)
                }

                val totalActiveMs = baseActiveMs + (now - sessionStartMs).coerceAtLeast(0L)
                coordinator.activeDurationMs.set(totalActiveMs)

                val remainingSec = if (task.totalBytes > 0L && effectiveSpeed > 0L) {
                    (task.totalBytes - currentBytes).coerceAtLeast(0L) / effectiveSpeed
                } else -1L

                if (history.size >= 48) history.removeFirst()
                history.addLast(speed)

                val snapshots = coordinator.snapshotSegments(elapsedMs, now)
                val currentSourceHost = runCatching { URI(resolvedCdnUrlRef.get() ?: activeSourceRef.get()).host }.getOrNull() ?: task.host
                _telemetry.update { map ->
                    map + (task.id to TaskTelemetry(
                        taskId = task.id,
                        downloadedBytes = currentBytes,
                        totalBytes = task.totalBytes,
                        speedBytesPerSec = speed,
                        smoothedSpeedBytesPerSec = effectiveSpeed,
                        peakSpeedBytesPerSec = coordinator.peakSpeedBytesPerSec.get(),
                        remainingSeconds = remainingSec,
                        activeDurationMs = totalActiveMs,
                        activeWorkers = activeWorkerCount.get(),
                        workStealCount = coordinator.workStealCounter.get(),
                        writeBufferBytes = coordinator.currentWriteBufferBytes.get(),
                        stallRecoveries = coordinator.stallRecoveryCount.get(),
                        hedgedCompletions = coordinator.hedgeCount.get(),
                        activeSourceHost = currentSourceHost,
                        speedHistory = history.toList(),
                        liveSegments = snapshots
                    ))
                }

                tick++
                if (tick % 3 == 0) {
                    coordinator.flushCheckpointsToDb(markActiveAsPaused = false)
                }
            }
        }

        // Stalled-Lane Watchdog + 99% Tail Hedging coroutine
        val watchdogJob = if (prefs.stalledWatchdogEnabled) {
            launch {
                while (isActive) {
                    delay(2_000L)
                    val now = System.currentTimeMillis()

                    // 1. Recycle zombie stalled lanes (>12s with 0 bytes) without burning real failure retries
                    val stalledLanes = coordinator.findStalledActiveSegments(now, STALL_TIMEOUT_MS)
                    for (stalled in stalledLanes) {
                        stalled.watchdogCancelled.set(true)
                        stalled.activeCall.getAndSet(null)?.cancel()
                        coordinator.stallRecoveryCount.incrementAndGet()
                    }

                    // 2. Speculative 99% tail hedging for the last lagging segment
                    if (task.supportsRanges && task.totalBytes > 0L) {
                        val tailCandidate = coordinator.findSlowTailCandidate(now, coordinator.currentSpeedBytesPerSec.get())
                        if (tailCandidate != null && tailCandidate.isHedged.compareAndSet(false, true)) {
                            launch {
                                executeHedgedTailTransfer(
                                    task = task,
                                    sourceUrl = resolvedCdnUrlRef.get() ?: activeSourceRef.get(),
                                    segment = tailCandidate,
                                    coordinator = coordinator,
                                    channel = channel,
                                    prefs = prefs
                                )
                            }
                        }
                    }
                }
            }
        } else null

        try {
            val aimdLastSpeed = java.util.concurrent.atomic.AtomicLong(0L)
            val aimdPlateauCount = AtomicInteger(0)
            val workers = List(workerSlots) { workerIdx ->
                launch {
                    // Gradual lane ramp-up with optional throughput-guided AIMD plateau detection
                    if (prefs.gradualRampUpEnabled && workerIdx >= 2) {
                        delay((workerIdx - 1) * RAMP_UP_STEP_MS)
                        if (prefs.adaptiveLaneAimd && workerIdx >= 4) {
                            val currentSpeed = coordinator.currentSpeedBytesPerSec.get()
                            val prevSpeed = aimdLastSpeed.getAndSet(currentSpeed)
                            if (prevSpeed >= AIMD_MIN_SPEED_BYTES && currentSpeed < (prevSpeed * 1.05).toLong()) {
                                val plateaus = aimdPlateauCount.incrementAndGet()
                                if (plateaus >= 2) {
                                    coordinator.maxWorkers.updateAndGet { cur -> minOf(cur, workerIdx) }
                                    return@launch
                                }
                            } else if (currentSpeed > prevSpeed) {
                                aimdPlateauCount.set(0)
                            }
                        }
                    }
                    workerLoop(
                        workerSlotIndex = workerIdx,
                        task = task,
                        coordinator = coordinator,
                        channel = channel,
                        activeWorkerCount = activeWorkerCount,
                        prefs = prefs,
                        mirrorCandidates = mirrorCandidates,
                        mirrorIndex = mirrorIndex,
                        activeSourceRef = activeSourceRef,
                        resolvedCdnUrlRef = resolvedCdnUrlRef
                    )
                }
            }
            workers.forEach { it.join() }
        } finally {
            watchdogJob?.cancel()
            telemetryJob.cancel()
            // Ensure OS page cache is committed to flash storage before checkpointing/finalizing
            runCatching { channel.force(false) }
            coordinator.activeDurationMs.set(
                baseActiveMs + (System.currentTimeMillis() - sessionStartMs).coerceAtLeast(0L)
            )
            coordinator.flushCheckpointsToDb(markActiveAsPaused = false)
        }
    }

    private suspend fun workerLoop(
        workerSlotIndex: Int,
        task: DownloadTaskEntity,
        coordinator: SegmentCoordinator,
        channel: FileChannel,
        activeWorkerCount: AtomicInteger,
        prefs: AppPreferences,
        mirrorCandidates: List<String>,
        mirrorIndex: AtomicInteger,
        activeSourceRef: AtomicReference<String>,
        resolvedCdnUrlRef: AtomicReference<String?>
    ) {
        val headers = task.parsedHeaders()
        while (true) {
            if (coordinator.needsSingleStreamRestart || coordinator.linkExpiredStatusCode != null) return
            if (workerSlotIndex >= coordinator.maxWorkers.get()) return

            val currentSourceUrl = resolvedCdnUrlRef.get() ?: activeSourceRef.get()
            val currentHost = runCatching { URI(currentSourceUrl).host }.getOrNull() ?: task.host
            val backoffMs = hostLimitsGuard.getBackoffDelayMs(currentHost)
            if (backoffMs > 0L) {
                delay(backoffMs.coerceAtMost(8_000L))
            }

            val segment = coordinator.claimOrStealNextSegment() ?: return
            if (segment.wasStolen && segment.newlyStolenNotified.compareAndSet(false, true)) {
                _events.tryEmit(EngineEvent.WorkStolen(task.id, segment.segmentIndex))
            }

            activeWorkerCount.incrementAndGet()
            try {
                executeSegmentTransfer(
                    task = task,
                    sourceUrl = currentSourceUrl,
                    customHeaders = headers,
                    segment = segment,
                    coordinator = coordinator,
                    channel = channel,
                    activeWorkerCount = activeWorkerCount,
                    prefs = prefs,
                    resolvedCdnUrlRef = resolvedCdnUrlRef
                )
            } catch (ce: CancellationException) {
                runCatching { channel.force(false) }
                coordinator.releaseSegment(segment, SegmentStatus.PAUSED)
                throw ce
            } catch (e: LinkExpiredException) {
                // If a pinned redirect CDN URL expired, retry once against the original source URL before failing
                if (resolvedCdnUrlRef.getAndSet(null) != null && currentSourceUrl != activeSourceRef.get()) {
                    coordinator.releaseSegment(segment, SegmentStatus.PENDING)
                    continue
                }
                val switched = trySwitchToNextMirror(task, mirrorCandidates, mirrorIndex, activeSourceRef, prefs)
                if (switched) {
                    resolvedCdnUrlRef.set(null)
                    coordinator.releaseSegment(segment, SegmentStatus.PENDING)
                } else {
                    coordinator.linkExpiredStatusCode = e.statusCode
                    coordinator.releaseSegment(segment, SegmentStatus.PAUSED)
                    return
                }
            } catch (e: ThrottleException) {
                val updatedLimit = hostLimitsGuard.recordThrottleEvent(
                    host = currentHost,
                    currentActiveWorkers = activeWorkerCount.get().coerceAtLeast(1),
                    statusCode = e.statusCode,
                    retryAfterHeader = e.retryAfterHeader
                )
                coordinator.maxWorkers.set(updatedLimit.maxAllowedConnections)
                coordinator.releaseSegment(segment, SegmentStatus.PENDING)
                _events.tryEmit(
                    EngineEvent.HostThrottled(
                        host = currentHost,
                        newCap = updatedLimit.maxAllowedConnections,
                        statusCode = e.statusCode,
                        retryAfterSec = updatedLimit.lastRetryAfterSec
                    )
                )
                // Attempt mirror failover if available on throttle
                if (trySwitchToNextMirror(task, mirrorCandidates, mirrorIndex, activeSourceRef, prefs)) {
                    resolvedCdnUrlRef.set(null)
                }

                if (workerSlotIndex >= updatedLimit.maxAllowedConnections) {
                    return
                }
                val baseWait = (updatedLimit.backoffUntil - System.currentTimeMillis()).coerceIn(1_000L, 20_000L)
                val jitteredWait = (baseWait * (0.85 + kotlin.random.Random.nextDouble() * 0.35)).toLong()
                delay(jitteredWait)
            } catch (e: IOException) {
                // Separate clean watchdog socket recycles from real failure retries
                val wasWatchdogRecycle = segment.watchdogCancelled.compareAndSet(true, false)
                if (wasWatchdogRecycle) {
                    val stalls = segment.consecutiveStalls.incrementAndGet()
                    if (stalls <= MAX_CONSECUTIVE_STALLS) {
                        coordinator.releaseSegment(segment, SegmentStatus.PENDING)
                        delay(RetryBackoff.computeJitteredDelayMs(stalls.coerceAtMost(3), baseMs = 500L, maxMs = 4_000L))
                        continue
                    }
                }

                val retries = segment.retryCount.incrementAndGet()
                val activeNow = activeWorkerCount.get()
                if (retries <= MAX_SEGMENT_RETRIES) {
                    if (retries >= 2) {
                        // Drop pinned CDN edge URL on repeated failures to re-resolve fresh edge
                        resolvedCdnUrlRef.set(null)
                    }
                    if (activeNow > 2 && retries >= 3) {
                        val limit = hostLimitsGuard.recordThrottleEvent(currentHost, activeNow, 0)
                        coordinator.maxWorkers.set(limit.maxAllowedConnections)
                        _events.tryEmit(EngineEvent.HostThrottled(currentHost, limit.maxAllowedConnections, 0))
                    }
                    if (retries >= 2) {
                        if (trySwitchToNextMirror(task, mirrorCandidates, mirrorIndex, activeSourceRef, prefs)) {
                            resolvedCdnUrlRef.set(null)
                        }
                    }
                    coordinator.releaseSegment(segment, SegmentStatus.PENDING)
                    delay(RetryBackoff.computeJitteredDelayMs(retries))
                } else {
                    coordinator.lastError = e.message ?: "Connection reset"
                    coordinator.releaseSegment(segment, SegmentStatus.FAILED)
                    return
                }
            } finally {
                activeWorkerCount.decrementAndGet()
            }
        }
    }

    private suspend fun trySwitchToNextMirror(
        task: DownloadTaskEntity,
        mirrors: List<String>,
        mirrorIndex: AtomicInteger,
        activeSourceRef: AtomicReference<String>,
        prefs: AppPreferences
    ): Boolean {
        if (mirrors.size <= 1) return false
        val nextIdx = (mirrorIndex.get() + 1) % mirrors.size
        val candidate = mirrors[nextIdx]
        if (candidate == activeSourceRef.get()) return false
        val compatible = probeClient.verifyMirrorCompatibility(
            mirrorUrl = candidate,
            expectedTotalBytes = task.totalBytes,
            customHeaders = task.parsedHeaders(),
            userAgent = prefs.userAgentProfile.headerValue
        )
        if (!compatible) return false
        mirrorIndex.set(nextIdx)
        activeSourceRef.set(candidate)
        repository.updateActiveSourceUrl(task.id, candidate)
        val newHost = runCatching { URI(candidate).host }.getOrNull() ?: candidate
        _events.tryEmit(EngineEvent.MirrorSwitched(task.fileName, newHost))
        return true
    }

    private suspend fun executeSegmentTransfer(
        task: DownloadTaskEntity,
        sourceUrl: String,
        customHeaders: Map<String, String>,
        segment: MutableSegmentState,
        coordinator: SegmentCoordinator,
        channel: FileChannel,
        activeWorkerCount: AtomicInteger,
        prefs: AppPreferences,
        resolvedCdnUrlRef: AtomicReference<String?>
    ) {
        val startOffset = segment.currentByte.get()
        val endOffset = segment.endByte.get()
        if (endOffset >= 0L && startOffset > endOffset) {
            coordinator.markSegmentCompleted(segment)
            return
        }

        val sourceHost = runCatching { URI(sourceUrl).host }.getOrNull() ?: task.host
        val isSameHost = sourceHost.equals(task.host, ignoreCase = true)
        val safeHeaders = if (isSameHost) {
            customHeaders
        } else {
            customHeaders.filterKeys { key ->
                !key.equals("Cookie", ignoreCase = true) &&
                    !key.equals("Authorization", ignoreCase = true)
            }
        }

        val reqBuilder = Request.Builder()
            .url(sourceUrl)
            .get()
            .header("Connection", "keep-alive")
        HttpProbeClient.applyStandardBrowserHeaders(
            builder = reqBuilder,
            defaultUserAgent = prefs.userAgentProfile.headerValue,
            customHeaders = safeHeaders
        )

        val isRangedRequest = task.supportsRanges && endOffset >= 0L
        if (isRangedRequest) {
            reqBuilder.header("Range", "bytes=$startOffset-$endOffset")
            val validator = task.eTag ?: task.lastModified
            if (!validator.isNullOrBlank() && sourceUrl == task.url) {
                reqBuilder.header("If-Range", validator)
            }
        }

        // Use dedicated HTTP/1.1 multi-socket client for parallel ranged lanes to eliminate H2 single-TCP HoL stalls
        val transferClient = if (prefs.multiSocketMode && isRangedRequest && coordinator.maxWorkers.get() > 1) {
            multiSocketClient
        } else {
            okHttpClient
        }

        val call = transferClient.newCall(reqBuilder.build())
        segment.watchdogCancelled.set(false)
        segment.activeCall.set(call)
        segment.lastProgressAtMs.set(System.currentTimeMillis())

        call.execute().use { response ->
            val code = response.code
            if (code == 429 || code == 503) {
                throw ThrottleException(code, response.header("Retry-After"))
            }
            if (code == 401 || code == 403 || code == 410) {
                throw LinkExpiredException(code)
            }
            if (!response.isSuccessful && code != 206) {
                throw IOException("HTTP $code ${response.message}")
            }

            // Pin resolved final CDN URL after redirects so sibling lanes hit the same edge node
            val finalResolvedUrl = response.request.url.toString()
            if (finalResolvedUrl.isNotBlank() && finalResolvedUrl != sourceUrl) {
                resolvedCdnUrlRef.compareAndSet(null, finalResolvedUrl)
            }

            // Capture HTTP/2 or HTTP/1.1 protocol if not previously probed
            if (task.protocol.isNullOrBlank()) {
                val proto = when (response.protocol) {
                    Protocol.HTTP_2 -> "HTTP/2"
                    Protocol.HTTP_1_1 -> "HTTP/1.1"
                    Protocol.QUIC -> "HTTP/3"
                    else -> response.protocol.toString().uppercase(Locale.US)
                }
                repository.updateTask(task.copy(protocol = proto))
            }

            if (isRangedRequest && code == 200 && (startOffset > 0L || coordinator.segmentCount() > 1)) {
                coordinator.needsSingleStreamRestart = true
                return
            }

            // Strict Content-Range validation on 206 responses to prevent shifted byte-offset corruption
            if (isRangedRequest && code == 206) {
                val contentRange = response.header("Content-Range")
                if (!ContentRangeValidator.isStartOffsetValid(contentRange, startOffset)) {
                    throw IOException("Server returned mismatched Content-Range ($contentRange) for offset $startOffset")
                }
            }

            val body = response.body ?: throw IOException("Empty response body")
            val input = body.byteStream()
            val readBuffer = ByteArray(IO_READ_CHUNK_SIZE)

            // Adaptive write batching buffer to minimize Android flash FileChannel write syscalls
            val batchSize = AdaptiveBufferSizer.recommendWriteBatchBytes(
                laneSpeedBytesPerSec = segment.lastSpeedBytesPerSec.get().coerceAtLeast(coordinator.currentSpeedBytesPerSec.get()),
                activeLanes = activeWorkerCount.get().coerceAtLeast(1),
                adaptiveEnabled = prefs.adaptiveBufferEnabled
            )
            coordinator.currentWriteBufferBytes.set(batchSize)
            val writeBatch = ByteArray(batchSize)
            var batchLen = 0
            var batchStartPos = startOffset

            fun flushWriteBatch() {
                if (batchLen <= 0) return
                val bb = ByteBuffer.wrap(writeBatch, 0, batchLen)
                var writeOffset = batchStartPos
                while (bb.hasRemaining()) {
                    val written = channel.write(bb, writeOffset)
                    writeOffset += written
                }
                segment.currentByte.addAndGet(batchLen.toLong())
                batchStartPos += batchLen
                batchLen = 0
            }

            try {
                while (true) {
                    if (!kotlinx.coroutines.currentCoroutineContext().isActive) {
                        flushWriteBatch()
                        throw CancellationException("Download paused or cancelled")
                    }
                    if (segment.status == SegmentStatus.COMPLETED) break

                    val currentLogicalPos = batchStartPos + batchLen
                    val dynamicEnd = segment.endByte.get()
                    if (dynamicEnd >= 0L && currentLogicalPos > dynamicEnd) {
                        flushWriteBatch()
                        break
                    }

                    val maxToRead = if (dynamicEnd >= 0L) {
                        minOf(readBuffer.size.toLong(), dynamicEnd - currentLogicalPos + 1L).toInt()
                    } else {
                        readBuffer.size
                    }
                    if (maxToRead <= 0) {
                        flushWriteBatch()
                        break
                    }

                    val bytesRead = input.read(readBuffer, 0, maxToRead)
                    if (bytesRead == -1) {
                        flushWriteBatch()
                        break
                    }

                    bandwidthLimiter.acquire(bytesRead)
                    segment.lastProgressAtMs.set(System.currentTimeMillis())

                    val latestEnd = segment.endByte.get()
                    val allowed = if (latestEnd >= 0L) {
                        minOf(bytesRead.toLong(), (latestEnd - currentLogicalPos + 1L).coerceAtLeast(0L)).toInt()
                    } else {
                        bytesRead
                    }

                    if (allowed > 0) {
                        segment.bytesSinceLastSample.addAndGet(allowed.toLong())
                        // Reset failure & stall counters once this lane makes solid forward progress (>= 1 MB)
                        val progressed = segment.progressSinceRetryReset.addAndGet(allowed.toLong())
                        if (progressed >= RETRY_RESET_PROGRESS_BYTES) {
                            segment.progressSinceRetryReset.set(0L)
                            segment.retryCount.set(0)
                            segment.consecutiveStalls.set(0)
                        }

                        var copied = 0
                        while (copied < allowed) {
                            val spaceLeft = writeBatch.size - batchLen
                            val toCopy = minOf(spaceLeft, allowed - copied)
                            System.arraycopy(readBuffer, copied, writeBatch, batchLen, toCopy)
                            batchLen += toCopy
                            copied += toCopy
                            if (batchLen >= writeBatch.size) {
                                flushWriteBatch()
                            }
                        }
                    }

                    if (latestEnd >= 0L && (batchStartPos + batchLen) > latestEnd) {
                        flushWriteBatch()
                        break
                    }
                }
            } finally {
                flushWriteBatch()
                segment.activeCall.set(null)
            }

            val finalEnd = segment.endByte.get()
            if (segment.status == SegmentStatus.COMPLETED || finalEnd < 0L || segment.currentByte.get() > finalEnd) {
                coordinator.markSegmentCompleted(segment)
            } else {
                throw IOException("Stream closed early at byte ${segment.currentByte.get()} / $finalEnd")
            }
        }
    }

    /**
     * 99% Tail Hedging: issues a fresh parallel range request for the remaining bytes
     * of a lagging final segment. If it finishes first, it writes directly to the FileChannel
     * and cancels the stalled primary socket.
     */
    private suspend fun executeHedgedTailTransfer(
        task: DownloadTaskEntity,
        sourceUrl: String,
        segment: MutableSegmentState,
        coordinator: SegmentCoordinator,
        channel: FileChannel,
        prefs: AppPreferences
    ) {
        val startOffset = segment.currentByte.get()
        val endOffset = segment.endByte.get()
        if (endOffset < startOffset || segment.status != SegmentStatus.ACTIVE) return

        runCatching {
            val sourceHost = runCatching { URI(sourceUrl).host }.getOrNull() ?: task.host
            val isSameHost = sourceHost.equals(task.host, ignoreCase = true)
            val safeHeaders = if (isSameHost) {
                task.parsedHeaders()
            } else {
                task.parsedHeaders().filterKeys { key ->
                    !key.equals("Cookie", ignoreCase = true) &&
                        !key.equals("Authorization", ignoreCase = true)
                }
            }
            val reqBuilder = Request.Builder()
                .url(sourceUrl)
                .get()
                .header("Range", "bytes=$startOffset-$endOffset")
            HttpProbeClient.applyStandardBrowserHeaders(
                builder = reqBuilder,
                defaultUserAgent = prefs.userAgentProfile.headerValue,
                customHeaders = safeHeaders
            )

            val client = if (prefs.multiSocketMode) multiSocketClient else okHttpClient
            client.newCall(reqBuilder.build()).execute().use { response ->
                if (response.code != 206) return
                if (!ContentRangeValidator.isStartOffsetValid(response.header("Content-Range"), startOffset)) return
                val bytes = response.body?.bytes() ?: return
                val expectedLen = (endOffset - startOffset + 1L).toInt()
                if (bytes.size < expectedLen || segment.status == SegmentStatus.COMPLETED) return

                val bb = ByteBuffer.wrap(bytes, 0, expectedLen)
                var writeOffset = startOffset
                while (bb.hasRemaining()) {
                    writeOffset += channel.write(bb, writeOffset)
                }
                val prev = segment.currentByte.getAndSet(endOffset + 1L)
                val added = ((endOffset + 1L) - prev).coerceAtLeast(0L)
                segment.bytesSinceLastSample.addAndGet(added)
                coordinator.hedgeCount.incrementAndGet()
                coordinator.markSegmentCompleted(segment)
                segment.activeCall.getAndSet(null)?.cancel()
            }
        }
    }

    private fun createInitialSegments(task: DownloadTaskEntity, count: Int): List<DownloadSegmentEntity> {
        if (!task.supportsRanges || task.totalBytes <= 0L || count <= 1) {
            return listOf(
                DownloadSegmentEntity(
                    taskId = task.id,
                    segmentIndex = 0,
                    startByte = 0L,
                    endByte = if (task.totalBytes > 0L) task.totalBytes - 1L else -1L,
                    currentByte = 0L,
                    status = SegmentStatus.PENDING.name
                )
            )
        }

        val chunkSize = task.totalBytes / count
        return List(count) { idx ->
            val start = idx * chunkSize
            val end = if (idx == count - 1) task.totalBytes - 1L else (start + chunkSize - 1L)
            DownloadSegmentEntity(
                taskId = task.id,
                segmentIndex = idx,
                startByte = start,
                endByte = end,
                currentByte = start,
                status = SegmentStatus.PENDING.name
            )
        }
    }

    private class ThrottleException(
        val statusCode: Int,
        val retryAfterHeader: String? = null
    ) : IOException("Server throttled with HTTP $statusCode")

    private class LinkExpiredException(val statusCode: Int) : IOException("Download link expired (HTTP $statusCode)")

    companion object {
        private const val IO_READ_CHUNK_SIZE = 32 * 1024
        private const val MAX_SEGMENT_RETRIES = 6
        private const val MAX_CONSECUTIVE_STALLS = 8
        private const val RETRY_RESET_PROGRESS_BYTES = 1024L * 1024L // Reset retries after 1 MB progress
        private const val RAMP_UP_STEP_MS = 350L
        private const val STALL_TIMEOUT_MS = 12_000L
        private const val AIMD_MIN_SPEED_BYTES = 512L * 1024L
    }
}
