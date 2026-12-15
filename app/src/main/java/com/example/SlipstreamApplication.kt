package com.example

import android.app.Application
import com.example.data.db.SlipstreamDatabase
import com.example.data.prefs.PreferencesRepository
import com.example.data.repository.DownloadRepository
import com.example.engine.AdaptiveBdpSocketFactory
import com.example.engine.ConnectionWarmer
import com.example.engine.DohAndEdgeRacingDns
import com.example.engine.DynamicProxyAuthenticator
import com.example.engine.DynamicProxySelector
import com.example.engine.HostLimitsGuard
import com.example.engine.HttpProbeClient
import com.example.engine.SlipstreamEngine
import com.example.engine.ThermalGuard
import com.example.engine.WebViewBridgeCookieJar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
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

    val dohEdgeDns: DohAndEdgeRacingDns = DohAndEdgeRacingDns()
    val bdpSocketFactory: AdaptiveBdpSocketFactory = AdaptiveBdpSocketFactory()
    val proxySelector: DynamicProxySelector = DynamicProxySelector()
    val proxyAuthenticator: DynamicProxyAuthenticator = DynamicProxyAuthenticator(proxySelector)
    val cookieJar: WebViewBridgeCookieJar = WebViewBridgeCookieJar()
    val thermalGuard: ThermalGuard = ThermalGuard(application)

    /** Primary HTTP/2 + HTTP/1.1 client with DoH/Edge Racing, BDP tuning, Proxy, and WebView Cookie Bridge. */
    val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .dns(dohEdgeDns)
        .socketFactory(bdpSocketFactory)
        .proxySelector(proxySelector)
        .proxyAuthenticator(proxyAuthenticator)
        .cookieJar(cookieJar)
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
        .dns(dohEdgeDns)
        .socketFactory(bdpSocketFactory)
        .proxySelector(proxySelector)
        .proxyAuthenticator(proxyAuthenticator)
        .cookieJar(cookieJar)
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

    val connectionWarmer: ConnectionWarmer = ConnectionWarmer(okHttpClient, dohEdgeDns)
    val probeClient: HttpProbeClient = HttpProbeClient(okHttpClient)
    val hostLimitsGuard: HostLimitsGuard = HostLimitsGuard(downloadRepository)
    val downloadEngine: SlipstreamEngine = SlipstreamEngine(
        context = application,
        okHttpClient = okHttpClient,
        multiSocketClient = multiSocketTransferClient,
        probeClient = probeClient,
        repository = downloadRepository,
        hostLimitsGuard = hostLimitsGuard,
        preferencesRepository = preferencesRepository,
        thermalGuard = thermalGuard,
        bdpSocketFactory = bdpSocketFactory,
        dohEdgeDns = dohEdgeDns,
        connectionWarmer = connectionWarmer
    )
}

class SlipstreamApplication : Application() {
    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)

        // Live-sync network engine preferences (DoH, Edge Racing, BDP, Proxy, Cookie Bridge)
        appScope.launch {
            container.preferencesRepository.preferencesFlow.collect { prefs ->
                val dnsChanged = container.dohEdgeDns.dohProvider != prefs.dohProvider
                container.dohEdgeDns.dohProvider = prefs.dohProvider
                container.dohEdgeDns.edgeRacingEnabled = prefs.edgeRacingEnabled
                if (dnsChanged) {
                    container.dohEdgeDns.clearCache()
                }
                container.bdpSocketFactory.bdpTuningEnabled = prefs.bdpSocketTuningEnabled
                container.cookieJar.syncEnabled = prefs.cookieSyncEnabled
                container.proxySelector.config = prefs.toDynamicProxyConfig()
            }
        }

        // Recover any interrupted downloads cleanly on startup
        appScope.launch {
            val prefs = container.preferencesRepository.preferencesFlow.first()
            container.downloadRepository.pauseOrphanedTasksOnStartup(
                autoPausedReason = if (prefs.autoResumeOnBoot) "Interrupted by restart" else null
            )
            if (prefs.autoResumeOnBoot) {
                container.downloadEngine.resumeInterruptedAfterBoot()
            }
        }
    }
}
