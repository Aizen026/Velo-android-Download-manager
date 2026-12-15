package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.model.ChecksumStatus
import com.example.data.model.DownloadCategory
import com.example.data.model.DownloadStatus
import com.example.data.model.DownloadTaskWithSegments
import com.example.data.model.Formatters
import com.example.data.model.HostLimitEntity
import com.example.data.model.LaneMode
import com.example.data.model.QueuePriority
import com.example.data.prefs.AppPreferences
import com.example.engine.DeviceEnvironmentState
import com.example.engine.TaskTelemetry
import com.example.ui.components.GlassCard
import com.example.ui.components.MinimalHairlineDivider
import com.example.ui.components.StreamLaneBar
import com.example.ui.components.StreamPillBadge
import com.example.ui.theme.LocalGlassColors
import com.example.ui.theme.StreamMonoLarge
import com.example.ui.theme.StreamMonoMedium
import com.example.ui.theme.StreamMonoSmall
import com.example.ui.viewmodel.StatusFilter

@Composable
fun DownloadsScreen(
    allTasks: List<DownloadTaskWithSegments>,
    filteredTasks: List<DownloadTaskWithSegments>,
    telemetryMap: Map<Long, TaskTelemetry>,
    hostLimits: List<HostLimitEntity>,
    preferences: AppPreferences,
    deviceEnv: DeviceEnvironmentState,
    selectedCategory: DownloadCategory,
    selectedStatusFilter: StatusFilter,
    searchQuery: String,
    selectedInspectorTaskId: Long?,
    onSelectCategory: (DownloadCategory) -> Unit,
    onSelectStatusFilter: (StatusFilter) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onSelectTask: (Long) -> Unit,
    onAddUrlClick: () -> Unit,
    onTrySampleClick: () -> Unit,
    onOpenGrabberClick: () -> Unit,
    onPauseTask: (Long) -> Unit,
    onResumeTask: (Long) -> Unit,
    onPauseAll: () -> Unit,
    onResumeAll: () -> Unit,
    onDeleteTask: (Long) -> Unit,
    onSetPriority: (Long, QueuePriority) -> Unit,
    onUpdateLaneConfig: (Long, LaneMode, Int, Boolean, Int) -> Unit,
    onRefreshUrl: (Long, String) -> Unit,
    onUpdateMirrors: (Long, String) -> Unit,
    onVerifyChecksum: (Long, String) -> Unit,
    onOpenFile: (String, String) -> Unit,
    onShareFile: (String, String, String) -> Unit,
    onResetHostLimit: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var refreshUrlTaskId by remember { mutableStateOf<Long?>(null) }
    var refreshUrlDraft by remember { mutableStateOf("") }

    if (refreshUrlTaskId != null) {
        val targetId = refreshUrlTaskId!!
        AlertDialog(
            onDismissRequest = { refreshUrlTaskId = null },
            title = { Text("Refresh Download URL") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Paste a fresh link for this file to resume from the exact saved byte checkpoints.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = refreshUrlDraft,
                        onValueChange = { refreshUrlDraft = it },
                        label = { Text("New http(s):// URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onRefreshUrl(targetId, refreshUrlDraft)
                        refreshUrlTaskId = null
                    },
                    enabled = refreshUrlDraft.trim().startsWith("http", ignoreCase = true)
                ) {
                    Text("Resume")
                }
            },
            dismissButton = {
                TextButton(onClick = { refreshUrlTaskId = null }) { Text("Cancel") }
            }
        )
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val isExpanded = maxWidth >= 840.dp

        if (isExpanded) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                DownloadsListPane(
                    allTasks = allTasks,
                    filteredTasks = filteredTasks,
                    telemetryMap = telemetryMap,
                    preferences = preferences,
                    deviceEnv = deviceEnv,
                    selectedCategory = selectedCategory,
                    selectedStatusFilter = selectedStatusFilter,
                    searchQuery = searchQuery,
                    selectedTaskId = selectedInspectorTaskId,
                    onSelectCategory = onSelectCategory,
                    onSelectStatusFilter = onSelectStatusFilter,
                    onSearchQueryChange = onSearchQueryChange,
                    onSelectTask = onSelectTask,
                    onAddUrlClick = onAddUrlClick,
                    onTrySampleClick = onTrySampleClick,
                    onOpenGrabberClick = onOpenGrabberClick,
                    onPauseTask = onPauseTask,
                    onResumeTask = onResumeTask,
                    onPauseAll = onPauseAll,
                    onResumeAll = onResumeAll,
                    onDeleteTask = onDeleteTask,
                    onOpenRefreshUrl = { id, url ->
                        refreshUrlTaskId = id
                        refreshUrlDraft = url
                    },
                    onOpenFile = onOpenFile,
                    onShareFile = onShareFile,
                    modifier = Modifier
                        .weight(1.05f)
                        .fillMaxHeight()
                )

                val selectedTask = allTasks.firstOrNull { it.task.id == selectedInspectorTaskId }
                    ?: filteredTasks.firstOrNull()
                Box(
                    modifier = Modifier
                        .weight(0.95f)
                        .fillMaxHeight()
                        .padding(top = 12.dp, bottom = 16.dp)
                ) {
                    if (selectedTask != null) {
                        val hostLimit = hostLimits.firstOrNull { it.host == selectedTask.task.host }
                        InspectorContent(
                            item = selectedTask,
                            telemetry = telemetryMap[selectedTask.task.id],
                            hostLimit = hostLimit,
                            showBackHeader = false,
                            onBack = {},
                            onPause = { onPauseTask(selectedTask.task.id) },
                            onResume = { onResumeTask(selectedTask.task.id) },
                            onDelete = { onDeleteTask(selectedTask.task.id) },
                            onSetPriority = { onSetPriority(selectedTask.task.id, it) },
                            onUpdateLaneConfig = { mode, lanes, safe, speed ->
                                onUpdateLaneConfig(selectedTask.task.id, mode, lanes, safe, speed)
                            },
                            onRefreshUrl = { onRefreshUrl(selectedTask.task.id, it) },
                            onUpdateMirrors = { onUpdateMirrors(selectedTask.task.id, it) },
                            onVerifyChecksum = { onVerifyChecksum(selectedTask.task.id, it) },
                            onOpenFile = onOpenFile,
                            onShareFile = onShareFile,
                            onResetHostLimit = onResetHostLimit
                        )
                    } else {
                        GlassCard(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(28.dp)
                        ) {
                            Spacer(Modifier.weight(1f))
                            Text(
                                text = "Select any file to inspect lanes, HTTP/2 protocol, TLS cipher, SHA-256 checksums, mirrors, and host limits.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        } else {
            DownloadsListPane(
                allTasks = allTasks,
                filteredTasks = filteredTasks,
                telemetryMap = telemetryMap,
                preferences = preferences,
                deviceEnv = deviceEnv,
                selectedCategory = selectedCategory,
                selectedStatusFilter = selectedStatusFilter,
                searchQuery = searchQuery,
                selectedTaskId = null,
                onSelectCategory = onSelectCategory,
                onSelectStatusFilter = onSelectStatusFilter,
                onSearchQueryChange = onSearchQueryChange,
                onSelectTask = onSelectTask,
                onAddUrlClick = onAddUrlClick,
                onTrySampleClick = onTrySampleClick,
                onOpenGrabberClick = onOpenGrabberClick,
                onPauseTask = onPauseTask,
                onResumeTask = onResumeTask,
                onPauseAll = onPauseAll,
                onResumeAll = onResumeAll,
                onDeleteTask = onDeleteTask,
                onOpenRefreshUrl = { id, url ->
                    refreshUrlTaskId = id
                    refreshUrlDraft = url
                },
                onOpenFile = onOpenFile,
                onShareFile = onShareFile,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp)
            )
        }
    }
}

@Composable
private fun DownloadsListPane(
    allTasks: List<DownloadTaskWithSegments>,
    filteredTasks: List<DownloadTaskWithSegments>,
    telemetryMap: Map<Long, TaskTelemetry>,
    preferences: AppPreferences,
    deviceEnv: DeviceEnvironmentState,
    selectedCategory: DownloadCategory,
    selectedStatusFilter: StatusFilter,
    searchQuery: String,
    selectedTaskId: Long?,
    onSelectCategory: (DownloadCategory) -> Unit,
    onSelectStatusFilter: (StatusFilter) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onSelectTask: (Long) -> Unit,
    onAddUrlClick: () -> Unit,
    onTrySampleClick: () -> Unit,
    onOpenGrabberClick: () -> Unit,
    onPauseTask: (Long) -> Unit,
    onResumeTask: (Long) -> Unit,
    onPauseAll: () -> Unit,
    onResumeAll: () -> Unit,
    onDeleteTask: (Long) -> Unit,
    onOpenRefreshUrl: (Long, String) -> Unit,
    onOpenFile: (String, String) -> Unit,
    onShareFile: (String, String, String) -> Unit,
    modifier: Modifier = Modifier
) {
    var showSearchBar by remember { mutableStateOf(false) }

    val activeTaskIds = allTasks
        .asSequence()
        .filter { it.task.statusEnum == DownloadStatus.DOWNLOADING || it.task.statusEnum == DownloadStatus.PROBING }
        .map { it.task.id }
        .toSet()
    val activeTelemetry = telemetryMap.filterKeys { it in activeTaskIds }
    val aggregateSpeed = activeTelemetry.values.sumOf { it.speedBytesPerSec }
    val activeLanes = activeTelemetry.values.sumOf { it.activeWorkers }
    val activeCount = activeTaskIds.size
    val queuedCount = allTasks.count { it.task.statusEnum == DownloadStatus.QUEUED }
    val doneCount = allTasks.count { it.task.statusEnum == DownloadStatus.COMPLETED }
    val pausedCount = allTasks.count { it.task.statusEnum == DownloadStatus.PAUSED }

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(top = 12.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item(key = "header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.dashboard_title),
                        style = MaterialTheme.typography.headlineLarge,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    val envParts = buildList {
                        add(deviceEnv.networkLabel)
                        if (deviceEnv.availableStorageBytes > 0L) {
                            add("${Formatters.formatBytes(deviceEnv.availableStorageBytes)} free")
                        }
                        if (preferences.speedLimitKBps > 0) {
                            add("Cap ${Formatters.formatSpeedCapKBps(preferences.speedLimitKBps)}")
                        }
                        if (preferences.chargeOnly) {
                            add(if (deviceEnv.isCharging) "Charging" else "Unplugged")
                        }
                    }
                    Text(
                        text = envParts.joinToString(" · "),
                        style = StreamMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    IconButton(
                        onClick = {
                            showSearchBar = !showSearchBar
                            if (!showSearchBar) onSearchQueryChange("")
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("toggle_search_button")
                    ) {
                        Icon(
                            imageVector = if (showSearchBar) Icons.Default.Close else Icons.Default.Search,
                            contentDescription = "Search downloads"
                        )
                    }
                    if (activeCount > 0) {
                        IconButton(
                            onClick = onPauseAll,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("pause_all_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Pause,
                                contentDescription = stringResource(R.string.action_pause_all)
                            )
                        }
                    } else if (pausedCount > 0 || queuedCount > 0) {
                        IconButton(
                            onClick = onResumeAll,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("resume_all_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = stringResource(R.string.action_resume_all)
                            )
                        }
                    }
                }
            }
        }

        item(key = "search") {
            AnimatedVisibility(visible = showSearchBar) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChange,
                    placeholder = { Text("Search filename, host, or MIME…") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("search_downloads_input"),
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { onSearchQueryChange("") }) {
                                Icon(Icons.Default.Close, contentDescription = "Clear search")
                            }
                        }
                    }
                )
            }
        }

        item(key = "telemetry_card") {
            val activeTelemetries = telemetryMap.values
            val maxActiveMs = activeTelemetries.maxOfOrNull { it.activeDurationMs } ?: 0L
            val knownTotal = activeTelemetries.filter { it.totalBytes > 0L }.sumOf { it.totalBytes }
            val knownDone = activeTelemetries.filter { it.totalBytes > 0L }.sumOf { it.downloadedBytes }
            val smoothedTotalSpeed = activeTelemetries.sumOf {
                it.smoothedSpeedBytesPerSec.coerceAtLeast(it.speedBytesPerSec)
            }
            val globalRemainingSec = if (knownTotal > 0L && smoothedTotalSpeed > 0L) {
                (knownTotal - knownDone).coerceAtLeast(0L) / smoothedTotalSpeed
            } else -1L

            MinimalTelemetryStrip(
                aggregateSpeed = aggregateSpeed,
                activeLanes = activeLanes,
                activeCount = activeCount,
                queuedCount = queuedCount,
                doneCount = doneCount,
                totalCount = allTasks.size,
                activeTimeMs = maxActiveMs,
                globalRemainingSec = globalRemainingSec
            )
        }

        if (allTasks.isNotEmpty()) {
            item(key = "filters") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(StatusFilter.entries) { filter ->
                            FilterChip(
                                selected = selectedStatusFilter == filter,
                                onClick = { onSelectStatusFilter(filter) },
                                label = { Text(filter.label, style = MaterialTheme.typography.labelMedium) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                    selectedLabelColor = MaterialTheme.colorScheme.primary
                                ),
                                modifier = Modifier.testTag("status_filter_${filter.name.lowercase()}")
                            )
                        }
                        items(DownloadCategory.entries.filter { it != DownloadCategory.ALL }) { cat ->
                            FilterChip(
                                selected = selectedCategory == cat,
                                onClick = {
                                    onSelectCategory(if (selectedCategory == cat) DownloadCategory.ALL else cat)
                                },
                                label = { Text(cat.label, style = MaterialTheme.typography.labelMedium) },
                                modifier = Modifier.testTag("category_filter_${cat.name.lowercase()}")
                            )
                        }
                    }
                }
            }
        }

        if (allTasks.isEmpty()) {
            item(key = "empty_hero") {
                MinimalEmptyStateCard(
                    onAddUrlClick = onAddUrlClick,
                    onOpenGrabberClick = onOpenGrabberClick,
                    onTrySampleClick = onTrySampleClick
                )
            }
        } else if (filteredTasks.isEmpty()) {
            item(key = "empty_filtered") {
                GlassCard(contentPadding = PaddingValues(20.dp)) {
                    Text("No matching files", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Adjust your status, category, or search filter.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            items(filteredTasks, key = { it.task.id }) { item ->
                DownloadItemCard(
                    item = item,
                    telemetry = telemetryMap[item.task.id],
                    isSelected = selectedTaskId == item.task.id,
                    onClick = { onSelectTask(item.task.id) },
                    onPause = { onPauseTask(item.task.id) },
                    onResume = { onResumeTask(item.task.id) },
                    onDelete = { onDeleteTask(item.task.id) },
                    onRefreshUrl = { onOpenRefreshUrl(item.task.id, item.task.url) },
                    onOpenFile = onOpenFile,
                    onShareFile = onShareFile
                )
            }
        }
    }
}

@Composable
private fun MinimalTelemetryStrip(
    aggregateSpeed: Long,
    activeLanes: Int,
    activeCount: Int,
    queuedCount: Int,
    doneCount: Int,
    totalCount: Int,
    activeTimeMs: Long,
    globalRemainingSec: Long
) {
    val glass = LocalGlassColors.current
    GlassCard(
        elevated = activeCount > 0,
        accentBorder = activeCount > 0,
        cornerRadius = 16.dp,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = Formatters.formatSpeed(aggregateSpeed),
                    style = StreamMonoLarge,
                    color = if (aggregateSpeed > 0L) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                )
                val timingLine = if (activeCount > 0) {
                    val eta = if (globalRemainingSec >= 0L) Formatters.formatDurationSeconds(globalRemainingSec) else "est…"
                    "Active ${Formatters.formatClockMs(activeTimeMs)} · $eta left"
                } else {
                    "Idle · Ready for multi-lane transfers"
                }
                Text(
                    text = timingLine,
                    style = StreamMonoSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            StreamPillBadge(
                text = if (activeLanes > 0) "$activeLanes LANES" else "IDLE",
                color = if (activeLanes > 0) glass.success else MaterialTheme.colorScheme.onSurfaceVariant,
                showDot = activeLanes > 0
            )
        }

        Spacer(Modifier.height(10.dp))
        MinimalHairlineDivider()
        Spacer(Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            CompactMetricLabel("ACTIVE", activeCount.toString(), MaterialTheme.colorScheme.primary)
            CompactMetricLabel("QUEUED", queuedCount.toString(), glass.warning)
            CompactMetricLabel("DONE", doneCount.toString(), glass.success)
            CompactMetricLabel("TOTAL", totalCount.toString(), MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
private fun CompactMetricLabel(label: String, value: String, color: Color) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = StreamMonoSmall,
            color = color
        )
    }
}

@Composable
private fun MinimalEmptyStateCard(
    onAddUrlClick: () -> Unit,
    onOpenGrabberClick: () -> Unit,
    onTrySampleClick: () -> Unit
) {
    GlassCard(
        elevated = true,
        cornerRadius = 18.dp,
        contentPadding = PaddingValues(0.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(132.dp)
        ) {
            Image(
                painter = painterResource(id = R.drawable.img_slipstream_hero_1797239737308),
                contentDescription = "Velo minimalist speed banner",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color(0x33080B12), Color(0xDD080B12))
                        )
                    )
            )
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(16.dp)
            ) {
                Text(
                    text = stringResource(R.string.empty_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = Color.White
                )
                Text(
                    text = "HTTP/2 · Direct FileChannel · Work-Stealing · SHA-256",
                    style = StreamMonoSmall,
                    color = Color(0xFFD0DCEB)
                )
            }
        }

        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onAddUrlClick,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("empty_add_url_button")
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.action_paste_probe))
                }
                FilledTonalButton(
                    onClick = onOpenGrabberClick,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("empty_open_grabber_button")
                ) {
                    Icon(Icons.Default.Language, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.action_open_grabber))
                }
            }

            OutlinedButton(
                onClick = onTrySampleClick,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("empty_try_sample_button")
            ) {
                Icon(Icons.Default.Bolt, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("${stringResource(R.string.action_try_sample)} (10 MB)")
            }
        }
    }
}

