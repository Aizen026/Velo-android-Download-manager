package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.DownloadStatus
import com.example.data.model.DownloadTaskEntity
import com.example.data.model.Formatters
import com.example.engine.StorageExporter
import com.example.ui.components.SlipstreamBackdrop
import com.example.ui.screens.DownloadsScreen
import com.example.ui.screens.GrabberScreen
import com.example.ui.screens.InspectorContent
import com.example.ui.screens.NewDownloadSheet
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.LocalGlassColors
import com.example.ui.theme.SlipstreamTheme
import com.example.ui.viewmodel.SlipstreamViewModel

private enum class AppTab(
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    DOWNLOADS(R.string.nav_downloads, Icons.Filled.Download, Icons.Outlined.Download),
    GRABBER(R.string.nav_grabber, Icons.Filled.Language, Icons.Outlined.Language),
    SETTINGS(R.string.nav_settings, Icons.Filled.Settings, Icons.Outlined.Settings)
}

class MainActivity : ComponentActivity() {

    private val viewModel: SlipstreamViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIncomingIntent(intent)

        setContent {
            val prefs by viewModel.preferences.collectAsStateWithLifecycle()

            SlipstreamTheme(
                themeMode = prefs.themeMode,
                accent = prefs.accent
            ) {
                SlipstreamAppRoot(viewModel = viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val extractedHeaders = extractBrowserHeadersFromIntent(intent)
        val suggestedName = extractSuggestedFileName(intent)
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
                val extractedUrl = extractFirstUrl(sharedText)
                if (!extractedUrl.isNullOrBlank()) {
                    viewModel.openAddSheet(
                        prefillUrl = extractedUrl,
                        sourceLabel = "Android Share-Sheet",
                        autoProbe = true,
                        prefillHeaders = extractedHeaders,
                        prefillFileName = suggestedName
                    )
                }
            }
            Intent.ACTION_VIEW -> {
                val url = intent.dataString ?: extractFirstUrl(intent.getStringExtra(Intent.EXTRA_TEXT))
                if (!url.isNullOrBlank() && (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true))) {
                    val mime = intent.type?.takeIf { it.isNotBlank() && it != "*/*" }
                    val source = if (mime != null) "External Downloader ($mime)" else "External Download Link"
                    viewModel.openAddSheet(
                        prefillUrl = url,
                        sourceLabel = source,
                        autoProbe = true,
                        prefillHeaders = extractedHeaders,
                        prefillFileName = suggestedName
                    )
                }
            }
        }
    }

    private fun extractSuggestedFileName(intent: Intent): String {
        val candidates = listOf(
            intent.getStringExtra("filename"),
            intent.getStringExtra("extra_filename"),
            intent.getStringExtra(Intent.EXTRA_TITLE)
        )
        return candidates.firstOrNull { !it.isNullOrBlank() && !it.startsWith("http", ignoreCase = true) }
            ?.trim()
            .orEmpty()
    }

    private fun extractBrowserHeadersFromIntent(intent: Intent): String {
        val lines = linkedMapOf<String, String>()
        // Standard Android browser headers bundle (used by Firefox / Chromium / external download handoffs)
        @Suppress("DEPRECATION")
        val headersBundle = intent.getBundleExtra("com.android.browser.headers")
        if (headersBundle != null) {
            for (key in headersBundle.keySet()) {
                val value = headersBundle.getString(key)?.trim()
                if (!value.isNullOrBlank()) {
                    lines[key] = value
                }
            }
        }
        // Direct string extras used by 1DM / ADM / browser integrations
        listOf(
            "Cookie" to listOf("Cookie", "cookie", "cookies"),
            "Referer" to listOf("Referer", "referer", "referrer", Intent.EXTRA_REFERRER_NAME),
            "User-Agent" to listOf("User-Agent", "user-agent", "useragent", "UserAgent")
        ).forEach { (headerName, keys) ->
            if (!lines.containsKey(headerName)) {
                val v = keys.firstNotNullOfOrNull { k -> intent.getStringExtra(k)?.takeIf { it.isNotBlank() } }
                if (!v.isNullOrBlank()) {
                    lines[headerName] = v.trim()
                }
            }
        }
        return lines.entries.joinToString("\n") { (k, v) -> "$k: $v" }
    }

    private fun extractFirstUrl(text: String?): String? {
        if (text.isNullOrBlank()) return null
        val match = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE).find(text)
        return match?.value
    }
}

