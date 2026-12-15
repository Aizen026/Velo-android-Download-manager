package com.example.ui.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.SlipstreamApplication
import com.example.data.model.CapturedResource
import com.example.data.model.ChecksumStatus
import com.example.data.model.DownloadCategory
import com.example.data.model.DownloadStatus
import com.example.data.model.DownloadTaskEntity
import com.example.data.model.DownloadTaskWithSegments
import com.example.data.model.HostLimitEntity
import com.example.data.model.LaneMode
import com.example.data.model.ProbeResult
import com.example.data.model.QueuePriority
import com.example.data.model.UserAgentProfile
import com.example.data.prefs.AppPreferences
import com.example.engine.ChecksumVerifier
import com.example.engine.DeviceEnvironmentState
import com.example.engine.DohProvider
import com.example.engine.EngineEvent
import com.example.engine.HttpProbeClient
import com.example.engine.ProxyType
import com.example.engine.SegmentPlanner
import com.example.engine.StreamManifestEngine
import com.example.engine.TaskTelemetry
import com.example.engine.ThermalState
import com.example.ui.theme.AccentPreset
import com.example.ui.theme.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.net.URI
import java.security.MessageDigest

enum class StatusFilter(val label: String) {
    ALL("All"),
    ACTIVE("Active"),
    COMPLETED("Done"),
    PAUSED("Paused")
}

sealed interface ProbeUiState {
    data object Idle : ProbeUiState
    data object Probing : ProbeUiState
    data class Ready(val result: ProbeResult, val hostCap: Int?) : ProbeUiState
    data class Error(val message: String) : ProbeUiState
}

data class AddDownloadUiState(
    val isVisible: Boolean = false,
    val urlInput: String = "",
    val fileNameInput: String = "",
    val connections: Int = 6,
    val laneMode: LaneMode = LaneMode.GRADUAL_STEP,
    val safeSwitchEnabled: Boolean = true,
    val priority: QueuePriority = QueuePriority.NORMAL,
    val perTaskSpeedLimitKBps: Int = 0,
    val autoExtract: Boolean = false,
    val customHeadersInput: String = "",
    val mirrorUrlsInput: String = "",
    val expectedChecksumInput: String = "",
    val probeState: ProbeUiState = ProbeUiState.Idle,
    val duplicateCandidate: DownloadTaskEntity? = null,
    val sourceLabel: String? = null
)

data class GrabberUiState(
    val currentUrl: String = "",
    val addressBarInput: String = "",
    val pageTitle: String = "Link Grabber",
    val isLoading: Boolean = false,
    val progress: Int = 0,
    val capturedResources: List<CapturedResource> = emptyList(),
    val showDetectedSheet: Boolean = false
)

class SlipstreamViewModel(application: Application) : AndroidViewModel(application) {

    private val container = (application as SlipstreamApplication).container
    private val repository = container.downloadRepository
    private val prefsRepo = container.preferencesRepository
    private val probeClient = container.probeClient
    private val hostLimitsGuard = container.hostLimitsGuard
    private val engine = container.downloadEngine

