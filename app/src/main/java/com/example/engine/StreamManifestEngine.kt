package com.example.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.max

data class StreamMediaSegment(
    val index: Int,
    val url: String,
    val sequenceNumber: Long,
    val keyUri: String? = null,
    val keyIv: ByteArray? = null
)

data class StreamManifestResult(
    val totalBytes: Long,
    val segmentCount: Int,
    val suggestedExtension: String,
    val suggestedMimeType: String,
    val streamSummary: String
)

/**
 * Native parallel HLS (.m3u8 including master variant quality picking + AES-128 decryption)
 * and MPEG-DASH (.mpd) segment downloader.
 */
object StreamManifestEngine {

    fun isStreamManifestUrl(url: String, mimeType: String? = null): Boolean {
        val cleanPath = url.substringBefore('?').substringBefore('#').lowercase()
        val mime = mimeType?.lowercase().orEmpty()
        return cleanPath.endsWith(".m3u8") ||
            cleanPath.endsWith(".mpd") ||
            mime.contains("mpegurl") ||
            mime.contains("dash+xml")
    }

    suspend fun downloadStreamManifest(
        client: OkHttpClient,
        manifestUrl: String,
        headers: Map<String, String>,
        stagingFile: File,
        parallelLanes: Int,
        bandwidthLimiter: BandwidthLimiter,
        taskId: String,
        priorityWeight: Int,
        taskSpeedLimitKBps: Int,
        activeCalls: CopyOnWriteArrayList<Call>,
        onProgress: suspend (downloadedBytes: Long, completedSegments: Int, totalSegments: Int, speedBytesPerSec: Long, summary: String) -> Unit
    ): StreamManifestResult = withContext(Dispatchers.IO) {
        val cleanPath = manifestUrl.substringBefore('?').lowercase()
        val manifestBody = fetchText(client, manifestUrl, headers, activeCalls)

        val (segments, extension, mimeType, summary) = if (
            cleanPath.endsWith(".mpd") || manifestBody.trimStart().startsWith("<") && manifestBody.contains("<MPD", ignoreCase = true)
        ) {
            parseDashManifest(manifestBody, manifestUrl)
        } else {
            parseHlsManifest(client, manifestBody, manifestUrl, headers, activeCalls)
        }

        require(segments.isNotEmpty()) {
            "Stream playlist contained no downloadable media segments"
        }

        val tempDir = File(stagingFile.parentFile, "${stagingFile.name}.stream_parts")
        if (!tempDir.exists()) tempDir.mkdirs()

        // Cache AES-128 keys by URI so we only fetch each key once.
        val keyCache = HashMap<String, ByteArray>()
        segments.mapNotNull { it.keyUri }.distinct().forEach { keyUri ->
            keyCache[keyUri] = fetchBytes(client, keyUri, headers, activeCalls)
        }

        val totalSegments = segments.size
        val completedCount = AtomicInteger(0)
        val totalDownloadedBytes = AtomicLong(0L)
        val startTimeMs = System.currentTimeMillis()
        val lastReportTimeMs = AtomicLong(0L)
        val semaphore = Semaphore(parallelLanes.coerceIn(1, 16))

        // Resume support: count already downloaded segment files
        segments.forEach { seg ->
            val segFile = File(tempDir, "seg_%06d.part".format(seg.index))
            if (segFile.exists() && segFile.length() > 0L) {
                completedCount.incrementAndGet()
                totalDownloadedBytes.addAndGet(segFile.length())
            }
        }

        coroutineScope {
            segments.map { seg ->
                async(Dispatchers.IO) {
                    val segFile = File(tempDir, "seg_%06d.part".format(seg.index))
                    if (segFile.exists() && segFile.length() > 0L) {
                        return@async
                    }
                    semaphore.withPermit {
                        if (!currentCoroutineContext().isActive) throw CancellationException("Paused")
                        val rawBytes = downloadSegmentWithRetry(
                            client = client,
                            url = seg.url,
                            headers = headers,
                            activeCalls = activeCalls,
                            bandwidthLimiter = bandwidthLimiter,
                            taskId = taskId,
                            priorityWeight = priorityWeight,
                            taskSpeedLimitKBps = taskSpeedLimitKBps
                        )
                        val finalBytes = if (seg.keyUri != null) {
                            val key = keyCache[seg.keyUri]
                                ?: throw IllegalStateException("Missing AES-128 key for segment ${seg.index}")
                            decryptAes128(rawBytes, key, seg.keyIv ?: sequenceToIv(seg.sequenceNumber))
                        } else {
                            rawBytes
                        }
                        val tmpPart = File(tempDir, "seg_%06d.tmp".format(seg.index))
                        FileOutputStream(tmpPart).use { it.write(finalBytes) }
                        if (!tmpPart.renameTo(segFile)) {
                            tmpPart.copyTo(segFile, overwrite = true)
                            tmpPart.delete()
                        }

                        val done = completedCount.incrementAndGet()
                        val bytesNow = totalDownloadedBytes.addAndGet(finalBytes.size.toLong())
                        val now = System.currentTimeMillis()
                        val prev = lastReportTimeMs.get()
                        if (now - prev >= 350L || done == totalSegments) {
                            if (lastReportTimeMs.compareAndSet(prev, now) || done == totalSegments) {
                                val elapsedSec = max(0.25, (now - startTimeMs) / 1000.0)
                                val speed = (bytesNow / elapsedSec).toLong()
                                onProgress(bytesNow, done, totalSegments, speed, summary)
                            }
                        }
                    }
                }
            }.awaitAll()
        }

        // Concatenate segments cleanly into stagingFile
        if (stagingFile.exists()) stagingFile.delete()
        var assembledBytes = 0L
        val copyBuf = ByteArray(256 * 1024)
        BufferedOutputStream(FileOutputStream(stagingFile), 256 * 1024).use { out ->
            for (seg in segments) {
                val segFile = File(tempDir, "seg_%06d.part".format(seg.index))
                segFile.inputStream().use { input ->
                    while (true) {
                        val read = input.read(copyBuf)
                        if (read == -1) break
                        out.write(copyBuf, 0, read)
                        assembledBytes += read
                    }
                }
            }
        }
        tempDir.deleteRecursively()

        StreamManifestResult(
            totalBytes = assembledBytes,
            segmentCount = totalSegments,
            suggestedExtension = extension,
            suggestedMimeType = mimeType,
            streamSummary = summary
        )
    }

