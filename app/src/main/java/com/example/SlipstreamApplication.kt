package com.example

import android.app.Application
import com.example.data.db.SlipstreamDatabase
import com.example.data.prefs.PreferencesRepository
import com.example.data.repository.DownloadRepository
import com.example.engine.HostLimitsGuard
import com.example.engine.HttpProbeClient
import com.example.engine.ResilientDns
import com.example.engine.SlipstreamEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.util.concurrent.TimeUnit

class AppContainer(application: Application) {
    val database: SlipstreamDatabase = SlipstreamDatabase.getInstance(application)
    val downloadRepository: DownloadRepository = DownloadRepository(database.downloadDao())
    val preferencesRepository: PreferencesRepository = PreferencesRepository(application)

    /** Primary HTTP/2 + HTTP/1.1 client used for fast probes and optional multiplexed transfers. */
    val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .dns(ResilientDns)
        .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
        .dispatcher(
            Dispatcher().apply {
                maxRequests = 128
                maxRequestsPerHost = 64
            }
        )
        .connectionPool(ConnectionPool(64, 5, TimeUnit.MINUTES))
        .retryOnConnectionFailure(true)
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(18, TimeUnit.SECONDS)
        .readTimeout(22, TimeUnit.SECONDS)
        .writeTimeout(22, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    /**
     * Dedicated HTTP/1.1 multi-socket transfer client so each parallel lane owns an independent
     * TCP socket, eliminating single-socket HTTP/2 head-of-line blocking under mobile packet loss.
     */
    val multiSocketTransferClient: OkHttpClient = OkHttpClient.Builder()
        .dns(ResilientDns)
        .protocols(listOf(Protocol.HTTP_1_1))
        .dispatcher(
            Dispatcher().apply {
                maxRequests = 160
                maxRequestsPerHost = 64
            }
        )
        .connectionPool(ConnectionPool(64, 5, TimeUnit.MINUTES))
        .retryOnConnectionFailure(true)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    val probeClient: HttpProbeClient = HttpProbeClient(okHttpClient)
    val hostLimitsGuard: HostLimitsGuard = HostLimitsGuard(downloadRepository)
    val downloadEngine: SlipstreamEngine = SlipstreamEngine(
        context = application,
        okHttpClient = okHttpClient,
        multiSocketClient = multiSocketTransferClient,
        probeClient = probeClient,
        repository = downloadRepository,
        hostLimitsGuard = hostLimitsGuard,
        preferencesRepository = preferencesRepository
    )
}

class SlipstreamApplication : Application() {
    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        appScope.launch {
            container.downloadRepository.pauseOrphanedTasksOnStartup()
        }
    }
}
