package com.example.data.model

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date
import java.util.Locale

enum class DownloadStatus {
    PROBING,
    QUEUED,
    DOWNLOADING,
    PAUSED,
    EXPIRED,
    FINALIZING,
    COMPLETED,
    FAILED
}

enum class SegmentStatus {
    PENDING,
    ACTIVE,
    PAUSED,
    COMPLETED,
    FAILED
}

enum class ChecksumStatus(val label: String) {
    NONE("Not checked"),
    COMPUTED("Computed"),
    VERIFIED("Verified"),
    MISMATCH("Mismatch")
}

enum class QueuePriority(val level: Int, val label: String) {
    LOW(-1, "Low"),
    NORMAL(0, "Normal"),
    HIGH(1, "High");

    companion object {
        fun fromLevel(level: Int): QueuePriority =
            entries.firstOrNull { it.level == level } ?: NORMAL
    }
}

enum class LaneMode(
    val key: String,
    val label: String,
    val shortLabel: String,
    val description: String
) {
    SINGLE_FIXED(
        key = "single_fixed",
        label = "1 Fixed",
        shortLabel = "1 FIXED",
        description = "Strictly 1 steady lane — zero splits, safest on strict servers"
    ),
    FIXED_CUSTOM(
        key = "fixed_custom",
        label = "Fixed Custom",
        shortLabel = "FIXED",
        description = "Opens your exact chosen lane count right away"
    ),
    GRADUAL_STEP(
        key = "gradual_step",
        label = "Gradual 1→2→3",
        shortLabel = "1→2→3",
        description = "Starts at 1 lane, proves healthy flow, then steps 1→2→3… up to your cap"
    );

    companion object {
        fun fromKey(key: String?): LaneMode =
            entries.firstOrNull {
                it.key.equals(key, ignoreCase = true) || it.name.equals(key, ignoreCase = true)
            } ?: GRADUAL_STEP
    }
}

enum class UserAgentProfile(val key: String, val label: String, val headerValue: String) {
    CHROME_MOBILE(
        key = "chrome_mobile",
        label = "Chrome Mobile",
        headerValue = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"
    ),
    CHROME_DESKTOP(
        key = "chrome_desktop",
        label = "Chrome Desktop",
        headerValue = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"
    ),
    VELO_ENGINE(
        key = "velo_engine",
        label = "Velo Engine",
        headerValue = "Mozilla/5.0 (Linux; Android 14; VeloDownloadManager/2.0) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"
    );

    companion object {
        fun fromKey(key: String?): UserAgentProfile =
            entries.firstOrNull { it.key == key } ?: CHROME_MOBILE
    }
}

enum class DownloadCategory(val label: String) {
    ALL("All"),
    VIDEO("Video"),
    AUDIO("Audio"),
    ARCHIVES("Archives"),
    DOCUMENTS("Docs"),
    IMAGES("Images"),
    APPS("Apps"),
    OTHER("Other");

    companion object {
        fun classify(fileName: String, mimeType: String?): DownloadCategory {
            val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
            val mime = mimeType?.lowercase(Locale.US).orEmpty()
            return when {
                mime.startsWith("video/") || ext in setOf("mp4", "mkv", "webm", "mov", "avi", "m4v", "ts", "m3u8", "mpd") -> VIDEO
                mime.startsWith("audio/") || ext in setOf("mp3", "flac", "wav", "aac", "ogg", "m4a", "opus") -> AUDIO
                ext in setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz", "iso", "dmg", "img") ||
                    mime.contains("zip") || mime.contains("compressed") || mime.contains("tar") -> ARCHIVES
                ext in setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "epub", "txt", "csv", "md", "json") ||
                    mime.contains("pdf") || mime.startsWith("text/") -> DOCUMENTS
                mime.startsWith("image/") || ext in setOf("png", "jpg", "jpeg", "webp", "gif", "svg", "avif") -> IMAGES
                ext in setOf("apk", "aab", "exe", "msi", "deb", "rpm", "appimage", "bin") -> APPS
                else -> OTHER
            }
        }
    }
}