    val preferences: StateFlow<AppPreferences> = prefsRepo.preferencesFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = AppPreferences()
    )

    val allTasks: StateFlow<List<DownloadTaskWithSegments>> = repository.allTasks.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    val hostLimits: StateFlow<List<HostLimitEntity>> = repository.hostLimits.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    val telemetry: StateFlow<Map<Long, TaskTelemetry>> = engine.telemetry
    val deviceEnvironment: StateFlow<DeviceEnvironmentState> = engine.networkPowerMonitor.state
    val thermalState: StateFlow<ThermalState> = engine.thermalGuard.state

    private val _selectedCategory = MutableStateFlow(DownloadCategory.ALL)
    val selectedCategory: StateFlow<DownloadCategory> = _selectedCategory.asStateFlow()

    private val _selectedStatusFilter = MutableStateFlow(StatusFilter.ALL)
    val selectedStatusFilter: StateFlow<StatusFilter> = _selectedStatusFilter.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    val filteredTasks: StateFlow<List<DownloadTaskWithSegments>> = combine(
        allTasks,
        _selectedCategory,
        _selectedStatusFilter,
        _searchQuery
    ) { tasks, category, statusFilter, query ->
        val trimmed = query.trim().lowercase()
        tasks.filter { item ->
            val task = item.task
            val matchesCat = category == DownloadCategory.ALL || task.categoryEnum == category
            val matchesStatus = when (statusFilter) {
                StatusFilter.ALL -> true
                StatusFilter.ACTIVE -> task.statusEnum in setOf(
                    DownloadStatus.DOWNLOADING,
                    DownloadStatus.QUEUED,
                    DownloadStatus.PROBING,
                    DownloadStatus.FINALIZING
                )
                StatusFilter.COMPLETED -> task.statusEnum == DownloadStatus.COMPLETED
                StatusFilter.PAUSED -> task.statusEnum in setOf(
                    DownloadStatus.PAUSED,
                    DownloadStatus.EXPIRED,
                    DownloadStatus.FAILED
                )
            }
            val matchesQuery = trimmed.isEmpty() ||
                task.fileName.lowercase().contains(trimmed) ||
                task.host.lowercase().contains(trimmed) ||
                task.mimeType.lowercase().contains(trimmed) ||
                task.url.lowercase().contains(trimmed)
            matchesCat && matchesStatus && matchesQuery
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    private val _addSheetState = MutableStateFlow(AddDownloadUiState())
    val addSheetState: StateFlow<AddDownloadUiState> = _addSheetState.asStateFlow()

    private val _grabberState = MutableStateFlow(GrabberUiState())
    val grabberState: StateFlow<GrabberUiState> = _grabberState.asStateFlow()

    private val _selectedInspectorTaskId = MutableStateFlow<Long?>(null)
    val selectedInspectorTaskId: StateFlow<Long?> = _selectedInspectorTaskId.asStateFlow()

    private val _snackbarMessages = MutableSharedFlow<String>(extraBufferCapacity = 32)
    val snackbarMessages: SharedFlow<String> = _snackbarMessages.asSharedFlow()

    private var activeProbeJob: Job? = null

    init {
        viewModelScope.launch {
            engine.events.collect { event ->
                val message = when (event) {
                    is EngineEvent.HostThrottled -> {
                        val codeText = if (event.statusCode > 0) "HTTP ${event.statusCode}" else "reset"
                        val retryText = if (event.retryAfterSec > 0L) " · Retry-After ${event.retryAfterSec}s" else ""
                        "HostLimits: ${event.host} ($codeText$retryText) → ${event.newCap} lanes"
                    }
                    is EngineEvent.SafeSwitchEngaged ->
                        "Safe Switch: ${event.host} (${event.reason}) → locked at ${event.lockedLanes} lane(s) to prevent block"
                    is EngineEvent.HostRecovered ->
                        "HostLimits recovered: ${event.host} raised to ${event.newCap} lanes"
                    is EngineEvent.WorkStolen -> null
                    is EngineEvent.MirrorSwitched ->
                        "Switched ${event.fileName} to mirror ${event.newHost}"
                    is EngineEvent.LinkExpired ->
                        "Link expired (${event.fileName}, HTTP ${event.statusCode}) — tap Refresh URL to resume"
                    is EngineEvent.ResumeInvalidated ->
                        "Server file changed for ${event.fileName} — restarted from byte 0"
                    is EngineEvent.ChecksumMismatch ->
                        "Checksum mismatch detected on ${event.fileName}"
                    is EngineEvent.DownloadCompleted -> {
                        val check = if (event.checksumStatus == ChecksumStatus.VERIFIED) " (Checksum verified)" else ""
                        "Saved ${event.fileName} to Downloads/Velo$check"
                    }
                    is EngineEvent.DownloadFailed ->
                        "Transfer failed (${event.fileName}): ${event.reason}"
                    is EngineEvent.InfoNotice -> event.message
                }
                if (message != null) {
                    _snackbarMessages.tryEmit(message)
                }
            }
        }
    }

    fun selectCategory(category: DownloadCategory) {
        _selectedCategory.value = category
    }

    fun selectStatusFilter(filter: StatusFilter) {
        _selectedStatusFilter.value = filter
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun selectInspectorTask(taskId: Long?) {
        _selectedInspectorTaskId.value = taskId
    }

    fun openAddSheet(
        prefillUrl: String = "",
        sourceLabel: String? = null,
        autoProbe: Boolean = false,
        prefillHeaders: String = "",
        prefillFileName: String = ""
    ) {
        val prefs = preferences.value
        if (prefillUrl.isNotBlank()) {
            engine.preWarmUrl(prefillUrl)
        }
        _addSheetState.value = AddDownloadUiState(
            isVisible = true,
            urlInput = prefillUrl,
            fileNameInput = prefillFileName,
            connections = prefs.defaultConnections,
            laneMode = prefs.defaultLaneMode,
            safeSwitchEnabled = prefs.safeSwitchEnabled,
            priority = QueuePriority.NORMAL,
            perTaskSpeedLimitKBps = 0,
            autoExtract = prefs.autoExtractArchives,
            customHeadersInput = prefillHeaders,
            mirrorUrlsInput = "",
            expectedChecksumInput = "",
            probeState = ProbeUiState.Idle,
            duplicateCandidate = null,
            sourceLabel = sourceLabel
        )
        if (prefillUrl.isNotBlank()) {
            checkDuplicateCandidate(prefillUrl, null, prefillFileName, -1L)
        }
        if (autoProbe && prefillUrl.isNotBlank()) {
            probeCurrentUrl()
        }
    }

    fun dismissAddSheet() {
        activeProbeJob?.cancel()
        _addSheetState.update { it.copy(isVisible = false) }
    }

    fun updateAddUrl(url: String) {
        val trimmed = url.trim()
        val isHttp = trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        if (isHttp) {
            // Speculative DNS + TLS pre-warming as soon as user pastes a link
            engine.preWarmUrl(trimmed)
        }
        val inferredName = if (isHttp) {
            val candidate = HttpProbeClient.resolveFileName(null, trimmed, null)
            if (candidate.startsWith("velo_file_")) "" else candidate
        } else ""
        _addSheetState.update { state ->
            state.copy(
                urlInput = url,
                fileNameInput = if (state.fileNameInput.isBlank()) inferredName else state.fileNameInput,
                probeState = ProbeUiState.Idle,
                duplicateCandidate = null
            )
        }
        if (isHttp) {
            checkDuplicateCandidate(trimmed, null, inferredName, -1L)
        }
    }

    private fun checkDuplicateCandidate(url: String, eTag: String?, fileName: String, totalBytes: Long) {
        viewModelScope.launch {
            val match = repository.findDuplicateCandidates(
                url = url,
                eTag = eTag,
                fileName = fileName,
                totalBytes = totalBytes
            ).firstOrNull()
            if (match != null && _addSheetState.value.urlInput.trim() == url.trim()) {
                _addSheetState.update { it.copy(duplicateCandidate = match) }
            }
        }
    }

    fun dismissDuplicateWarning() {
        _addSheetState.update { it.copy(duplicateCandidate = null) }
    }

    fun resumeDuplicateCandidate(taskId: Long) {
        activeProbeJob?.cancel()
        _addSheetState.update { it.copy(isVisible = false, duplicateCandidate = null) }
        val existing = allTasks.value.firstOrNull { it.task.id == taskId }?.task
        if (existing?.statusEnum == DownloadStatus.COMPLETED) {
            _selectedInspectorTaskId.value = taskId
            _snackbarMessages.tryEmit("Opened existing completed file: ${existing.fileName}")
        } else {
            engine.startOrResume(taskId)
            _snackbarMessages.tryEmit("Resumed existing download instead of duplicating")
        }
    }

    fun updateAddFileName(name: String) {
        _addSheetState.update { it.copy(fileNameInput = name) }
    }

    fun updateAddConnections(count: Int) {
        _addSheetState.update { it.copy(connections = count.coerceIn(1, SegmentPlanner.MAX_USER_LANES)) }
    }

    fun updateAddLaneMode(mode: LaneMode) {
        _addSheetState.update { state ->
            val adjustedConnections = when (mode) {
                LaneMode.SINGLE_FIXED -> state.connections
                LaneMode.FIXED_CUSTOM, LaneMode.GRADUAL_STEP -> state.connections.coerceAtLeast(2)
            }
            state.copy(laneMode = mode, connections = adjustedConnections)
        }
    }

    fun updateAddSafeSwitch(enabled: Boolean) {
        _addSheetState.update { it.copy(safeSwitchEnabled = enabled) }
    }

    fun updateAddPriority(priority: QueuePriority) {
        _addSheetState.update { it.copy(priority = priority) }
    }

    fun updateAddSpeedLimitKBps(kbps: Int) {
        _addSheetState.update { it.copy(perTaskSpeedLimitKBps = kbps.coerceIn(0, 51200)) }
    }

    fun updateAddAutoExtract(enabled: Boolean) {
        _addSheetState.update { it.copy(autoExtract = enabled) }
    }

    fun updateAddCustomHeaders(headers: String) {
        _addSheetState.update { it.copy(customHeadersInput = headers) }
    }

    fun updateAddMirrorUrls(mirrors: String) {
        _addSheetState.update { it.copy(mirrorUrlsInput = mirrors) }
    }

    fun updateAddExpectedChecksum(checksum: String) {
        _addSheetState.update { it.copy(expectedChecksumInput = checksum) }
    }

    fun probeCurrentUrl() {
        val url = _addSheetState.value.urlInput.trim()
        if (url.isBlank()) {
            _addSheetState.update { it.copy(probeState = ProbeUiState.Error("Enter an http:// or https:// URL first")) }
            return
        }
        val parsedHeaders = parseRawHeaders(_addSheetState.value.customHeadersInput)
        val userAgent = preferences.value.userAgentProfile.headerValue

        activeProbeJob?.cancel()
        activeProbeJob = viewModelScope.launch {
            _addSheetState.update { it.copy(probeState = ProbeUiState.Probing) }
            val result = probeClient.probe(url, parsedHeaders, userAgent)
            result.fold(
                onSuccess = { probe ->
                    val existingCap = repository.getHostLimit(probe.host)?.maxAllowedConnections
                    val currentState = _addSheetState.value
                    val suggestedLanes = when {
                        !probe.supportsRanges -> 1
                        currentState.laneMode == LaneMode.SINGLE_FIXED -> currentState.connections
                        currentState.laneMode == LaneMode.FIXED_CUSTOM && !currentState.safeSwitchEnabled ->
                            currentState.connections.coerceIn(1, SegmentPlanner.MAX_USER_LANES)
                        else -> {
                            val capped = if (currentState.safeSwitchEnabled && existingCap != null) {
                                minOf(currentState.connections, existingCap)
                            } else {
                                currentState.connections
                            }
                            SegmentPlanner.computeOptimalLanes(
                                totalBytes = probe.contentLength,
                                requestedConnections = capped,
                                supportsRanges = probe.supportsRanges,
                                strictFixed = true
                            )
                        }
                    }
                    val duplicate = repository.findDuplicateCandidates(
                        url = probe.finalUrl,
                        eTag = probe.eTag,
                        fileName = probe.fileName,
                        totalBytes = probe.contentLength
                    ).firstOrNull()
                    _addSheetState.update { state ->
                        state.copy(
                            fileNameInput = state.fileNameInput.ifBlank { probe.fileName },
                            connections = suggestedLanes,
                            probeState = ProbeUiState.Ready(probe, existingCap),
                            duplicateCandidate = duplicate ?: state.duplicateCandidate
                        )
                    }
                },
                onFailure = { err ->
                    _addSheetState.update {
                        it.copy(probeState = ProbeUiState.Error(err.message ?: "Failed to probe URL"))
                    }
                }
            )
        }
    }

    fun enqueueFromSheet(startImmediately: Boolean) {
        val state = _addSheetState.value
        val rawUrl = state.urlInput.trim()
        if (!rawUrl.startsWith("http://", ignoreCase = true) &&
            !rawUrl.startsWith("https://", ignoreCase = true)
        ) {
            _addSheetState.update { it.copy(probeState = ProbeUiState.Error("URL must start with http:// or https://")) }
            return
        }

        // Never block the modal sheet waiting for a slow probe — dismiss immediately!
        activeProbeJob?.cancel()
        _addSheetState.update { it.copy(isVisible = false) }

        viewModelScope.launch {
            val probe = (state.probeState as? ProbeUiState.Ready)?.result
            val finalUrl = probe?.finalUrl ?: rawUrl
            val host = probe?.host ?: runCatching { URI(finalUrl).host.orEmpty() }.getOrDefault("unknown")
            val resolvedFileName = HttpProbeClient.sanitizeFileName(
                state.fileNameInput.ifBlank {
                    probe?.fileName ?: HttpProbeClient.resolveFileName(null, finalUrl, null)
                }
            ).ifBlank { "velo_file_${System.currentTimeMillis() % 10000}.bin" }
            val mimeType = probe?.mimeType ?: "application/octet-stream"
            val category = probe?.category ?: DownloadCategory.classify(resolvedFileName, mimeType)
            val supportsRanges = probe?.supportsRanges ?: true
            val effectiveMode = if (!supportsRanges) LaneMode.SINGLE_FIXED else state.laneMode
            val requestedLanes = when (effectiveMode) {
                LaneMode.SINGLE_FIXED -> 1
                LaneMode.FIXED_CUSTOM, LaneMode.GRADUAL_STEP -> {
                    val userCount = state.connections.coerceIn(1, SegmentPlanner.MAX_USER_LANES)
                    if (probe != null) {
                        SegmentPlanner.computeOptimalLanes(
                            totalBytes = probe.contentLength,
                            requestedConnections = userCount,
                            supportsRanges = probe.supportsRanges,
                            strictFixed = true
                        )
                    } else {
                        userCount
                    }
                }
            }

            val entity = DownloadTaskEntity(
                url = finalUrl,
                originalUrl = rawUrl,
                fileName = resolvedFileName,
                host = host,
                mimeType = mimeType,
                category = category.name,
                totalBytes = probe?.contentLength ?: -1L,
                downloadedBytes = 0L,
                status = if (startImmediately) DownloadStatus.QUEUED.name else DownloadStatus.PAUSED.name,
                supportsRanges = supportsRanges,
                requestedConnections = requestedLanes,
                laneMode = effectiveMode.name,
                safeSwitchEnabled = state.safeSwitchEnabled,
                eTag = probe?.eTag,
                lastModified = probe?.lastModified,
                customHeadersSerialized = state.customHeadersInput.trim(),
                mirrorUrlsSerialized = state.mirrorUrlsInput.trim(),
                activeSourceUrl = finalUrl,
                priority = state.priority.level,
                protocol = probe?.protocol,
                serverHeader = probe?.serverHeader,
                tlsInfo = probe?.tlsInfo,
                probeLatencyMs = probe?.probeLatencyMs ?: -1L,
                redirectCount = probe?.redirectCount ?: 0,
                serverDigestHeader = probe?.serverDigestHeader,
                expectedChecksum = state.expectedChecksumInput.trim().ifBlank { null },
                speedLimitKBps = state.perTaskSpeedLimitKBps,
                autoExtract = state.autoExtract,
                isStreamManifest = StreamManifestEngine.isStreamManifestUrl(finalUrl, mimeType)
            )
            val newId = repository.insertTask(entity)
            if (startImmediately) {
                engine.enqueueAndSchedule(newId)
                val modeSummary = when (effectiveMode) {
                    LaneMode.SINGLE_FIXED -> "1 fixed lane"
                    LaneMode.FIXED_CUSTOM -> "$requestedLanes fixed lanes"
                    LaneMode.GRADUAL_STEP -> "1→$requestedLanes gradual"
                }
                val safeTag = if (state.safeSwitchEnabled) " · Safe Switch" else ""
                _snackbarMessages.tryEmit("Started $resolvedFileName ($modeSummary$safeTag)")
            } else {
                _snackbarMessages.tryEmit("Added $resolvedFileName (paused)")
            }
        }
    }

    fun startOrResumeTask(taskId: Long) = engine.startOrResume(taskId)

    fun pauseTask(taskId: Long) = engine.pause(taskId)

    fun pauseAllActive() {
        engine.pauseAll()
        _snackbarMessages.tryEmit("Paused all active transfers")
    }

    fun resumeAllPaused() {
        val paused = allTasks.value.filter {
            it.task.statusEnum == DownloadStatus.PAUSED ||
                it.task.statusEnum == DownloadStatus.QUEUED ||
                it.task.statusEnum == DownloadStatus.FAILED
        }
        if (paused.isEmpty()) return
        paused.forEach { engine.enqueueAndSchedule(it.task.id) }
        _snackbarMessages.tryEmit("Resumed ${paused.size} transfer(s)")
    }

    fun setTaskPriority(taskId: Long, priority: QueuePriority) {
        viewModelScope.launch {
            repository.updateTaskPriority(taskId, priority.level)
            _snackbarMessages.tryEmit("Priority set to ${priority.label}")
        }
    }

    fun refreshExpiredUrl(taskId: Long, newUrl: String) {
        engine.refreshUrlAndResume(taskId, newUrl)
    }

    fun updateTaskLaneConfig(
        taskId: Long,
        laneMode: LaneMode,
        requestedConnections: Int,
        safeSwitchEnabled: Boolean,
        speedLimitKBps: Int
    ) {
        engine.updateTaskLaneConfig(
            taskId = taskId,
            laneMode = laneMode,
            requestedConnections = requestedConnections,
            safeSwitchEnabled = safeSwitchEnabled,
            speedLimitKBps = speedLimitKBps
        )
    }

    fun updateTaskMirrors(taskId: Long, mirrorsRaw: String) {
        viewModelScope.launch {
            repository.updateTaskMirrors(taskId, mirrorsRaw.trim())
            _snackbarMessages.tryEmit("Updated failover mirrors")
        }
    }

    fun verifyExpectedChecksum(taskId: Long, expectedInput: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val task = repository.getTaskById(taskId) ?: return@launch
            val cleaned = expectedInput.trim().ifBlank { null }
            var sha256 = task.computedSha256
            var md5 = task.computedMd5

            // Compute on-demand if not yet computed and we have either exportedUri or stagingFile
            if (sha256.isNullOrBlank()) {
                val staging = task.stagingPath.takeIf { it.isNotBlank() }?.let(::File)
                if (staging != null && staging.exists()) {
                    val report = ChecksumVerifier.computeAndVerify(staging, cleaned, task.serverDigestHeader)
                    sha256 = report?.sha256
                    md5 = report?.md5
                } else if (!task.exportedUri.isNullOrBlank()) {
                    runCatching {
                        val resolver = getApplication<Application>().contentResolver
                        resolver.openInputStream(Uri.parse(task.exportedUri))?.use { stream ->
                            val sha = MessageDigest.getInstance("SHA-256")
                            val m = MessageDigest.getInstance("MD5")
                            val buf = ByteArray(128 * 1024)
                            while (true) {
                                val r = stream.read(buf)
                                if (r <= 0) break
                                sha.update(buf, 0, r)
                                m.update(buf, 0, r)
                            }
                            sha256 = sha.digest().joinToString("") { "%02x".format(it) }
                            md5 = m.digest().joinToString("") { "%02x".format(it) }
                        }
                    }
                }
            }

            val status = ChecksumVerifier.evaluateStatus(sha256, md5, cleaned, task.serverDigestHeader)
            repository.updateTaskChecksum(taskId, cleaned, sha256, md5, status.name)
            val msg = when (status) {
                ChecksumStatus.VERIFIED -> "Checksum verified — file is intact"
                ChecksumStatus.MISMATCH -> "Checksum mismatch — file does not match expected hash"
                ChecksumStatus.COMPUTED -> "Computed SHA-256 & MD5 hashes"
                ChecksumStatus.NONE -> "Saved expected checksum for verification on completion"
            }
            _snackbarMessages.tryEmit(msg)
        }
    }

    fun deleteTask(taskId: Long, deleteFileFromDevice: Boolean = false) {
        if (_selectedInspectorTaskId.value == taskId) {
            _selectedInspectorTaskId.value = null
        }
        engine.deleteTask(taskId, deleteLocalFile = deleteFileFromDevice)
        _snackbarMessages.tryEmit(
            if (deleteFileFromDevice) "Removed download and deleted file" else "Removed download link"
        )
    }

    // Grabber Actions
    fun updateGrabberAddressInput(input: String) {
        _grabberState.update { it.copy(addressBarInput = input) }
    }

    fun navigateGrabberTo(rawInput: String) {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return
        val target = when {
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            trimmed.contains('.') && !trimmed.contains(' ') -> "https://$trimmed"
            else -> "https://duckduckgo.com/?q=${java.net.URLEncoder.encode(trimmed, "UTF-8")}"
        }
        _grabberState.update {
            it.copy(
                currentUrl = target,
                addressBarInput = target,
                isLoading = true,
                progress = 10
            )
        }
    }

    fun onGrabberPageUpdate(url: String?, title: String?, loading: Boolean, progress: Int) {
        _grabberState.update { state ->
            state.copy(
                currentUrl = url ?: state.currentUrl,
                addressBarInput = if (!loading && !url.isNullOrBlank()) url else state.addressBarInput,
                pageTitle = title?.takeIf { it.isNotBlank() } ?: state.pageTitle,
                isLoading = loading,
                progress = progress
            )
        }
    }

    fun recordCapturedResource(resource: CapturedResource) {
        _grabberState.update { state ->
            if (state.capturedResources.any { it.url == resource.url }) {
                state
            } else {
                state.copy(
                    capturedResources = (listOf(resource) + state.capturedResources).take(60)
                )
            }
        }
    }

    fun setGrabberSheetVisible(visible: Boolean) {
        _grabberState.update { it.copy(showDetectedSheet = visible) }
    }

    fun clearCapturedResources() {
        _grabberState.update { it.copy(capturedResources = emptyList()) }
    }

    // Settings & HostLimits Actions
    fun setThemeMode(mode: ThemeMode) { viewModelScope.launch { prefsRepo.setThemeMode(mode) } }
    fun setAccent(accent: AccentPreset) { viewModelScope.launch { prefsRepo.setAccent(accent) } }
    fun setDefaultConnections(count: Int) { viewModelScope.launch { prefsRepo.setDefaultConnections(count) } }
    fun setMaxConcurrentDownloads(count: Int) { viewModelScope.launch { prefsRepo.setMaxConcurrentDownloads(count) } }
    fun setWifiOnly(enabled: Boolean) { viewModelScope.launch { prefsRepo.setWifiOnly(enabled) } }
    fun setChargeOnly(enabled: Boolean) { viewModelScope.launch { prefsRepo.setChargeOnly(enabled) } }
    fun setWorkStealingEnabled(enabled: Boolean) { viewModelScope.launch { prefsRepo.setWorkStealingEnabled(enabled) } }
    fun setGradualRampUpEnabled(enabled: Boolean) { viewModelScope.launch { prefsRepo.setGradualRampUpEnabled(enabled) } }
    fun setStalledWatchdogEnabled(enabled: Boolean) { viewModelScope.launch { prefsRepo.setStalledWatchdogEnabled(enabled) } }
    fun setPerHostFairnessEnabled(enabled: Boolean) { viewModelScope.launch { prefsRepo.setPerHostFairnessEnabled(enabled) } }
    fun setAdaptiveBufferEnabled(enabled: Boolean) { viewModelScope.launch { prefsRepo.setAdaptiveBufferEnabled(enabled) } }
    fun setAutoChecksumEnabled(enabled: Boolean) { viewModelScope.launch { prefsRepo.setAutoChecksumEnabled(enabled) } }
    fun setAutoRecoverHostLimits(enabled: Boolean) { viewModelScope.launch { prefsRepo.setAutoRecoverHostLimits(enabled) } }
    fun setSpeedLimitKBps(kbps: Int) { viewModelScope.launch { prefsRepo.setSpeedLimitKBps(kbps) } }
    fun setUserAgentProfile(profile: UserAgentProfile) { viewModelScope.launch { prefsRepo.setUserAgentProfile(profile) } }
    fun setScheduleEnabled(enabled: Boolean) { viewModelScope.launch { prefsRepo.setScheduleEnabled(enabled) } }
    fun setScheduleWindow(startHour: Int, endHour: Int) { viewModelScope.launch { prefsRepo.setScheduleWindow(startHour, endHour) } }
    fun setMultiSocketMode(enabled: Boolean) { viewModelScope.launch { prefsRepo.setMultiSocketMode(enabled) } }
    fun setAdaptiveLaneAimd(enabled: Boolean) { viewModelScope.launch { prefsRepo.setAdaptiveLaneAimd(enabled) } }
    fun setDefaultLaneMode(mode: LaneMode) { viewModelScope.launch { prefsRepo.setDefaultLaneMode(mode) } }
    fun setSafeSwitchEnabled(enabled: Boolean) { viewModelScope.launch { prefsRepo.setSafeSwitchEnabled(enabled) } }
    fun setDohProvider(provider: DohProvider) { viewModelScope.launch { prefsRepo.setDohProvider(provider) } }
    fun setEdgeRacingEnabled(enabled: Boolean) { viewModelScope.launch { prefsRepo.setEdgeRacingEnabled(enabled) } }
    fun setBdpSocketTuningEnabled(enabled: Boolean) { viewModelScope.launch { prefsRepo.setBdpSocketTuningEnabled(enabled) } }
    fun setMirrorSwarmingEnabled(enabled: Boolean) { viewModelScope.launch { prefsRepo.setMirrorSwarmingEnabled(enabled) } }
    fun setThermalGuardEnabled(enabled: Boolean) { viewModelScope.launch { prefsRepo.setThermalGuardEnabled(enabled) } }
    fun setAutoResumeOnBoot(enabled: Boolean) { viewModelScope.launch { prefsRepo.setAutoResumeOnBoot(enabled) } }
    fun setAutoExtractArchives(enabled: Boolean) { viewModelScope.launch { prefsRepo.setAutoExtractArchives(enabled) } }
    fun setCategorySubfoldersEnabled(enabled: Boolean) { viewModelScope.launch { prefsRepo.setCategorySubfoldersEnabled(enabled) } }
    fun setCookieSyncEnabled(enabled: Boolean) { viewModelScope.launch { prefsRepo.setCookieSyncEnabled(enabled) } }
    fun setGrabberAdBlockEnabled(enabled: Boolean) { viewModelScope.launch { prefsRepo.setGrabberAdBlockEnabled(enabled) } }
    fun setProxyConfig(
        type: ProxyType,
        host: String,
        port: Int,
        username: String,
        password: String,
        bypassHosts: String
    ) {
        viewModelScope.launch {
            prefsRepo.setProxyConfig(type, host, port, username, password, bypassHosts)
            _snackbarMessages.tryEmit(
                if (type == ProxyType.DIRECT) "Proxy disabled — using direct connections"
                else "Saved ${type.label} proxy ($host:$port)"
            )
        }
    }

    fun resetHostLimit(host: String) {
        viewModelScope.launch {
            hostLimitsGuard.resetHost(host)
            _snackbarMessages.tryEmit("Reset concurrency limit for $host")
        }
    }

    fun clearAllHostLimits() {
        viewModelScope.launch {
            hostLimitsGuard.clearAll()
            _snackbarMessages.tryEmit("Cleared all HostLimits entries")
        }
    }

    fun emitSnackbar(message: String) {
        _snackbarMessages.tryEmit(message)
    }

    private fun parseRawHeaders(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        return raw.lineSequence()
            .mapNotNull { line ->
                val idx = line.indexOf(':')
                if (idx <= 0) null
                else {
                    val k = line.substring(0, idx).trim()
                    val v = line.substring(idx + 1).trim()
                    if (k.isNotEmpty() && v.isNotEmpty()) k to v else null
                }
            }
            .toMap()
    }

    companion object {
        const val SAMPLE_TEST_URL = "https://proof.ovh.net/files/10Mb.dat"
    }
}
