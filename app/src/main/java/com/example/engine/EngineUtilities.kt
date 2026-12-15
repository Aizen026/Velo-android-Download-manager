package com.example.engine

import android.content.Context
import android.os.Environment
import android.os.StatFs
import android.util.Base64
import com.example.data.model.ChecksumStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.math.max
import kotlin.math.min

/**
 * Parses HTTP `Retry-After` headers (delta-seconds or RFC 7231 IMF-fixdate).
 */
object RetryAfterParser {
    fun parseDelaySeconds(headerValue: String?): Long? {
        val raw = headerValue?.trim() ?: return null
        if (raw.isEmpty()) return null

        raw.toLongOrNull()?.let { seconds ->
            return seconds.coerceIn(1L, 300L)
        }

        val formats = listOf(
            "EEE, dd MMM yyyy HH:mm:ss zzz",
            "EEEE, dd-MMM-yy HH:mm:ss zzz",
            "EEE MMM d HH:mm:ss yyyy"
        )
        for (pattern in formats) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("GMT")
                }.parse(raw)
            }.getOrNull()
            if (parsed != null) {
                val deltaSec = (parsed.time - System.currentTimeMillis()) / 1000L
                return deltaSec.coerceIn(1L, 300L)
            }
        }
        return null
    }
}

/**
 * Shared token-bucket bandwidth limiter supporting:
 * 1) Global speed cap with priority-weighted sharing (HIGH=3x, NORMAL=2x, LOW=1x).
 * 2) Independent per-task speed caps (KB/s) so a single background download can be throttled
 *    without slowing down high-priority transfers.
 */
class BandwidthLimiter {
    private val globalMutex = Mutex()
    @Volatile
    private var limitBytesPerSec: Long = 0L
    private var availableTokens: Double = 0.0
    private var lastRefillMs: Long = System.currentTimeMillis()

    private class TaskBucket(var lastRefillMs: Long = System.currentTimeMillis(), var tokens: Double = 0.0) {
        val mutex = Mutex()
    }

    private val taskBuckets = java.util.concurrent.ConcurrentHashMap<String, TaskBucket>()

    fun updateLimitKBps(kbps: Int) {
        val newLimit = if (kbps <= 0) 0L else kbps.toLong() * 1024L
        limitBytesPerSec = newLimit
        if (newLimit > 0L) {
            availableTokens = min(availableTokens, newLimit.toDouble())
        }
    }

    fun clearTaskBucket(taskId: String) {
        taskBuckets.remove(taskId)
    }

    suspend fun acquire(
        bytes: Int,
        priorityWeight: Int = 2,
        taskSpeedLimitKBps: Int = 0,
        taskId: String? = null
    ) {
        if (bytes <= 0) return

        // 1. Per-task speed cap (if configured)
        if (taskSpeedLimitKBps > 0 && !taskId.isNullOrBlank()) {
            val taskRate = taskSpeedLimitKBps.toLong() * 1024L
            val bucket = taskBuckets.computeIfAbsent(taskId) { TaskBucket() }
            var taskSleepMs = 0L
            bucket.mutex.withLock {
                val now = System.currentTimeMillis()
                val elapsedSec = ((now - bucket.lastRefillMs).coerceAtLeast(0L)) / 1000.0
                bucket.lastRefillMs = now
                bucket.tokens = min(taskRate.toDouble(), bucket.tokens + elapsedSec * taskRate.toDouble())
                bucket.tokens -= bytes.toDouble()
                if (bucket.tokens < 0.0) {
                    taskSleepMs = ((-bucket.tokens / taskRate.toDouble()) * 1000.0).toLong().coerceIn(5L, 1000L)
                }
            }
            if (taskSleepMs > 0L) {
                delay(taskSleepMs)
            }
        }

        // 2. Global speed cap with weighted priority scheduling (HIGH waits less than LOW)
        val rate = limitBytesPerSec
        if (rate <= 0L) return

        val weight = priorityWeight.coerceIn(1, 3)
        var sleepMs = 0L
        globalMutex.withLock {
            val now = System.currentTimeMillis()
            val elapsedSec = ((now - lastRefillMs).coerceAtLeast(0L)) / 1000.0
            lastRefillMs = now
            availableTokens = min(rate.toDouble(), availableTokens + elapsedSec * rate.toDouble())
            availableTokens -= bytes.toDouble()
            if (availableTokens < 0.0) {
                val rawSleep = (-availableTokens / rate.toDouble()) * 1000.0
                // Scale wait inversely by priority weight: HIGH (3) ~0.65x, NORMAL (2) ~1.0x, LOW (1) ~1.5x
                val priorityFactor = when (weight) {
                    3 -> 0.65
                    1 -> 1.50
                    else -> 1.0
                }
                sleepMs = (rawSleep * priorityFactor).toLong().coerceIn(5L, 1200L)
            }
        }
        if (sleepMs > 0L) {
            delay(sleepMs)
        }
    }
}

/**
 * Size- and speed-aware dynamic segment planner.
 */
object SegmentPlanner {
    const val MAX_USER_LANES = 64