@Entity(tableName = "download_tasks")
data class DownloadTaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val url: String,
    val originalUrl: String = url,
    val fileName: String,
    val host: String,
    val mimeType: String = "application/octet-stream",
    val category: String = DownloadCategory.OTHER.name,
    val totalBytes: Long = -1L,
    val downloadedBytes: Long = 0L,
    val status: String = DownloadStatus.QUEUED.name,
    val supportsRanges: Boolean = false,
    val requestedConnections: Int = 8,
    val activeConnections: Int = 0,
    val laneMode: String = LaneMode.GRADUAL_STEP.name,
    val safeSwitchEnabled: Boolean = true,
    val eTag: String? = null,
    val lastModified: String? = null,
    val customHeadersSerialized: String = "",
    val mirrorUrlsSerialized: String = "",
    val activeSourceUrl: String? = null,
    val stagingPath: String = "",
    val exportedUri: String? = null,
    val errorMessage: String? = null,
    val workStealCount: Int = 0,
    val activeDurationMs: Long = 0L,
    val peakSpeedBytesPerSec: Long = 0L,
    val priority: Int = QueuePriority.NORMAL.level,
    val protocol: String? = null,
    val serverHeader: String? = null,
    val tlsInfo: String? = null,
    val probeLatencyMs: Long = -1L,
    val redirectCount: Int = 0,
    val serverDigestHeader: String? = null,
    val expectedChecksum: String? = null,
    val computedSha256: String? = null,
    val computedMd5: String? = null,
    val checksumStatus: String = ChecksumStatus.NONE.name,
    val preAllocated: Boolean = false,
    val autoPausedReason: String? = null,
    val speedLimitKBps: Int = 0,
    val autoExtract: Boolean = false,
    val isStreamManifest: Boolean = false,
    val extractedPath: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
) {
    val statusEnum: DownloadStatus
        get() = runCatching { DownloadStatus.valueOf(status) }.getOrDefault(DownloadStatus.QUEUED)

    val categoryEnum: DownloadCategory
        get() = runCatching { DownloadCategory.valueOf(category) }.getOrDefault(DownloadCategory.OTHER)

    val priorityEnum: QueuePriority
        get() = QueuePriority.fromLevel(priority)

    val laneModeEnum: LaneMode
        get() = LaneMode.fromKey(laneMode)

    val checksumStatusEnum: ChecksumStatus
        get() = runCatching { ChecksumStatus.valueOf(checksumStatus) }.getOrDefault(ChecksumStatus.NONE)

    val fileExtension: String
        get() = fileName.substringAfterLast('.', "").uppercase(Locale.US).take(6)

    val progressFraction: Float
        get() = if (totalBytes > 0L) {
            (downloadedBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
        } else if (statusEnum == DownloadStatus.COMPLETED) {
            1f
        } else {
            0f
        }

    fun parsedHeaders(): Map<String, String> {
        if (customHeadersSerialized.isBlank()) return emptyMap()
        return customHeadersSerialized
            .lineSequence()
            .mapNotNull { line ->
                val idx = line.indexOf(':')
                if (idx <= 0) null
                else {
                    val k = line.substring(0, idx).trim()
                    val v = line.substring(idx + 1).trim()
                    if (k.isNotEmpty() && v.isNotEmpty()) k to v else null
                }
            }
            .toMap()
    }

    fun parsedMirrors(): List<String> {
        if (mirrorUrlsSerialized.isBlank()) return emptyList()
        return mirrorUrlsSerialized
            .lineSequence()
            .map { it.trim() }
            .filter {
                it.startsWith("http://", ignoreCase = true) ||
                    it.startsWith("https://", ignoreCase = true)
            }
            .distinct()
            .toList()
    }
}

@Entity(
    tableName = "download_segments",
    foreignKeys = [
        ForeignKey(
            entity = DownloadTaskEntity::class,
            parentColumns = ["id"],
            childColumns = ["taskId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["taskId"])]
)
data class DownloadSegmentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val taskId: Long,
    val segmentIndex: Int,
    val startByte: Long,
    val endByte: Long,
    val currentByte: Long,
    val status: String = SegmentStatus.PENDING.name,
    val wasStolen: Boolean = false
) {
    val statusEnum: SegmentStatus
        get() = runCatching { SegmentStatus.valueOf(status) }.getOrDefault(SegmentStatus.PENDING)

    val totalSegmentBytes: Long
        get() = if (endByte >= startByte) (endByte - startByte + 1L) else -1L

    val downloadedInSegment: Long
        get() = (currentByte - startByte).coerceAtLeast(0L)

    val remainingBytes: Long
        get() = if (endByte >= startByte) (endByte - currentByte + 1L).coerceAtLeast(0L) else -1L

    val isComplete: Boolean
        get() = statusEnum == SegmentStatus.COMPLETED || (endByte >= startByte && currentByte > endByte)
}

@Entity(tableName = "host_limits")
data class HostLimitEntity(
    @PrimaryKey val host: String,
    val maxAllowedConnections: Int,
    val throttleHits: Int = 1,
    val lastStatusCode: Int = 429,
    val lastThrottledAt: Long = System.currentTimeMillis(),
    val backoffUntil: Long = 0L,
    val consecutiveHealthyRuns: Int = 0,
    val lastHealthyAt: Long = 0L,
    val lastRetryAfterSec: Long = 0L
)

data class DownloadTaskWithSegments(
    @Embedded val task: DownloadTaskEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "taskId"
    )
    val segments: List<DownloadSegmentEntity>
)

data class ProbeResult(
    val url: String,
    val finalUrl: String,
    val host: String,
    val fileName: String,
    val mimeType: String,
    val contentLength: Long,
    val supportsRanges: Boolean,
    val eTag: String?,
    val lastModified: String?,
    val category: DownloadCategory,
    val protocol: String? = null,
    val serverHeader: String? = null,
    val tlsInfo: String? = null,
    val probeLatencyMs: Long = -1L,
    val redirectCount: Int = 0,
    val serverDigestHeader: String? = null,
    val cacheControl: String? = null
)

data class CapturedResource(
    val url: String,
    val fileName: String,
    val host: String,
    val mimeType: String,
    val category: DownloadCategory,
    val contentLength: Long = -1L,
    val source: String = "Network",
    val refererUrl: String? = null,
    val capturedAt: Long = System.currentTimeMillis()
)

object Formatters {
    fun formatBytes(bytes: Long): String {
        if (bytes < 0L) return "Unknown"
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.2f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB", gb)
    }

    fun formatExactBytes(bytes: Long): String {
        if (bytes < 0L) return "Unknown"
        return "${NumberFormat.getIntegerInstance(Locale.US).format(bytes)} B"
    }

    fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0L) return "0 B/s"
        return "${formatBytes(bytesPerSec)}/s"
    }

    fun formatSpeedCapKBps(kbps: Int): String {
        if (kbps <= 0) return "Unlimited"
        return if (kbps >= 1024) {
            String.format(Locale.US, "%.1f MB/s", kbps / 1024.0)
        } else {
            "$kbps KB/s"
        }
    }

    fun formatEta(remainingBytes: Long, bytesPerSec: Long): String {
        if (remainingBytes <= 0L || bytesPerSec <= 0L) return "—"
        return formatDurationSeconds(remainingBytes / bytesPerSec)
    }

    fun formatDurationMs(durationMs: Long): String {
        if (durationMs <= 0L) return "0s"
        return formatDurationSeconds(durationMs / 1000L)
    }

    fun formatDurationSeconds(totalSec: Long): String {
        if (totalSec < 0L) return "—"
        val hours = totalSec / 3600
        val mins = (totalSec % 3600) / 60
        val secs = totalSec % 60
        return when {
            hours > 0 -> String.format(Locale.US, "%dh %02dm %02ds", hours, mins, secs)
            mins > 0 -> String.format(Locale.US, "%dm %02ds", mins, secs)
            else -> "${secs}s"
        }
    }

    fun formatClockMs(durationMs: Long): String {
        val totalSec = (durationMs / 1000L).coerceAtLeast(0L)
        val hours = totalSec / 3600
        val mins = (totalSec % 3600) / 60
        val secs = totalSec % 60
        return if (hours > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs)
        } else {
            String.format(Locale.US, "%02d:%02d", mins, secs)
        }
    }

    fun formatTimestamp(epochMs: Long): String {
        if (epochMs <= 0L) return "—"
        return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(epochMs))
    }

    fun formatHour(hour24: Int): String {
        val h = hour24.coerceIn(0, 23)
        return String.format(Locale.US, "%02d:00", h)
    }
}
