package com.example.ui.screens

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.R
import com.example.data.model.CapturedResource
import com.example.data.model.DownloadCategory
import com.example.engine.HttpProbeClient
import com.example.ui.components.GlassCard
import com.example.ui.components.StreamPillBadge
import com.example.ui.theme.LocalGlassColors
import com.example.ui.theme.StreamMonoSmall
import com.example.ui.viewmodel.GrabberUiState
import java.net.URI
import java.util.Locale

private val DOWNLOADABLE_EXTENSIONS = setOf(
    "zip", "rar", "7z", "tar", "gz", "bz2", "xz", "iso", "dmg", "bin",
    "pdf", "epub", "docx", "xlsx", "pptx",
    "mp4", "mkv", "webm", "mov", "m3u8", "mpd",
    "mp3", "flac", "wav", "ogg", "m4a", "aac",
    "apk", "deb", "rpm", "exe", "msi"
)

private data class GrabberBookmark(val title: String, val subtitle: String, val url: String)

private val QUICK_BOOKMARKS = listOf(
    GrabberBookmark("Internet Archive", "Public domain media & books", "https://archive.org"),
    GrabberBookmark("Wikimedia Commons", "Free high-res media & videos", "https://commons.wikimedia.org"),
    GrabberBookmark("OVH Test Files", "Direct multi-segment speed benchmarks", "https://proof.ovh.net/files/"),
    GrabberBookmark("GitHub Releases", "Open-source binaries & archives", "https://github.com/explore")
)

private val AD_AND_TRACKER_DOMAINS = setOf(
    "doubleclick.net", "googlesyndication.com", "googleadservices.com", "adservice.google.com",
    "pagead2.googlesyndication.com", "adnxs.com", "popads.net", "popcash.net", "propellerads.com",
    "exoclick.com", "juicyads.com", "taboola.com", "outbrain.com", "mgid.com", "revcontent.com",
    "criteo.com", "rubiconproject.com", "pubmatic.com", "openx.net", "amazon-adsystem.com",
    "adsterra.com", "hilltopads.net", "onclickalgo.com", "adskeeper.com", "trafficjunky.net",
    "zedo.com", "adcolony.com", "unityads.unity3d.com", "scorecardresearch.com", "quantserve.com"
)

