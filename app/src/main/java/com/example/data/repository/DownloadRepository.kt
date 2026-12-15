package com.example.data.repository

import com.example.data.db.DownloadDao
import com.example.data.model.DownloadSegmentEntity
import com.example.data.model.DownloadTaskEntity
import com.example.data.model.DownloadTaskWithSegments
import com.example.data.model.HostLimitEntity
import kotlinx.coroutines.flow.Flow

class DownloadRepository(private val dao: DownloadDao) {

    val allTasks: Flow<List<DownloadTaskWithSegments>> = dao.observeAllTasksWithSegments()
    val hostLimits: Flow<List<HostLimitEntity>> = dao.observeHostLimits()

    fun observeTask(taskId: Long): Flow<DownloadTaskWithSegments?> = dao.observeTaskWithSegments(taskId)

    suspend fun getTaskWithSegments(taskId: Long): DownloadTaskWithSegments? = dao.getTaskWithSegments(taskId)

    suspend fun getTaskById(taskId: Long): DownloadTaskEntity? = dao.getTaskById(taskId)

    suspend fun getQueuedTasksOrdered(): List<DownloadTaskEntity> = dao.getQueuedTasksOrdered()

    suspend fun getAutoPausedTasks(): List<DownloadTaskEntity> = dao.getAutoPausedTasks()

    suspend fun getBootResumableTasks(): List<DownloadTaskEntity> = dao.getBootResumableTasks()

    suspend fun findDuplicateCandidates(
        url: String,
        eTag: String?,
        fileName: String,
        totalBytes: Long
    ): List<DownloadTaskEntity> = dao.findDuplicateCandidates(url, eTag, fileName, totalBytes)

    suspend fun insertTask(task: DownloadTaskEntity): Long = dao.insertTask(task)

    suspend fun updateTask(task: DownloadTaskEntity) = dao.updateTask(task)

    suspend fun updateTaskStatus(
        taskId: Long,
        status: String,
        errorMessage: String? = null,
        activeConnections: Int = 0,
        autoPausedReason: String? = null
    ) = dao.updateTaskStatus(taskId, status, errorMessage, activeConnections, autoPausedReason)

    suspend fun updateTaskProgress(
        taskId: Long,
        downloadedBytes: Long,
        activeConnections: Int,
        workStealCount: Int,
        activeDurationMs: Long,
        peakSpeed: Long
    ) = dao.updateTaskProgress(taskId, downloadedBytes, activeConnections, workStealCount, activeDurationMs, peakSpeed)

    suspend fun markTaskCompleted(
        taskId: Long,
        finalSize: Long,
        activeDurationMs: Long,
        exportedUri: String?,
        sha256: String?,
        md5: String?,
        checksumStatus: String
    ) = dao.markTaskCompleted(taskId, finalSize, activeDurationMs, exportedUri, sha256, md5, checksumStatus)

    suspend fun updateTaskPriority(taskId: Long, priority: Int) = dao.updateTaskPriority(taskId, priority)

    suspend fun refreshTaskUrl(taskId: Long, newUrl: String, newHost: String) =
        dao.refreshTaskUrl(taskId, newUrl, newHost)

    suspend fun updateTaskMirrors(taskId: Long, mirrorsSerialized: String) =
        dao.updateTaskMirrors(taskId, mirrorsSerialized)

    suspend fun updateActiveSourceUrl(taskId: Long, sourceUrl: String?) =
        dao.updateActiveSourceUrl(taskId, sourceUrl)

    suspend fun updateTaskChecksum(
        taskId: Long,
        expectedChecksum: String?,
        sha256: String?,
        md5: String?,
        checksumStatus: String
    ) = dao.updateTaskChecksum(taskId, expectedChecksum, sha256, md5, checksumStatus)

    suspend fun updateTaskLaneSettings(
        taskId: Long,
        laneMode: String,
        requestedConnections: Int,
        safeSwitchEnabled: Boolean,
        speedLimitKBps: Int
    ) = dao.updateTaskLaneSettings(taskId, laneMode, requestedConnections, safeSwitchEnabled, speedLimitKBps)

    suspend fun updateTaskExtractedPath(taskId: Long, extractedPath: String?) =
        dao.updateTaskExtractedPath(taskId, extractedPath)

    suspend fun pauseOrphanedTasksOnStartup(autoPausedReason: String? = "Interrupted by restart") =
        dao.pauseOrphanedTasksOnStartup(autoPausedReason = autoPausedReason)

    suspend fun deleteTaskById(taskId: Long) = dao.deleteTaskById(taskId)

    suspend fun getSegmentsForTask(taskId: Long): List<DownloadSegmentEntity> = dao.getSegmentsForTask(taskId)

    suspend fun insertSegment(segment: DownloadSegmentEntity): Long = dao.insertSegment(segment)

    suspend fun insertSegments(segments: List<DownloadSegmentEntity>): List<Long> = dao.insertSegments(segments)

    suspend fun updateSegmentCheckpoint(segmentId: Long, currentByte: Long, status: String) =
        dao.updateSegmentCheckpoint(segmentId, currentByte, status)

    suspend fun updateSegmentEndByte(segmentId: Long, endByte: Long) =
        dao.updateSegmentEndByte(segmentId, endByte)

    suspend fun deleteSegmentsForTask(taskId: Long) = dao.deleteSegmentsForTask(taskId)

    suspend fun getHostLimit(host: String): HostLimitEntity? = dao.getHostLimit(host)

    suspend fun upsertHostLimit(limit: HostLimitEntity) = dao.upsertHostLimit(limit)

    suspend fun resetHostLimit(host: String) = dao.deleteHostLimit(host)

    suspend fun clearAllHostLimits() = dao.clearAllHostLimits()
}