@Composable
private fun SlipstreamAppRoot(viewModel: SlipstreamViewModel) {
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    val preferences by viewModel.preferences.collectAsStateWithLifecycle()
    val allTasks by viewModel.allTasks.collectAsStateWithLifecycle()
    val filteredTasks by viewModel.filteredTasks.collectAsStateWithLifecycle()
    val telemetryMap by viewModel.telemetry.collectAsStateWithLifecycle()
    val hostLimits by viewModel.hostLimits.collectAsStateWithLifecycle()
    val deviceEnv by viewModel.deviceEnvironment.collectAsStateWithLifecycle()
    val thermalState by viewModel.thermalState.collectAsStateWithLifecycle()
    val selectedCategory by viewModel.selectedCategory.collectAsStateWithLifecycle()
    val selectedStatusFilter by viewModel.selectedStatusFilter.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val addSheetState by viewModel.addSheetState.collectAsStateWithLifecycle()
    val grabberState by viewModel.grabberState.collectAsStateWithLifecycle()
    val selectedInspectorTaskId by viewModel.selectedInspectorTaskId.collectAsStateWithLifecycle()

    var currentTab by rememberSaveable { mutableStateOf(AppTab.DOWNLOADS) }
    var pendingDeleteTask by remember { mutableStateOf<DownloadTaskEntity?>(null) }

    val requestDeleteTask: (Long) -> Unit = { taskId ->
        pendingDeleteTask = allTasks.firstOrNull { it.task.id == taskId }?.task
    }

    val notificationPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
        onResult = { }
    )
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    LaunchedEffect(Unit) {
        viewModel.snackbarMessages.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    val openFileSafely: (String, String) -> Unit = { uriString, mimeType ->
        runCatching {
            context.startActivity(StorageExporter.buildOpenIntent(uriString, mimeType))
        }.onFailure {
            viewModel.emitSnackbar("No app installed to open this file type")
        }
    }

    val shareFileSafely: (String, String, String) -> Unit = { uriString, fileName, mimeType ->
        runCatching {
            context.startActivity(StorageExporter.buildShareIntent(uriString, fileName, mimeType))
        }.onFailure {
            viewModel.emitSnackbar("Unable to share file")
        }
    }

    SlipstreamBackdrop {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val useNavRail = maxWidth >= 600.dp
            val isTabletDetail = maxWidth >= 840.dp
            val showCompactInspector = !isTabletDetail &&
                currentTab == AppTab.DOWNLOADS &&
                selectedInspectorTaskId != null

            if (showCompactInspector) {
                BackHandler { viewModel.selectInspectorTask(null) }
            }

            val glass = LocalGlassColors.current

            Row(modifier = Modifier.fillMaxSize()) {
                if (useNavRail) {
                    NavigationRail(
                        containerColor = glass.glassSurfaceElevated,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        header = {
                            FloatingActionButton(
                                onClick = { viewModel.openAddSheet() },
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.testTag("add_download_fab")
                            ) {
                                Icon(Icons.Default.Add, contentDescription = stringResource(R.string.action_add_download))
                            }
                        }
                    ) {
                        AppTab.entries.forEach { tab ->
                            val selected = currentTab == tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = {
                                    currentTab = tab
                                    if (tab != AppTab.DOWNLOADS) viewModel.selectInspectorTask(null)
                                },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = stringResource(tab.labelRes)
                                    )
                                },
                                label = { Text(stringResource(tab.labelRes)) },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.primary,
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                ),
                                modifier = Modifier.testTag("nav_tab_${tab.name.lowercase()}")
                            )
                        }
                    }
                }

                Scaffold(
                    containerColor = Color.Transparent,
                    contentColor = MaterialTheme.colorScheme.onBackground,
                    contentWindowInsets = WindowInsets.safeDrawing,
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                    floatingActionButton = {
                        if (!useNavRail && currentTab == AppTab.DOWNLOADS && !showCompactInspector) {
                            FloatingActionButton(
                                onClick = { viewModel.openAddSheet() },
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.testTag("add_download_fab")
                            ) {
                                Icon(Icons.Default.Add, contentDescription = stringResource(R.string.action_add_download))
                            }
                        }
                    },
                    bottomBar = {
                        if (!useNavRail && !showCompactInspector) {
                            NavigationBar(
                                containerColor = glass.glassSurfaceElevated,
                                contentColor = MaterialTheme.colorScheme.onSurface,
                                windowInsets = WindowInsets.navigationBars
                            ) {
                                AppTab.entries.forEach { tab ->
                                    val selected = currentTab == tab
                                    NavigationBarItem(
                                        selected = selected,
                                        onClick = { currentTab = tab },
                                        icon = {
                                            Icon(
                                                imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                                contentDescription = stringResource(tab.labelRes)
                                            )
                                        },
                                        label = { Text(stringResource(tab.labelRes)) },
                                        colors = NavigationBarItemDefaults.colors(
                                            selectedIconColor = MaterialTheme.colorScheme.primary,
                                            selectedTextColor = MaterialTheme.colorScheme.primary,
                                            indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                        ),
                                        modifier = Modifier.testTag("nav_tab_${tab.name.lowercase()}")
                                    )
                                }
                            }
                        }
                    }
                ) { innerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        if (showCompactInspector) {
                            val selectedTask = allTasks.firstOrNull { it.task.id == selectedInspectorTaskId }
                            if (selectedTask != null) {
                                InspectorContent(
                                    item = selectedTask,
                                    telemetry = telemetryMap[selectedTask.task.id],
                                    hostLimit = hostLimits.firstOrNull { it.host == selectedTask.task.host },
                                    showBackHeader = true,
                                    onBack = { viewModel.selectInspectorTask(null) },
                                    onPause = { viewModel.pauseTask(selectedTask.task.id) },
                                    onResume = { viewModel.startOrResumeTask(selectedTask.task.id) },
                                    onDelete = { requestDeleteTask(selectedTask.task.id) },
                                    onSetPriority = { viewModel.setTaskPriority(selectedTask.task.id, it) },
                                    onUpdateLaneConfig = { mode, lanes, safe, speed ->
                                        viewModel.updateTaskLaneConfig(selectedTask.task.id, mode, lanes, safe, speed)
                                    },
                                    onRefreshUrl = { viewModel.refreshExpiredUrl(selectedTask.task.id, it) },
                                    onUpdateMirrors = { viewModel.updateTaskMirrors(selectedTask.task.id, it) },
                                    onVerifyChecksum = { viewModel.verifyExpectedChecksum(selectedTask.task.id, it) },
                                    onOpenFile = openFileSafely,
                                    onShareFile = shareFileSafely,
                                    onResetHostLimit = viewModel::resetHostLimit
                                )
                            } else {
                                LaunchedEffect(Unit) { viewModel.selectInspectorTask(null) }
                            }
                        } else {
                            when (currentTab) {
                                AppTab.DOWNLOADS -> DownloadsScreen(
                                    allTasks = allTasks,
                                    filteredTasks = filteredTasks,
                                    telemetryMap = telemetryMap,
                                    hostLimits = hostLimits,
                                    preferences = preferences,
                                    deviceEnv = deviceEnv,
                                    selectedCategory = selectedCategory,
                                    selectedStatusFilter = selectedStatusFilter,
                                    searchQuery = searchQuery,
                                    selectedInspectorTaskId = selectedInspectorTaskId,
                                    onSelectCategory = viewModel::selectCategory,
                                    onSelectStatusFilter = viewModel::selectStatusFilter,
                                    onSearchQueryChange = viewModel::updateSearchQuery,
                                    onSelectTask = viewModel::selectInspectorTask,
                                    onAddUrlClick = { viewModel.openAddSheet() },
                                    onTrySampleClick = {
                                        viewModel.openAddSheet(
                                            prefillUrl = SlipstreamViewModel.SAMPLE_TEST_URL,
                                            sourceLabel = "Quick 10 MB Velocity Test",
                                            autoProbe = true
                                        )
                                    },
                                    onOpenGrabberClick = { currentTab = AppTab.GRABBER },
                                    onPauseTask = viewModel::pauseTask,
                                    onResumeTask = viewModel::startOrResumeTask,
                                    onPauseAll = viewModel::pauseAllActive,
                                    onResumeAll = viewModel::resumeAllPaused,
                                    onDeleteTask = requestDeleteTask,
                                    onSetPriority = viewModel::setTaskPriority,
                                    onUpdateLaneConfig = viewModel::updateTaskLaneConfig,
                                    onRefreshUrl = viewModel::refreshExpiredUrl,
                                    onUpdateMirrors = viewModel::updateTaskMirrors,
                                    onVerifyChecksum = viewModel::verifyExpectedChecksum,
                                    onOpenFile = openFileSafely,
                                    onShareFile = shareFileSafely,
                                    onResetHostLimit = viewModel::resetHostLimit
                                )

                                AppTab.GRABBER -> GrabberScreen(
                                    state = grabberState,
                                    userAgent = preferences.userAgentProfile.headerValue,
                                    adBlockEnabled = preferences.grabberAdBlockEnabled,
                                    onToggleAdBlock = viewModel::setGrabberAdBlockEnabled,
                                    onAddressInputChange = viewModel::updateGrabberAddressInput,
                                    onNavigateTo = viewModel::navigateGrabberTo,
                                    onPageUpdate = viewModel::onGrabberPageUpdate,
                                    onResourceCaptured = viewModel::recordCapturedResource,
                                    onToggleDetectedSheet = viewModel::setGrabberSheetVisible,
                                    onClearCaptured = viewModel::clearCapturedResources,
                                    onSendToQueue = { url, source, sessionHeaders ->
                                        viewModel.openAddSheet(
                                            prefillUrl = url,
                                            sourceLabel = source,
                                            autoProbe = true,
                                            prefillHeaders = sessionHeaders
                                        )
                                    }
                                )

                                AppTab.SETTINGS -> SettingsScreen(
                                    preferences = preferences,
                                    hostLimits = hostLimits,
                                    deviceEnv = deviceEnv,
                                    thermalState = thermalState,
                                    onThemeModeChange = viewModel::setThemeMode,
                                    onAccentChange = viewModel::setAccent,
                                    onDefaultConnectionsChange = viewModel::setDefaultConnections,
                                    onMaxConcurrentChange = viewModel::setMaxConcurrentDownloads,
                                    onWifiOnlyChange = viewModel::setWifiOnly,
                                    onChargeOnlyChange = viewModel::setChargeOnly,
                                    onWorkStealingChange = viewModel::setWorkStealingEnabled,
                                    onGradualRampUpChange = viewModel::setGradualRampUpEnabled,
                                    onStalledWatchdogChange = viewModel::setStalledWatchdogEnabled,
                                    onPerHostFairnessChange = viewModel::setPerHostFairnessEnabled,
                                    onAdaptiveBufferChange = viewModel::setAdaptiveBufferEnabled,
                                    onAutoChecksumChange = viewModel::setAutoChecksumEnabled,
                                    onAutoRecoverHostLimitsChange = viewModel::setAutoRecoverHostLimits,
                                    onSpeedLimitKBpsChange = viewModel::setSpeedLimitKBps,
                                    onUserAgentProfileChange = viewModel::setUserAgentProfile,
                                    onScheduleEnabledChange = viewModel::setScheduleEnabled,
                                    onScheduleWindowChange = viewModel::setScheduleWindow,
                                    onMultiSocketModeChange = viewModel::setMultiSocketMode,
                                    onAdaptiveLaneAimdChange = viewModel::setAdaptiveLaneAimd,
                                    onDefaultLaneModeChange = viewModel::setDefaultLaneMode,
                                    onSafeSwitchChange = viewModel::setSafeSwitchEnabled,
                                    onDohProviderChange = viewModel::setDohProvider,
                                    onEdgeRacingChange = viewModel::setEdgeRacingEnabled,
                                    onBdpSocketTuningChange = viewModel::setBdpSocketTuningEnabled,
                                    onMirrorSwarmingChange = viewModel::setMirrorSwarmingEnabled,
                                    onThermalGuardChange = viewModel::setThermalGuardEnabled,
                                    onAutoResumeOnBootChange = viewModel::setAutoResumeOnBoot,
                                    onAutoExtractArchivesChange = viewModel::setAutoExtractArchives,
                                    onCategorySubfoldersChange = viewModel::setCategorySubfoldersEnabled,
                                    onCookieSyncChange = viewModel::setCookieSyncEnabled,
                                    onGrabberAdBlockChange = viewModel::setGrabberAdBlockEnabled,
                                    onProxyConfigChange = viewModel::setProxyConfig,
                                    onResetHostLimit = viewModel::resetHostLimit,
                                    onClearAllHostLimits = viewModel::clearAllHostLimits
                                )
                            }
                        }
                    }
                }
            }

            if (addSheetState.isVisible) {
                NewDownloadSheet(
                    state = addSheetState,
                    onDismiss = viewModel::dismissAddSheet,
                    onUrlChange = viewModel::updateAddUrl,
                    onFileNameChange = viewModel::updateAddFileName,
                    onConnectionsChange = viewModel::updateAddConnections,
                    onLaneModeChange = viewModel::updateAddLaneMode,
                    onSafeSwitchChange = viewModel::updateAddSafeSwitch,
                    onSpeedLimitChange = viewModel::updateAddSpeedLimitKBps,
                    onAutoExtractChange = viewModel::updateAddAutoExtract,
                    onPriorityChange = viewModel::updateAddPriority,
                    onCustomHeadersChange = viewModel::updateAddCustomHeaders,
                    onMirrorUrlsChange = viewModel::updateAddMirrorUrls,
                    onExpectedChecksumChange = viewModel::updateAddExpectedChecksum,
                    onProbeClick = viewModel::probeCurrentUrl,
                    onResumeDuplicate = viewModel::resumeDuplicateCandidate,
                    onDismissDuplicate = viewModel::dismissDuplicateWarning,
                    onStartDownload = viewModel::enqueueFromSheet
                )
            }

            val taskToRemove = pendingDeleteTask
            if (taskToRemove != null) {
                RemoveDownloadDialog(
                    task = taskToRemove,
                    onDismiss = { pendingDeleteTask = null },
                    onConfirmRemove = { deleteLocalFile ->
                        viewModel.deleteTask(taskToRemove.id, deleteFileFromDevice = deleteLocalFile)
                        pendingDeleteTask = null
                    }
                )
            }
        }
    }
}

