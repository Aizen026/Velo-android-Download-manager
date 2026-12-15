package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.model.ChecksumStatus
import com.example.data.model.DownloadStatus
import com.example.data.model.DownloadTaskWithSegments
import com.example.data.model.Formatters
import com.example.data.model.HostLimitEntity
import com.example.data.model.LaneMode
import com.example.data.model.QueuePriority
import com.example.data.model.SegmentStatus
import com.example.engine.LiveSegmentSnapshot
import com.example.engine.SegmentPlanner
import com.example.engine.TaskTelemetry
import com.example.ui.components.GlassCard
import com.example.ui.components.MinimalHairlineDivider
import com.example.ui.components.StreamLaneBar
import com.example.ui.components.StreamPillBadge
import com.example.ui.components.ThroughputSparkline
import com.example.ui.theme.LocalGlassColors
import com.example.ui.theme.StreamMonoLarge
import com.example.ui.theme.StreamMonoMedium
import com.example.ui.theme.StreamMonoSmall

private val PER_TASK_SPEED_PRESETS = listOf(0, 512, 1024, 2048, 5120, 10240)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InspectorContent(
    item: DownloadTaskWithSegments,
    telemetry: TaskTelemetry?,
    hostLimit: HostLimitEntity?,
    showBackHeader: Boolean,
    onBack: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onDelete: () -> Unit,
    onSetPriority: (QueuePriority) -> Unit,
    onUpdateLaneConfig: (LaneMode, Int, Boolean, Int) -> Unit,
    onRefreshUrl: (String) -> Unit,
    onUpdateMirrors: (String) -> Unit,
    onVerifyChecksum: (String) -> Unit,
    onOpenFile: (String, String) -> Unit,
    onShareFile: (String, String, String) -> Unit,
    onResetHostLimit: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val task = item.task
    val status = task.statusEnum
    val glass = LocalGlassColors.current
    val clipboard = LocalClipboardManager.current

    val downloaded = telemetry?.downloadedBytes ?: task.downloadedBytes
    val speed = telemetry?.speedBytesPerSec ?: 0L
    val peakSpeed = maxOf(telemetry?.peakSpeedBytesPerSec ?: 0L, task.peakSpeedBytesPerSec)
    val activeDurationMs = telemetry?.activeDurationMs ?: task.activeDurationMs
    val remainingSec = telemetry?.remainingSeconds ?: -1L
    val avgSpeed = if (activeDurationMs >= 1000L && downloaded > 0L) {
        (downloaded * 1000L) / activeDurationMs
    } else 0L
    val activeWorkers = telemetry?.activeWorkers ?: task.activeConnections
    val stealCount = telemetry?.workStealCount ?: task.workStealCount
    val writeBufKb = (telemetry?.writeBufferBytes ?: 65536) / 1024
    val stallRecoveries = telemetry?.stallRecoveries ?: 0
    val hedges = telemetry?.hedgedCompletions ?: 0
    val progress = if (task.totalBytes > 0L) {
        (downloaded.toDouble() / task.totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
    } else if (status == DownloadStatus.COMPLETED) 1f else 0f

    var expectedHashDraft by remember(task.id, task.expectedChecksum) {
        mutableStateOf(task.expectedChecksum.orEmpty())
    }
    var refreshUrlDraft by remember(task.id, task.url) { mutableStateOf(task.url) }
    var mirrorsDraft by remember(task.id, task.mirrorUrlsSerialized) {
        mutableStateOf(task.mirrorUrlsSerialized)
    }
    var draftLaneMode by remember(task.id, task.laneMode) { mutableStateOf(task.laneModeEnum) }
    var draftLaneCount by remember(task.id, task.requestedConnections) {
        mutableIntStateOf(task.requestedConnections.coerceIn(1, SegmentPlanner.MAX_USER_LANES))
    }
    var draftSafeSwitch by remember(task.id, task.safeSwitchEnabled) {
        mutableStateOf(task.safeSwitchEnabled)
    }
    var draftSpeedLimitKBps by remember(task.id, task.speedLimitKBps) {
        mutableIntStateOf(task.speedLimitKBps)
    }

    val segmentsForDisplay: List<LiveSegmentSnapshot> = telemetry?.liveSegments?.takeIf { it.isNotEmpty() }
        ?: item.segments.sortedBy { it.startByte }.map {
            LiveSegmentSnapshot(
                segmentId = it.id,
                segmentIndex = it.segmentIndex,
                startByte = it.startByte,
                endByte = it.endByte,
                currentByte = it.currentByte,
                speedBytesPerSec = 0L,
                status = it.statusEnum,
                wasStolen = it.wasStolen
            )
        }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = if (showBackHeader) 16.dp else 0.dp,
            end = if (showBackHeader) 16.dp else 0.dp,
            top = 8.dp,
            bottom = 104.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (showBackHeader) {
            item(key = "inspector_nav") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("inspector_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back to downloads"
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.inspector_title),
                        style = MaterialTheme.typography.headlineSmall
                    )
                }
            }
        }

        // 1. Minimalist Hero Summary + Timers + Controls
        item(key = "hero_summary") {
            GlassCard(
                elevated = true,
                accentBorder = status == DownloadStatus.DOWNLOADING,
                cornerRadius = 16.dp,
                contentPadding = PaddingValues(16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = task.fileName,
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(3.dp))
                        val subtitle = buildList {
                            add(task.host)
                            task.protocol?.let { add(it) }
                            add(task.mimeType)
                        }.joinToString(" · ")
                        Text(
                            text = subtitle,
                            style = StreamMonoSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    StreamPillBadge(
                        text = status.name,
                        color = when (status) {
                            DownloadStatus.COMPLETED -> glass.success
                            DownloadStatus.FAILED, DownloadStatus.EXPIRED -> glass.danger
                            DownloadStatus.DOWNLOADING -> MaterialTheme.colorScheme.primary
                            else -> glass.warning
                        },
                        showDot = status == DownloadStatus.DOWNLOADING
                    )
                }

                Spacer(Modifier.height(14.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom
                ) {
                    Column {
                        Text(
                            text = "${(progress * 100f).toInt()}%",
                            style = StreamMonoLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "${Formatters.formatBytes(downloaded)} / ${Formatters.formatBytes(task.totalBytes)}",
                            style = StreamMonoSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = Formatters.formatSpeed(speed),
                            style = StreamMonoMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "Peak ${Formatters.formatSpeed(peakSpeed)}",
                            style = StreamMonoSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                MinimalHairlineDivider()
                Spacer(Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    InspectorStatTile(
                        label = "Active Time",
                        value = Formatters.formatClockMs(activeDurationMs),
                        accent = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f)
                    )
                    InspectorStatTile(
                        label = "Remaining",
                        value = when {
                            status == DownloadStatus.COMPLETED -> "Done"
                            status == DownloadStatus.DOWNLOADING && remainingSec >= 0L ->
                                Formatters.formatDurationSeconds(remainingSec)
                            status == DownloadStatus.DOWNLOADING -> "Est…"
                            else -> "Paused"
                        },
                        accent = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.weight(1f)
                    )
                    InspectorStatTile(
                        label = "Avg Speed",
                        value = if (avgSpeed > 0L) Formatters.formatSpeed(avgSpeed) else "—",
                        accent = glass.success,
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(Modifier.height(12.dp))

                // Queue Priority Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Queue Priority",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        QueuePriority.entries.forEach { p ->
                            FilterChip(
                                selected = task.priorityEnum == p,
                                onClick = { onSetPriority(p) },
                                label = { Text(p.label, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    when (status) {
                        DownloadStatus.DOWNLOADING -> {
                            Button(
                                onClick = onPause,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("inspector_pause_button")
                            ) {
                                Icon(Icons.Default.Pause, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.action_pause))
                            }
                        }
                        DownloadStatus.PAUSED, DownloadStatus.QUEUED, DownloadStatus.FAILED, DownloadStatus.EXPIRED -> {
                            Button(
                                onClick = onResume,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("inspector_resume_button")
                            ) {
                                Icon(
                                    if (status == DownloadStatus.FAILED) Icons.Default.Refresh else Icons.Default.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(if (status == DownloadStatus.FAILED) "Retry" else "Resume")
                            }
                        }
                        DownloadStatus.COMPLETED -> {
                            val uri = task.exportedUri
                            if (!uri.isNullOrBlank()) {
                                Button(
                                    onClick = { onOpenFile(uri, task.mimeType) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                ) {
                                    Icon(Icons.Default.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Open")
                                }
                                FilledTonalButton(
                                    onClick = { onShareFile(uri, task.fileName, task.mimeType) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                ) {
                                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Share")
                                }
                            }
                        }
                        else -> Unit
                    }

                    OutlinedButton(
                        onClick = onDelete,
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("inspector_delete_button")
                    ) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = stringResource(R.string.action_delete))
                    }
                }
            }
        }

        // 2. Live Throughput Graph & Multi-Lane Map
        item(key = "speed_and_lanes") {
            val samples = telemetry?.speedHistory.orEmpty()
            GlassCard(cornerRadius = 16.dp, contentPadding = PaddingValues(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = "Throughput & Lanes", style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        StreamPillBadge(text = "$activeWorkers/${segmentsForDisplay.size}L", color = MaterialTheme.colorScheme.primary)
                        if (stealCount > 0) {
                            StreamPillBadge(text = "SPLIT ×$stealCount", color = MaterialTheme.colorScheme.secondary)
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                ThroughputSparkline(samples = samples)
                Spacer(Modifier.height(12.dp))
                StreamLaneBar(
                    totalBytes = task.totalBytes,
                    fallbackProgress = progress,
                    liveSegments = telemetry?.liveSegments.orEmpty(),
                    persistedSegments = item.segments,
                    isActive = status == DownloadStatus.DOWNLOADING,
                    barHeight = 14.dp
                )
            }
        }

        // 2b. Live Per-Task Lane Switching & Speed Cap
        if (status != DownloadStatus.COMPLETED) {
            item(key = "live_lane_controls") {
                val hasChanges = draftLaneMode != task.laneModeEnum ||
                    draftLaneCount != task.requestedConnections ||
                    draftSafeSwitch != task.safeSwitchEnabled ||
                    draftSpeedLimitKBps != task.speedLimitKBps
                GlassCard(cornerRadius = 16.dp, contentPadding = PaddingValues(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Bolt,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(text = "Live Lane & Speed Controls", style = MaterialTheme.typography.titleMedium)
                        }
                        StreamPillBadge(
                            text = if (draftLaneMode == LaneMode.SINGLE_FIXED) "1 FIXED" else "${draftLaneMode.shortLabel} $draftLaneCount",
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        LaneMode.entries.forEach { mode ->
                            val selected = draftLaneMode == mode
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("inspector_lane_mode_${mode.key}"),
                                shape = RoundedCornerShape(10.dp),
                                color = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) MaterialTheme.colorScheme.primary else glass.glassBorder
                                ),
                                onClick = {
                                    draftLaneMode = mode
                                    if (mode != LaneMode.SINGLE_FIXED && draftLaneCount < 2) {
                                        draftLaneCount = 4
                                    }
                                }
                            ) {
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 4.dp)) {
                                    Text(
                                        text = mode.label,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    if (draftLaneMode != LaneMode.SINGLE_FIXED) {
                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (draftLaneMode == LaneMode.FIXED_CUSTOM) "Fixed Lanes" else "Max Gradual Cap",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilledTonalIconButton(
                                    onClick = { draftLaneCount = (draftLaneCount - 1).coerceAtLeast(1) },
                                    enabled = draftLaneCount > 1,
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(Icons.Default.Remove, contentDescription = "Decrease lanes")
                                }
                                Text(
                                    text = "$draftLaneCount",
                                    style = StreamMonoMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                FilledTonalIconButton(
                                    onClick = { draftLaneCount = (draftLaneCount + 1).coerceAtMost(SegmentPlanner.MAX_USER_LANES) },
                                    enabled = draftLaneCount < SegmentPlanner.MAX_USER_LANES,
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(Icons.Default.Add, contentDescription = "Increase lanes")
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Shield,
                            contentDescription = null,
                            tint = if (draftSafeSwitch) glass.success else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Safe Switch (Anti-Block)",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = draftSafeSwitch,
                            onCheckedChange = { draftSafeSwitch = it },
                            modifier = Modifier.testTag("inspector_safe_switch_toggle")
                        )
                    }

                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Per-Task Speed Cap: ${Formatters.formatSpeedCapKBps(draftSpeedLimitKBps)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        PER_TASK_SPEED_PRESETS.forEach { preset ->
                            FilterChip(
                                selected = draftSpeedLimitKBps == preset,
                                onClick = { draftSpeedLimitKBps = preset },
                                label = { Text(Formatters.formatSpeedCapKBps(preset), style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = {
                            onUpdateLaneConfig(
                                draftLaneMode,
                                if (draftLaneMode == LaneMode.SINGLE_FIXED) 1 else draftLaneCount,
                                draftSafeSwitch,
                                draftSpeedLimitKBps
                            )
                        },
                        enabled = hasChanges,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("inspector_apply_lanes_button")
                    ) {
                        Text(if (status == DownloadStatus.DOWNLOADING) "Apply Live (Zero Data Loss)" else "Save Lane & Speed Settings")
                    }
                }
            }
        }

        // 3. Complete File Intelligence Card
        item(key = "file_intelligence") {
            GlassCard(cornerRadius = 16.dp, contentPadding = PaddingValues(16.dp)) {
                Text(text = "File Intelligence", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                DiagnosticRow("File Name", task.fileName)
                DiagnosticRow("Extension / Category", "${task.fileExtension.ifBlank { "—" }} · ${task.categoryEnum.label}")
                DiagnosticRow("MIME Type", task.mimeType)
                if (task.isStreamManifest) {
                    DiagnosticRow("Transfer Engine", "Parallel HLS / MPEG-DASH Stream")
                }
                DiagnosticRow("Formatted Size", Formatters.formatBytes(task.totalBytes))
                DiagnosticRow("Exact Bytes", Formatters.formatExactBytes(task.totalBytes))
                DiagnosticRow("Downloaded Bytes", Formatters.formatExactBytes(downloaded))
                DiagnosticRow("Destination", if (task.exportedUri != null) "Downloads/Velo/${task.fileName}" else "Staging (in progress)")
                if (!task.extractedPath.isNullOrBlank()) {
                    DiagnosticRow("Auto-Extracted To", task.extractedPath)
                }
                DiagnosticRow("Per-Task Speed Cap", Formatters.formatSpeedCapKBps(task.speedLimitKBps))
                DiagnosticRow("Pre-Allocated Extents", if (task.preAllocated) "Yes (sparse-safe)" else "Dynamic")
                DiagnosticRow("Created", Formatters.formatTimestamp(task.createdAt))
                DiagnosticRow("Last Updated", Formatters.formatTimestamp(task.updatedAt))
            }
        }

        // 4. Network, Protocol & Engine Telemetry Card
        item(key = "network_diagnostics") {
            GlassCard(cornerRadius = 16.dp, contentPadding = PaddingValues(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = "Network & Protocol", style = MaterialTheme.typography.titleMedium)
                    IconButton(
                        onClick = { clipboard.setText(AnnotatedString(task.url)) },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = "Copy download URL",
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                DiagnosticRow("Active Host", telemetry?.activeSourceHost?.ifBlank { task.host } ?: task.host)
                DiagnosticRow("Source URL", task.url)
                if (task.originalUrl != task.url) {
                    DiagnosticRow("Original URL", task.originalUrl)
                }
                DiagnosticRow("HTTP Protocol", task.protocol ?: "Negotiating")
                DiagnosticRow("TLS / Cipher", task.tlsInfo ?: "Plain HTTP / N/A")
                DiagnosticRow("Server Banner", task.serverHeader ?: "Not advertised")
                DiagnosticRow("Probe Latency", if (task.probeLatencyMs > 0L) "${task.probeLatencyMs} ms" else "—")
                DiagnosticRow("Redirects Followed", "${task.redirectCount}")
                DiagnosticRow("Byte-Range Resume", if (task.supportsRanges) "HTTP 206 Partial" else "Single stream")
                DiagnosticRow("ETag Validator", task.eTag ?: "None")
                DiagnosticRow("Last-Modified", task.lastModified ?: "None")
                DiagnosticRow("Adaptive Write Buffer", "$writeBufKb KB / lane")
                DiagnosticRow("Watchdog / Tail Hedge", "$stallRecoveries recycled · $hedges hedged")
                DiagnosticRow("Custom Headers", "${task.parsedHeaders().size} header(s)")
                DiagnosticRow(
                    "HostLimits Ceiling",
                    if (hostLimit != null) {
                        "${hostLimit.maxAllowedConnections} lanes (${hostLimit.throttleHits}x hits · ${hostLimit.consecutiveHealthyRuns} healthy)"
                    } else {
                        "Unrestricted (${task.requestedConnections} requested)"
                    }
                )

                if (hostLimit != null) {
                    Spacer(Modifier.height(6.dp))
                    TextButton(onClick = { onResetHostLimit(hostLimit.host) }) {
                        Text("Reset HostLimits for ${hostLimit.host}")
                    }
                }
            }
        }

        // 5. End-to-End Integrity & Checksum Verification
        item(key = "checksum_card") {
            val csStatus = task.checksumStatusEnum
            val csColor = when (csStatus) {
                ChecksumStatus.VERIFIED -> glass.success
                ChecksumStatus.MISMATCH -> glass.danger
                ChecksumStatus.COMPUTED -> MaterialTheme.colorScheme.primary
                ChecksumStatus.NONE -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            GlassCard(cornerRadius = 16.dp, contentPadding = PaddingValues(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Verified,
                            contentDescription = null,
                            tint = csColor,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(text = "Integrity & Checksums", style = MaterialTheme.typography.titleMedium)
                    }
                    StreamPillBadge(text = csStatus.label.uppercase(), color = csColor)
                }
                Spacer(Modifier.height(8.dp))
                CopyableHashRow("SHA-256", task.computedSha256) {
                    clipboard.setText(AnnotatedString(it))
                }
                CopyableHashRow("MD5", task.computedMd5) {
                    clipboard.setText(AnnotatedString(it))
                }
                if (!task.serverDigestHeader.isNullOrBlank()) {
                    DiagnosticRow("Server Digest", task.serverDigestHeader)
                }

                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = expectedHashDraft,
                    onValueChange = { expectedHashDraft = it },
                    label = { Text("Expected SHA-256 or MD5") },
                    placeholder = { Text("Paste hash to verify file integrity") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                FilledTonalButton(
                    onClick = { onVerifyChecksum(expectedHashDraft) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("verify_checksum_button")
                ) {
                    Text(if (task.computedSha256.isNullOrBlank()) "Compute & Verify Checksum" else "Verify Against Expected Hash")
                }
            }
        }

        // 6. Expiring-Link Refresh & Failover Mirrors
        item(key = "mirrors_and_refresh") {
            GlassCard(
                accentBorder = status == DownloadStatus.EXPIRED,
                cornerRadius = 16.dp,
                contentPadding = PaddingValues(16.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Key,
                        contentDescription = null,
                        tint = if (status == DownloadStatus.EXPIRED) glass.warning else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(text = "Link Refresh & Failover Mirrors", style = MaterialTheme.typography.titleMedium)
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = refreshUrlDraft,
                    onValueChange = { refreshUrlDraft = it },
                    label = { Text("Active / Refreshed URL (preserves checkpoints)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { onRefreshUrl(refreshUrlDraft) },
                    enabled = refreshUrlDraft.trim().startsWith("http", ignoreCase = true),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("inspector_refresh_url_button")
                ) {
                    Text("Update URL & Resume From Checkpoints")
                }

                Spacer(Modifier.height(12.dp))
                MinimalHairlineDivider()
                Spacer(Modifier.height(10.dp))

                OutlinedTextField(
                    value = mirrorsDraft,
                    onValueChange = { mirrorsDraft = it },
                    label = { Text("Backup Mirror URLs (one per line)") },
                    placeholder = { Text("https://mirror1.example.com/file.zip") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                FilledTonalButton(
                    onClick = { onUpdateMirrors(mirrorsDraft) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                ) {
                    Text("Save Failover Mirrors (${task.parsedMirrors().size} active)")
                }
            }
        }

        // 7. Per-Lane Segment Breakdown
        item(key = "segments_header") {
            Text(
                text = "Segment Lanes (${segmentsForDisplay.size})",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(top = 4.dp)
            )
        }

        itemsIndexed(segmentsForDisplay, key = { _, seg -> seg.segmentId }) { idx, seg ->
            val laneColor = glass.lanePalette[idx % glass.lanePalette.size]
            GlassCard(
                cornerRadius = 12.dp,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(laneColor)
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "Lane #${seg.segmentIndex + 1}",
                                style = StreamMonoSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            if (seg.wasStolen) {
                                StreamPillBadge(text = "STOLEN", color = MaterialTheme.colorScheme.secondary)
                            }
                            if (seg.isHedged) {
                                StreamPillBadge(text = "HEDGED", color = glass.success)
                            }
                            if (seg.isStalled) {
                                StreamPillBadge(text = "STALLED", color = glass.warning)
                            }
                        }
                        val rangeLabel = if (seg.endByte >= 0L) {
                            "${Formatters.formatBytes(seg.startByte)} → ${Formatters.formatBytes(seg.endByte)}"
                        } else {
                            "Single open stream"
                        }
                        Text(
                            text = rangeLabel,
                            style = StreamMonoSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Column(horizontalAlignment = Alignment.End) {
                        val rightStat = when (seg.status) {
                            SegmentStatus.ACTIVE -> Formatters.formatSpeed(seg.speedBytesPerSec)
                            SegmentStatus.COMPLETED -> "100%"
                            else -> seg.status.name
                        }
                        Text(
                            text = rightStat,
                            style = StreamMonoSmall,
                            color = if (seg.status == SegmentStatus.COMPLETED) glass.success else laneColor
                        )
                        Text(
                            text = "${(seg.progress * 100).toInt()}%",
                            style = StreamMonoSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun InspectorStatTile(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    val glass = LocalGlassColors.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .border(0.75.dp, glass.glassBorder, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Text(
            text = value,
            style = StreamMonoMedium,
            color = accent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
    }
}

@Composable
private fun CopyableHashRow(
    label: String,
    hash: String?,
    onCopy: (String) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.width(12.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.End
        ) {
            Text(
                text = hash ?: "Pending completion",
                style = StreamMonoSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (!hash.isNullOrBlank()) {
                IconButton(
                    onClick = { onCopy(hash) },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = "Copy $label",
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun DiagnosticRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = value,
            style = StreamMonoSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
    }
}