    fun computeOptimalLanes(
        totalBytes: Long,
        requestedConnections: Int,
        supportsRanges: Boolean,
        strictFixed: Boolean = false
    ): Int {
        if (!supportsRanges || totalBytes <= 0L) return 1
        val cappedRequest = requestedConnections.coerceIn(1, MAX_USER_LANES)
        if (strictFixed) {
            // Respect user's exact fixed lane count as long as each lane gets at least 64 KB
            val maxMeaningful = (totalBytes / (64L * 1024L)).toInt().coerceAtLeast(1)
            return min(cappedRequest, maxMeaningful).coerceAtLeast(1)
        }
        val sizeBasedCeiling = when {
            totalBytes < 512L * 1024L -> 1
            totalBytes < 2L * 1024L * 1024L -> 2
            totalBytes < 8L * 1024L * 1024L -> 4
            totalBytes < 32L * 1024L * 1024L -> 8
            totalBytes < 128L * 1024L * 1024L -> 16
            totalBytes < 512L * 1024L * 1024L -> 32
            else -> MAX_USER_LANES
        }
        return min(cappedRequest, sizeBasedCeiling).coerceAtLeast(1)
    }

    fun computeMinStealSplitBytes(totalBytes: Long, currentSpeedBytesPerSec: Long): Long {
        val sizeFloor = when {
            totalBytes <= 0L -> 512L * 1024L
            totalBytes < 4L * 1024L * 1024L -> 256L * 1024L
            totalBytes < 32L * 1024L * 1024L -> 512L * 1024L
            totalBytes < 256L * 1024L * 1024L -> 1024L * 1024L
            else -> 2L * 1024L * 1024L
        }
        // Ensure a stolen span takes at least ~1.5s of transfer work to amortize range request overhead
        val speedFloor = (currentSpeedBytesPerSec * 3L) / 2L
        return max(sizeFloor, speedFloor).coerceIn(256L * 1024L, 8L * 1024L * 1024L)
    }
}

/**
 * Tunes per-lane in-memory write batching buffer size based on throughput and available JVM heap.
 */
object AdaptiveBufferSizer {
    private const val MIN_BATCH = 32 * 1024
    private const val MAX_BATCH = 512 * 1024

    fun recommendWriteBatchBytes(
        laneSpeedBytesPerSec: Long,
        activeLanes: Int,
        adaptiveEnabled: Boolean
    ): Int {
        if (!adaptiveEnabled) return 64 * 1024
        val target = when {
            laneSpeedBytesPerSec >= 8L * 1024L * 1024L -> 512 * 1024
            laneSpeedBytesPerSec >= 2L * 1024L * 1024L -> 256 * 1024
            laneSpeedBytesPerSec >= 512L * 1024L -> 128 * 1024
            else -> 64 * 1024
        }
        val runtime = Runtime.getRuntime()
        val freeHeadroom = (runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())).coerceAtLeast(4L * 1024L * 1024L)
        val safePerLane = (freeHeadroom / (activeLanes.coerceAtLeast(1) * 16L)).toInt()
        return min(target, safePerLane).coerceIn(MIN_BATCH, MAX_BATCH)
    }
}

data class StorageStatus(
    val availableBytes: Long,
    val totalBytes: Long,
    val hasEnoughSpace: Boolean,
    val requiredWithHeadroomBytes: Long
)

/**
 * Pre-flight storage checker using StatFs (accounts for staging + export headroom on Android 10+).
 */
object StorageGuard {
    private const val MIN_SAFETY_MARGIN = 32L * 1024L * 1024L

    fun inspectDeviceStorage(context: Context): Pair<Long, Long> {
        val targetDir = context.getExternalFilesDir(null)
            ?: Environment.getExternalStorageDirectory()
            ?: context.filesDir
        return runCatching {
            val stat = StatFs(targetDir.absolutePath)
            stat.availableBytes to stat.totalBytes
        }.getOrDefault(0L to 0L)
    }

    fun checkPreflightSpace(context: Context, totalFileBytes: Long, alreadyAllocatedBytes: Long): StorageStatus {
        val (available, total) = inspectDeviceStorage(context)
        if (totalFileBytes <= 0L) {
            return StorageStatus(
                availableBytes = available,
                totalBytes = total,
                hasEnoughSpace = available > MIN_SAFETY_MARGIN,
                requiredWithHeadroomBytes = MIN_SAFETY_MARGIN
            )
        }
        // MediaStore export temporarily holds staging + exported copy until staging is deleted
        val remainingStaging = (totalFileBytes - alreadyAllocatedBytes).coerceAtLeast(0L)
        val required = remainingStaging + totalFileBytes + MIN_SAFETY_MARGIN
        return StorageStatus(
            availableBytes = available,
            totalBytes = total,
            hasEnoughSpace = available <= 0L || available >= required,
            requiredWithHeadroomBytes = required
        )
    }
}

data class ChecksumReport(
    val sha256: String,
    val md5: String,
    val status: ChecksumStatus
)

/**
 * Streaming SHA-256 + MD5 verifier supporting both user-provided hashes and HTTP Digest/Content-MD5 headers.
 */