    private data class ParsedManifest(
        val segments: List<StreamMediaSegment>,
        val extension: String,
        val mimeType: String,
        val summary: String
    )

    private fun parseHlsManifest(
        client: OkHttpClient,
        initialText: String,
        initialUrl: String,
        headers: Map<String, String>,
        activeCalls: CopyOnWriteArrayList<Call>
    ): ParsedManifest {
        var mediaPlaylistText = initialText
        var mediaPlaylistUrl = initialUrl
        var variantLabel = "HLS Stream"

        // Master playlist: select highest-bandwidth variant automatically
        if (initialText.contains("#EXT-X-STREAM-INF", ignoreCase = true)) {
            val lines = initialText.lines()
            var bestBandwidth = -1L
            var bestResolution = ""
            var bestVariantUrl: String? = null

            var i = 0
            while (i < lines.size) {
                val line = lines[i].trim()
                if (line.startsWith("#EXT-X-STREAM-INF", ignoreCase = true)) {
                    val bw = Regex("""BANDWIDTH=(\d+)""", RegexOption.IGNORE_CASE)
                        .find(line)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                    val res = Regex("""RESOLUTION=([0-9xX]+)""", RegexOption.IGNORE_CASE)
                        .find(line)?.groupValues?.getOrNull(1).orEmpty()
                    var nextIdx = i + 1
                    while (nextIdx < lines.size && (lines[nextIdx].isBlank() || lines[nextIdx].trim().startsWith("#"))) {
                        nextIdx++
                    }
                    if (nextIdx < lines.size && bw >= bestBandwidth) {
                        bestBandwidth = bw
                        bestResolution = res
                        bestVariantUrl = resolveUrl(initialUrl, lines[nextIdx].trim())
                    }
                }
                i++
            }
            if (!bestVariantUrl.isNullOrBlank()) {
                mediaPlaylistUrl = bestVariantUrl
                mediaPlaylistText = fetchText(client, mediaPlaylistUrl, headers, activeCalls)
                variantLabel = buildString {
                    append("HLS")
                    if (bestResolution.isNotBlank()) append(" $bestResolution")
                    if (bestBandwidth > 0L) append(" (${bestBandwidth / 1000} kbps)")
                }
            }
        }

        val lines = mediaPlaylistText.lines()
        val segments = mutableListOf<StreamMediaSegment>()
        var mediaSequence = 0L
        var currentKeyUri: String? = null
        var currentKeyIv: ByteArray? = null
        var isFmp4 = false

        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:", ignoreCase = true) -> {
                    mediaSequence = line.substringAfter(':').trim().toLongOrNull() ?: 0L
                }
                line.startsWith("#EXT-X-MAP:", ignoreCase = true) -> {
                    val mapUri = Regex("""URI="([^"]+)"""").find(line)?.groupValues?.getOrNull(1)
                    if (!mapUri.isNullOrBlank()) {
                        isFmp4 = true
                        segments.add(
                            StreamMediaSegment(
                                index = segments.size,
                                url = resolveUrl(mediaPlaylistUrl, mapUri),
                                sequenceNumber = mediaSequence,
                                keyUri = null,
                                keyIv = null
                            )
                        )
                    }
                }
                line.startsWith("#EXT-X-KEY:", ignoreCase = true) -> {
                    val method = Regex("""METHOD=([A-Z0-9-]+)""", RegexOption.IGNORE_CASE)
                        .find(line)?.groupValues?.getOrNull(1)?.uppercase()
                    if (method == "NONE") {
                        currentKeyUri = null
                        currentKeyIv = null
                    } else if (method == "AES-128") {
                        val rawUri = Regex("""URI="([^"]+)"""").find(line)?.groupValues?.getOrNull(1)
                        currentKeyUri = rawUri?.let { resolveUrl(mediaPlaylistUrl, it) }
                        val rawIv = Regex("""IV=0[xX]([0-9a-fA-F]+)""").find(line)?.groupValues?.getOrNull(1)
                        currentKeyIv = rawIv?.let { parseHexIv(it) }
                    }
                }
                !line.startsWith("#") -> {
                    val segUrl = resolveUrl(mediaPlaylistUrl, line)
                    if (segUrl.substringBefore('?').endsWith(".m4s", true) ||
                        segUrl.substringBefore('?').endsWith(".mp4", true)
                    ) {
                        isFmp4 = true
                    }
                    val seqNum = mediaSequence + segments.size
                    segments.add(
                        StreamMediaSegment(
                            index = segments.size,
                            url = segUrl,
                            sequenceNumber = seqNum,
                            keyUri = currentKeyUri,
                            keyIv = currentKeyIv
                        )
                    )
                }
            }
        }

