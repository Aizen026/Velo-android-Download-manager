package com.example.engine

import android.content.Context
import com.example.data.model.ChecksumStatus
import com.example.data.model.DownloadSegmentEntity
import com.example.data.model.DownloadStatus
import com.example.data.model.DownloadTaskEntity
import com.example.data.model.Formatters
import com.example.data.model.LaneMode
import com.example.data.model.QueuePriority
import com.example.data.model.SegmentStatus
import com.example.data.prefs.AppPreferences
import com.example.data.prefs.PreferencesRepository
import com.example.data.repository.DownloadRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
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
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
import java.util.concurrent.CopyOnWriteArrayList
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
    val safeSwitchTripped: Boolean = false,
    val safeLaneCap: Int = 0,
    val speedHistory: List<Long> = emptyList(),
    val liveSegments: List<LiveSegmentSnapshot> = emptyList()
)

sealed interface EngineEvent {
    data class HostThrottled(val host: String, val newCap: Int, val statusCode: Int, val retryAfterSec: Long = 0L) : EngineEvent
    data class SafeSwitchEngaged(val host: String, val lockedLanes: Int, val reason: String) : EngineEvent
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
    private val preferencesRepository: PreferencesRepository,
    val thermalGuard: ThermalGuard,
    private val bdpSocketFactory: AdaptiveBdpSocketFactory,
    private val dohEdgeDns: DohAndEdgeRacingDns,
    private val connectionWarmer: ConnectionWarmer
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<Long, Job>()
    private val activeCoordinators = ConcurrentHashMap<Long, SegmentCoordinator>()
    private val activeStreamCalls = ConcurrentHashMap<Long, CopyOnWriteArrayList<okhttp3.Call>>()
    private val activeHostsByTask = ConcurrentHashMap<Long, String>()
    private val pausingTasks = ConcurrentHashMap.newKeySet<Long>()
    private val schedulerMutex = Mutex()
    private val bandwidthLimiter = BandwidthLimiter()

    fun preWarmUrl(url: String) {
        connectionWarmer.preWarm(url)
    }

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
            pausingTasks.remove(taskId)
            val task = repository.getTaskById(taskId) ?: return@launch
            if (task.statusEnum == DownloadStatus.COMPLETED) return@launch

            val existing = activeJobs[taskId]
            if (existing != null) {
                if (existing.isActive) {
                    // Self-heal if DB status drifted to QUEUED/PAUSED while job is already running
                    if (task.statusEnum != DownloadStatus.DOWNLOADING && task.statusEnum != DownloadStatus.PROBING) {
                        repository.updateTaskStatus(
                            taskId = taskId,
                            status = DownloadStatus.DOWNLOADING.name,
                            errorMessage = null,
                            activeConnections = task.requestedConnections,
                            autoPausedReason = null
                        )
                    }
                    return@launch
                } else {
                    activeJobs.remove(taskId, existing)
                    activeHostsByTask.remove(taskId)
                    activeCoordinators.remove(taskId)
                }
            }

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
            pausingTasks.remove(taskId)
            val existing = activeJobs[taskId]
            if (existing != null && existing.isActive) {
                // Never overwrite an actively running job back to QUEUED
                val current = repository.getTaskById(taskId)
                if (current != null && current.statusEnum == DownloadStatus.QUEUED) {
                    repository.updateTaskStatus(
                        taskId = taskId,
                        status = DownloadStatus.DOWNLOADING.name,
                        errorMessage = null,
                        activeConnections = current.requestedConnections,
                        autoPausedReason = null
                    )
                }
                return@launch
            } else if (existing != null) {
                activeJobs.remove(taskId, existing)
                activeHostsByTask.remove(taskId)
                activeCoordinators.remove(taskId)
            }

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
        pausingTasks.add(taskId)
        // Synchronously abort all active OkHttp sockets immediately so pause feels instant (<10ms)
        activeCoordinators.remove(taskId)?.cancelAllActiveCalls()
        activeStreamCalls.remove(taskId)?.forEach { runCatching { it.cancel() } }
        val existingJob = activeJobs[taskId]
        existingJob?.cancel()