object ChecksumVerifier {

    fun computeAndVerify(
        file: File,
        expectedChecksum: String? = null,
        serverDigestHeader: String? = null
    ): ChecksumReport? {
        if (!file.exists() || !file.isFile) return null
        return runCatching {
            val sha256Digest = MessageDigest.getInstance("SHA-256")
            val md5Digest = MessageDigest.getInstance("MD5")
            val buffer = ByteArray(128 * 1024)
            file.inputStream().use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    sha256Digest.update(buffer, 0, read)
                    md5Digest.update(buffer, 0, read)
                }
            }
            val sha256Hex = sha256Digest.digest().toHex()
            val md5Hex = md5Digest.digest().toHex()
            val status = evaluateStatus(sha256Hex, md5Hex, expectedChecksum, serverDigestHeader)
            ChecksumReport(sha256 = sha256Hex, md5 = md5Hex, status = status)
        }.getOrNull()
    }

    fun evaluateStatus(
        sha256Hex: String?,
        md5Hex: String?,
        expectedChecksum: String?,
        serverDigestHeader: String?
    ): ChecksumStatus {
        if (sha256Hex.isNullOrBlank() && md5Hex.isNullOrBlank()) return ChecksumStatus.NONE

        val normalizedUser = expectedChecksum
            ?.trim()
            ?.removePrefix("sha256:")
            ?.removePrefix("sha-256:")
            ?.removePrefix("md5:")
            ?.trim()
            ?.lowercase(Locale.US)

        if (!normalizedUser.isNullOrBlank()) {
            val matches = normalizedUser == sha256Hex?.lowercase(Locale.US) ||
                normalizedUser == md5Hex?.lowercase(Locale.US)
            return if (matches) ChecksumStatus.VERIFIED else ChecksumStatus.MISMATCH
        }

        val parsedServer = parseServerDigest(serverDigestHeader)
        if (parsedServer != null) {
            val (algo, expectedHex) = parsedServer
            val actual = if (algo == "SHA-256") sha256Hex else md5Hex
            if (!actual.isNullOrBlank()) {
                return if (actual.equals(expectedHex, ignoreCase = true)) {
                    ChecksumStatus.VERIFIED
                } else {
                    ChecksumStatus.MISMATCH
                }
            }
        }

        return ChecksumStatus.COMPUTED
    }

    private fun parseServerDigest(header: String?): Pair<String, String>? {
        val raw = header?.trim() ?: return null
        if (raw.isEmpty()) return null
        // Format: "sha-256=<base64>" or "MD5=<base64>" or raw base64 Content-MD5
        val lower = raw.lowercase(Locale.US)
        return when {
            lower.contains("sha-256=") -> {
                val b64 = raw.substringAfter("=", "").substringBefore(',').trim()
                decodeBase64ToHex(b64)?.let { "SHA-256" to it }
            }
            lower.contains("md5=") -> {
                val b64 = raw.substringAfter("=", "").substringBefore(',').trim()
                decodeBase64ToHex(b64)?.let { "MD5" to it }
            }
            raw.length in 22..28 && !raw.contains('=') || raw.endsWith("==") -> {
                decodeBase64ToHex(raw)?.takeIf { it.length == 32 }?.let { "MD5" to it }
            }
            else -> null
        }
    }

    private fun decodeBase64ToHex(b64: String): String? = runCatching {
        Base64.decode(b64, Base64.DEFAULT).toHex()
    }.getOrNull()

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}

/**
 * Respects Android's native RFC 6724 / Happy Eyeballs DNS ordering so 5G+ IPv6-native
 * cellular networks and dual-stack Wi-Fi both connect over the fastest healthy route.
 */
object ResilientDns : okhttp3.Dns {
    override fun lookup(hostname: String): List<java.net.InetAddress> {
        return okhttp3.Dns.SYSTEM.lookup(hostname)
    }
}

/**
 * Validates HTTP `Content-Range: bytes <start>-<end>/<total>` headers on 206 Partial Content
 * responses so shifted or truncated proxy/CDN ranges never corrupt byte offsets.
 */
object ContentRangeValidator {
    private val REGEX = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE)

    fun isStartOffsetValid(contentRangeHeader: String?, expectedStart: Long): Boolean {
        if (contentRangeHeader.isNullOrBlank()) return true
        val match = REGEX.find(contentRangeHeader.trim()) ?: return true
        val actualStart = match.groupValues[1].toLongOrNull() ?: return true
        return actualStart == expectedStart
    }
}

/**
 * Jittered exponential backoff (±30% jitter) to prevent thundering-herd reconnect storms
 * when multiple parallel lanes hit a brief network blip at the same time.
 */
object RetryBackoff {
    fun computeJitteredDelayMs(attempt: Int, baseMs: Long = 900L, maxMs: Long = 16_000L): Long {
        val exp = (baseMs shl (attempt - 1).coerceIn(0, 5)).coerceAtMost(maxMs)
        val jitterFactor = 0.70 + (kotlin.random.Random.nextDouble() * 0.60)
        return (exp * jitterFactor).toLong().coerceIn(300L, maxMs)
    }
}

