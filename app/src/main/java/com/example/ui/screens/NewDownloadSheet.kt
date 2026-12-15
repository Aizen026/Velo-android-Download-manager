package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PauseCircleOutline
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.model.Formatters
import com.example.data.model.LaneMode
import com.example.data.model.QueuePriority
import com.example.engine.SegmentPlanner
import com.example.ui.components.GlassCard
import com.example.ui.components.MinimalHairlineDivider
import com.example.ui.components.StreamPillBadge
import com.example.ui.theme.LocalGlassColors
import com.example.ui.theme.StreamMonoMedium
import com.example.ui.theme.StreamMonoSmall
import com.example.ui.viewmodel.AddDownloadUiState
import com.example.ui.viewmodel.ProbeUiState
import kotlin.math.roundToInt

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.TextButton
import com.example.data.model.DownloadStatus

private val SHEET_SPEED_CAP_PRESETS = listOf(0, 512, 1024, 2048, 5120, 10240)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NewDownloadSheet(
    state: AddDownloadUiState,
    onDismiss: () -> Unit,
    onUrlChange: (String) -> Unit,
    onFileNameChange: (String) -> Unit,
    onConnectionsChange: (Int) -> Unit,
    onLaneModeChange: (LaneMode) -> Unit,
    onSafeSwitchChange: (Boolean) -> Unit,
    onPriorityChange: (QueuePriority) -> Unit,
    onSpeedLimitChange: (Int) -> Unit,
    onAutoExtractChange: (Boolean) -> Unit,
    onResumeDuplicate: (Long) -> Unit,
    onDismissDuplicate: () -> Unit,
    onCustomHeadersChange: (String) -> Unit,
    onMirrorUrlsChange: (String) -> Unit,
    onExpectedChecksumChange: (String) -> Unit,
    onProbeClick: () -> Unit,
    onStartDownload: (Boolean) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val clipboard = LocalClipboardManager.current
    val glass = LocalGlassColors.current
    var showAdvanced by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = stringResource(R.string.sheet_new_download),
                        style = MaterialTheme.typography.headlineSmall
                    )
                    if (!state.sourceLabel.isNullOrBlank()) {
                        val hasCookie = state.customHeadersInput.contains("Cookie:", ignoreCase = true)
                        val hasReferer = state.customHeadersInput.contains("Referer:", ignoreCase = true)
                        val contextSummary = buildList {
                            add(state.sourceLabel)
                            if (hasCookie) add("Cookie")
                            if (hasReferer) add("Referer")
                        }.joinToString(" · ")
                        Text(
                            text = "Captured via $contextSummary",
                            style = StreamMonoSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                val headerBadgeText = when (state.laneMode) {
                    LaneMode.SINGLE_FIXED -> "1 FIXED"
                    LaneMode.FIXED_CUSTOM -> "${state.connections} FIXED"
                    LaneMode.GRADUAL_STEP -> "1→${state.connections} STEP"
                }
                StreamPillBadge(
                    text = headerBadgeText,
                    color = MaterialTheme.colorScheme.primary,
                    showDot = true
                )
            }

            OutlinedTextField(
                value = state.urlInput,
                onValueChange = onUrlChange,
                label = { Text(stringResource(R.string.label_url)) },
                placeholder = { Text(stringResource(R.string.hint_download_url)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("add_url_input"),
                trailingIcon = {
                    IconButton(
                        onClick = {
                            val clip = clipboard.getText()?.text?.trim()
                            if (!clip.isNullOrBlank()) {
                                onUrlChange(clip)
                            }
                        },
                        modifier = Modifier.testTag("paste_url_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentPaste,
                            contentDescription = stringResource(R.string.action_paste)
                        )
                    }
                }
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilledTonalButton(
                    onClick = onProbeClick,
                    enabled = state.probeState !is ProbeUiState.Probing && state.urlInput.isNotBlank(),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("probe_url_button")
                ) {
                    if (state.probeState is ProbeUiState.Probing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Probing…")
                    } else {
                        Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.action_probe))
                    }
                }

                when (val ps = state.probeState) {
                    is ProbeUiState.Ready -> {
                        StreamPillBadge(
                            text = if (ps.result.supportsRanges) "206 RANGE" else "SINGLE STREAM",
                            color = if (ps.result.supportsRanges) glass.success else glass.warning,
                            showDot = true
                        )
                        ps.result.protocol?.let { proto ->
                            StreamPillBadge(text = proto, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    is ProbeUiState.Error -> {
                        Text(
                            text = ps.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    else -> {
                        Text(
                            text = "Optional quick check — or tap Start right away",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // Smart Duplicate & ETag Match Warning Banner
            val dup = state.duplicateCandidate
            AnimatedVisibility(visible = dup != null) {
                if (dup != null) {
                    GlassCard(
                        accentBorder = true,
                        cornerRadius = 14.dp,
                        contentPadding = PaddingValues(12.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.WarningAmber,
                                contentDescription = null,
                                tint = glass.warning,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Duplicate transfer detected",
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Text(
                                    text = "${dup.fileName} (${dup.statusEnum.name} · ${Formatters.formatBytes(dup.downloadedBytes)})",
                                    style = StreamMonoSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(
                                onClick = { onResumeDuplicate(dup.id) },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp)
                                    .testTag("duplicate_resume_button")
                            ) {
                                Text(if (dup.statusEnum == DownloadStatus.COMPLETED) "Open Existing" else "Resume Existing")
                            }
                            TextButton(
                                onClick = onDismissDuplicate,
                                modifier = Modifier.height(44.dp)
                            ) {
                                Text("Download Copy")
                            }
                        }
                    }
                }
            }

            // Detailed probed file intelligence preview
            AnimatedVisibility(visible = state.probeState is ProbeUiState.Ready) {
                val ready = state.probeState as? ProbeUiState.Ready ?: return@AnimatedVisibility
                val r = ready.result
                GlassCard(
                    accentBorder = true,
                    cornerRadius = 14.dp,
                    contentPadding = PaddingValues(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = r.host,
                            style = StreamMonoMedium,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = Formatters.formatBytes(r.contentLength),
                            style = StreamMonoMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    MinimalHairlineDivider()
                    Spacer(Modifier.height(6.dp))

                    val line1 = buildList {
                        add(r.mimeType)
                        if (r.probeLatencyMs > 0L) add("${r.probeLatencyMs}ms")
                        if (r.redirectCount > 0) add("${r.redirectCount} redir")
                        r.serverHeader?.let { add(it.take(18)) }
                    }.joinToString(" · ")
                    Text(
                        text = line1,
                        style = StreamMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!r.tlsInfo.isNullOrBlank()) {
                        Text(
                            text = r.tlsInfo,
                            style = StreamMonoSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        StreamPillBadge(text = r.category.label.uppercase(), color = MaterialTheme.colorScheme.secondary)
                        if (!r.eTag.isNullOrBlank() || !r.lastModified.isNullOrBlank()) {
                            StreamPillBadge(text = "IF-RANGE", color = glass.success)
                        }
                        if (!r.serverDigestHeader.isNullOrBlank()) {
                            StreamPillBadge(text = "DIGEST", color = glass.success)
                        }
                        if (ready.hostCap != null) {
                            StreamPillBadge(text = "CAP ${ready.hostCap}L", color = glass.warning)
                        }
                    }
                }
            }

            OutlinedTextField(
                value = state.fileNameInput,
                onValueChange = onFileNameChange,
                label = { Text(stringResource(R.string.label_filename)) },
                placeholder = { Text("Auto-detected from server") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("add_filename_input")
            )

            // Queue priority selector
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Queue Priority", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    QueuePriority.entries.forEach { p ->
                        FilterChip(
                            selected = state.priority == p,
                            onClick = { onPriorityChange(p) },
                            label = { Text(p.label, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
            }

            val supportsRange = (state.probeState as? ProbeUiState.Ready)?.result?.supportsRanges ?: true
            GlassCard(
                cornerRadius = 14.dp,
                contentPadding = PaddingValues(14.dp)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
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
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "Lane Strategy",
                                style = MaterialTheme.typography.titleSmall
                            )
                        }
                        val statusLabel = when {
                            !supportsRange -> "1 lane (no Range)"
                            state.laneMode == LaneMode.SINGLE_FIXED -> "1 fixed lane"
                            state.laneMode == LaneMode.FIXED_CUSTOM -> "${state.connections} fixed lanes"
                            else -> "1 → 2 → 3 → … → ${state.connections}"
                        }
                        Text(
                            text = statusLabel,
                            style = StreamMonoSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    // 3-way Lane Mode selector: 1 Fixed | Fixed Custom | Gradual 1→2→3
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        LaneMode.entries.forEach { mode ->
                            val selected = (if (!supportsRange) LaneMode.SINGLE_FIXED else state.laneMode) == mode
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("sheet_lane_mode_${mode.key}"),
                                shape = RoundedCornerShape(10.dp),
                                color = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) MaterialTheme.colorScheme.primary else glass.glassBorder
                                ),
                                onClick = {
                                    if (supportsRange || mode == LaneMode.SINGLE_FIXED) {
                                        onLaneModeChange(mode)
                                    }
                                }
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 4.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center
                                ) {
                                    Text(
                                        text = mode.label,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                        }
                    }

                    Text(
                        text = if (!supportsRange) {
                            "Server does not support byte ranges — locked to 1 lane"
                        } else {
                            state.laneMode.description
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    // Lane count slider + exact custom stepper/input for Fixed Custom & Gradual 1→2→3
                    AnimatedVisibility(visible = supportsRange && state.laneMode != LaneMode.SINGLE_FIXED) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (state.laneMode == LaneMode.FIXED_CUSTOM) "Fixed lane count" else "Max gradual cap",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    FilledTonalIconButton(
                                        onClick = { onConnectionsChange((state.connections - 1).coerceAtLeast(1)) },
                                        enabled = state.connections > 1,
                                        modifier = Modifier
                                            .size(48.dp)
                                            .testTag("lanes_decrement_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Remove,
                                            contentDescription = "Decrease lanes",
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    OutlinedTextField(
                                        value = state.connections.toString(),
                                        onValueChange = { raw ->
                                            val digits = raw.filter { it.isDigit() }.take(2)
                                            val parsed = digits.toIntOrNull()
                                            if (parsed != null) {
                                                onConnectionsChange(parsed.coerceIn(1, SegmentPlanner.MAX_USER_LANES))
                                            }
                                        },
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        textStyle = StreamMonoMedium.copy(textAlign = TextAlign.Center),
                                        modifier = Modifier
                                            .width(64.dp)
                                            .testTag("lanes_custom_input")
                                    )
                                    FilledTonalIconButton(
                                        onClick = { onConnectionsChange((state.connections + 1).coerceAtMost(SegmentPlanner.MAX_USER_LANES)) },
                                        enabled = state.connections < SegmentPlanner.MAX_USER_LANES,
                                        modifier = Modifier
                                            .size(48.dp)
                                            .testTag("lanes_increment_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Add,
                                            contentDescription = "Increase lanes",
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                            Slider(
                                value = state.connections.coerceIn(1, 32).toFloat(),
                                onValueChange = { onConnectionsChange(it.roundToInt()) },
                                valueRange = 1f..32f,
                                steps = 30,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("connections_slider")
                            )
                            Text(
                                text = "Slide 1–32 or tap +/- / type up to ${SegmentPlanner.MAX_USER_LANES} lanes",
                                style = StreamMonoSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    MinimalHairlineDivider()

                    // Safe Switch (Anti-Block Guard)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Shield,
                            contentDescription = null,
                            tint = if (state.safeSwitchEnabled) glass.success else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Safe Switch (Anti-Block)",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = "Auto-freezes & drops extra lanes on 429/503/403 or resets so healthy lanes stay unblocked",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Switch(
                            checked = state.safeSwitchEnabled,
                            onCheckedChange = onSafeSwitchChange,
                            modifier = Modifier.testTag("sheet_safe_switch_toggle")
                        )
                    }
                }
            }

            OutlinedButton(
                onClick = { showAdvanced = !showAdvanced },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text("Mirrors, Checksum & Headers")
                Spacer(Modifier.weight(1f))
                Icon(
                    imageVector = if (showAdvanced) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null
                )
            }

            AnimatedVisibility(visible = showAdvanced) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Per-Task Speed Cap: ${Formatters.formatSpeedCapKBps(state.perTaskSpeedLimitKBps)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            SHEET_SPEED_CAP_PRESETS.forEach { preset ->
                                FilterChip(
                                    selected = state.perTaskSpeedLimitKBps == preset,
                                    onClick = { onSpeedLimitChange(preset) },
                                    label = { Text(Formatters.formatSpeedCapKBps(preset), style = MaterialTheme.typography.labelSmall) }
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.FolderZip,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Auto-Extract ZIP on Finish", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Safely unpack .zip archives right after completion",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = state.autoExtract,
                            onCheckedChange = onAutoExtractChange
                        )
                    }

                    OutlinedTextField(
                        value = state.expectedChecksumInput,
                        onValueChange = onExpectedChecksumChange,
                        label = { Text("Expected Checksum (SHA-256 or MD5)") },
                        placeholder = { Text("Optional hash verified automatically on finish") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = state.mirrorUrlsInput,
                        onValueChange = onMirrorUrlsChange,
                        label = { Text("Failover / Swarm Mirror URLs (one per line)") },
                        placeholder = { Text("https://mirror.example.com/file.zip") },
                        minLines = 2,
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = state.customHeadersInput,
                        onValueChange = onCustomHeadersChange,
                        label = { Text("Custom HTTP Headers (Key: Value)") },
                        placeholder = { Text("Referer: https://example.com\nAuthorization: Bearer ...") },
                        minLines = 2,
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = { onStartDownload(false) },
                    enabled = state.urlInput.isNotBlank(),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("queue_paused_button")
                ) {
                    Icon(Icons.Default.PauseCircleOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.action_queue_paused))
                }
                Button(
                    onClick = { onStartDownload(true) },
                    enabled = state.urlInput.isNotBlank(),
                    modifier = Modifier
                        .weight(1.35f)
                        .height(48.dp)
                        .testTag("start_download_button")
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.action_start_download))
                }
            }
        }
    }
}