        scope.launch {
            try {
                // Wait briefly for the cancelled job to flush final byte checkpoints before writing PAUSED
                if (existingJob != null) {
                    withTimeoutOrNull(1_500L) { existingJob.join() }
                    activeJobs.remove(taskId, existingJob)
                }
                activeHostsByTask.remove(taskId)
                _telemetry.update { it - taskId }

                val task = repository.getTaskById(taskId)
                if (task != null && task.statusEnum != DownloadStatus.COMPLETED) {
                    repository.updateTaskStatus(
                        taskId = taskId,
                        status = DownloadStatus.PAUSED.name,
                        errorMessage = autoReason,
                        activeConnections = 0,
                        autoPausedReason = autoReason
                    )
                }
                DownloadForegroundService.syncServiceState(context, activeJobs.size)
            } finally {
                pausingTasks.remove(taskId)
            }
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
            startOrResume(taskId)
            _events.tryEmit(EngineEvent.InfoNotice("Updated URL for task — resuming from saved checkpoints"))
        }
    }

    fun updateTaskLaneConfig(
        taskId: Long,
        laneMode: LaneMode,
        requestedConnections: Int,
        safeSwitchEnabled: Boolean,
        speedLimitKBps: Int
    ) {
        scope.launch {
            val clampedLanes = if (laneMode == LaneMode.SINGLE_FIXED) {
                1
            } else {
                requestedConnections.coerceIn(1, SegmentPlanner.MAX_USER_LANES)
            }
            val clampedSpeed = speedLimitKBps.coerceIn(0, 51200)
            val wasRunning = activeJobs[taskId]?.isActive == true
            repository.updateTaskLaneSettings(
                taskId = taskId,
                laneMode = laneMode.name,
                requestedConnections = clampedLanes,
                safeSwitchEnabled = safeSwitchEnabled,
                speedLimitKBps = clampedSpeed
            )
            if (wasRunning) {
                pausingTasks.add(taskId)
                activeCoordinators.remove(taskId)?.cancelAllActiveCalls()
                activeStreamCalls.remove(taskId)?.forEach { runCatching { it.cancel() } }
                val oldJob = activeJobs[taskId]
                oldJob?.cancel()
                if (oldJob != null) {
                    withTimeoutOrNull(1_500L) { oldJob.join() }
                    activeJobs.remove(taskId, oldJob)
                }
                pausingTasks.remove(taskId)
                startOrResume(taskId)
                _events.tryEmit(
                    EngineEvent.InfoNotice(
                        "Live switched to ${laneMode.label} ($clampedLanes lane${if (clampedLanes == 1) "" else "s"})"
                    )
                )
            } else {
                _events.tryEmit(
                    EngineEvent.InfoNotice(
                        "Updated lanes to ${laneMode.label} ($clampedLanes)"
                    )
                )
            }
        }
    }

    fun resumeInterruptedAfterBoot() {
        scope.launch {
            val prefs = preferencesRepository.preferencesFlow.first()
            if (!prefs.autoResumeOnBoot) return@launch
            val blocked = networkPowerMonitor.evaluateBlockingReason(prefs)
            if (blocked != null) return@launch
            val resumable = repository.getBootResumableTasks()
            if (resumable.isEmpty()) return@launch
            resumable.forEach { task ->
                repository.updateTaskStatus(
                    taskId = task.id,
                    status = DownloadStatus.QUEUED.name,
                    errorMessage = null,
                    activeConnections = 0,
                    autoPausedReason = null
                )
            }
            pumpQueue()
        }
    }

    fun deleteTask(taskId: Long, deleteLocalFile: Boolean = false) {
        pausingTasks.add(taskId)
        activeCoordinators.remove(taskId)?.cancelAllActiveCalls()
        activeStreamCalls.remove(taskId)?.forEach { runCatching { it.cancel() } }
        val existingJob = activeJobs[taskId]
        existingJob?.cancel()

        scope.launch {
            try {
                if (existingJob != null) {
                    withTimeoutOrNull(1_500L) { existingJob.join() }
                    activeJobs.remove(taskId, existingJob)
                }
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
            } finally {
                pausingTasks.remove(taskId)
            }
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

        // Clean out any completed/cancelled jobs that might still be lingering
        activeJobs.entries.removeIf { !it.value.isActive }

        val availableSlots = (prefs.maxConcurrentDownloads - activeJobs.size).coerceAtLeast(0)
        if (availableSlots <= 0) return@withLock

        val queued = repository.getQueuedTasksOrdered()
            .filterNot { activeJobs.containsKey(it.id) || pausingTasks.contains(it.id) }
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
        val existing = activeJobs[taskId]
        if (existing != null && existing.isActive) return
        pausingTasks.remove(taskId)
        activeHostsByTask[taskId] = host

        lateinit var jobRef: Job
        jobRef = scope.launch {
            try {
                runDownloadTask(taskId)
            } finally {
                withContext(NonCancellable) {
                    val removedMine = activeJobs.remove(taskId, jobRef)
                    if (removedMine) {
                        activeHostsByTask.remove(taskId)
                        _telemetry.update { it - taskId }
                    }
                    DownloadForegroundService.syncServiceState(context, activeJobs.size)
                    if (!pausingTasks.contains(taskId)) {
                        pumpQueue()
                    }
                }
            }
        }
        activeJobs[taskId] = jobRef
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

        connectionWarmer.preWarm(task.url)

        // Native HLS (.m3u8) / MPEG-DASH (.mpd) parallel segment stream pipeline
        if (StreamManifestEngine.isStreamManifestUrl(task.url, task.mimeType) || task.isStreamManifest) {
            runStreamManifestTask(task, prefs)
            return
        }

        // Fast inline background probe when user tapped "Start Transfer" immediately without waiting for sheet probe
        if (task.totalBytes <= 0L) {
            repository.updateTaskStatus(
                taskId = taskId,
                status = DownloadStatus.PROBING.name,
                errorMessage = null,
                activeConnections = 0,
                autoPausedReason = null
            )
            val probe = probeClient.probe(
                rawUrl = task.originalUrl.ifBlank { task.url },
                customHeaders = task.parsedHeaders(),
                userAgent = prefs.userAgentProfile.headerValue
            ).getOrNull()
            if (probe != null) {
                val resolvedName = if (task.fileName.startsWith("velo_file_") || !task.fileName.contains('.')) {
                    probe.fileName
                } else {
                    task.fileName
                }
                task = task.copy(
                    url = probe.finalUrl,
                    activeSourceUrl = probe.finalUrl,
                    host = probe.host,
                    fileName = resolvedName,
                    mimeType = probe.mimeType,
                    category = probe.category.name,
                    totalBytes = probe.contentLength,
                    supportsRanges = probe.supportsRanges,
                    eTag = probe.eTag,
                    lastModified = probe.lastModified,
                    protocol = probe.protocol,
                    serverHeader = probe.serverHeader,
                    tlsInfo = probe.tlsInfo,
                    probeLatencyMs = probe.probeLatencyMs,
                    redirectCount = probe.redirectCount,
                    serverDigestHeader = probe.serverDigestHeader
                )
                repository.updateTask(task)
                activeHostsByTask[taskId] = task.host
            } else {
                // If probe couldn't resolve size/ranges, proceed directly with single-stream GET
                task = task.copy(supportsRanges = false, requestedConnections = 1)
                repository.updateTask(task)
            }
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

        // Lane mode planning: 1 Fixed, Fixed Custom (exact user lanes), or Gradual 1->2->3...
        val laneMode = task.laneModeEnum
        val safeSwitchOn = task.safeSwitchEnabled
        val requestedForMode = when (laneMode) {
            LaneMode.SINGLE_FIXED -> 1
            LaneMode.FIXED_CUSTOM, LaneMode.GRADUAL_STEP -> {
                val baseReq = task.requestedConnections.coerceIn(1, SegmentPlanner.MAX_USER_LANES)
                if (safeSwitchOn) hostLimitsGuard.getEffectiveConnections(task.host, baseReq) else baseReq
            }
        }
        val rawEffectiveConnections = when (laneMode) {
            LaneMode.SINGLE_FIXED -> 1
            LaneMode.FIXED_CUSTOM, LaneMode.GRADUAL_STEP -> SegmentPlanner.computeOptimalLanes(
                totalBytes = task.totalBytes,
                requestedConnections = requestedForMode,
                supportsRanges = task.supportsRanges,
                strictFixed = true
            )
        }
        val effectiveConnections = thermalGuard.maxRecommendedLanes(
            requested = rawEffectiveConnections,
            guardEnabled = prefs.thermalGuardEnabled
        )
        if (effectiveConnections < rawEffectiveConnections) {
            _events.tryEmit(
                EngineEvent.InfoNotice(
                    "Thermal Guard scaled ${task.fileName} to $effectiveConnections lanes (${thermalGuard.state.value.summaryLabel})"
                )
            )
        }

        var segments = repository.getSegmentsForTask(taskId)
        val existingFileValid = stagingFile.exists() && segments.isNotEmpty()
        if (!existingFileValid) {
            repository.deleteSegmentsForTask(taskId)
            // Gradual 1->2->3 starts with 1 segment and dynamically splits on each verified step-up;
            // Fixed Custom creates all user-chosen lanes up front; 1 Fixed strictly uses 1 segment.
            val initialSegmentCount = when (laneMode) {
                LaneMode.SINGLE_FIXED, LaneMode.GRADUAL_STEP -> 1
                LaneMode.FIXED_CUSTOM -> effectiveConnections
            }
            segments = createInitialSegments(task, initialSegmentCount)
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
            activeConnections = if (laneMode == LaneMode.GRADUAL_STEP) 1 else effectiveConnections,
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
        val enableWorkStealing = when (laneMode) {
            LaneMode.SINGLE_FIXED -> false
            LaneMode.GRADUAL_STEP -> task.supportsRanges && task.totalBytes > 0L
            LaneMode.FIXED_CUSTOM -> prefs.workStealingEnabled && task.supportsRanges && task.totalBytes > 0L
        }
        val coordinator = SegmentCoordinator(
            task = task,
            initialSegments = segments,
            repository = repository,
            workStealingEnabled = enableWorkStealing,
            maxWorkers = AtomicInteger(effectiveConnections),
            workStealCounter = AtomicInteger(task.workStealCount)
        )
        activeCoordinators[taskId] = coordinator

        var currentCoordinator = coordinator
        var refreshedExpiredLink = false

        try {
            raf.use { randomAccess ->
                val channel = randomAccess.channel
                runWorkersAndTelemetry(task, currentCoordinator, channel, effectiveConnections, prefs, activeSourceRef)
            }

            // If a signed CDN URL (e.g. GitHub Releases / S3) expired, silently re-probe originalUrl once before failing
            if (currentCoordinator.linkExpiredStatusCode != null &&
                !refreshedExpiredLink &&
                task.originalUrl.isNotBlank() &&
                task.originalUrl != task.url &&
                !pausingTasks.contains(taskId)
            ) {
                refreshedExpiredLink = true
                val reprobe = probeClient.probe(
                    rawUrl = task.originalUrl,
                    customHeaders = task.parsedHeaders(),
                    userAgent = prefs.userAgentProfile.headerValue
                ).getOrNull()
                if (reprobe != null && reprobe.finalUrl.isNotBlank() && reprobe.finalUrl != task.url) {
                    withContext(NonCancellable) {
                        currentCoordinator.flushCheckpointsToDb(markActiveAsPaused = true)
                    }
                    task = task.copy(
                        url = reprobe.finalUrl,
                        activeSourceUrl = reprobe.finalUrl,
                        eTag = reprobe.eTag ?: task.eTag,
                        lastModified = reprobe.lastModified ?: task.lastModified
                    )
                    repository.updateTask(task)
                    activeSourceRef.set(reprobe.finalUrl)

                    val savedSegments = repository.getSegmentsForTask(taskId).map { seg ->
                        if (!seg.isComplete && seg.statusEnum != SegmentStatus.COMPLETED) {
                            seg.copy(status = SegmentStatus.PENDING.name)
                        } else seg
                    }
                    val refreshedCoord = SegmentCoordinator(
                        task = task,
                        initialSegments = savedSegments,
                        repository = repository,
                        workStealingEnabled = prefs.workStealingEnabled && task.supportsRanges && task.totalBytes > 0L,
                        maxWorkers = AtomicInteger(effectiveConnections),
                        workStealCounter = AtomicInteger(currentCoordinator.workStealCounter.get())
                    )
                    refreshedCoord.activeDurationMs.set(currentCoordinator.activeDurationMs.get())
                    activeCoordinators[taskId] = refreshedCoord
                    currentCoordinator = refreshedCoord

                    RandomAccessFile(stagingFile, "rw").use { refreshedRaf ->
                        runWorkersAndTelemetry(task, currentCoordinator, refreshedRaf.channel, effectiveConnections, prefs, activeSourceRef)
                    }
                }
            }

            if (pausingTasks.contains(taskId) || !currentCoroutineContext().isActive) {
                withContext(NonCancellable) {
                    currentCoordinator.flushCheckpointsToDb(markActiveAsPaused = true)
                }
                return
            }

            if (currentCoordinator.linkExpiredStatusCode != null) {
                val code = currentCoordinator.linkExpiredStatusCode ?: 403
                val msg = "Link expired (HTTP $code) — tap Refresh URL to resume from exact checkpoint"
                withContext(NonCancellable) {
                    currentCoordinator.flushCheckpointsToDb(markActiveAsPaused = true)
                }
                repository.updateTaskStatus(taskId, DownloadStatus.EXPIRED.name, errorMessage = msg, activeConnections = 0)
                _events.tryEmit(EngineEvent.LinkExpired(taskId, task.fileName, code))
                return
            }

            if (currentCoordinator.needsSingleStreamRestart) {
                if (currentCoordinator.forceUnrangedSingleLane.get()) {
                    _events.tryEmit(
                        EngineEvent.InfoNotice("Server restricted parallel ranges — switched ${task.fileName} to 1 steady lane")
                    )
                } else {
                    _events.tryEmit(EngineEvent.ResumeInvalidated(task.fileName))
                }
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
                val updatedTask = task.copy(
                    supportsRanges = false,
                    requestedConnections = 1,
                    laneMode = LaneMode.SINGLE_FIXED.name,
                    downloadedBytes = 0L
                )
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
                    fallbackCoord.forceHttp2Client.set(true)
                    activeCoordinators[taskId] = fallbackCoord
                    currentCoordinator = fallbackCoord
                    runWorkersAndTelemetry(updatedTask, fallbackCoord, freshRaf.channel, 1, prefs, activeSourceRef)
                    if (pausingTasks.contains(taskId) || !currentCoroutineContext().isActive) {
                        withContext(NonCancellable) {
                            fallbackCoord.flushCheckpointsToDb(markActiveAsPaused = true)
                        }
                        return
                    }
                    if (!fallbackCoord.isAllComplete()) {
                        throw IOException(fallbackCoord.lastError ?: "Restarted transfer failed")
                    }
                }
            }

            if (currentCoordinator.isAllComplete()) {
                repository.updateTaskStatus(taskId, DownloadStatus.FINALIZING.name, activeConnections = 0)
                var finalSize = stagingFile.length().coerceAtLeast(currentCoordinator.totalDownloadedBytes())

                // End-to-end SHA-256 & MD5 checksum verification before publishing
                val shouldComputeChecksum = prefs.autoChecksumEnabled ||
                    !task.expectedChecksum.isNullOrBlank() ||
                    !task.serverDigestHeader.isNullOrBlank()
                var checksumReport = if (shouldComputeChecksum) {
                    ChecksumVerifier.computeAndVerify(
                        file = stagingFile,
                        expectedChecksum = task.expectedChecksum,
                        serverDigestHeader = task.serverDigestHeader
                    )
                } else null

                // Block-Level Self-Healing: if checksum mismatches on a multi-lane download,
                // automatically attempt 1 clean HTTP/2 single-lane repair pass before declaring mismatch.
                if (checksumReport?.status == ChecksumStatus.MISMATCH &&
                    effectiveConnections > 1 &&
                    !pausingTasks.contains(taskId)
                ) {
                    _events.tryEmit(
                        EngineEvent.InfoNotice("Checksum mismatch on ${task.fileName} — running clean self-healing repair pass")
                    )
                    repository.deleteSegmentsForTask(taskId)
                    val healSeg = DownloadSegmentEntity(
                        taskId = taskId,
                        segmentIndex = 0,
                        startByte = 0L,
                        endByte = if (task.totalBytes > 0L) task.totalBytes - 1L else -1L,
                        currentByte = 0L,
                        status = SegmentStatus.PENDING.name
                    )
                    val healSegId = repository.insertSegment(healSeg)
                    val healTask = task.copy(
                        supportsRanges = false,
                        requestedConnections = 1,
                        laneMode = LaneMode.SINGLE_FIXED.name
                    )
                    RandomAccessFile(stagingFile, "rw").use { healRaf ->
                        healRaf.setLength(0L)
                        val healCoord = SegmentCoordinator(
                            task = healTask,
                            initialSegments = listOf(healSeg.copy(id = healSegId)),
                            repository = repository,
                            workStealingEnabled = false,
                            maxWorkers = AtomicInteger(1),
                            workStealCounter = AtomicInteger(0)
                        )
                        healCoord.forceHttp2Client.set(true)
                        activeCoordinators[taskId] = healCoord
                        currentCoordinator = healCoord
                        runWorkersAndTelemetry(healTask, healCoord, healRaf.channel, 1, prefs, activeSourceRef)
                    }
                    if (currentCoordinator.isAllComplete()) {
                        finalSize = stagingFile.length().coerceAtLeast(currentCoordinator.totalDownloadedBytes())
                        checksumReport = ChecksumVerifier.computeAndVerify(
                            file = stagingFile,
                            expectedChecksum = task.expectedChecksum,
                            serverDigestHeader = task.serverDigestHeader
                        )
                    }
                }

                if (checksumReport?.status == ChecksumStatus.MISMATCH) {
                    _events.tryEmit(EngineEvent.ChecksumMismatch(task.fileName))
                }

                // Post-Download Pipeline: optional Zip-Slip-safe ZIP extraction (before MediaStore export deletes staging)
                var extractedSummary: String? = null
                val shouldAutoExtract = (task.autoExtract || prefs.autoExtractArchives) &&
                    task.fileName.endsWith(".zip", ignoreCase = true)
                if (shouldAutoExtract) {
                    PostDownloadPipeline.extractZipSafely(context, stagingFile, task.fileName)
                        .onSuccess { res ->
                            repository.updateTaskExtractedPath(taskId, res.outputDir.absolutePath)
                            extractedSummary = "Extracted ${res.extractedFileCount} file(s)"
                            _events.tryEmit(EngineEvent.InfoNotice("Extracted ${task.fileName} (${res.extractedFileCount} files)"))
                        }
                        .onFailure { err ->
                            _events.tryEmit(EngineEvent.InfoNotice("Auto-extract skipped: ${err.message}"))
                        }
                }

                val categorySubfolder = if (prefs.categorySubfoldersEnabled) task.categoryEnum.label else null
                val exportedUri = StorageExporter.publishCompletedFile(
                    context = context,
                    stagingFile = stagingFile,
                    fileName = task.fileName,
                    mimeType = task.mimeType,
                    categorySubfolder = categorySubfolder
                )
                val finalStatus = checksumReport?.status ?: ChecksumStatus.NONE
                repository.markTaskCompleted(
                    taskId = taskId,
                    finalSize = finalSize,
                    activeDurationMs = currentCoordinator.activeDurationMs.get(),
                    exportedUri = exportedUri,
                    sha256 = checksumReport?.sha256,
                    md5 = checksumReport?.md5,
                    checksumStatus = finalStatus.name
                )

                // Rich completion notification with one-tap Open & Share actions
                DownloadForegroundService.showCompletionNotification(
                    context = context,
                    taskId = taskId.toString(),
                    fileName = task.fileName,
                    mimeType = task.mimeType,
                    exportedUri = exportedUri,
                    sizeBytes = finalSize,
                    extractedSummary = extractedSummary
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
                val errMsg = currentCoordinator.lastError ?: "Transfer interrupted before completion"
                repository.updateTaskStatus(taskId, DownloadStatus.FAILED.name, errorMessage = errMsg, activeConnections = 0)
                _events.tryEmit(EngineEvent.DownloadFailed(taskId, task.fileName, errMsg))
            }
        } catch (redirect: HtmlRedirectResolvedException) {
            val newHost = runCatching { URI(redirect.resolvedUrl).host.orEmpty() }.getOrDefault(task.host)
            repository.updateTask(
                task.copy(
                    url = redirect.resolvedUrl,
                    activeSourceUrl = redirect.resolvedUrl,
                    host = newHost,
                    totalBytes = -1L,
                    downloadedBytes = 0L,
                    errorMessage = null
                )
            )
            repository.deleteSegmentsForTask(taskId)
            _events.tryEmit(EngineEvent.InfoNotice("${redirect.reason} — restarting download"))
            runDownloadTask(taskId)
        } catch (ce: CancellationException) {
            withContext(NonCancellable) {
                currentCoordinator.flushCheckpointsToDb(markActiveAsPaused = true)
            }
            throw ce
        } catch (e: Exception) {
            if (pausingTasks.contains(taskId) || !currentCoroutineContext().isActive) {
                withContext(NonCancellable) {
                    currentCoordinator.flushCheckpointsToDb(markActiveAsPaused = true)
                }
                return
            }
            withContext(NonCancellable) {
                currentCoordinator.flushCheckpointsToDb(markActiveAsPaused = false)
            }
            val msg = e.message ?: "Network error"
            repository.updateTaskStatus(taskId, DownloadStatus.FAILED.name, errorMessage = msg, activeConnections = 0)
            _events.tryEmit(EngineEvent.DownloadFailed(taskId, task.fileName, msg))
        } finally {
            bandwidthLimiter.clearTaskBucket(taskId.toString())
            activeCoordinators.remove(taskId, currentCoordinator)
        }
    }

    private suspend fun runStreamManifestTask(initialTask: DownloadTaskEntity, prefs: AppPreferences) {
        var task = initialTask
        val taskId = task.id
        val calls = CopyOnWriteArrayList<okhttp3.Call>()
        activeStreamCalls[taskId] = calls
        val startMs = System.currentTimeMillis()
        try {
            val stagingFile = if (task.stagingPath.isNotBlank()) {
                File(task.stagingPath).also { it.parentFile?.mkdirs() }
            } else {
                StorageExporter.createStagingFile(context, task.fileName).also { created ->
                    task = task.copy(stagingPath = created.absolutePath, isStreamManifest = true)
                    repository.updateTask(task)
                }
            }
            val lanes = thermalGuard.maxRecommendedLanes(
                requested = if (task.laneModeEnum == LaneMode.SINGLE_FIXED) 1 else task.requestedConnections.coerceIn(1, 16),
                guardEnabled = prefs.thermalGuardEnabled
            )
            repository.updateTaskStatus(
                taskId = taskId,
                status = DownloadStatus.DOWNLOADING.name,
                errorMessage = null,
                activeConnections = lanes,
                autoPausedReason = null
            )

            val priorityWeight = when (task.priorityEnum) {
                QueuePriority.HIGH -> 3
                QueuePriority.LOW -> 1
                QueuePriority.NORMAL -> 2
            }
            val speedHistory = ArrayDeque<Long>(48)
            val result = StreamManifestEngine.downloadStreamManifest(
                client = okHttpClient,
                manifestUrl = task.url,
                headers = task.parsedHeaders(),
                stagingFile = stagingFile,
                parallelLanes = lanes,
                bandwidthLimiter = bandwidthLimiter,
                taskId = taskId.toString(),
                priorityWeight = priorityWeight,
                taskSpeedLimitKBps = task.speedLimitKBps,
                activeCalls = calls,
                onProgress = { downloadedBytes, completedSegments, totalSegments, speed, _ ->
                    if (speedHistory.size >= 48) speedHistory.removeFirst()
                    speedHistory.addLast(speed)
                    val estimatedTotal = if (completedSegments > 0) {
                        (downloadedBytes / completedSegments) * totalSegments
                    } else -1L
                    bdpSocketFactory.updateNetworkMetrics(speed, task.probeLatencyMs)
                    val elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                    _telemetry.update { map ->
                        if (pausingTasks.contains(taskId)) map else map + (taskId to TaskTelemetry(
                            taskId = taskId,
                            downloadedBytes = downloadedBytes,
                            totalBytes = estimatedTotal,
                            speedBytesPerSec = speed,
                            smoothedSpeedBytesPerSec = speed,
                            peakSpeedBytesPerSec = maxOf(task.peakSpeedBytesPerSec, speed),
                            remainingSeconds = if (estimatedTotal > downloadedBytes && speed > 0L) {
                                (estimatedTotal - downloadedBytes) / speed
                            } else -1L,
                            activeDurationMs = task.activeDurationMs + elapsedMs,
                            activeWorkers = lanes,
                            activeSourceHost = task.host,
                            speedHistory = speedHistory.toList()
                        ))
                    }
                    repository.updateTaskProgress(
                        taskId = taskId,
                        downloadedBytes = downloadedBytes,
                        activeConnections = lanes,
                        workStealCount = 0,
                        activeDurationMs = task.activeDurationMs + elapsedMs,
                        peakSpeed = speed
                    )
                }
            )

            repository.updateTaskStatus(taskId, DownloadStatus.FINALIZING.name, activeConnections = 0)
            val finalFileName = if (task.fileName.endsWith(".m3u8", true) || task.fileName.endsWith(".mpd", true)) {
                "${task.fileName.substringBeforeLast('.')}.${result.suggestedExtension}"
            } else {
                task.fileName
            }
            if (finalFileName != task.fileName || task.mimeType != result.suggestedMimeType) {
                task = task.copy(fileName = finalFileName, mimeType = result.suggestedMimeType)
                repository.updateTask(task)
            }

            val categorySubfolder = if (prefs.categorySubfoldersEnabled) task.categoryEnum.label else null
            val exportedUri = StorageExporter.publishCompletedFile(
                context = context,
                stagingFile = stagingFile,
                fileName = task.fileName,
                mimeType = task.mimeType,
                categorySubfolder = categorySubfolder
            )
            val checksumReport = if (prefs.autoChecksumEnabled && stagingFile.exists()) {
                ChecksumVerifier.computeAndVerify(stagingFile, task.expectedChecksum, null)
            } else null
            val finalDuration = task.activeDurationMs + (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            repository.markTaskCompleted(
                taskId = taskId,
                finalSize = result.totalBytes,
                activeDurationMs = finalDuration,
                exportedUri = exportedUri,
                sha256 = checksumReport?.sha256,
                md5 = checksumReport?.md5,
                checksumStatus = (checksumReport?.status ?: ChecksumStatus.NONE).name
            )
            DownloadForegroundService.showCompletionNotification(
                context = context,
                taskId = taskId.toString(),
                fileName = task.fileName,
                mimeType = task.mimeType,
                exportedUri = exportedUri,
                sizeBytes = result.totalBytes,
                extractedSummary = result.streamSummary
            )
            _events.tryEmit(EngineEvent.DownloadCompleted(taskId, task.fileName, checksumReport?.status ?: ChecksumStatus.NONE))
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            if (pausingTasks.contains(taskId) || !currentCoroutineContext().isActive) return
            val msg = e.message ?: "Stream transfer failed"
            repository.updateTaskStatus(taskId, DownloadStatus.FAILED.name, errorMessage = msg, activeConnections = 0)
            _events.tryEmit(EngineEvent.DownloadFailed(taskId, task.fileName, msg))
        } finally {
            bandwidthLimiter.clearTaskBucket(taskId.toString())
            activeStreamCalls.remove(taskId)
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
        // Simultaneous Multi-Mirror Swarming pool: verify compatible mirrors so parallel lanes stripe across all healthy hosts
        val swarmMirrors = CopyOnWriteArrayList<String>().apply { add(activeSourceRef.get()) }
        if (prefs.mirrorSwarmingEnabled && mirrorCandidates.size > 1 && workerSlots > 1) {
            launch {
                for (mirror in mirrorCandidates) {
                    if (mirror == activeSourceRef.get()) continue
                    val ok = probeClient.verifyMirrorCompatibility(
                        mirrorUrl = mirror,
                        expectedTotalBytes = task.totalBytes,
                        customHeaders = task.parsedHeaders(),
                        userAgent = prefs.userAgentProfile.headerValue
                    )
                    if (ok && !swarmMirrors.contains(mirror)) {
                        swarmMirrors.add(mirror)
                    }
                }
                if (swarmMirrors.size > 1) {
                    _events.tryEmit(EngineEvent.InfoNotice("Mirror Swarm active across ${swarmMirrors.size} mirrors"))
                }
            }
        }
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
                bdpSocketFactory.updateNetworkMetrics(effectiveSpeed, task.probeLatencyMs)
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

                if (!isActive || pausingTasks.contains(task.id)) break
                val snapshots = coordinator.snapshotSegments(elapsedMs, now)
                val currentSourceHost = runCatching { URI(resolvedCdnUrlRef.get() ?: activeSourceRef.get()).host }.getOrNull() ?: task.host
                _telemetry.update { map ->
                    if (pausingTasks.contains(task.id)) map else map + (task.id to TaskTelemetry(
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
                        safeSwitchTripped = coordinator.safeSwitchTripped.get(),
                        safeLaneCap = coordinator.maxWorkers.get(),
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

        val laneMode = task.laneModeEnum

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

                    // 2. Speculative 99% tail hedging (disabled in 1 Fixed lane mode to stay strictly single-lane)
                    if (laneMode != LaneMode.SINGLE_FIXED && task.supportsRanges && task.totalBytes > 0L) {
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

        // True sequential Gradual Step Controller: 1 -> 2 -> 3 -> 4 ... after proving healthy data flow
        val gradualRampJob = if (laneMode == LaneMode.GRADUAL_STEP && workerSlots > 1) {
            launch {
                // Wait for lane 1 to connect and deliver real bytes before opening lane 2
                var waitedMs = 0L
                while (isActive && !coordinator.hasReceivedData.get() && waitedMs < 4_500L) {
                    if (coordinator.rampFrozen.get() || pausingTasks.contains(task.id) || coordinator.isAllComplete()) {
                        return@launch
                    }
                    delay(200L)
                    waitedMs += 200L
                }

                var lastMeasuredSpeed = 0L
                var plateauSteps = 0

                while (isActive &&
                    !coordinator.rampFrozen.get() &&
                    !pausingTasks.contains(task.id) &&
                    coordinator.unlockedWorkers.get() < coordinator.maxWorkers.get()
                ) {
                    val bytesBefore = coordinator.totalDownloadedBytes()
                    val stallsBefore = coordinator.stallRecoveryCount.get()
                    delay(GRADUAL_STEP_INTERVAL_MS)

                    if (coordinator.rampFrozen.get() ||
                        pausingTasks.contains(task.id) ||
                        coordinator.linkExpiredStatusCode != null ||
                        coordinator.needsSingleStreamRestart ||
                        coordinator.isAllComplete()
                    ) {
                        break
                    }
                    if (!coordinator.hasSplittableWork()) {
                        break
                    }

                    val bytesAfter = coordinator.totalDownloadedBytes()
                    val stallsAfter = coordinator.stallRecoveryCount.get()
                    val madeHealthyProgress = bytesAfter > bytesBefore && stallsAfter == stallsBefore
                    if (!madeHealthyProgress) {
                        // Hold steady at current lane count until active lanes are flowing cleanly
                        continue
                    }

                    val currentUnlocked = coordinator.unlockedWorkers.get()
                    if (prefs.adaptiveLaneAimd && currentUnlocked >= 4) {
                        val currentSpeed = coordinator.currentSpeedBytesPerSec.get()
                        if (lastMeasuredSpeed >= AIMD_MIN_SPEED_BYTES && currentSpeed < (lastMeasuredSpeed * 1.05).toLong()) {
                            plateauSteps++
                            if (plateauSteps >= 2) {
                                coordinator.rampFrozen.set(true)
                                coordinator.maxWorkers.updateAndGet { cur -> minOf(cur, currentUnlocked) }
                                break
                            }
                        } else if (currentSpeed > lastMeasuredSpeed) {
                            plateauSteps = 0
                        }
                        lastMeasuredSpeed = currentSpeed
                    }

                    if (currentUnlocked < coordinator.maxWorkers.get() && !coordinator.rampFrozen.get()) {
                        coordinator.unlockedWorkers.incrementAndGet()
                    }
                }
            }
        } else null

        try {
            val workers = List(workerSlots) { workerIdx ->
                launch {
                    when (laneMode) {
                        LaneMode.SINGLE_FIXED -> {
                            if (workerIdx > 0) return@launch
                        }
                        LaneMode.GRADUAL_STEP -> {
                            // Wait until the Gradual Step Controller unlocks this lane (1->2, 2->3, 3->4...)
                            while (isActive && workerIdx >= coordinator.unlockedWorkers.get()) {
                                if (coordinator.rampFrozen.get() ||
                                    workerIdx >= coordinator.maxWorkers.get() ||
                                    coordinator.isAllComplete() ||
                                    coordinator.linkExpiredStatusCode != null ||
                                    coordinator.needsSingleStreamRestart ||
                                    pausingTasks.contains(task.id)
                                ) {
                                    return@launch
                                }
                                delay(120L)
                            }
                        }
                        LaneMode.FIXED_CUSTOM -> {
                            // Open all user-chosen lanes right away (tiny micro-stagger only when Safe Switch is ON)
                            if (task.safeSwitchEnabled && workerIdx >= 1) {
                                delay(workerIdx.coerceAtMost(12) * FIXED_SAFE_STAGGER_MS)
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
                        swarmMirrors = swarmMirrors,
                        mirrorIndex = mirrorIndex,
                        activeSourceRef = activeSourceRef,
                        resolvedCdnUrlRef = resolvedCdnUrlRef
                    )
                }
            }
            workers.forEach { it.join() }
        } finally {
            gradualRampJob?.cancel()
            watchdogJob?.cancel()
            telemetryJob.cancel()
            // Ensure OS page cache is committed to flash storage before checkpointing/finalizing
            runCatching { channel.force(false) }
            coordinator.activeDurationMs.set(
                baseActiveMs + (System.currentTimeMillis() - sessionStartMs).coerceAtLeast(0L)
            )
            val isPausing = pausingTasks.contains(task.id) || !currentCoroutineContext().isActive
            withContext(NonCancellable) {
                coordinator.flushCheckpointsToDb(markActiveAsPaused = isPausing)
            }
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
        swarmMirrors: CopyOnWriteArrayList<String>,
        mirrorIndex: AtomicInteger,
        activeSourceRef: AtomicReference<String>,
        resolvedCdnUrlRef: AtomicReference<String?>
    ) {
        val headers = task.parsedHeaders()
        var lastLaneSpeed = 0L
        while (true) {
            if (coordinator.needsSingleStreamRestart || coordinator.linkExpiredStatusCode != null) return
            if (workerSlotIndex >= coordinator.maxWorkers.get()) return

            val currentSourceUrl = if (prefs.mirrorSwarmingEnabled && swarmMirrors.size > 1) {
                swarmMirrors[workerSlotIndex % swarmMirrors.size]
            } else {
                resolvedCdnUrlRef.get() ?: activeSourceRef.get()
            }
            val currentHost = runCatching { URI(currentSourceUrl).host }.getOrNull() ?: task.host
            val backoffMs = hostLimitsGuard.getBackoffDelayMs(currentHost)
            if (backoffMs > 0L) {
                delay(backoffMs.coerceAtMost(8_000L))
            }

            val segment = coordinator.claimOrStealNextSegment(thiefSpeedBytesPerSec = lastLaneSpeed) ?: return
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
                lastLaneSpeed = segment.lastSpeedBytesPerSec.get()
            } catch (redirect: HtmlRedirectResolvedException) {
                coordinator.releaseSegment(segment, SegmentStatus.PAUSED)
                throw redirect
            } catch (ce: CancellationException) {
                runCatching { channel.force(false) }
                coordinator.releaseSegment(segment, SegmentStatus.PAUSED)
                throw ce
            } catch (e: LinkExpiredException) {
                // Tier 1: Many WAFs/CDNs (Cloudflare, Akamai, filehosters) return HTTP 403/401 when
                // multi-socket mode forces HTTP/1.1-only TLS ALPN. Switch to HTTP/2 okHttpClient and retry!
                if (e.usedMultiSocket) {
                    coordinator.forceHttp2Client.set(true)
                    coordinator.releaseSegment(segment, SegmentStatus.PENDING)
                    delay(RetryBackoff.computeJitteredDelayMs(1, baseMs = 350L, maxMs = 1_200L))
                    continue
                }

                // Tier 2: Multi-lane concurrency-block shield (HTTP 403/401/410 on strict servers that
                // reject >1 connection per IP or single-slot tokens). Freeze ramp & step down lanes
                // (all the way to 1 protected anchor lane if needed) instead of falsely saying Link Expired!
                val activeNow = activeWorkerCount.get().coerceAtLeast(1)
                val currentMax = coordinator.maxWorkers.get().coerceAtLeast(1)
                if (currentMax > 1 &&
                    (task.safeSwitchEnabled || activeNow > 1 || workerSlotIndex > 0 || coordinator.hasReceivedData.get())
                ) {
                    val safeCap = engageSafeSwitch(
                        coordinator = coordinator,
                        host = currentHost,
                        workerSlotIndex = workerSlotIndex,
                        activeNow = maxOf(activeNow, currentMax),
                        statusCode = e.statusCode,
                        retryAfterHeader = null,
                        reason = "HTTP ${e.statusCode} lane limit"
                    )
                    coordinator.releaseSegment(segment, SegmentStatus.PENDING)
                    if (workerSlotIndex >= safeCap) {
                        return
                    }
                    delay(RetryBackoff.computeJitteredDelayMs(1, baseMs = 900L, maxMs = 3_000L))
                    continue
                }

                // Tier 3: If a pinned redirect CDN URL expired, retry once against the original source URL
                if (resolvedCdnUrlRef.getAndSet(null) != null && currentSourceUrl != activeSourceRef.get()) {
                    coordinator.releaseSegment(segment, SegmentStatus.PENDING)
                    continue
                }

                // Tier 4: Some servers reject any Range header with HTTP 403. Fall back cleanly to a
                // plain un-ranged single-stream HTTP/2 GET (matching 1 Fixed behavior) before failing!
                if (e.wasRangedRequest && coordinator.forceUnrangedSingleLane.compareAndSet(false, true)) {
                    coordinator.forceHttp2Client.set(true)
                    coordinator.needsSingleStreamRestart = true
                    coordinator.releaseSegment(segment, SegmentStatus.PAUSED)
                    return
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
                val activeNow = activeWorkerCount.get().coerceAtLeast(1)
                if (task.safeSwitchEnabled) {
                    val safeCap = engageSafeSwitch(
                        coordinator = coordinator,
                        host = currentHost,
                        workerSlotIndex = workerSlotIndex,
                        activeNow = activeNow,
                        statusCode = e.statusCode,
                        retryAfterHeader = e.retryAfterHeader,
                        reason = "HTTP ${e.statusCode} throttle"
                    )
                    coordinator.releaseSegment(segment, SegmentStatus.PENDING)
                    if (trySwitchToNextMirror(task, mirrorCandidates, mirrorIndex, activeSourceRef, prefs)) {
                        resolvedCdnUrlRef.set(null)
                    }
                    if (workerSlotIndex >= safeCap) {
                        // Exit extra lane immediately so healthy anchor lanes finish unblocked
                        return
                    }
                    val backoffMs = hostLimitsGuard.getBackoffDelayMs(currentHost).coerceIn(1_000L, 20_000L)
                    val jitteredWait = (backoffMs * (0.85 + kotlin.random.Random.nextDouble() * 0.35)).toLong()
                    delay(jitteredWait)
                } else {
                    val updatedLimit = hostLimitsGuard.recordThrottleEvent(
                        host = currentHost,
                        currentActiveWorkers = activeNow,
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
                    if (trySwitchToNextMirror(task, mirrorCandidates, mirrorIndex, activeSourceRef, prefs)) {
                        resolvedCdnUrlRef.set(null)
                    }

                    if (workerSlotIndex >= updatedLimit.maxAllowedConnections) {
                        return
                    }
                    val baseWait = (updatedLimit.backoffUntil - System.currentTimeMillis()).coerceIn(1_000L, 20_000L)
                    val jitteredWait = (baseWait * (0.85 + kotlin.random.Random.nextDouble() * 0.35)).toLong()
                    delay(jitteredWait)
                }
            } catch (e: IOException) {
                if (!currentCoroutineContext().isActive || pausingTasks.contains(task.id)) {
                    runCatching { channel.force(false) }
                    coordinator.releaseSegment(segment, SegmentStatus.PAUSED)
                    throw CancellationException("Download paused")
                }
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

                    // Safe Switch socket-reset guard: freeze ramp & step down before server IP-blocks all lanes
                    val msgLower = e.message?.lowercase(Locale.US).orEmpty()
                    val looksLikeServerRejection = msgLower.contains("reset") ||
                        msgLower.contains("refused") ||
                        msgLower.contains("broken pipe") ||
                        msgLower.contains("stream was reset")
                    if (task.safeSwitchEnabled && activeNow > 1 && (looksLikeServerRejection || retries >= 2)) {
                        val safeCap = engageSafeSwitch(
                            coordinator = coordinator,
                            host = currentHost,
                            workerSlotIndex = workerSlotIndex,
                            activeNow = activeNow,
                            statusCode = 0,
                            retryAfterHeader = null,
                            reason = "connection reset"
                        )
                        coordinator.releaseSegment(segment, SegmentStatus.PENDING)
                        if (workerSlotIndex >= safeCap) {
                            return
                        }
                        delay(RetryBackoff.computeJitteredDelayMs(retries, baseMs = 1_100L, maxMs = 10_000L))
                        continue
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

    /**
     * Safe Switch anti-block circuit breaker:
     * Immediately freezes lane ramp-up and locks the ceiling below the blocking threshold
     * so healthy anchor lanes keep downloading without triggering an IP-wide block.
     */
    private suspend fun engageSafeSwitch(
        coordinator: SegmentCoordinator,
        host: String,
        workerSlotIndex: Int,
        activeNow: Int,
        statusCode: Int,
        retryAfterHeader: String?,
        reason: String
    ): Int {
        coordinator.rampFrozen.set(true)
        val currentMax = coordinator.maxWorkers.get().coerceAtLeast(1)
        val proposedCap = if (workerSlotIndex > 0) {
            minOf(currentMax - 1, activeNow - 1).coerceAtLeast(1)
        } else {
            (activeNow / 2).coerceAtLeast(1)
        }
        val locked = hostLimitsGuard.recordSafeSwitchLock(
            host = host,
            safeCap = proposedCap,
            statusCode = statusCode,
            retryAfterHeader = retryAfterHeader
        )
        val finalCap = locked.maxAllowedConnections.coerceAtLeast(1)
        val previousCap = coordinator.maxWorkers.getAndUpdate { cur -> minOf(cur, finalCap) }
        coordinator.unlockedWorkers.updateAndGet { cur -> minOf(cur, finalCap) }

        val firstTrip = coordinator.safeSwitchTripped.compareAndSet(false, true)
        if (firstTrip || finalCap < previousCap) {
            _events.tryEmit(EngineEvent.SafeSwitchEngaged(host = host, lockedLanes = finalCap, reason = reason))
        }
        return finalCap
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
        HttpProbeClient.applyStandardBrowserHeaders(
            builder = reqBuilder,
            defaultUserAgent = prefs.userAgentProfile.headerValue,
            customHeaders = safeHeaders
        )

        // When starting fresh from byte 0 covering the full file (1 Fixed or Lane 1 of Gradual 1->2->3),
        // issue a clean plain browser GET without Range/If-Range so strict WAFs & signed URLs accept it identically to Chrome.
        val isFullFileFreshRequest = startOffset == 0L &&
            (endOffset < 0L || (task.totalBytes > 0L && endOffset >= task.totalBytes - 1L))
        val isRangedRequest = task.supportsRanges && endOffset >= 0L && !isFullFileFreshRequest
        if (isRangedRequest) {
            reqBuilder.header("Range", "bytes=$startOffset-$endOffset")
            val validator = task.eTag ?: task.lastModified
            if (!validator.isNullOrBlank() && sourceUrl == task.url) {
                reqBuilder.header("If-Range", validator)
            }
        }

        // Use dedicated HTTP/1.1 multi-socket client only for true parallel ranged lanes when the host
        // hasn't rejected HTTP/1.1 ALPN; automatically fall back to HTTP/2 okHttpClient on any 403/retry/stall.
        val useMultiSocket = prefs.multiSocketMode &&
            isRangedRequest &&
            !coordinator.forceHttp2Client.get() &&
            coordinator.maxWorkers.get() > 1 &&
            segment.retryCount.get() == 0 &&
            segment.consecutiveStalls.get() == 0
        val transferClient = if (useMultiSocket) multiSocketClient else okHttpClient

        val call = transferClient.newCall(reqBuilder.build())
        segment.watchdogCancelled.set(false)
        segment.activeCall.set(call)
        segment.lastProgressAtMs.set(System.currentTimeMillis())

        val cancelHandle = currentCoroutineContext().job.invokeOnCompletion {
            call.cancel()
        }
        try {
            call.execute().use { response ->
            val code = response.code
            if (code == 429 || code == 503) {
                throw ThrottleException(code, response.header("Retry-After"))
            }
            if (code == 401 || code == 403 || code == 410) {
                throw LinkExpiredException(
                    statusCode = code,
                    usedMultiSocket = useMultiSocket,
                    wasRangedRequest = isRangedRequest
                )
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

            // Smart Challenge / HTML Redirect Gate Detector: if a non-HTML file download returns text/html
            // on byte 0, inspect the snippet to unwrap meta-refresh / direct download links automatically.
            val respContentType = response.header("Content-Type")?.lowercase(Locale.US).orEmpty()
            val isExpectedHtml = task.fileName.endsWith(".html", true) || task.fileName.endsWith(".htm", true)
            if (startOffset == 0L && !isExpectedHtml && respContentType.contains("text/html")) {
                val peekBytes = response.peekBody(32 * 1024L).string()
                when (val gate = ChallengeResolver.inspectHtmlRedirect(peekBytes, finalResolvedUrl)) {
                    is HtmlGateOutcome.RedirectUrl -> {
                        if (gate.resolvedUrl != sourceUrl && gate.resolvedUrl != finalResolvedUrl) {
                            throw HtmlRedirectResolvedException(gate.resolvedUrl, gate.reason)
                        }
                    }
                    is HtmlGateOutcome.BotChallenge -> {
                        throw IOException(gate.reason)
                    }
                    HtmlGateOutcome.NotHtmlGate -> Unit
                }
            }

            val body = response.body ?: throw IOException("Empty response body")
            val input = body.byteStream()
            val readBuffer = ByteArray(IO_READ_CHUNK_SIZE)

            // Pooled Off-Heap Direct ByteBuffer write batching to minimize JVM heap churn & GC pauses
            val batchSize = AdaptiveBufferSizer.recommendWriteBatchBytes(
                laneSpeedBytesPerSec = segment.lastSpeedBytesPerSec.get().coerceAtLeast(coordinator.currentSpeedBytesPerSec.get()),
                activeLanes = activeWorkerCount.get().coerceAtLeast(1),
                adaptiveEnabled = prefs.adaptiveBufferEnabled
            )
            coordinator.currentWriteBufferBytes.set(batchSize)
            val directBatch = DirectBufferPool.acquire(batchSize)
            val effectiveBatchCap = minOf(batchSize, directBatch.capacity())
            var batchLen = 0
            var batchStartPos = startOffset

            val priorityWeight = when (task.priorityEnum) {
                QueuePriority.HIGH -> 3
                QueuePriority.LOW -> 1
                QueuePriority.NORMAL -> 2
            }
            val taskIdKey = task.id.toString()

            fun flushWriteBatch() {
                if (batchLen <= 0) return
                directBatch.flip()
                var writeOffset = batchStartPos
                while (directBatch.hasRemaining()) {
                    val written = channel.write(directBatch, writeOffset)
                    writeOffset += written
                }
                directBatch.clear()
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

                    bandwidthLimiter.acquire(
                        bytes = bytesRead,
                        priorityWeight = priorityWeight,
                        taskSpeedLimitKBps = task.speedLimitKBps,
                        taskId = taskIdKey
                    )
                    segment.lastProgressAtMs.set(System.currentTimeMillis())

                    val latestEnd = segment.endByte.get()
                    val allowed = if (latestEnd >= 0L) {
                        minOf(bytesRead.toLong(), (latestEnd - currentLogicalPos + 1L).coerceAtLeast(0L)).toInt()
                    } else {
                        bytesRead
                    }

                    if (allowed > 0) {
                        coordinator.hasReceivedData.set(true)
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
                            val spaceLeft = effectiveBatchCap - batchLen
                            val toCopy = minOf(spaceLeft, allowed - copied)
                            directBatch.put(readBuffer, copied, toCopy)
                            batchLen += toCopy
                            copied += toCopy
                            val bytesInLane = (batchStartPos + batchLen) - segment.startByte
                            val flushThreshold = if (bytesInLane < FAST_INITIAL_FLUSH_LIMIT_BYTES) {
                                minOf(effectiveBatchCap, FAST_INITIAL_FLUSH_CHUNK_BYTES)
                            } else {
                                effectiveBatchCap
                            }
                            if (batchLen >= flushThreshold) {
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
                DirectBufferPool.release(directBatch)
                segment.activeCall.set(null)
            }

            val finalEnd = segment.endByte.get()
            if (segment.status == SegmentStatus.COMPLETED || finalEnd < 0L || segment.currentByte.get() > finalEnd) {
                coordinator.markSegmentCompleted(segment)
            } else {
                throw IOException("Stream closed early at byte ${segment.currentByte.get()} / $finalEnd")
            }
            }
        } finally {
            cancelHandle.dispose()
            segment.activeCall.set(null)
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

            val client = if (prefs.multiSocketMode && !coordinator.forceHttp2Client.get()) multiSocketClient else okHttpClient
            val call = client.newCall(reqBuilder.build())
            val cancelHandle = currentCoroutineContext().job.invokeOnCompletion { call.cancel() }
            try {
                call.execute().use { response ->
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
            } finally {
                cancelHandle.dispose()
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

    private class LinkExpiredException(
        val statusCode: Int,
        val usedMultiSocket: Boolean = false,
        val wasRangedRequest: Boolean = false
    ) : IOException("Download link expired (HTTP $statusCode)")

    private class HtmlRedirectResolvedException(
        val resolvedUrl: String,
        val reason: String
    ) : IOException(reason)

    companion object {
        private const val IO_READ_CHUNK_SIZE = 32 * 1024
        private const val FAST_INITIAL_FLUSH_CHUNK_BYTES = 16 * 1024
        private const val FAST_INITIAL_FLUSH_LIMIT_BYTES = 256L * 1024L
        private const val MAX_SEGMENT_RETRIES = 6
        private const val MAX_CONSECUTIVE_STALLS = 8
        private const val RETRY_RESET_PROGRESS_BYTES = 1024L * 1024L // Reset retries after 1 MB progress
        private const val GRADUAL_STEP_INTERVAL_MS = 1_500L
        private const val FIXED_SAFE_STAGGER_MS = 60L
        private const val STALL_TIMEOUT_MS = 12_000L
        private const val AIMD_MIN_SPEED_BYTES = 512L * 1024L
    }
}
