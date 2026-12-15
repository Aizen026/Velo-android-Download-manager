package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.SettingsBrightness
import androidx.compose.material.icons.filled.Storage
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.model.Formatters
import com.example.data.model.HostLimitEntity
import com.example.data.model.LaneMode
import com.example.data.model.UserAgentProfile
import com.example.data.prefs.AppPreferences
import com.example.engine.DeviceEnvironmentState
import com.example.engine.DohProvider
import com.example.engine.ProxyType
import com.example.engine.ThermalState
import com.example.ui.components.GlassCard
import com.example.ui.components.MinimalHairlineDivider
import com.example.ui.components.StreamPillBadge
import com.example.ui.theme.AccentPreset
import com.example.ui.theme.LocalGlassColors
import com.example.ui.theme.StreamMonoMedium
import com.example.ui.theme.StreamMonoSmall
import com.example.ui.theme.ThemeMode
import kotlin.math.roundToInt

private val SPEED_CAP_STEPS_KBPS = listOf(0, 256, 512, 1024, 2048, 5120, 10240, 20480)

@Composable
fun SettingsScreen(
    preferences: AppPreferences,
    hostLimits: List<HostLimitEntity>,
    deviceEnv: DeviceEnvironmentState,
    thermalState: ThermalState,
    onThemeModeChange: (ThemeMode) -> Unit,
    onAccentChange: (AccentPreset) -> Unit,
    onDefaultConnectionsChange: (Int) -> Unit,
    onMaxConcurrentChange: (Int) -> Unit,
    onWifiOnlyChange: (Boolean) -> Unit,
    onChargeOnlyChange: (Boolean) -> Unit,
    onWorkStealingChange: (Boolean) -> Unit,
    onGradualRampUpChange: (Boolean) -> Unit,
    onStalledWatchdogChange: (Boolean) -> Unit,
    onPerHostFairnessChange: (Boolean) -> Unit,
    onAdaptiveBufferChange: (Boolean) -> Unit,
    onAutoChecksumChange: (Boolean) -> Unit,
    onAutoRecoverHostLimitsChange: (Boolean) -> Unit,
    onSpeedLimitKBpsChange: (Int) -> Unit,
    onUserAgentProfileChange: (UserAgentProfile) -> Unit,
    onScheduleEnabledChange: (Boolean) -> Unit,
    onScheduleWindowChange: (Int, Int) -> Unit,
    onMultiSocketModeChange: (Boolean) -> Unit,
    onAdaptiveLaneAimdChange: (Boolean) -> Unit,
    onDefaultLaneModeChange: (LaneMode) -> Unit,
    onSafeSwitchChange: (Boolean) -> Unit,
    onDohProviderChange: (DohProvider) -> Unit,
    onEdgeRacingChange: (Boolean) -> Unit,
    onBdpSocketTuningChange: (Boolean) -> Unit,
    onMirrorSwarmingChange: (Boolean) -> Unit,
    onThermalGuardChange: (Boolean) -> Unit,
    onAutoResumeOnBootChange: (Boolean) -> Unit,
    onAutoExtractArchivesChange: (Boolean) -> Unit,
    onCategorySubfoldersChange: (Boolean) -> Unit,
    onCookieSyncChange: (Boolean) -> Unit,
    onGrabberAdBlockChange: (Boolean) -> Unit,
    onProxyConfigChange: (ProxyType, String, Int, String, String, String) -> Unit,
    onResetHostLimit: (String) -> Unit,
    onClearAllHostLimits: () -> Unit,
    modifier: Modifier = Modifier
) {
    val glass = LocalGlassColors.current
    val currentSpeedStepIndex = SPEED_CAP_STEPS_KBPS
        .indexOfFirst { it >= preferences.speedLimitKBps }
        .let { if (it < 0) SPEED_CAP_STEPS_KBPS.lastIndex else it }

    var proxyTypeDraft by remember(preferences.proxyType) { mutableStateOf(preferences.proxyType) }
    var proxyHostDraft by remember(preferences.proxyHost) { mutableStateOf(preferences.proxyHost) }
    var proxyPortDraft by remember(preferences.proxyPort) { mutableStateOf(preferences.proxyPort.toString()) }
    var proxyUserDraft by remember(preferences.proxyUsername) { mutableStateOf(preferences.proxyUsername) }
    var proxyPassDraft by remember(preferences.proxyPassword) { mutableStateOf(preferences.proxyPassword) }
    var proxyBypassDraft by remember(preferences.proxyBypassHosts) { mutableStateOf(preferences.proxyBypassHosts) }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "settings_header") {
            Column {
                Text(
                    text = stringResource(R.string.settings_title),
                    style = MaterialTheme.typography.headlineLarge
                )
                Text(
                    text = "Engine precision, anti-throttle controls & automation",
                    style = StreamMonoSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // 1. Appearance
        item(key = "appearance_card") {
            GlassCard(cornerRadius = 16.dp, contentPadding = PaddingValues(16.dp)) {
                Text(text = stringResource(R.string.settings_appearance), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ThemeMode.entries.forEach { mode ->
                        val selected = preferences.themeMode == mode
                        val icon = when (mode) {
                            ThemeMode.DARK -> Icons.Default.DarkMode
                            ThemeMode.LIGHT -> Icons.Default.LightMode
                            ThemeMode.SYSTEM -> Icons.Default.SettingsBrightness
                        }
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("theme_mode_${mode.name.lowercase()}"),
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                            border = BorderStroke(
                                1.dp,
                                if (selected) MaterialTheme.colorScheme.primary else glass.glassBorder
                            ),
                            onClick = { onThemeModeChange(mode) }
                        ) {
                            Row(
                                modifier = Modifier.fillMaxSize(),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = mode.label,
                                    tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    text = mode.label.substringBefore(' '),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    AccentPreset.entries.forEach { accent ->
                        val isSelected = preferences.accent == accent
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onAccentChange(accent) }
                                .padding(6.dp)
                                .testTag("accent_${accent.key}")
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(
                                        Brush.linearGradient(
                                            colors = listOf(accent.darkPrimary, accent.secondaryStream)
                                        )
                                    )
                                    .border(
                                        width = if (isSelected) 2.dp else 1.dp,
                                        color = if (isSelected) MaterialTheme.colorScheme.onSurface else glass.glassBorder,
                                        shape = CircleShape
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = "${accent.label} selected",
                                        tint = Color(0xFF04131B),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = accent.label.substringBefore(' '),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // 2. Speed, Anti-Throttle & Core Engine
        item(key = "engine_settings") {
            GlassCard(cornerRadius = 16.dp, contentPadding = PaddingValues(16.dp)) {
                Text(text = "Speed & Anti-Throttle Engine", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(12.dp))

                Text("Default Lane Strategy", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    LaneMode.entries.forEach { mode ->
                        val selected = preferences.defaultLaneMode == mode
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("settings_lane_mode_${mode.key}"),
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                            border = BorderStroke(
                                1.dp,
                                if (selected) MaterialTheme.colorScheme.primary else glass.glassBorder
                            ),
                            onClick = { onDefaultLaneModeChange(mode) }
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 4.dp),
                                contentAlignment = Alignment.Center
                            ) {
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
                Spacer(Modifier.height(4.dp))
                Text(
                    text = preferences.defaultLaneMode.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(Modifier.height(8.dp))
                MinimalSettingToggle(
                    title = "Safe Switch (Anti-Block Guard)",
                    subtitle = "Auto-freeze ramp-up & drop extra lanes on 429/503/403 or resets so healthy lanes don't get blocked",
                    checked = preferences.safeSwitchEnabled,
                    onCheckedChange = onSafeSwitchChange,
                    testTag = "settings_safe_switch_toggle"
                )
                MinimalHairlineDivider()
                Spacer(Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = if (preferences.defaultLaneMode == LaneMode.GRADUAL_STEP) "Default Gradual Lane Cap" else "Default Parallel Lanes",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = if (preferences.defaultLaneMode == LaneMode.SINGLE_FIXED) "1 fixed" else "${preferences.defaultConnections} lanes",
                        style = StreamMonoSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Slider(
                    value = preferences.defaultConnections.coerceIn(1, 32).toFloat(),
                    onValueChange = { onDefaultConnectionsChange(it.roundToInt()) },
                    valueRange = 1f..32f,
                    steps = 30,
                    enabled = preferences.defaultLaneMode != LaneMode.SINGLE_FIXED,
                    modifier = Modifier.testTag("settings_connections_slider")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Max Simultaneous Files", style = MaterialTheme.typography.bodyMedium)
                    Text("${preferences.maxConcurrentDownloads} files", style = StreamMonoSmall, color = MaterialTheme.colorScheme.primary)
                }
                Slider(
                    value = preferences.maxConcurrentDownloads.toFloat(),
                    onValueChange = { onMaxConcurrentChange(it.roundToInt()) },
                    valueRange = 1f..4f,
                    steps = 2
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Bandwidth Speed Cap", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = Formatters.formatSpeedCapKBps(preferences.speedLimitKBps),
                        style = StreamMonoSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Slider(
                    value = currentSpeedStepIndex.toFloat(),
                    onValueChange = { idx ->
                        val step = SPEED_CAP_STEPS_KBPS[idx.roundToInt().coerceIn(0, SPEED_CAP_STEPS_KBPS.lastIndex)]
                        onSpeedLimitKBpsChange(step)
                    },
                    valueRange = 0f..SPEED_CAP_STEPS_KBPS.lastIndex.toFloat(),
                    steps = SPEED_CAP_STEPS_KBPS.size - 2,
                    modifier = Modifier.testTag("settings_speed_cap_slider")
                )

                Spacer(Modifier.height(6.dp))
                Text("User-Agent Identity", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    UserAgentProfile.entries.forEach { profile ->
                        FilterChip(
                            selected = preferences.userAgentProfile == profile,
                            onClick = { onUserAgentProfileChange(profile) },
                            label = {
                                Text(
                                    text = profile.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1
                                )
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))
                MinimalHairlineDivider()

                MinimalSettingToggle(
                    title = "Gradual Lane Ramp-Up",
                    subtitle = "Stagger sockets every 350ms to prevent burst 429 throttles",
                    checked = preferences.gradualRampUpEnabled,
                    onCheckedChange = onGradualRampUpChange
                )
                MinimalHairlineDivider()
                MinimalSettingToggle(
                    title = "Dynamic Work-Stealing",
                    subtitle = "Fast lanes split lagging byte spans dynamically by speed",
                    checked = preferences.workStealingEnabled,
                    onCheckedChange = onWorkStealingChange,
                    testTag = "toggle_work_stealing"
                )
                MinimalHairlineDivider()
                MinimalSettingToggle(
                    title = "Stalled Watchdog & 99% Tail Hedge",
                    subtitle = "Recycle zombie lanes after 12s & hedge slow final chunks",
                    checked = preferences.stalledWatchdogEnabled,
                    onCheckedChange = onStalledWatchdogChange
                )
                MinimalHairlineDivider()
                MinimalSettingToggle(
                    title = "Per-Host Queue Fairness",
                    subtitle = "Prefer idle domains before stacking multiple files on one host",
                    checked = preferences.perHostFairnessEnabled,
                    onCheckedChange = onPerHostFairnessChange
                )
                MinimalHairlineDivider()
                MinimalSettingToggle(
                    title = "Adaptive Flash Write Buffering",
                    subtitle = "Scale per-lane write batches (64–512 KB) to cut I/O wear",
                    checked = preferences.adaptiveBufferEnabled,
                    onCheckedChange = onAdaptiveBufferChange
                )
                MinimalHairlineDivider()
                MinimalSettingToggle(
                    title = "Auto Host-Limit Recovery",
                    subtitle = "Step throttled domains back up after healthy completions",
                    checked = preferences.autoRecoverHostLimits,
                    onCheckedChange = onAutoRecoverHostLimitsChange
                )
                MinimalHairlineDivider()
                MinimalSettingToggle(
                    title = "Multi-Socket Lane Isolation",
                    subtitle = "Dedicated HTTP/1.1 TCP socket per lane to prevent single-packet stalls",
                    checked = preferences.multiSocketMode,
                    onCheckedChange = onMultiSocketModeChange,
                    testTag = "toggle_multi_socket"
                )
                MinimalHairlineDivider()
                MinimalSettingToggle(
                    title = "Throughput-Guided Lane Tuning",
                    subtitle = "Stop opening extra lanes once bandwidth saturates to eliminate jitter",
                    checked = preferences.adaptiveLaneAimd,
                    onCheckedChange = onAdaptiveLaneAimdChange,
                    testTag = "toggle_aimd_tuning"
                )
            }
        }

        // 3. Network, Power & Verification Automation
        item(key = "automation_settings") {
            GlassCard(cornerRadius = 16.dp, contentPadding = PaddingValues(16.dp)) {
                Text(text = "Network, Power & Verification", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))

                MinimalSettingToggle(
                    title = "Wi-Fi Only + Auto-Resume",
                    subtitle = "Pause on cellular/offline and resume when Wi-Fi returns",
                    checked = preferences.wifiOnly,
                    onCheckedChange = onWifiOnlyChange,
                    testTag = "toggle_wifi_only"
                )
                MinimalHairlineDivider()
                MinimalSettingToggle(
                    title = "Download Only While Charging",
                    subtitle = "Wait for power adapter and auto-resume when plugged in",
                    checked = preferences.chargeOnly,
                    onCheckedChange = onChargeOnlyChange
                )
                MinimalHairlineDivider()
                MinimalSettingToggle(
                    title = "Off-Peak Scheduled Window",
                    subtitle = "Only run transfers between ${Formatters.formatHour(preferences.scheduleStartHour)} and ${Formatters.formatHour(preferences.scheduleEndHour)}",
                    checked = preferences.scheduleEnabled,
                    onCheckedChange = onScheduleEnabledChange
                )
                if (preferences.scheduleEnabled) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(
                            onClick = {
                                onScheduleWindowChange((preferences.scheduleStartHour + 1) % 24, preferences.scheduleEndHour)
                            }
                        ) {
                            Text("Start: ${Formatters.formatHour(preferences.scheduleStartHour)}")
                        }
                        Text("→", style = StreamMonoSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(
                            onClick = {
                                onScheduleWindowChange(preferences.scheduleStartHour, (preferences.scheduleEndHour + 1) % 24)
                            }
                        ) {
                            Text("End: ${Formatters.formatHour(preferences.scheduleEndHour)}")
                        }
                    }
                }
                MinimalHairlineDivider()
                MinimalSettingToggle(
                    title = "Auto SHA-256 & MD5 Checksums",
                    subtitle = "Verify integrity & auto-heal multi-lane mismatches before publishing",
                    checked = preferences.autoChecksumEnabled,
                    onCheckedChange = onAutoChecksumChange
                )
                MinimalHairlineDivider()
                MinimalSettingToggle(
                    title = "Thermal & Battery Auto-Scaling",
                    subtitle = "Device status: ${thermalState.summaryLabel} — caps lanes safely when hot or low battery",
                    checked = preferences.thermalGuardEnabled,
                    onCheckedChange = onThermalGuardChange,
                    testTag = "toggle_thermal_guard"
                )
                MinimalHairlineDivider()
                MinimalSettingToggle(
                    title = "Auto-Resume After Reboot",
                    subtitle = "Restore active downloads automatically after app restart or device reboot",
                    checked = preferences.autoResumeOnBoot,
                    onCheckedChange = onAutoResumeOnBootChange,
                    testTag = "toggle_boot_resume"
                )
                MinimalHairlineDivider()
                MinimalSettingToggle(
                    title = "Category Subfolders",
                    subtitle = "Sort completed files into Downloads/Velo/Video, Apps, Archives, Docs",
                    checked = preferences.categorySubfoldersEnabled,
                    onCheckedChange = onCategorySubfoldersChange,
                    testTag = "toggle_category_subfolders"
                )
                MinimalHairlineDivider()
                MinimalSettingToggle(
                    title = "Auto-Extract ZIP Archives",
                    subtitle = "Safely unpack .zip downloads right after completion (Zip-Slip protected)",
                    checked = preferences.autoExtractArchives,
                    onCheckedChange = onAutoExtractArchivesChange,
                    testTag = "toggle_auto_extract"
                )
            }
        }

        // 3b. DNS-over-HTTPS, Edge Racing, BDP & Mirror Swarming
        item(key = "advanced_network_engine") {
            GlassCard(cornerRadius = 16.dp, contentPadding = PaddingValues(16.dp)) {
                Text(text = "DNS, Edge Racing & Swarming", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(10.dp))
                Text("DNS-over-HTTPS (DoH) Resolver", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    DohProvider.entries.forEach { provider ->
                        FilterChip(
                            selected = preferences.dohProvider == provider,
                            onClick = { onDohProviderChange(provider) },
                            label = {
                                Text(
                                    text = provider.label.substringBefore(' '),
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1
                                )
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("doh_provider_${provider.key}")
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                MinimalHairlineDivider()
                MinimalSettingToggle(
                    title = "Multi-IP CDN Edge Racing",
                    subtitle = "Rotate healthy CDN edge IPs across parallel lanes & demote failing nodes",
                    checked = preferences.edgeRacingEnabled,
                    onCheckedChange = onEdgeRacingChange,
                    testTag = "toggle_edge_racing"
                )
                MinimalHairlineDivider()
                MinimalSettingToggle(
                    title = "BDP TCP Socket Auto-Tuning",
                    subtitle = "Scale socket receive buffers (256 KB–4 MB) dynamically for fast 5G+/Wi-Fi 6",
                    checked = preferences.bdpSocketTuningEnabled,
                    onCheckedChange = onBdpSocketTuningChange,
                    testTag = "toggle_bdp_tuning"
                )
                MinimalHairlineDivider()
                MinimalSettingToggle(
                    title = "Simultaneous Multi-Mirror Swarming",
                    subtitle = "Stripe parallel lanes across all verified backup mirrors simultaneously",
                    checked = preferences.mirrorSwarmingEnabled,
                    onCheckedChange = onMirrorSwarmingChange,
                    testTag = "toggle_mirror_swarming"
                )
                MinimalHairlineDivider()
                MinimalSettingToggle(
                    title = "Shared WebView Cookie Bridge",
                    subtitle = "Live-sync Grabber login & verification cookies into download engine",
                    checked = preferences.cookieSyncEnabled,
                    onCheckedChange = onCookieSyncChange,
                    testTag = "toggle_cookie_sync"
                )
                MinimalHairlineDivider()
                MinimalSettingToggle(
                    title = "Grabber Ad & Popup Blocker",
                    subtitle = "Block ad networks & redirect popups while hunting download links",
                    checked = preferences.grabberAdBlockEnabled,
                    onCheckedChange = onGrabberAdBlockChange,
                    testTag = "toggle_grabber_adblock"
                )
            }
        }

        // 3c. HTTP / SOCKS5 Proxy Routing
        item(key = "proxy_routing_card") {
            GlassCard(cornerRadius = 16.dp, contentPadding = PaddingValues(16.dp)) {
                Text(text = "Proxy Routing (HTTP / SOCKS5)", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ProxyType.entries.forEach { pType ->
                        FilterChip(
                            selected = proxyTypeDraft == pType,
                            onClick = {
                                proxyTypeDraft = pType
                                if (pType == ProxyType.DIRECT) {
                                    onProxyConfigChange(
                                        ProxyType.DIRECT,
                                        proxyHostDraft,
                                        proxyPortDraft.toIntOrNull() ?: 8080,
                                        proxyUserDraft,
                                        proxyPassDraft,
                                        proxyBypassDraft
                                    )
                                }
                            },
                            label = { Text(pType.label, style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("proxy_type_${pType.key}")
                        )
                    }
                }

                if (proxyTypeDraft != ProxyType.DIRECT) {
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = proxyHostDraft,
                            onValueChange = { proxyHostDraft = it },
                            label = { Text("Proxy Host") },
                            placeholder = { Text("192.168.1.10") },
                            singleLine = true,
                            modifier = Modifier.weight(2f)
                        )
                        OutlinedTextField(
                            value = proxyPortDraft,
                            onValueChange = { proxyPortDraft = it.filter(Char::isDigit).take(5) },
                            label = { Text("Port") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = proxyUserDraft,
                            onValueChange = { proxyUserDraft = it },
                            label = { Text("Username (opt)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = proxyPassDraft,
                            onValueChange = { proxyPassDraft = it },
                            label = { Text("Password (opt)") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = proxyBypassDraft,
                        onValueChange = { proxyBypassDraft = it },
                        label = { Text("Bypass Hosts (comma-separated)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = {
                            onProxyConfigChange(
                                proxyTypeDraft,
                                proxyHostDraft,
                                (proxyPortDraft.toIntOrNull() ?: 8080).coerceIn(1, 65535),
                                proxyUserDraft,
                                proxyPassDraft,
                                proxyBypassDraft
                            )
                        },
                        enabled = proxyHostDraft.isNotBlank(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("save_proxy_button")
                    ) {
                        Text("Apply ${proxyTypeDraft.label} Proxy")
                    }
                }
            }
        }

        // 4. Adaptive Host Limits
        item(key = "host_limits_header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.settings_host_limits),
                    style = MaterialTheme.typography.titleMedium
                )
                if (hostLimits.isNotEmpty()) {
                    TextButton(onClick = onClearAllHostLimits) {
                        Text("Reset All")
                    }
                }
            }
        }

        if (hostLimits.isEmpty()) {
            item(key = "host_limits_empty") {
                GlassCard(cornerRadius = 14.dp, contentPadding = PaddingValues(14.dp)) {
                    Text(
                        text = stringResource(R.string.settings_host_limits_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            items(hostLimits, key = { it.host }) { limit ->
                GlassCard(cornerRadius = 14.dp, contentPadding = PaddingValues(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = limit.host,
                                style = StreamMonoMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(4.dp))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                StreamPillBadge(
                                    text = "CAP ${limit.maxAllowedConnections}L",
                                    color = glass.warning
                                )
                                val codeLabel = if (limit.lastStatusCode > 0) "HTTP ${limit.lastStatusCode}" else "RESET"
                                val retryInfo = if (limit.lastRetryAfterSec > 0L) " · RA ${limit.lastRetryAfterSec}s" else ""
                                Text(
                                    text = "$codeLabel · ${limit.throttleHits}×$retryInfo · ${limit.consecutiveHealthyRuns}/2 ok",
                                    style = StreamMonoSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        TextButton(onClick = { onResetHostLimit(limit.host) }) {
                            Icon(Icons.Default.RestartAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Reset")
                        }
                    }
                }
            }
        }

        // 5. Device Storage & Privacy Card
        item(key = "storage_privacy_card") {
            GlassCard(cornerRadius = 16.dp, contentPadding = PaddingValues(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Storage,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Storage & Pre-Flight Guard", style = MaterialTheme.typography.titleSmall)
                }
                Spacer(Modifier.height(8.dp))
                if (deviceEnv.totalStorageBytes > 0L) {
                    val usedRatio = (1.0 - (deviceEnv.availableStorageBytes.toDouble() / deviceEnv.totalStorageBytes.toDouble()))
                        .toFloat()
                        .coerceIn(0f, 1f)
                    LinearProgressIndicator(
                        progress = { usedRatio },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "${Formatters.formatBytes(deviceEnv.availableStorageBytes)} free of ${Formatters.formatBytes(deviceEnv.totalStorageBytes)} · Exports to Downloads/Velo",
                        style = StreamMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.height(10.dp))
                MinimalHairlineDivider()
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = glass.success,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "100% local · Zero ads · Zero accounts · Zero tracking",
                        style = StreamMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun MinimalSettingToggle(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.titleSmall)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = if (testTag != null) Modifier.testTag(testTag) else Modifier
        )
    }
}
