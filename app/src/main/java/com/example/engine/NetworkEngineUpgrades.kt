package com.example.engine

import android.webkit.CookieManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.Authenticator
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Credentials
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import org.json.JSONObject
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.Socket
import java.net.SocketAddress
import java.net.URI
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.net.SocketFactory

enum class DohProvider(val key: String, val label: String, val endpoint: String?) {
    SYSTEM("system", "System DNS", null),
    CLOUDFLARE("cloudflare", "Cloudflare 1.1.1.1", "https://1.1.1.1/dns-query"),
    GOOGLE("google", "Google 8.8.8.8", "https://8.8.8.8/resolve");

    companion object {
        fun fromKey(key: String?): DohProvider =
            entries.firstOrNull { it.key.equals(key, ignoreCase = true) || it.name.equals(key, ignoreCase = true) }
                ?: SYSTEM
    }
}

enum class ProxyType(val key: String, val label: String) {
    DIRECT("direct", "Direct"),
    HTTP("http", "HTTP"),
    SOCKS5("socks5", "SOCKS5");

    companion object {
        fun fromKey(key: String?): ProxyType =
            entries.firstOrNull { it.key.equals(key, ignoreCase = true) || it.name.equals(key, ignoreCase = true) }
                ?: DIRECT
    }
}

data class DynamicProxyConfig(
    val type: ProxyType = ProxyType.DIRECT,
    val host: String = "",
    val port: Int = 8080,
    val username: String = "",
    val password: String = "",
    val bypassHostsRaw: String = "localhost,127.0.0.1"
) {
    val isActive: Boolean
        get() = type != ProxyType.DIRECT && host.isNotBlank() && port in 1..65535

    fun shouldBypass(targetHost: String?): Boolean {
        val h = targetHost?.lowercase(Locale.US)?.trim() ?: return false
        if (h.isEmpty()) return false
        return bypassHostsRaw
            .split(',', ';', '\n', ' ')
            .map { it.trim().lowercase(Locale.US) }
            .filter { it.isNotEmpty() }
            .any { rule ->
                h == rule || (rule.startsWith(".") && h.endsWith(rule)) || h.endsWith(".$rule")
            }
    }
}

/**
 * Live-updatable ProxySelector supporting Direct, HTTP, and SOCKS5 proxies with per-host bypass.
 */
class DynamicProxySelector : ProxySelector() {
    @Volatile
    var config: DynamicProxyConfig = DynamicProxyConfig()

    override fun select(uri: URI?): List<Proxy> {
        val cfg = config
        if (!cfg.isActive || cfg.shouldBypass(uri?.host)) {
            return listOf(Proxy.NO_PROXY)
        }
        val javaType = when (cfg.type) {
            ProxyType.HTTP -> Proxy.Type.HTTP
            ProxyType.SOCKS5 -> Proxy.Type.SOCKS
            ProxyType.DIRECT -> return listOf(Proxy.NO_PROXY)
        }
        val proxy = runCatching {
            Proxy(javaType, InetSocketAddress.createUnresolved(cfg.host.trim(), cfg.port))
        }.getOrNull() ?: return listOf(Proxy.NO_PROXY)
        return listOf(proxy)
    }

    override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: java.io.IOException?) {
        // Handled cleanly by retry & failover layer
    }
}

/**
 * Live-updatable HTTP Proxy Authenticator (never logs credentials).
 */
class DynamicProxyAuthenticator(private val selector: DynamicProxySelector) : Authenticator {
    override fun authenticate(route: Route?, response: Response): Request? {
        val cfg = selector.config
        if (!cfg.isActive || cfg.username.isBlank()) return null
        if (response.request.header("Proxy-Authorization") != null) return null
        val credential = Credentials.basic(cfg.username, cfg.password)
        return response.request.newBuilder()
            .header("Proxy-Authorization", credential)
            .build()
    }
}

/**
 * Combined DNS-over-HTTPS (RFC 8484 JSON) + Multi-IP CDN Edge Racing resolver.
 * - Optional DoH (Cloudflare / Google) bypasses slow carrier DNS or DNS-level host blocks.
 * - Multi-IP Edge Racing rotates healthy CDN IPs across parallel lanes and demotes slow/failing IPs.
 */
