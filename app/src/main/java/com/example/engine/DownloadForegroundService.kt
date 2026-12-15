package com.example.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.SlipstreamApplication
import com.example.data.model.Formatters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class DownloadForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var telemetryObserverJob: Job? = null
    private var cpuWakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as SlipstreamApplication
        when (intent?.action) {
            ACTION_PAUSE_ALL -> {
                app.container.downloadEngine.pauseAll()
                stopSelfCleanly()
                return START_NOT_STICKY
            }
            ACTION_RESUME_PENDING -> {
                app.container.downloadEngine.resumeInterruptedAfterBoot()
            }
            ACTION_STOP -> {
                stopSelfCleanly()
                return START_NOT_STICKY
            }
        }

        val initialNotification = buildNotification(
            activeCount = app.container.downloadEngine.activeTaskCount.coerceAtLeast(1),
            totalSpeed = 0L,
            progressPercent = -1,
            remainingSec = -1L
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                initialNotification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, initialNotification)
        }

        acquireTransferLocks()
        observeTelemetry(app)
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun acquireTransferLocks() {
        runCatching {
            if (cpuWakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                cpuWakeLock = pm?.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "Velo::ActiveDownloadWakeLock"
                )?.apply {
                    setReferenceCounted(false)
                }
            }
            if (cpuWakeLock?.isHeld == false) {
                // Re-acquired safely while transfers stay active; 60-minute safety cap prevents runaway battery drain
                cpuWakeLock?.acquire(60L * 60L * 1000L)
            }
        }

        runCatching {
            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm?.createWifiLock(lockMode, "Velo::ActiveDownloadWifiLock")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (wifiLock?.isHeld == false) {
                wifiLock?.acquire()
            }
        }
    }

    private fun releaseTransferLocks() {
        runCatching {
            if (cpuWakeLock?.isHeld == true) {
                cpuWakeLock?.release()
            }
        }
        runCatching {
            if (wifiLock?.isHeld == true) {
                wifiLock?.release()
            }
        }
    }

    private fun observeTelemetry(app: SlipstreamApplication) {
        if (telemetryObserverJob != null) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        telemetryObserverJob = serviceScope.launch {
            app.container.downloadEngine.telemetry.collectLatest { map ->
                if (map.isEmpty() && app.container.downloadEngine.activeTaskCount == 0) {
                    stopSelfCleanly()
                    return@collectLatest
                }
                acquireTransferLocks()
                val activeCount = map.size.coerceAtLeast(app.container.downloadEngine.activeTaskCount)
                val totalSpeed = map.values.sumOf { it.speedBytesPerSec }
                val knownTotal = map.values.filter { it.totalBytes > 0L }.sumOf { it.totalBytes }
                val knownDone = map.values.filter { it.totalBytes > 0L }.sumOf { it.downloadedBytes }
                val percent = if (knownTotal > 0L) {
                    ((knownDone.toDouble() / knownTotal.toDouble()) * 100.0).toInt().coerceIn(0, 100)
                } else -1
                val smoothedTotalSpeed = map.values.sumOf { it.smoothedSpeedBytesPerSec.coerceAtLeast(it.speedBytesPerSec) }
                val remainingSec = if (knownTotal > 0L && smoothedTotalSpeed > 0L) {
                    (knownTotal - knownDone).coerceAtLeast(0L) / smoothedTotalSpeed
                } else -1L

                nm.notify(
                    NOTIFICATION_ID,
                    buildNotification(activeCount, totalSpeed, percent, remainingSec)
                )
            }
        }
    }

    private fun buildNotification(
        activeCount: Int,
        totalSpeed: Long,
        progressPercent: Int,
        remainingSec: Long
    ): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pauseIntent = Intent(this, DownloadForegroundService::class.java).apply {
            action = ACTION_PAUSE_ALL
        }
        val pausePending = PendingIntent.getService(
            this,
            1,
            pauseIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val speedText = if (totalSpeed > 0L) " • ${Formatters.formatSpeed(totalSpeed)}" else ""
        val title = if (activeCount == 1) "Downloading 1 file$speedText" else "Downloading $activeCount files$speedText"
        val etaText = if (remainingSec >= 0L) " • ${Formatters.formatDurationSeconds(remainingSec)} left" else ""
        val subtitle = if (progressPercent >= 0) "$progressPercent% complete$etaText" else "Active multi-lane transfer"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentPending)
            .setProgress(100, progressPercent.coerceAtLeast(0), progressPercent < 0)
            .addAction(
                android.R.drawable.ic_media_pause,
                getString(R.string.action_pause_all),
                pausePending
            )
            .build()
    }

    private fun ensureNotificationChannel() {
        ensureNotificationChannels(this)
    }

    private fun stopSelfCleanly() {
        telemetryObserverJob?.cancel()
        telemetryObserverJob = null
        releaseTransferLocks()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        releaseTransferLocks()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "slipstream_downloads_channel"
        private const val CHANNEL_COMPLETED_ID = "slipstream_completed_channel"
        private const val NOTIFICATION_ID = 4021
        private const val ACTION_START = "com.example.slipstream.ACTION_START"
        private const val ACTION_STOP = "com.example.slipstream.ACTION_STOP"
        private const val ACTION_PAUSE_ALL = "com.example.slipstream.ACTION_PAUSE_ALL"
        private const val ACTION_RESUME_PENDING = "com.example.slipstream.ACTION_RESUME_PENDING"

        private fun ensureNotificationChannels(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                val activeChannel = NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.notification_channel_downloads),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = context.getString(R.string.notification_channel_desc)
                    setShowBadge(false)
                }
                val completedChannel = NotificationChannel(
                    CHANNEL_COMPLETED_ID,
                    "Completed Transfers",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "Alerts when downloads finish with quick Open and Share actions"
                    setShowBadge(true)
                }
                nm.createNotificationChannel(activeChannel)
                nm.createNotificationChannel(completedChannel)
            }
        }

        fun startService(context: Context) {
            val intent = Intent(context, DownloadForegroundService::class.java).apply {
                action = ACTION_START
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }
        }

        fun startResumePending(context: Context) {
            val intent = Intent(context, DownloadForegroundService::class.java).apply {
                action = ACTION_RESUME_PENDING
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }
        }

        fun syncServiceState(context: Context, activeCount: Int) {
            if (activeCount <= 0) {
                val intent = Intent(context, DownloadForegroundService::class.java).apply {
                    action = ACTION_STOP
                }
                runCatching { context.startService(intent) }
            }
        }

        fun showCompletionNotification(
            context: Context,
            taskId: String,
            fileName: String,
            mimeType: String,
            exportedUri: String?,
            sizeBytes: Long,
            extractedSummary: String? = null
        ) {
            runCatching {
                ensureNotificationChannels(context)
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                val notifId = 5000 + (taskId.hashCode() and 0x7FFF)

                val appOpenIntent = Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }
                val defaultContentPending = PendingIntent.getActivity(
                    context,
                    notifId,
                    appOpenIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )

                val sizeText = if (sizeBytes > 0L) Formatters.formatBytes(sizeBytes) else "Saved"
                val subtitle = buildString {
                    append("$sizeText • Saved to Downloads/Velo")
                    if (!extractedSummary.isNullOrBlank()) {
                        append(" • $extractedSummary")
                    }
                }

                val builder = NotificationCompat.Builder(context, CHANNEL_COMPLETED_ID)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle(fileName)
                    .setContentText(subtitle)
                    .setAutoCancel(true)
                    .setContentIntent(defaultContentPending)

                if (!exportedUri.isNullOrBlank()) {
                    val openFileIntent = StorageExporter.buildOpenIntent(exportedUri, mimeType)
                    val openPending = PendingIntent.getActivity(
                        context,
                        notifId + 1,
                        openFileIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    val shareIntent = StorageExporter.buildShareIntent(exportedUri, fileName, mimeType)
                    val sharePending = PendingIntent.getActivity(
                        context,
                        notifId + 2,
                        shareIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    builder.setContentIntent(openPending)
                    builder.addAction(android.R.drawable.ic_menu_view, "Open", openPending)
                    builder.addAction(android.R.drawable.ic_menu_share, "Share", sharePending)
                }

                nm.notify(notifId, builder.build())
            }
        }
    }
}