        val ext = if (isFmp4) "mp4" else "ts"
        val mime = if (isFmp4) "video/mp4" else "video/mp2t"
        return ParsedManifest(
            segments = segments,
            extension = ext,
            mimeType = mime,
            summary = "$variantLabel • ${segments.size} segments"
        )
    }

    private fun parseDashManifest(mpdXml: String, manifestUrl: String): ParsedManifest {
        val baseUrl = Regex("""<BaseURL[^>]*>([^<]+)</BaseURL>""", RegexOption.IGNORE_CASE)
            .find(mpdXml)?.groupValues?.getOrNull(1)?.trim()
            ?.let { resolveUrl(manifestUrl, it) }
            ?: manifestUrl

        val segments = mutableListOf<StreamMediaSegment>()

        // 1) Direct <SegmentURL media="..."> list
        val initMatch = Regex("""<Initialization[^>]*sourceURL=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(mpdXml)?.groupValues?.getOrNull(1)
        if (!initMatch.isNullOrBlank()) {
            segments.add(StreamMediaSegment(segments.size, resolveUrl(baseUrl, initMatch), 0L))
        }

        val segUrlMatches = Regex("""<SegmentURL[^>]*media=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .findAll(mpdXml)
        for (match in segUrlMatches) {
            val media = match.groupValues[1].replace("&amp;", "&")
            segments.add(
                StreamMediaSegment(
                    index = segments.size,
                    url = resolveUrl(baseUrl, media),
                    sequenceNumber = segments.size.toLong()
                )
            )
        }

        // 2) Single BaseURL direct representation fallback
        if (segments.isEmpty() && baseUrl != manifestUrl) {
            segments.add(StreamMediaSegment(0, baseUrl, 0L))
        }

        return ParsedManifest(
            segments = segments,
            extension = "mp4",
            mimeType = "video/mp4",
            summary = "MPEG-DASH • ${segments.size} segments"
        )
    }

    private suspend fun downloadSegmentWithRetry(
        client: OkHttpClient,
        url: String,
        headers: Map<String, String>,
        activeCalls: CopyOnWriteArrayList<Call>,
        bandwidthLimiter: BandwidthLimiter,
        taskId: String,
        priorityWeight: Int,
        taskSpeedLimitKBps: Int
    ): ByteArray {
        var lastError: Exception? = null
        repeat(4) { attempt ->
            if (!currentCoroutineContext().isActive) throw CancellationException("Paused")
            try {
                val bytes = fetchBytes(client, url, headers, activeCalls)
                if (bytes.isNotEmpty()) {
                    bandwidthLimiter.acquire(
                        bytes = bytes.size,
                        priorityWeight = priorityWeight,
                        taskSpeedLimitKBps = taskSpeedLimitKBps,
                        taskId = taskId
                    )
                }
                return bytes
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                lastError = e
                if (attempt < 3) {
                    kotlinx.coroutines.delay(500L * (attempt + 1))
                }
            }
        }
        throw lastError ?: IllegalStateException("Segment download failed for $url")
    }

    private fun fetchText(
        client: OkHttpClient,
        url: String,
        headers: Map<String, String>,
        activeCalls: CopyOnWriteArrayList<Call>
    ): String {
        val bytes = fetchBytes(client, url, headers, activeCalls)
        return bytes.toString(Charsets.UTF_8)
    }

    private fun fetchBytes(
        client: OkHttpClient,
        url: String,
        headers: Map<String, String>,
        activeCalls: CopyOnWriteArrayList<Call>
    ): ByteArray {
        val builder = Request.Builder().url(url).get()
        headers.forEach { (k, v) -> builder.header(k, v) }
        val call = client.newCall(builder.build())
        activeCalls.add(call)
        return try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("HTTP ${resp.code} fetching stream segment")
                }
                resp.body?.bytes() ?: ByteArray(0)
            }
        } finally {
            activeCalls.remove(call)
        }
    }

    private fun decryptAes128(data: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(data)
    }

    private fun sequenceToIv(seq: Long): ByteArray {
        val buf = ByteBuffer.allocate(16)
        buf.putLong(0L)
        buf.putLong(seq)
        return buf.array()
    }

    private fun parseHexIv(hex: String): ByteArray {
        val padded = hex.padStart(32, '0').takeLast(32)
        return ByteArray(16) { idx ->
            padded.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
        }
    }

    private fun resolveUrl(baseUrl: String, relative: String): String {
        val cleaned = relative.trim()
        if (cleaned.startsWith("http://", true) || cleaned.startsWith("https://", true)) {
            return cleaned
        }
        return runCatching { URI(baseUrl).resolve(cleaned).toString() }.getOrDefault(cleaned)
    }
}