class DohAndEdgeRacingDns : Dns {

    @Volatile
    var dohProvider: DohProvider = DohProvider.SYSTEM

    @Volatile
    var edgeRacingEnabled: Boolean = true

    private data class CachedDnsEntry(
        val addresses: List<InetAddress>,
        val expiresAtMs: Long
    )

    private val cache = ConcurrentHashMap<String, CachedDnsEntry>()
    private val rrCounter = ConcurrentHashMap<String, AtomicInteger>()
    private val ipPenalties = ConcurrentHashMap<String, AtomicInteger>()

    private val dohBootstrapClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(Dns.SYSTEM)
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .callTimeout(4, TimeUnit.SECONDS)
            .build()
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val host = hostname.trim().lowercase(Locale.US)
        val now = System.currentTimeMillis()
        val cached = cache[host]
        val resolved = if (cached != null && cached.expiresAtMs > now && cached.addresses.isNotEmpty()) {
            cached.addresses
        } else {
            val fresh = resolveFresh(host)
            if (fresh.isNotEmpty()) {
                cache[host] = CachedDnsEntry(fresh, now + DNS_CACHE_TTL_MS)
            }
            fresh
        }

        if (!edgeRacingEnabled || resolved.size <= 1) {
            return resolved
        }

        // Sort by lowest failure penalty first, then rotate across top healthy edge IPs so parallel lanes
        // spread across multiple CDN edge nodes instead of piling onto one overloaded IP.
        val sorted = resolved.sortedBy { addr -> ipPenalties[addr.hostAddress ?: ""]?.get() ?: 0 }
        val minPenalty = ipPenalties[sorted.first().hostAddress ?: ""]?.get() ?: 0
        val healthyTier = sorted.filter { (ipPenalties[it.hostAddress ?: ""]?.get() ?: 0) <= minPenalty + 1 }
        if (healthyTier.size <= 1) return sorted

        val shift = (rrCounter.computeIfAbsent(host) { AtomicInteger(0) }.getAndIncrement() and 0x7fffffff) % healthyTier.size
        val rotatedHealthy = healthyTier.drop(shift) + healthyTier.take(shift)
        val rest = sorted.filterNot { it in healthyTier }
        return rotatedHealthy + rest
    }

    fun recordEdgeFailure(hostAddress: String?) {
        if (hostAddress.isNullOrBlank()) return
        ipPenalties.computeIfAbsent(hostAddress) { AtomicInteger(0) }.incrementAndGet()
    }

    fun recordEdgeSuccess(hostAddress: String?) {
        if (hostAddress.isNullOrBlank()) return
        ipPenalties[hostAddress]?.updateAndGet { (it - 1).coerceAtLeast(0) }
    }

    fun preResolve(hostname: String) {
        runCatching { lookup(hostname) }
    }

    fun clearCache() {
        cache.clear()
        ipPenalties.clear()
    }

    private fun resolveFresh(hostname: String): List<InetAddress> {
        // Avoid recursion for literal IP addresses or DoH endpoints
        if (hostname == "1.1.1.1" || hostname == "8.8.8.8" ||
            hostname.all { it.isDigit() || it == '.' || it == ':' }
        ) {
            return Dns.SYSTEM.lookup(hostname)
        }

        val provider = dohProvider
        if (provider != DohProvider.SYSTEM && provider.endpoint != null) {
            val dohIps = queryDohJson(provider.endpoint, hostname)
            if (dohIps.isNotEmpty()) {
                return dohIps
            }
        }
        return Dns.SYSTEM.lookup(hostname)
    }

    private fun queryDohJson(endpoint: String, hostname: String): List<InetAddress> {
        val results = mutableListOf<InetAddress>()
        val types = listOf("AAAA", "A")
        for (qType in types) {
            runCatching {
                val req = Request.Builder()
                    .url("$endpoint?name=$hostname&type=$qType")
                    .header("Accept", "application/dns-json")
                    .get()
                    .build()
                dohBootstrapClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val raw = resp.body?.string() ?: return@use
                    val json = JSONObject(raw)
                    val answers = json.optJSONArray("Answer") ?: return@use
                    for (i in 0 until answers.length()) {
                        val ans = answers.optJSONObject(i) ?: continue
                        val typeNum = ans.optInt("type", -1)
                        if (typeNum == 1 || typeNum == 28) {
                            val data = ans.optString("data").trim()
                            if (data.isNotEmpty()) {
                                runCatching { InetAddress.getByName(data) }.getOrNull()?.let(results::add)
                            }
                        }
                    }
                }
            }
        }
        return results.distinctBy { it.hostAddress }
    }

    companion object {
        private const val DNS_CACHE_TTL_MS = 120_000L
    }
}