@Composable
private fun RemoveDownloadDialog(
    task: DownloadTaskEntity,
    onDismiss: () -> Unit,
    onConfirmRemove: (deleteFileFromDevice: Boolean) -> Unit
) {
    val hasExportedFile = !task.exportedUri.isNullOrBlank()
    val hasPartialOrLocalFile = hasExportedFile || task.stagingPath.isNotBlank() || task.downloadedBytes > 0L
    var alsoDeleteFile by remember(task.id) { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "Remove Download?",
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = task.fileName,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                val statusHint = if (task.statusEnum == DownloadStatus.COMPLETED && task.totalBytes > 0L) {
                    "Completed · ${Formatters.formatBytes(task.totalBytes)}"
                } else if (task.downloadedBytes > 0L) {
                    "${Formatters.formatBytes(task.downloadedBytes)} downloaded so far"
                } else {
                    "Queued / not started yet"
                }
                Text(
                    text = "Remove this download link from Velo ($statusHint).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (hasPartialOrLocalFile) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { alsoDeleteFile = !alsoDeleteFile }
                            .padding(vertical = 8.dp, horizontal = 4.dp)
                            .testTag("delete_file_checkbox_row"),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = alsoDeleteFile,
                            onCheckedChange = { alsoDeleteFile = it },
                            modifier = Modifier.testTag("delete_file_checkbox")
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Also delete downloaded file from device",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = if (hasExportedFile) {
                                    "Permanently removes file from Downloads/Velo"
                                } else {
                                    "Removes partial downloaded data from storage"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirmRemove(alsoDeleteFile) },
                colors = if (alsoDeleteFile) {
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                } else {
                    ButtonDefaults.buttonColors()
                },
                modifier = Modifier.testTag("confirm_remove_download_button")
            ) {
                Text(if (alsoDeleteFile) "Remove & Delete File" else "Remove Link")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("cancel_remove_download_button")
            ) {
                Text("Cancel")
            }
        }
    )
}
