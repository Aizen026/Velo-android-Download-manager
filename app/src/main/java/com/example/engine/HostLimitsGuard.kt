package com.example.engine

import com.example.data.model.HostLimitEntity
import com.example.data.repository.DownloadRepository
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.min

/**
 * Server-aware per-host concurrency guard with:
 * - HTTP 429 / 503 / reset detection and graceful lane step-down
 * - Exact HTTP `Retry-After` header support
 * - Automatic limit recovery after sustained healthy transfers & cooldown expiry
 */
class HostLimitsGuard(private val repository: DownloadRepository) {

    private val mutex = Mutex()

    suspend fun getEffectiveConnections(host: String, requested: Int): Int = mutex.withLock {
        val existing = repository.getHostLimit(host)
        if (existing != null) {
            min(requested, existing.maxAllowedConnections).coerceAtLeast(1)
        } else {
            requested.coerceIn(1, 16)
        }
    }

    suspend fun getBackoffDelayMs(host: String): Long = mutex.withLock {
        val existing = repository.getHostLimit(host) ?: return@withLock 0L
        val remaining = existing.backoffUntil - System.currentTimeMillis()
        remaining.coerceAtLeast(0L)
    }

    suspend fun recordThrottleEvent(
        host: String,
        currentActiveWorkers: Int,
        statusCode: Int,
        retryAfterHeader: String? = null
    ): HostLimitEntity = mutex.withLock {
        val now = System.currentTimeMillis()
        val existing = repository.getHostLimit(host)
        val currentCap = existing?.maxAllowedConnections ?: currentActiveWorkers.coerceAtLeast(1)

        // Step down aggressively on 429/503 if running many lanes, otherwise decrement by 1 (floor 1)
        val newCap = when {
            currentCap >= 8 -> (currentCap / 2).coerceAtLeast(2)
            currentCap > 1 -> currentCap - 1
            else -> 1
        }
        val hits = (existing?.throttleHits ?: 0) + 1
        val parsedRetryAfter = RetryAfterParser.parseDelaySeconds(retryAfterHeader)
        val fallbackBackoffSec = (1L shl hits.coerceAtMost(4)).coerceAtMost(20L)
        val backoffSec = parsedRetryAfter ?: fallbackBackoffSec

        val updated = HostLimitEntity(
            host = host,
            maxAllowedConnections = newCap,
            throttleHits = hits,
            lastStatusCode = statusCode,
            lastThrottledAt = now,
            backoffUntil = now + backoffSec * 1000L,
            consecutiveHealthyRuns = 0,
            lastHealthyAt = existing?.lastHealthyAt ?: 0L,
            lastRetryAfterSec = parsedRetryAfter ?: 0L
        )
        repository.upsertHostLimit(updated)
        updated
    }

    /**
     * Automatic host-limit recovery: after a host completes clean transfers without throttling
     * past a cooldown period, step its ceiling up by +1 until fully restored.
     */
    suspend fun recordHealthyCompletion(host: String, autoRecoverEnabled: Boolean): HostLimitEntity? =
        mutex.withLock {
            if (!autoRecoverEnabled) return@withLock null
            val existing = repository.getHostLimit(host) ?: return@withLock null
            val now = System.currentTimeMillis()
            val sinceThrottleMs = now - existing.lastThrottledAt
            val healthyRuns = existing.consecutiveHealthyRuns + 1

            val shouldStepUp = healthyRuns >= 2 || sinceThrottleMs >= RECOVERY_COOLDOWN_MS
            if (!shouldStepUp) {
                val tracked = existing.copy(
                    consecutiveHealthyRuns = healthyRuns,
                    lastHealthyAt = now
                )
                repository.upsertHostLimit(tracked)
                return@withLock tracked
            }

            val nextCap = existing.maxAllowedConnections + 1
            if (nextCap >= 16) {
                repository.resetHostLimit(host)
                return@withLock null
            }

            val recovered = existing.copy(
                maxAllowedConnections = nextCap,
                consecutiveHealthyRuns = 0,
                lastHealthyAt = now,
                backoffUntil = 0L
            )
            repository.upsertHostLimit(recovered)
            recovered
        }

    suspend fun resetHost(host: String) = mutex.withLock {
        repository.resetHostLimit(host)
    }

    suspend fun clearAll() = mutex.withLock {
        repository.clearAllHostLimits()
    }

    companion object {
        private const val RECOVERY_COOLDOWN_MS = 10L * 60L * 1000L // 10 minutes
    }
}
