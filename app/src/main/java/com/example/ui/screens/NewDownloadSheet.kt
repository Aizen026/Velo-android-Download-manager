package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PauseCircleOutline
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.model.Formatters
import com.example.data.model.QueuePriority
import com.example.ui.components.GlassCard
import com.example.ui.components.MinimalHairlineDivider
import com.example.ui.components.StreamPillBadge
import com.example.ui.theme.LocalGlassColors
import com.example.ui.theme.StreamMonoMedium
import com.example.ui.theme.StreamMonoSmall
import com.example.ui.viewmodel.AddDownloadUiState
import com.example.ui.viewmodel.ProbeUiState
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewDownloadSheet(
    state: AddDownloadUiState,
    onDismiss: () -> Unit,
    onUrlChange: (String) -> Unit,
    onFileNameChange: (String) -> Unit,
    onConnectionsChange: (Int) -> Unit,
    onPriorityChange: (QueuePriority) -> Unit,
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
                StreamPillBadge(
                    text = "${state.connections} LANES",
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
                            text = "Inspects size, HTTP/2, TLS, latency & Range support",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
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
            Column(modifier = Modifier.fillMaxWidth()) {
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
                            text = stringResource(R.string.label_connections),
                            style = MaterialTheme.typography.titleSmall
                        )
                    }
                    Text(
                        text = if (supportsRange) "${state.connections} lanes (size-optimized)" else "1 (no Range)",
                        style = StreamMonoSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Slider(
                    value = state.connections.toFloat(),
                    onValueChange = { onConnectionsChange(it.roundToInt()) },
                    valueRange = 1f..16f,
                    steps = 14,
                    enabled = supportsRange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("connections_slider")
                )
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
                        label = { Text("Failover Mirror URLs (one per line)") },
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