@Composable
private fun DownloadItemCard(
    item: DownloadTaskWithSegments,
    telemetry: TaskTelemetry?,
    isSelected: Boolean,
    onClick: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onDelete: () -> Unit,
    onRefreshUrl: () -> Unit,
    onOpenFile: (String, String) -> Unit,
    onShareFile: (String, String, String) -> Unit
) {
    val task = item.task
    val status = task.statusEnum
    val glass = LocalGlassColors.current
    val downloaded = telemetry?.downloadedBytes ?: task.downloadedBytes
    val speed = telemetry?.speedBytesPerSec ?: 0L
    val activeDurationMs = telemetry?.activeDurationMs ?: task.activeDurationMs
    val remainingSec = telemetry?.remainingSeconds ?: -1L
    val activeWorkers = telemetry?.activeWorkers ?: task.activeConnections
    val stealCount = telemetry?.workStealCount ?: task.workStealCount
    val sourceHost = telemetry?.activeSourceHost?.takeIf { it.isNotBlank() } ?: task.host
    val mirrorCount = task.parsedMirrors().size

    val progress = if (task.totalBytes > 0L) {
        (downloaded.toDouble() / task.totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
    } else if (status == DownloadStatus.COMPLETED) 1f else 0f

    val statusColor = when (status) {
        DownloadStatus.DOWNLOADING, DownloadStatus.FINALIZING -> MaterialTheme.colorScheme.primary
        DownloadStatus.COMPLETED -> glass.success
        DownloadStatus.PAUSED, DownloadStatus.QUEUED, DownloadStatus.PROBING -> glass.warning
        DownloadStatus.EXPIRED, DownloadStatus.FAILED -> glass.danger
    }

    GlassCard(
        elevated = isSelected || status == DownloadStatus.DOWNLOADING,
        accentBorder = isSelected || status == DownloadStatus.DOWNLOADING,
        cornerRadius = 16.dp,
        contentPadding = PaddingValues(14.dp),
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("download_card_${task.id}")
    ) {
        // Row 1: Extension badge, Filename, Priority, Primary action
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(statusColor.copy(alpha = 0.12f))
                    .border(0.75.dp, statusColor.copy(alpha = 0.28f), RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center
            ) {
                val ext = task.fileExtension
                if (ext.isNotEmpty() && ext.length <= 4) {
                    Text(
                        text = ext,
                        style = StreamMonoSmall,
                        color = statusColor,
                        maxLines = 1
                    )
                } else {
                    Icon(
                        imageVector = categoryIcon(task.categoryEnum),
                        contentDescription = task.categoryEnum.label,
                        tint = statusColor,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = task.fileName,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (task.priorityEnum == QueuePriority.HIGH) {
                        StreamPillBadge(text = "HIGH", color = MaterialTheme.colorScheme.primary)
                    }
                    if (telemetry?.safeSwitchTripped == true && status == DownloadStatus.DOWNLOADING) {
                        StreamPillBadge(text = "SAFE ${telemetry.safeLaneCap}L", color = glass.warning)
                    }
                }
                Spacer(Modifier.height(2.dp))
                // High-info file metadata line
                val metaLine = buildList {
                    add(sourceHost)
                    task.protocol?.let { add(it) }
                    if (task.supportsRanges) {
                        val modeTag = when (task.laneModeEnum) {
                            LaneMode.SINGLE_FIXED -> "1L FIXED"
                            LaneMode.FIXED_CUSTOM -> if (status == DownloadStatus.DOWNLOADING) {
                                "${activeWorkers.coerceAtLeast(1)}/${task.requestedConnections}L"
                            } else {
                                "${task.requestedConnections}L FIXED"
                            }
                            LaneMode.GRADUAL_STEP -> if (status == DownloadStatus.DOWNLOADING) {
                                "${activeWorkers.coerceAtLeast(1)}/${task.requestedConnections}L 1→N"
                            } else {
                                "1→${task.requestedConnections}L"
                            }
                        }
                        add(modeTag)
                    } else {
                        add("1L")
                    }
                    if (task.safeSwitchEnabled && telemetry?.safeSwitchTripped != true) {
                        add("SAFE")
                    }
                    if (mirrorCount > 0) add("+${mirrorCount}M")
                }.joinToString(" · ")

                Text(
                    text = metaLine,
                    style = StreamMonoSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(Modifier.width(4.dp))

            when (status) {
                DownloadStatus.DOWNLOADING, DownloadStatus.PROBING -> {
                    IconButton(
                        onClick = onPause,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("pause_task_${task.id}")
                    ) {
                        Icon(
                            Icons.Default.Pause,
                            contentDescription = stringResource(R.string.action_pause),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                DownloadStatus.EXPIRED -> {
                    IconButton(
                        onClick = onRefreshUrl,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("refresh_url_task_${task.id}")
                    ) {
                        Icon(
                            Icons.Default.Key,
                            contentDescription = "Refresh expired URL",
                            tint = glass.warning
                        )
                    }
                }
                DownloadStatus.PAUSED, DownloadStatus.QUEUED -> {
                    IconButton(
                        onClick = onResume,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("resume_task_${task.id}")
                    ) {
                        Icon(
                            Icons.Default.PlayArrow,
                            contentDescription = stringResource(R.string.action_resume),
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
                DownloadStatus.FAILED -> {
                    IconButton(
                        onClick = onResume,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("retry_task_${task.id}")
                    ) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = stringResource(R.string.action_retry),
                            tint = glass.danger
                        )
                    }
                }
                DownloadStatus.COMPLETED -> {
                    val uri = task.exportedUri
                    if (!uri.isNullOrBlank()) {
                        IconButton(
                            onClick = { onOpenFile(uri, task.mimeType) },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("open_task_${task.id}")
                        ) {
                            Icon(
                                Icons.Default.OpenInNew,
                                contentDescription = stringResource(R.string.action_open),
                                tint = glass.success
                            )
                        }
                    }
                }
                else -> Unit
            }
        }

        Spacer(Modifier.height(10.dp))

        // Razor-thin precision multi-lane progress bar
        StreamLaneBar(
            totalBytes = task.totalBytes,
            fallbackProgress = progress,
            liveSegments = telemetry?.liveSegments.orEmpty(),
            persistedSegments = item.segments,
            isActive = status == DownloadStatus.DOWNLOADING,
            barHeight = 4.dp
        )

        Spacer(Modifier.height(8.dp))

        // Row 2: Bytes + Percentage + Live speed / Checksum / Status
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val sizeInfo = if (task.totalBytes > 0L) {
                "${Formatters.formatBytes(downloaded)} / ${Formatters.formatBytes(task.totalBytes)} (${(progress * 100).toInt()}%)"
            } else {
                Formatters.formatBytes(downloaded)
            }
            Text(
                text = sizeInfo,
                style = StreamMonoSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                when (status) {
                    DownloadStatus.DOWNLOADING -> {
                        Text(
                            text = Formatters.formatSpeed(speed),
                            style = StreamMonoSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    DownloadStatus.COMPLETED -> {
                        if (task.checksumStatusEnum == ChecksumStatus.VERIFIED) {
                            Icon(
                                imageVector = Icons.Default.Verified,
                                contentDescription = "Checksum verified",
                                tint = glass.success,
                                modifier = Modifier.size(14.dp)
                            )
                        } else if (task.checksumStatusEnum == ChecksumStatus.MISMATCH) {
                            Icon(
                                imageVector = Icons.Default.WarningAmber,
                                contentDescription = "Checksum mismatch",
                                tint = glass.danger,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                        Text(
                            text = task.mimeType.substringAfter('/').take(12).uppercase(),
                            style = StreamMonoSmall,
                            color = glass.success
                        )
                        val uri = task.exportedUri
                        if (!uri.isNullOrBlank()) {
                            IconButton(
                                onClick = { onShareFile(uri, task.fileName, task.mimeType) },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    Icons.Default.Share,
                                    contentDescription = stringResource(R.string.action_share),
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                    else -> {
                        Text(
                            text = status.name,
                            style = StreamMonoSmall,
                            color = statusColor
                        )
                    }
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        Icons.Default.DeleteOutline,
                        contentDescription = stringResource(R.string.action_delete),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }

        // Row 3: Minimalist timing + technical detail footer
        val footerItems = buildList {
            if (status == DownloadStatus.DOWNLOADING) {
                add("Active ${Formatters.formatClockMs(activeDurationMs)}")
                val left = if (remainingSec >= 0L) "${Formatters.formatDurationSeconds(remainingSec)} left" else "Est…"
                add(left)
                if (stealCount > 0) add("Split ×$stealCount")
                val bufKb = (telemetry?.writeBufferBytes ?: 65536) / 1024
                add("${bufKb}KB buf")
            } else if (status == DownloadStatus.COMPLETED) {
                if (activeDurationMs > 0L) {
                    add("Took ${Formatters.formatDurationMs(activeDurationMs)}")
                    val avg = if (activeDurationMs >= 1000L) (downloaded * 1000L) / activeDurationMs else 0L
                    if (avg > 0L) add("Avg ${Formatters.formatSpeed(avg)}")
                }
                task.computedSha256?.let { add("SHA256 ${it.take(8)}…") }
            } else {
                if (activeDurationMs > 0L) add("Active ${Formatters.formatClockMs(activeDurationMs)}")
                if (!task.errorMessage.isNullOrBlank()) {
                    add(task.errorMessage.take(44))
                } else {
                    add(task.mimeType)
                }
            }
        }

        if (footerItems.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            MinimalHairlineDivider()
            Spacer(Modifier.height(6.dp))
            Text(
                text = footerItems.joinToString(" · "),
                style = StreamMonoSmall,
                color = if (status == DownloadStatus.EXPIRED || status == DownloadStatus.FAILED) {
                    glass.danger
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

fun categoryIcon(category: DownloadCategory): ImageVector = when (category) {
    DownloadCategory.VIDEO -> Icons.Default.VideoFile
    DownloadCategory.AUDIO -> Icons.Default.AudioFile
    DownloadCategory.ARCHIVES -> Icons.Default.FolderZip
    DownloadCategory.DOCUMENTS -> Icons.Default.Description
    DownloadCategory.IMAGES -> Icons.Default.Image
    DownloadCategory.APPS -> Icons.Default.Android
    else -> Icons.Default.InsertDriveFile
}