/**
 * Bandwidth-Delay Product (BDP) TCP receive-buffer auto-tuner.
 * Dynamically scales SO_RCVBUF (256 KB -> 4 MB) based on live aggregate throughput so fast
 * 5G+/Wi-Fi 6 transfers aren't artificially capped by Android's default TCP receive window.
 */
class AdaptiveBdpSocketFactory : SocketFactory() {

    private val delegate = getDefault()

    @Volatile
    var bdpTuningEnabled: Boolean = true

    private val liveThroughputBytesPerSec = AtomicLong(0L)
    private val lastObservedRttMs = AtomicLong(45L)

    fun updateNetworkMetrics(throughputBytesPerSec: Long, rttMs: Long = -1L) {
        if (throughputBytesPerSec > 0L) {
            liveThroughputBytesPerSec.set(throughputBytesPerSec)
        }
        if (rttMs in 5L..2_000L) {
            lastObservedRttMs.set(rttMs)
        }
    }

    fun recommendedReceiveBufferBytes(): Int {
        if (!bdpTuningEnabled) return DEFAULT_RCV_BUF
        val speed = liveThroughputBytesPerSec.get().coerceAtLeast(2L * 1024L * 1024L)
        val rttSec = lastObservedRttMs.get().coerceIn(20L, 400L) / 1000.0
        // BDP * 2 headroom, clamped safely between 256 KB and 4 MB
        val bdp = (speed * rttSec * 2.0).toLong()
        return bdp.coerceIn(MIN_RCV_BUF.toLong(), MAX_RCV_BUF.toLong()).toInt()
    }

    private fun tune(socket: Socket): Socket {
        runCatching {
            socket.tcpNoDelay = true
            socket.receiveBufferSize = recommendedReceiveBufferBytes()
        }
        return socket
    }

    override fun createSocket(): Socket = tune(delegate.createSocket())

    override fun createSocket(host: String?, port: Int): Socket =
        tune(delegate.createSocket(host, port))

    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
        tune(delegate.createSocket(host, port, localHost, localPort))

    override fun createSocket(host: InetAddress?, port: Int): Socket =
        tune(delegate.createSocket(host, port))

    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
        tune(delegate.createSocket(address, port, localAddress, localPort))

    companion object {
        private const val DEFAULT_RCV_BUF = 256 * 1024
        private const val MIN_RCV_BUF = 256 * 1024
        private const val MAX_RCV_BUF = 4 * 1024 * 1024
    }
}

/**
 * Shared persistent CookieJar bridging Android WebView's CookieManager <-> OkHttp.
 * Login cookies and cf_clearance tokens obtained inside the Grabber WebView flow seamlessly
 * into every multi-lane download request and resume, strictly respecting domain & HTTPS rules.
 */
class WebViewBridgeCookieJar : CookieJar {

    @Volatile
    var syncEnabled: Boolean = true