private fun isBlockedAdHost(host: String?): Boolean {
    val h = host?.lowercase(Locale.US)?.trim() ?: return false
    if (h.isEmpty()) return false
    return AD_AND_TRACKER_DOMAINS.any { domain -> h == domain || h.endsWith(".$domain") }
}

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun GrabberScreen(
    state: GrabberUiState,
    userAgent: String,
    adBlockEnabled: Boolean,
    onToggleAdBlock: (Boolean) -> Unit,
    onAddressInputChange: (String) -> Unit,
    onNavigateTo: (String) -> Unit,
    onPageUpdate: (url: String?, title: String?, loading: Boolean, progress: Int) -> Unit,
    onResourceCaptured: (CapturedResource) -> Unit,
    onToggleDetectedSheet: (Boolean) -> Unit,
    onClearCaptured: () -> Unit,
    onSendToQueue: (url: String, source: String, sessionHeaders: String) -> Unit,
    modifier: Modifier = Modifier
) {
    val glass = LocalGlassColors.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    val latestOnPageUpdate by rememberUpdatedState(onPageUpdate)
    val latestOnResourceCaptured by rememberUpdatedState(onResourceCaptured)
    val latestOnSendToQueue by rememberUpdatedState(onSendToQueue)
    val latestAdBlockEnabled by rememberUpdatedState(adBlockEnabled)

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var lastLoadedUrl by remember { mutableStateOf("") }
    var webViewGeneration by remember { mutableIntStateOf(0) }
    var rendererCrashed by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp)
            .padding(top = 10.dp)
    ) {
        // Minimalist Browser Control Bar
        GlassCard(
            elevated = true,
            cornerRadius = 16.dp,
            contentPadding = PaddingValues(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                IconButton(
                    onClick = { if (webViewRef?.canGoBack() == true) webViewRef?.goBack() },
                    modifier = Modifier.size(44.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
                IconButton(
                    onClick = { if (webViewRef?.canGoForward() == true) webViewRef?.goForward() },
                    modifier = Modifier.size(44.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Forward")
                }

                OutlinedTextField(
                    value = state.addressBarInput,
                    onValueChange = onAddressInputChange,
                    placeholder = {
                        Text(
                            stringResource(R.string.grabber_url_hint),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(
                        onGo = {
                            rendererCrashed = false
                            onNavigateTo(state.addressBarInput)
                        }
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("grabber_address_input"),
                    trailingIcon = {
                        IconButton(
                            onClick = {
                                if (rendererCrashed) {
                                    rendererCrashed = false
                                    lastLoadedUrl = ""
                                    webViewGeneration++
                                } else if (state.isLoading) {
                                    webViewRef?.stopLoading()
                                } else if (state.currentUrl.isNotBlank()) {
                                    webViewRef?.reload()
                                } else {
                                    onNavigateTo(state.addressBarInput)
                                }
                            }
                        ) {
                            Icon(
                                imageVector = if (state.isLoading) Icons.Default.Close else Icons.Default.Refresh,
                                contentDescription = if (state.isLoading) "Stop" else "Reload"
                            )
                        }
                    }
                )

                // Built-in Ad & Popup Blocker Toggle
                IconButton(
                    onClick = { onToggleAdBlock(!adBlockEnabled) },
                    modifier = Modifier
                        .size(44.dp)
                        .testTag("grabber_adblock_toggle")
                ) {
                    Icon(
                        imageVector = Icons.Default.Shield,
                        contentDescription = if (adBlockEnabled) "Ad blocker active" else "Ad blocker paused",
                        tint = if (adBlockEnabled) glass.success else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // Detected Resources Radar Button
                FilledTonalIconButton(
                    onClick = { onToggleDetectedSheet(true) },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("grabber_detected_button")
                ) {
                    BadgedBox(
                        badge = {
                            if (state.capturedResources.isNotEmpty()) {
                                Badge { Text(state.capturedResources.size.toString()) }
                            }
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Default.Radar,
                            contentDescription = "View detected downloadable links"
                        )
                    }
                }
            }

            if (state.isLoading && !rendererCrashed) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { (state.progress / 100f).coerceIn(0.05f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.5.dp)
                        .clip(RoundedCornerShape(100.dp))
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        // Main Browser Viewport, Recovery Card, or Quick-Start Home
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(bottom = 8.dp)
        ) {
            when {
                state.currentUrl.isBlank() -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(vertical = 4.dp)
                    ) {
                        item {
                            GlassCard(
                                elevated = true,
                                accentBorder = true,
                                cornerRadius = 16.dp,
                                contentPadding = PaddingValues(16.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Default.Radar,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(22.dp)
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Column {
                                        Text(
                                            text = "WebView Link & Media Grabber",
                                            style = MaterialTheme.typography.titleMedium
                                        )
                                        Text(
                                            text = "Sniffs archives, PDFs, media streams & direct downloads as you browse.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }

                        items(QUICK_BOOKMARKS) { bookmark ->
                            GlassCard(
                                cornerRadius = 14.dp,
                                contentPadding = PaddingValues(14.dp),
                                onClick = {
                                    rendererCrashed = false
                                    onNavigateTo(bookmark.url)
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("grabber_bookmark_${bookmark.title.lowercase().replace(" ", "_")}")
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(38.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(MaterialTheme.colorScheme.primaryContainer),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            Icons.Default.Language,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(bookmark.title, style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            bookmark.subtitle,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                rendererCrashed -> {
                    GlassCard(
                        elevated = true,
                        cornerRadius = 16.dp,
                        contentPadding = PaddingValues(20.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.WarningAmber,
                                contentDescription = null,
                                tint = glass.warning,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = "Browser renderer was reset by Android",
                                style = MaterialTheme.typography.titleMedium
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "The page renderer ran out of memory or crashed safely without closing Velo. Tap below to restore the session.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(14.dp))
                        Button(
                            onClick = {
                                rendererCrashed = false
                                lastLoadedUrl = ""
                                webViewGeneration++
                            },
                            modifier = Modifier.height(48.dp)
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Reload Page")
                        }
                    }
                }

                else -> {
                    // Keyed lazily on webViewGeneration and NOT clipped with RoundedCornerShape to avoid
                    // Chromium GPU/Skia surface crash on Android WebView resize/scroll.
                    key(webViewGeneration) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .border(0.75.dp, glass.glassBorder)
                        ) {
                            AndroidView(
                                modifier = Modifier.fillMaxSize(),
                                factory = { ctx ->
                                    WebView(ctx).apply {
                                        layoutParams = ViewGroup.LayoutParams(
                                            ViewGroup.LayoutParams.MATCH_PARENT,
                                            ViewGroup.LayoutParams.MATCH_PARENT
                                        )
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                            setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
                                        }
                                        settings.javaScriptEnabled = true
                                        settings.domStorageEnabled = true
                                        settings.loadWithOverviewMode = true
                                        settings.useWideViewPort = true
                                        settings.builtInZoomControls = true
                                        settings.displayZoomControls = false
                                        settings.mediaPlaybackRequiresUserGesture = true
                                        settings.cacheMode = WebSettings.LOAD_DEFAULT
                                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                        settings.userAgentString = userAgent

                                        runCatching {
                                            val cm = CookieManager.getInstance()
                                            cm.setAcceptCookie(true)
                                            cm.setAcceptThirdPartyCookies(this, true)
                                        }

                                        setDownloadListener { url, dlUserAgent, contentDisposition, mimeType, contentLength ->
                                            if (!url.isNullOrBlank()) {
                                                val pageUrl = this.url ?: state.currentUrl
                                                val fileName = HttpProbeClient.resolveFileName(contentDisposition, url, mimeType)
                                                val host = runCatching { URI(url).host.orEmpty() }.getOrDefault("web")
                                                val effectiveUa = dlUserAgent?.takeIf { it.isNotBlank() } ?: userAgent
                                                val sessionHeaders = buildGrabberSessionHeaders(
                                                    targetUrl = url,
                                                    refererUrl = pageUrl,
                                                    userAgent = effectiveUa
                                                )
                                                latestOnResourceCaptured(
                                                    CapturedResource(
                                                        url = url,
                                                        fileName = fileName,
                                                        host = host,
                                                        mimeType = mimeType ?: "application/octet-stream",
                                                        category = DownloadCategory.classify(fileName, mimeType),
                                                        contentLength = contentLength,
                                                        source = "Browser Download",
                                                        refererUrl = pageUrl
                                                    )
                                                )
                                                latestOnSendToQueue(url, "Link Grabber", sessionHeaders)
                                            }
                                        }

                                        webChromeClient = object : WebChromeClient() {
                                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                                latestOnPageUpdate(view?.url, view?.title, newProgress < 100, newProgress)
                                            }
                                        }

                                        webViewClient = object : WebViewClient() {
                                            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                                latestOnPageUpdate(url, view?.title, true, 15)
                                            }

                                            override fun onPageFinished(view: WebView?, url: String?) {
                                                latestOnPageUpdate(url, view?.title, false, 100)
                                                if (view == null || !view.isAttachedToWindow) return
                                                runCatching {
                                                    view.evaluateJavascript(
                                                        """
                                                        (function() {
                                                          var urls = new Set();
                                                          document.querySelectorAll('a[href], video source[src], video[src], audio source[src], audio[src]').forEach(function(el) {
                                                            var u = el.href || el.src;
                                                            if (u && (u.startsWith('http://') || u.startsWith('https://'))) {
                                                              urls.add(u);
                                                            }
                                                          });
                                                          return Array.from(urls).slice(0, 60).join('\n');
                                                        })();
                                                        """.trimIndent()
                                                    ) { rawResult ->
                                                        if (!rawResult.isNullOrBlank() && rawResult != "null") {
                                                            val unquoted = rawResult.trim('"').replace("\\n", "\n")
                                                            unquoted.lineSequence().forEach { candidate ->
                                                                detectDownloadableUrl(candidate, "Page Link", url)?.let(latestOnResourceCaptured)
                                                            }
                                                        }
                                                    }
                                                }
                                            }

                                            override fun shouldInterceptRequest(
                                                view: WebView?,
                                                request: WebResourceRequest?
                                            ): WebResourceResponse? {
                                                val reqUri = request?.url
                                                val reqUrl = reqUri?.toString()
                                                if (latestAdBlockEnabled && isBlockedAdHost(reqUri?.host)) {
                                                    return WebResourceResponse(
                                                        "text/plain",
                                                        "utf-8",
                                                        java.io.ByteArrayInputStream(ByteArray(0))
                                                    )
                                                }
                                                if (!reqUrl.isNullOrBlank()) {
                                                    val ref = request.requestHeaders?.get("Referer") ?: state.currentUrl
                                                    val detected = detectDownloadableUrl(reqUrl, "Network Sniff", ref)
                                                    if (detected != null) {
                                                        mainHandler.post { latestOnResourceCaptured(detected) }
                                                    }
                                                }
                                                return super.shouldInterceptRequest(view, request)
                                            }

                                            override fun onRenderProcessGone(
                                                view: WebView?,
                                                detail: RenderProcessGoneDetail?
                                            ): Boolean {
                                                // Cleanly detach and destroy the crashed WebView so Chromium never crashes the host app
                                                mainHandler.post {
                                                    runCatching {
                                                        (view?.parent as? ViewGroup)?.removeView(view)
                                                        view?.destroy()
                                                    }
                                                    if (webViewRef === view) {
                                                        webViewRef = null
                                                    }
                                                    latestOnPageUpdate(state.currentUrl, state.pageTitle, false, 0)
                                                    rendererCrashed = true
                                                }
                                                return true
                                            }
                                        }

                                        webViewRef = this
                                        if (state.currentUrl.isNotBlank()) {
                                            lastLoadedUrl = state.currentUrl
                                            loadUrl(state.currentUrl)
                                        }
                                    }
                                },
                                update = { wv ->
                                    webViewRef = wv
                                    if (state.currentUrl.isNotBlank() &&
                                        state.currentUrl != lastLoadedUrl &&
                                        wv.url != state.currentUrl
                                    ) {
                                        lastLoadedUrl = state.currentUrl
                                        wv.loadUrl(state.currentUrl)
                                    }
                                },
                                onRelease = { wv ->
                                    if (webViewRef === wv) {
                                        webViewRef = null
                                    }
                                    runCatching {
                                        wv.stopLoading()
                                        wv.setDownloadListener(null)
                                        wv.webChromeClient = null
                                        wv.webViewClient = WebViewClient()
                                        wv.loadUrl("about:blank")
                                        (wv.parent as? ViewGroup)?.removeView(wv)
                                        wv.destroy()
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    // Slide-Up Detected Resources Modal Sheet
    if (state.showDetectedSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { onToggleDetectedSheet(false) },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .navigationBarsPadding()
                    .padding(bottom = 24.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.grabber_detected_sheet_title),
                        style = MaterialTheme.typography.headlineSmall
                    )
                    if (state.capturedResources.isNotEmpty()) {
                        TextButton(onClick = onClearCaptured) {
                            Text("Clear")
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))

                if (state.capturedResources.isEmpty()) {
                    GlassCard(contentPadding = PaddingValues(18.dp)) {
                        Text(
                            text = stringResource(R.string.grabber_empty_detected),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        items(state.capturedResources, key = { it.url }) { res ->
                            GlassCard(
                                cornerRadius = 14.dp,
                                contentPadding = PaddingValues(12.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = res.fileName,
                                            style = MaterialTheme.typography.titleSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Spacer(Modifier.height(3.dp))
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            StreamPillBadge(
                                                text = res.category.label.uppercase(),
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                            Text(
                                                text = res.host,
                                                style = StreamMonoSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    FilledTonalButton(
                                        onClick = {
                                            val sessionHeaders = buildGrabberSessionHeaders(
                                                targetUrl = res.url,
                                                refererUrl = res.refererUrl ?: state.currentUrl,
                                                userAgent = webViewRef?.settings?.userAgentString ?: userAgent
                                            )
                                            onToggleDetectedSheet(false)
                                            onSendToQueue(res.url, "Link Grabber", sessionHeaders)
                                        },
                                        modifier = Modifier.height(44.dp)
                                    ) {
                                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Grab")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun buildGrabberSessionHeaders(
    targetUrl: String,
    refererUrl: String?,
    userAgent: String
): String {
    val lines = mutableListOf<String>()
    if (userAgent.isNotBlank()) {
        lines.add("User-Agent: ${userAgent.trim()}")
    }
    val validReferer = refererUrl?.trim()?.takeIf {
        it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
    }
    if (!validReferer.isNullOrBlank()) {
        lines.add("Referer: $validReferer")
    }
    val cookie = runCatching {
        val cm = CookieManager.getInstance()
        val direct = cm.getCookie(targetUrl)
        if (!direct.isNullOrBlank()) {
            direct
        } else if (!validReferer.isNullOrBlank()) {
            val targetHost = runCatching { URI(targetUrl).host }.getOrNull()
            val refHost = runCatching { URI(validReferer).host }.getOrNull()
            if (targetHost != null && targetHost.equals(refHost, ignoreCase = true)) {
                cm.getCookie(validReferer)
            } else null
        } else null
    }.getOrNull()
    if (!cookie.isNullOrBlank()) {
        lines.add("Cookie: ${cookie.trim()}")
    }
    return lines.joinToString("\n")
}

private fun detectDownloadableUrl(
    url: String,
    source: String,
    refererUrl: String? = null
): CapturedResource? {
    val cleanPath = url.substringBefore('?').substringBefore('#')
    val ext = cleanPath.substringAfterLast('.', "").lowercase(Locale.US)
    if (ext !in DOWNLOADABLE_EXTENSIONS) return null

    val fileName = HttpProbeClient.resolveFileName(null, url, null)
    val host = runCatching { URI(url).host.orEmpty() }.getOrDefault("web")
    val category = DownloadCategory.classify(fileName, null)
    return CapturedResource(
        url = url,
        fileName = fileName,
        host = host,
        mimeType = "application/octet-stream",
        category = category,
        source = source,
        refererUrl = refererUrl
    )
}
