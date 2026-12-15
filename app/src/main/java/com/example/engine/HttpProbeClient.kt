package com.example.engine

import com.example.data.model.DownloadCategory
import com.example.data.model.ProbeResult
import com.example.data.model.UserAgentProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.TimeUnit

class HttpProbeClient(okHttpClient: OkHttpClient) {

    /**
     * Dedicated fast-timeout probe client so probing completes in ~0.3–1.5s
     * and never hangs for 20–40 seconds on slow or non-responsive endpoints.
     */
    private val probeHttpClient: OkHttpClient = okHttpClient.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .writeTimeout(6, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .build()

    suspend fun probe(
        rawUrl: String,
        customHeaders: Map<String, String> = emptyMap(),
        userAgent: String = UserAgentProfile.CHROME_MOBILE.headerValue
    ): Result<ProbeResult> = withContext(Dispatchers.IO) {
        runCatching {
            val normalizedUrl = rawUrl.trim()
            require(
                normalizedUrl.startsWith("http://", ignoreCase = true) ||
                    normalizedUrl.startsWith("https://", ignoreCase = true)
            ) { "URL must start with http:// or https://" }

            // Single-shot GET Range: bytes=0-0 works in 1 round-trip on S3, GitHub Releases, Azure,
            // and CDNs that reject HEAD requests (403/405), while giving exact Range + total size.
            val rangeResult = runCatching {
                executeRangeZeroProbe(normalizedUrl, customHeaders, userAgent)
            }.getOrNull()
            if (rangeResult != null) {
                return@runCatching rangeResult
            }

            // Fallback to HEAD only when Range: bytes=0-0 fails or returns 416 (e.g. empty file)
            val headResult = runCatching {
                executeHead(normalizedUrl, customHeaders, userAgent)
            }.getOrNull()
            if (headResult != null) {
                return@runCatching headResult
            }

            error("Could not reach server or inspect file metadata.")
        }
    }

    /**
     * Verifies whether a backup mirror URL serves a compatible file (matching byte size when known).
     */
    suspend fun verifyMirrorCompatibility(
        mirrorUrl: String,
        expectedTotalBytes: Long,
        customHeaders: Map<String, String> = emptyMap(),
        userAgent: String = UserAgentProfile.CHROME_MOBILE.headerValue
    ): Boolean {
        val result = probe(mirrorUrl, customHeaders, userAgent).getOrNull() ?: return false
        if (expectedTotalBytes > 0L && result.contentLength > 0L && result.contentLength != expectedTotalBytes) {
            return false
        }
        return true
    }

    private suspend fun executeHead(
        url: String,
        customHeaders: Map<String, String>,
        userAgent: String
    ): ProbeResult? {
        val reqBuilder = Request.Builder()
            .url(url)
            .head()
        applyStandardBrowserHeaders(reqBuilder, userAgent, customHeaders)

        val call = probeHttpClient.newCall(reqBuilder.build())
        val cancelHandle = currentCoroutineContext().job.invokeOnCompletion { call.cancel() }
        val startedAt = System.currentTimeMillis()
        try {
            call.execute().use { response ->
                val latencyMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L)
                if (!response.isSuccessful) return null
                val finalUrl = response.request.url.toString()
                val host = response.request.url.host
                val contentLength = response.header("Content-Length")?.toLongOrNull() ?: -1L
                val acceptRanges = response.header("Accept-Ranges")?.lowercase(Locale.US).orEmpty()
                val supportsRanges = acceptRanges.contains("bytes") && contentLength > 0L
                return buildProbeResult(
                    url = url,
                    finalUrl = finalUrl,
                    host = host,
                    contentLength = contentLength,
                    supportsRanges = supportsRanges,
                    response = response,
                    latencyMs = latencyMs
                )
            }
        } finally {
            cancelHandle.dispose()
        }
    }