    private val memoryFallback = ConcurrentHashMap<String, MutableList<Cookie>>()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (!syncEnabled || cookies.isEmpty()) return
        val cm = runCatching { CookieManager.getInstance() }.getOrNull()
        if (cm != null) {
            val urlStr = url.toString()
            for (cookie in cookies) {
                runCatching { cm.setCookie(urlStr, cookie.toString()) }
            }
        } else {
            val list = memoryFallback.computeIfAbsent(url.host) { mutableListOf() }
            synchronized(list) {
                for (c in cookies) {
                    list.removeAll { it.name == c.name && it.path == c.path }
                    list.add(c)
                }
            }
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        if (!syncEnabled) return emptyList()
        val cm = runCatching { CookieManager.getInstance() }.getOrNull()
        if (cm != null) {
            val rawHeader = runCatching { cm.getCookie(url.toString()) }.getOrNull()
            if (rawHeader.isNullOrBlank()) return emptyList()
            return rawHeader.split(';')
                .mapNotNull { part ->
                    val idx = part.indexOf('=')
                    if (idx <= 0) return@mapNotNull null
                    val name = part.substring(0, idx).trim()
                    val value = part.substring(idx + 1).trim()
                    if (name.isEmpty()) return@mapNotNull null
                    runCatching {
                        Cookie.Builder()
                            .name(name)
                            .value(value)
                            .domain(url.host)
                            .path("/")
                            .apply { if (url.isHttps) secure() }
                            .build()
                    }.getOrNull()
                }
        }
        val list = memoryFallback[url.host] ?: return emptyList()
        synchronized(list) {
            return list.filter { it.matches(url) }
        }
    }
}

/**
 * Pooled off-heap Direct ByteBuffer allocator to minimize JVM heap churn & GC pauses
 * when running 16–64 parallel lanes simultaneously.
 */
object DirectBufferPool {
    private const val MAX_POOLED_PER_BUCKET = 24
    private val pools = ConcurrentHashMap<Int, ConcurrentLinkedQueue<ByteBuffer>>()

    private fun bucketFor(requestedSize: Int): Int = when {
        requestedSize <= 64 * 1024 -> 64 * 1024
        requestedSize <= 128 * 1024 -> 128 * 1024
        requestedSize <= 256 * 1024 -> 256 * 1024
        else -> 512 * 1024
    }

    fun acquire(minCapacity: Int): ByteBuffer {
        val bucket = bucketFor(minCapacity)
        val queue = pools.computeIfAbsent(bucket) { ConcurrentLinkedQueue() }
        val reused = queue.poll()
        if (reused != null) {
            reused.clear()
            return reused
        }
        return runCatching { ByteBuffer.allocateDirect(bucket) }
            .getOrElse { ByteBuffer.allocate(bucket) }
    }

    fun release(buffer: ByteBuffer) {
        if (!buffer.isDirect) return
        val bucket = buffer.capacity()
        val queue = pools.computeIfAbsent(bucket) { ConcurrentLinkedQueue() }
        if (queue.size < MAX_POOLED_PER_BUCKET) {
            buffer.clear()
            queue.offer(buffer)
        }
    }
}

/**
 * Speculative DNS + TLS Connection Pre-Warmer.
 * Pre-resolves DNS and opens a warm TLS session in the ConnectionPool as soon as a user
 * pastes a URL (or right before a queued download starts) so bytes begin flowing immediately.
 */
class ConnectionWarmer(
    private val okHttpClient: OkHttpClient,
    private val dns: DohAndEdgeRacingDns
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lastWarmedHostAt = ConcurrentHashMap<String, Long>()

    fun preWarm(rawUrl: String) {
        val trimmed = rawUrl.trim()
        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true)
        ) return

        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return
        val host = uri.host?.lowercase(Locale.US)?.takeIf { it.isNotBlank() } ?: return
        val now = System.currentTimeMillis()
        val prev = lastWarmedHostAt[host] ?: 0L
        if (now - prev < WARM_COOLDOWN_MS) return
        lastWarmedHostAt[host] = now

        scope.launch {
            // 1. Pre-populate DNS cache (including DoH & multi-IP edge list)
            dns.preResolve(host)
            // 2. Light TLS + TCP keep-alive socket pre-connect to host root (OPTIONS / HEAD ignored body)
            runCatching {
                val origin = "${uri.scheme}://$host${if (uri.port > 0) ":${uri.port}" else ""}/"
                val warmClient = okHttpClient.newBuilder()
                    .connectTimeout(3, TimeUnit.SECONDS)
                    .readTimeout(2, TimeUnit.SECONDS)
                    .callTimeout(3, TimeUnit.SECONDS)
                    .followRedirects(false)
                    .build()
                val req = Request.Builder().url(origin).head().build()
                warmClient.newCall(req).execute().use { /* populates connectionPool with warm TLS socket */ }
            }
        }
    }

    companion object {
        private const val WARM_COOLDOWN_MS = 30_000L
    }
}
