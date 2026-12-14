package com.example.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.example.data.model.DownloadSegmentEntity
import com.example.data.model.DownloadTaskEntity
import com.example.data.model.DownloadTaskWithSegments
import com.example.data.model.HostLimitEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadDao {

    @Transaction
    @Query("SELECT * FROM download_tasks ORDER BY priority DESC, createdAt DESC")
    fun observeAllTasksWithSegments(): Flow<List<DownloadTaskWithSegments>>

    @Transaction
    @Query("SELECT * FROM download_tasks WHERE id = :taskId")
    fun observeTaskWithSegments(taskId: Long): Flow<DownloadTaskWithSegments?>

    @Transaction
    @Query("SELECT * FROM download_tasks WHERE id = :taskId")
    suspend fun getTaskWithSegments(taskId: Long): DownloadTaskWithSegments?

    @Query("SELECT * FROM download_tasks WHERE id = :taskId")
    suspend fun getTaskById(taskId: Long): DownloadTaskEntity?

    @Query("SELECT * FROM download_tasks WHERE status = 'QUEUED' ORDER BY priority DESC, createdAt ASC")
    suspend fun getQueuedTasksOrdered(): List<DownloadTaskEntity>

    @Query("SELECT * FROM download_tasks WHERE status = 'PAUSED' AND autoPausedReason IS NOT NULL ORDER BY priority DESC, createdAt ASC")
    suspend fun getAutoPausedTasks(): List<DownloadTaskEntity>

    @Query("SELECT * FROM download_tasks WHERE status IN ('DOWNLOADING', 'QUEUED', 'PROBING', 'FINALIZING')")
    suspend fun getNonTerminalActiveTasks(): List<DownloadTaskEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTask(task: DownloadTaskEntity): Long

    @Update
    suspend fun updateTask(task: DownloadTaskEntity)

    @Query(
        "UPDATE download_tasks SET status = :status, errorMessage = :errorMessage, activeConnections = :activeConnections, autoPausedReason = :autoPausedReason, updatedAt = :updatedAt WHERE id = :taskId"
    )
    suspend fun updateTaskStatus(
        taskId: Long,
        status: String,
        errorMessage: String? = null,
        activeConnections: Int = 0,
        autoPausedReason: String? = null,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE download_tasks SET downloadedBytes = :downloadedBytes, activeConnections = :activeConnections, workStealCount = :workStealCount, activeDurationMs = :activeDurationMs, peakSpeedBytesPerSec = CASE WHEN :peakSpeed > peakSpeedBytesPerSec THEN :peakSpeed ELSE peakSpeedBytesPerSec END, updatedAt = :updatedAt WHERE id = :taskId"
    )
    suspend fun updateTaskProgress(
        taskId: Long,
        downloadedBytes: Long,
        activeConnections: Int,
        workStealCount: Int,
        activeDurationMs: Long,
        peakSpeed: Long,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE download_tasks SET status = 'COMPLETED', downloadedBytes = :finalSize, totalBytes = CASE WHEN totalBytes < 0 THEN :finalSize ELSE totalBytes END, activeConnections = 0, activeDurationMs = :activeDurationMs, exportedUri = :exportedUri, computedSha256 = :sha256, computedMd5 = :md5, checksumStatus = :checksumStatus, errorMessage = NULL, autoPausedReason = NULL, updatedAt = :updatedAt WHERE id = :taskId"
    )
    suspend fun markTaskCompleted(
        taskId: Long,
        finalSize: Long,
        activeDurationMs: Long,
        exportedUri: String?,
        sha256: String?,
        md5: String?,
        checksumStatus: String,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("UPDATE download_tasks SET priority = :priority, updatedAt = :updatedAt WHERE id = :taskId")
    suspend fun updateTaskPriority(
        taskId: Long,
        priority: Int,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("UPDATE download_tasks SET url = :newUrl, host = :newHost, activeSourceUrl = :newUrl, errorMessage = NULL, updatedAt = :updatedAt WHERE id = :taskId")
    suspend fun refreshTaskUrl(
        taskId: Long,
        newUrl: String,
        newHost: String,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("UPDATE download_tasks SET mirrorUrlsSerialized = :mirrorsSerialized, updatedAt = :updatedAt WHERE id = :taskId")
    suspend fun updateTaskMirrors(
        taskId: Long,
        mirrorsSerialized: String,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("UPDATE download_tasks SET activeSourceUrl = :sourceUrl, updatedAt = :updatedAt WHERE id = :taskId")
    suspend fun updateActiveSourceUrl(
        taskId: Long,
        sourceUrl: String?,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("UPDATE download_tasks SET expectedChecksum = :expectedChecksum, computedSha256 = :sha256, computedMd5 = :md5, checksumStatus = :checksumStatus, updatedAt = :updatedAt WHERE id = :taskId")
    suspend fun updateTaskChecksum(
        taskId: Long,
        expectedChecksum: String?,
        sha256: String?,
        md5: String?,
        checksumStatus: String,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE download_tasks SET status = 'PAUSED', activeConnections = 0, updatedAt = :updatedAt WHERE status IN ('DOWNLOADING', 'PROBING', 'FINALIZING')"
    )
    suspend fun pauseOrphanedTasksOnStartup(updatedAt: Long = System.currentTimeMillis())

    @Query("DELETE FROM download_tasks WHERE id = :taskId")
    suspend fun deleteTaskById(taskId: Long)

    // Segments
    @Query("SELECT * FROM download_segments WHERE taskId = :taskId ORDER BY segmentIndex ASC")
    suspend fun getSegmentsForTask(taskId: Long): List<DownloadSegmentEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSegment(segment: DownloadSegmentEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSegments(segments: List<DownloadSegmentEntity>): List<Long>

    @Query("UPDATE download_segments SET currentByte = :currentByte, status = :status WHERE id = :segmentId")
    suspend fun updateSegmentCheckpoint(segmentId: Long, currentByte: Long, status: String)

    @Query("UPDATE download_segments SET endByte = :endByte WHERE id = :segmentId")
    suspend fun updateSegmentEndByte(segmentId: Long, endByte: Long)

    @Query("DELETE FROM download_segments WHERE taskId = :taskId")
    suspend fun deleteSegmentsForTask(taskId: Long)

    // HostLimits
    @Query("SELECT * FROM host_limits ORDER BY lastThrottledAt DESC")
    fun observeHostLimits(): Flow<List<HostLimitEntity>>

    @Query("SELECT * FROM host_limits WHERE host = :host")
    suspend fun getHostLimit(host: String): HostLimitEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertHostLimit(limit: HostLimitEntity)

    @Query("DELETE FROM host_limits WHERE host = :host")
    suspend fun deleteHostLimit(host: String)

    @Query("DELETE FROM host_limits")
    suspend fun clearAllHostLimits()
}