    private suspend fun executeRangeZeroProbe(
        url: String,
        customHeaders: Map<String, String>,
        userAgent: String
    ): ProbeResult? {
        val reqBuilder = Request.Builder()
            .url(url)
            .get()
            .header("Range", "bytes=0-0")
        applyStandardBrowserHeaders(reqBuilder, userAgent, customHeaders)

        val call = probeHttpClient.newCall(reqBuilder.build())
        val cancelHandle = currentCoroutineContext().job.invokeOnCompletion { call.cancel() }
        val startedAt = System.currentTimeMillis()
        try {
            call.execute().use { response ->
                val latencyMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L)
                if (!response.isSuccessful && response.code != 206) return null
                val finalUrl = response.request.url.toString()
                val host = response.request.url.host
                val isPartial = response.code == 206
                val contentRange = response.header("Content-Range")
                val totalFromRange = contentRange
                    ?.substringAfter('/', "")
                    ?.trim()
                    ?.takeIf { it != "*" }
                    ?.toLongOrNull()
                val contentLength = totalFromRange
                    ?: response.header("Content-Length")?.toLongOrNull()
                    ?: -1L
                val acceptRanges = response.header("Accept-Ranges")?.lowercase(Locale.US).orEmpty()
                val supportsRanges = (isPartial || acceptRanges.contains("bytes")) && contentLength > 0L
                val result = buildProbeResult(
                    url = url,
                    finalUrl = finalUrl,
                    host = host,
                    contentLength = contentLength,
                    supportsRanges = supportsRanges,
                    response = response,
                    latencyMs = latencyMs
                )
                // If server ignored Range: bytes=0-0 and returned full 200 OK stream, abort immediately
                // so OkHttp doesn't waste time draining a large response body on close().
                if (!isPartial) {
                    call.cancel()
                }
                return result
            }
        } finally {
            cancelHandle.dispose()
        }
    }

    private fun buildProbeResult(
        url: String,
        finalUrl: String,
        host: String,
        contentLength: Long,
        supportsRanges: Boolean,
        response: Response,
        latencyMs: Long
    ): ProbeResult {
        val mimeType = response.header("Content-Type")
            ?.substringBefore(';')
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: "application/octet-stream"
        val fileName = resolveFileName(
            contentDisposition = response.header("Content-Disposition"),
            finalUrl = finalUrl,
            mimeType = mimeType
        )
        val altSvc = response.header("Alt-Svc")?.lowercase(Locale.US).orEmpty()
        val h3Capable = altSvc.contains("h3=") || altSvc.contains("h3-")
        val baseProtocol = when (response.protocol) {
            Protocol.HTTP_2 -> "HTTP/2"
            Protocol.HTTP_1_1 -> "HTTP/1.1"
            Protocol.HTTP_1_0 -> "HTTP/1.0"
            Protocol.QUIC -> "HTTP/3 (QUIC)"
            else -> response.protocol.toString().uppercase(Locale.US)
        }
        val protocolLabel = if (h3Capable && response.protocol != Protocol.QUIC) {
            "$baseProtocol · H3-Ready"
        } else {
            baseProtocol
        }
        val handshake = response.handshake
        val tlsLabel = handshake?.let {
            "${it.tlsVersion.javaName} · ${it.cipherSuite.javaName.substringAfter("TLS_").take(26)}"
        }
        val redirects = countRedirects(response)
        val digestHeader = response.header("Digest") ?: response.header("Content-MD5")

        return ProbeResult(
            url = url,
            finalUrl = finalUrl,
            host = host,
            fileName = fileName,
            mimeType = mimeType,
            contentLength = contentLength,
            supportsRanges = supportsRanges,
            eTag = response.header("ETag"),
            lastModified = response.header("Last-Modified"),
            category = DownloadCategory.classify(fileName, mimeType),
            protocol = protocolLabel,
            serverHeader = response.header("Server")?.take(48),
            tlsInfo = tlsLabel,
            probeLatencyMs = latencyMs,
            redirectCount = redirects,
            serverDigestHeader = digestHeader,
            cacheControl = response.header("Cache-Control")?.take(48)
        )
    }

    private fun countRedirects(response: Response): Int {
        var count = 0
        var prior = response.priorResponse
        while (prior != null) {
            count++
            prior = prior.priorResponse
        }
        return count
    }

    companion object {
        val DEFAULT_USER_AGENT: String
            get() = UserAgentProfile.CHROME_MOBILE.headerValue

        fun applyStandardBrowserHeaders(
            builder: Request.Builder,
            defaultUserAgent: String,
            customHeaders: Map<String, String>
        ) {
            val langTag = Locale.getDefault().toLanguageTag().ifBlank { "en-US" }
            builder
                .header("User-Agent", defaultUserAgent)
                .header("Accept", "*/*")
                .header("Accept-Language", "$langTag,en;q=0.9")
                .header("Accept-Encoding", "identity")
            customHeaders.forEach { (k, v) ->
                if (k.isNotBlank() && v.isNotBlank()) {
                    builder.header(k.trim(), v.trim())
                }
            }
        }

        fun resolveFileName(
            contentDisposition: String?,
            finalUrl: String,
            mimeType: String?
        ): String {
            if (!contentDisposition.isNullOrBlank()) {
                val utf8Regex = Regex("""filename\*\s*=\s*UTF-8''([^;]+)""", RegexOption.IGNORE_CASE)
                val utf8Match = utf8Regex.find(contentDisposition)?.groupValues?.getOrNull(1)
                if (!utf8Match.isNullOrBlank()) {
                    val decoded = runCatching { URLDecoder.decode(utf8Match.trim(), "UTF-8") }
                        .getOrDefault(utf8Match.trim())
                    val clean = sanitizeFileName(decoded)
                    if (clean.isNotBlank()) return clean
                }

                val quotedRegex = Regex("""filename\s*=\s*"?([^";]+)"?""", RegexOption.IGNORE_CASE)
                val quotedMatch = quotedRegex.find(contentDisposition)?.groupValues?.getOrNull(1)
                if (!quotedMatch.isNullOrBlank()) {
                    val clean = sanitizeFileName(quotedMatch.trim())
                    if (clean.isNotBlank()) return clean
                }
            }

            val pathNoQuery = finalUrl.substringBefore('?').substringBefore('#')
            val lastSegment = pathNoQuery.substringAfterLast('/', "")
            val decodedSegment = runCatching { URLDecoder.decode(lastSegment, "UTF-8") }
                .getOrDefault(lastSegment)
            val cleanSegment = sanitizeFileName(decodedSegment)
            if (cleanSegment.isNotBlank() && cleanSegment.contains('.')) {
                return cleanSegment
            }

            val ext = guessExtensionFromMime(mimeType)
            val baseName = cleanSegment.ifBlank { "velo_file_${System.currentTimeMillis() % 100000}" }
            return if (ext != null && !baseName.endsWith(".$ext", ignoreCase = true)) {
                "$baseName.$ext"
            } else {
                baseName
            }
        }

        fun sanitizeFileName(name: String): String {
            return name
                .replace(Regex("""[\\/:*?"<>|]"""), "_")
                .trim()
                .take(140)
        }

        private fun guessExtensionFromMime(mimeType: String?): String? = when (mimeType?.lowercase(Locale.US)) {
            "application/pdf" -> "pdf"
            "application/zip" -> "zip"
            "application/x-gzip", "application/gzip" -> "gz"
            "application/vnd.android.package-archive" -> "apk"
            "video/mp4" -> "mp4"
            "video/webm" -> "webm"
            "video/x-matroska" -> "mkv"
            "audio/mpeg" -> "mp3"
            "audio/flac" -> "flac"
            "image/jpeg" -> "jpg"
            "image/png" -> "png"
            "image/webp" -> "webp"
            "application/json" -> "json"
            "text/plain" -> "txt"
            else -> null
        }
    }
}
