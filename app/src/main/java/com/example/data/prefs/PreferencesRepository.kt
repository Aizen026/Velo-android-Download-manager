package com.example.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.model.LaneMode
import com.example.data.model.UserAgentProfile
import com.example.engine.DohProvider
import com.example.engine.DynamicProxyConfig
import com.example.engine.ProxyType
import com.example.ui.theme.AccentPreset
import com.example.ui.theme.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.slipstreamDataStore: DataStore<Preferences> by preferencesDataStore(name = "slipstream_preferences")

data class AppPreferences(
    val themeMode: ThemeMode = ThemeMode.DARK,
    val accent: AccentPreset = AccentPreset.TEAL,
    val defaultConnections: Int = 6,
    val maxConcurrentDownloads: Int = 3,
    val wifiOnly: Boolean = false,
    val chargeOnly: Boolean = false,
    val workStealingEnabled: Boolean = true,
    val gradualRampUpEnabled: Boolean = true,
    val stalledWatchdogEnabled: Boolean = true,
    val perHostFairnessEnabled: Boolean = true,
    val adaptiveBufferEnabled: Boolean = true,
    val autoChecksumEnabled: Boolean = true,
    val autoRecoverHostLimits: Boolean = true,
    val speedLimitKBps: Int = 0, // 0 = Unlimited
    val userAgentProfile: UserAgentProfile = UserAgentProfile.CHROME_MOBILE,
    val scheduleEnabled: Boolean = false,
    val scheduleStartHour: Int = 23,
    val scheduleEndHour: Int = 7,
    val multiSocketMode: Boolean = true,
    val adaptiveLaneAimd: Boolean = true,
    val defaultLaneMode: LaneMode = LaneMode.GRADUAL_STEP,
    val safeSwitchEnabled: Boolean = true,
    // 20-Upgrade Engine Controls
    val dohProvider: DohProvider = DohProvider.SYSTEM,
    val edgeRacingEnabled: Boolean = true,
    val bdpSocketTuningEnabled: Boolean = true,
    val mirrorSwarmingEnabled: Boolean = true,
    val thermalGuardEnabled: Boolean = true,
    val autoResumeOnBoot: Boolean = true,
    val autoExtractArchives: Boolean = false,
    val categorySubfoldersEnabled: Boolean = false,
    val cookieSyncEnabled: Boolean = true,
    val grabberAdBlockEnabled: Boolean = true,
    val proxyType: ProxyType = ProxyType.DIRECT,
    val proxyHost: String = "",
    val proxyPort: Int = 8080,
    val proxyUsername: String = "",
    val proxyPassword: String = "",
    val proxyBypassHosts: String = "localhost,127.0.0.1"
) {
    fun toDynamicProxyConfig(): DynamicProxyConfig = DynamicProxyConfig(
        type = proxyType,
        host = proxyHost,
        port = proxyPort,
        username = proxyUsername,
        password = proxyPassword,
        bypassHostsRaw = proxyBypassHosts
    )
}

class PreferencesRepository(private val context: Context) {

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val ACCENT = stringPreferencesKey("stream_accent")
        val DEFAULT_CONNECTIONS = intPreferencesKey("default_connections")
        val MAX_CONCURRENT = intPreferencesKey("max_concurrent_downloads")
        val WIFI_ONLY = booleanPreferencesKey("wifi_only")
        val CHARGE_ONLY = booleanPreferencesKey("charge_only")
        val WORK_STEALING = booleanPreferencesKey("work_stealing_enabled")
        val GRADUAL_RAMP_UP = booleanPreferencesKey("gradual_ramp_up")
        val STALLED_WATCHDOG = booleanPreferencesKey("stalled_watchdog")
        val PER_HOST_FAIRNESS = booleanPreferencesKey("per_host_fairness")
        val ADAPTIVE_BUFFER = booleanPreferencesKey("adaptive_buffer")
        val AUTO_CHECKSUM = booleanPreferencesKey("auto_checksum")
        val AUTO_RECOVER_HOST_LIMITS = booleanPreferencesKey("auto_recover_host_limits")
        val SPEED_LIMIT_KBPS = intPreferencesKey("speed_limit_kbps")
        val USER_AGENT_PROFILE = stringPreferencesKey("user_agent_profile")
        val SCHEDULE_ENABLED = booleanPreferencesKey("schedule_enabled")
        val SCHEDULE_START_HOUR = intPreferencesKey("schedule_start_hour")
        val SCHEDULE_END_HOUR = intPreferencesKey("schedule_end_hour")
        val MULTI_SOCKET_MODE = booleanPreferencesKey("multi_socket_mode")
        val ADAPTIVE_LANE_AIMD = booleanPreferencesKey("adaptive_lane_aimd")
        val DEFAULT_LANE_MODE = stringPreferencesKey("default_lane_mode")
        val SAFE_SWITCH_ENABLED = booleanPreferencesKey("safe_switch_enabled")
        val DOH_PROVIDER = stringPreferencesKey("doh_provider")
        val EDGE_RACING = booleanPreferencesKey("edge_racing_enabled")
        val BDP_TUNING = booleanPreferencesKey("bdp_socket_tuning")
        val MIRROR_SWARMING = booleanPreferencesKey("mirror_swarming_enabled")
        val THERMAL_GUARD = booleanPreferencesKey("thermal_guard_enabled")
        val AUTO_RESUME_BOOT = booleanPreferencesKey("auto_resume_on_boot")
        val AUTO_EXTRACT_ARCHIVES = booleanPreferencesKey("auto_extract_archives")
        val CATEGORY_SUBFOLDERS = booleanPreferencesKey("category_subfolders_enabled")
        val COOKIE_SYNC = booleanPreferencesKey("cookie_sync_enabled")
        val GRABBER_ADBLOCK = booleanPreferencesKey("grabber_adblock_enabled")
        val PROXY_TYPE = stringPreferencesKey("proxy_type")
        val PROXY_HOST = stringPreferencesKey("proxy_host")
        val PROXY_PORT = intPreferencesKey("proxy_port")
        val PROXY_USERNAME = stringPreferencesKey("proxy_username")
        val PROXY_PASSWORD = stringPreferencesKey("proxy_password")
        val PROXY_BYPASS_HOSTS = stringPreferencesKey("proxy_bypass_hosts")
    }

    val preferencesFlow: Flow<AppPreferences> = context.slipstreamDataStore.data.map { prefs ->
        AppPreferences(
            themeMode = runCatching {
                ThemeMode.valueOf(prefs[Keys.THEME_MODE] ?: ThemeMode.DARK.name)
            }.getOrDefault(ThemeMode.DARK),
            accent = AccentPreset.fromKey(prefs[Keys.ACCENT]),
            defaultConnections = (prefs[Keys.DEFAULT_CONNECTIONS] ?: 6).coerceIn(1, 64),
            maxConcurrentDownloads = (prefs[Keys.MAX_CONCURRENT] ?: 3).coerceIn(1, 4),
            wifiOnly = prefs[Keys.WIFI_ONLY] ?: false,
            chargeOnly = prefs[Keys.CHARGE_ONLY] ?: false,
            workStealingEnabled = prefs[Keys.WORK_STEALING] ?: true,
            gradualRampUpEnabled = prefs[Keys.GRADUAL_RAMP_UP] ?: true,
            stalledWatchdogEnabled = prefs[Keys.STALLED_WATCHDOG] ?: true,
            perHostFairnessEnabled = prefs[Keys.PER_HOST_FAIRNESS] ?: true,
            adaptiveBufferEnabled = prefs[Keys.ADAPTIVE_BUFFER] ?: true,
            autoChecksumEnabled = prefs[Keys.AUTO_CHECKSUM] ?: true,
            autoRecoverHostLimits = prefs[Keys.AUTO_RECOVER_HOST_LIMITS] ?: true,
            speedLimitKBps = (prefs[Keys.SPEED_LIMIT_KBPS] ?: 0).coerceIn(0, 51200),
            userAgentProfile = UserAgentProfile.fromKey(prefs[Keys.USER_AGENT_PROFILE]),
            scheduleEnabled = prefs[Keys.SCHEDULE_ENABLED] ?: false,
            scheduleStartHour = (prefs[Keys.SCHEDULE_START_HOUR] ?: 23).coerceIn(0, 23),
            scheduleEndHour = (prefs[Keys.SCHEDULE_END_HOUR] ?: 7).coerceIn(0, 23),
            multiSocketMode = prefs[Keys.MULTI_SOCKET_MODE] ?: true,
            adaptiveLaneAimd = prefs[Keys.ADAPTIVE_LANE_AIMD] ?: true,
            defaultLaneMode = LaneMode.fromKey(prefs[Keys.DEFAULT_LANE_MODE]),
            safeSwitchEnabled = prefs[Keys.SAFE_SWITCH_ENABLED] ?: true,
            dohProvider = DohProvider.fromKey(prefs[Keys.DOH_PROVIDER]),
            edgeRacingEnabled = prefs[Keys.EDGE_RACING] ?: true,
            bdpSocketTuningEnabled = prefs[Keys.BDP_TUNING] ?: true,
            mirrorSwarmingEnabled = prefs[Keys.MIRROR_SWARMING] ?: true,
            thermalGuardEnabled = prefs[Keys.THERMAL_GUARD] ?: true,
            autoResumeOnBoot = prefs[Keys.AUTO_RESUME_BOOT] ?: true,
            autoExtractArchives = prefs[Keys.AUTO_EXTRACT_ARCHIVES] ?: false,
            categorySubfoldersEnabled = prefs[Keys.CATEGORY_SUBFOLDERS] ?: false,
            cookieSyncEnabled = prefs[Keys.COOKIE_SYNC] ?: true,
            grabberAdBlockEnabled = prefs[Keys.GRABBER_ADBLOCK] ?: true,
            proxyType = ProxyType.fromKey(prefs[Keys.PROXY_TYPE]),
            proxyHost = prefs[Keys.PROXY_HOST] ?: "",
            proxyPort = (prefs[Keys.PROXY_PORT] ?: 8080).coerceIn(1, 65535),
            proxyUsername = prefs[Keys.PROXY_USERNAME] ?: "",
            proxyPassword = prefs[Keys.PROXY_PASSWORD] ?: "",
            proxyBypassHosts = prefs[Keys.PROXY_BYPASS_HOSTS] ?: "localhost,127.0.0.1"
        )
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.slipstreamDataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setAccent(accent: AccentPreset) {
        context.slipstreamDataStore.edit { it[Keys.ACCENT] = accent.key }
    }

    suspend fun setDefaultConnections(count: Int) {
        context.slipstreamDataStore.edit { it[Keys.DEFAULT_CONNECTIONS] = count.coerceIn(1, 64) }
    }

    suspend fun setMaxConcurrentDownloads(count: Int) {
        context.slipstreamDataStore.edit { it[Keys.MAX_CONCURRENT] = count.coerceIn(1, 4) }
    }

    suspend fun setWifiOnly(enabled: Boolean) {
        context.slipstreamDataStore.edit { it[Keys.WIFI_ONLY] = enabled }
    }

    suspend fun setChargeOnly(enabled: Boolean) {
        context.slipstreamDataStore.edit { it[Keys.CHARGE_ONLY] = enabled }
    }

    suspend fun setWorkStealingEnabled(enabled: Boolean) {
        context.slipstreamDataStore.edit { it[Keys.WORK_STEALING] = enabled }
    }

    suspend fun setGradualRampUpEnabled(enabled: Boolean) {
        context.slipstreamDataStore.edit { it[Keys.GRADUAL_RAMP_UP] = enabled }
    }

    suspend fun setStalledWatchdogEnabled(enabled: Boolean) {
        context.slipstreamDataStore.edit { it[Keys.STALLED_WATCHDOG] = enabled }
    }

    suspend fun setPerHostFairnessEnabled(enabled: Boolean) {
        context.slipstreamDataStore.edit { it[Keys.PER_HOST_FAIRNESS] = enabled }
    }

    suspend fun setAdaptiveBufferEnabled(enabled: Boolean) {
        context.slipstreamDataStore.edit { it[Keys.ADAPTIVE_BUFFER] = enabled }
    }

    suspend fun setAutoChecksumEnabled(enabled: Boolean) {
        context.slipstreamDataStore.edit { it[Keys.AUTO_CHECKSUM] = enabled }
    }

    suspend fun setAutoRecoverHostLimits(enabled: Boolean) {
        context.slipstreamDataStore.edit { it[Keys.AUTO_RECOVER_HOST_LIMITS] = enabled }
    }

    suspend fun setSpeedLimitKBps(kbps: Int) {
        context.slipstreamDataStore.edit { it[Keys.SPEED_LIMIT_KBPS] = kbps.coerceIn(0, 51200) }
    }

    suspend fun setUserAgentProfile(profile: UserAgentProfile) {
        context.slipstreamDataStore.edit { it[Keys.USER_AGENT_PROFILE] = profile.key }
    }

    suspend fun setScheduleEnabled(enabled: Boolean) {
        context.slipstreamDataStore.edit { it[Keys.SCHEDULE_ENABLED] = enabled }
    }

    suspend fun setScheduleWindow(startHour: Int, endHour: Int) {
        context.slipstreamDataStore.edit {
            it[Keys.SCHEDULE_START_HOUR] = startHour.coerceIn(0, 23)
            it[Keys.SCHEDULE_END_HOUR] = endHour.coerceIn(0, 23)
        }
    }

    suspend fun setMultiSocketMode(enabled: Boolean) {
        context.slipstreamDataStore.edit { it[Keys.MULTI_SOCKET_MODE] = enabled }
    }

    suspend fun setAdaptiveLaneAimd(enabled: Boolean) {
        context.slipstreamDataStore.edit { it[Keys.ADAPTIVE_LANE_AIMD] = enabled }
    }

    suspend fun setDefaultLaneMode(mode: LaneMode) {
        context.slipstreamDataStore.edit { it[Keys.DEFAULT_LANE_MODE] = mode.key }
    }

    suspend fun setSafeSwitchEnabled(enabled: Boolean) {
        context.slipstreamDataStore.edit { it[Keys.SAFE_SWITCH_ENABLED] = enabled }
    }

    suspend fun setDohProvider(provider: DohProvider) {
        context.slipstreamDataStore.edit { it[Keys.DOH_PROVIDER] = provider.key }
    }

    suspend fun setEdgeRacingEnabled(enabled: Boolean) {
        context.slipstreamDataStore.edit { it[Keys.EDGE_RACING] = enabled }
    }

    suspend fun setBdpSocketTuningEnabled(enabled: Boolean) {
        context.slipstreamDataStore.edit { it[Keys.BDP_TUNING] = enabled }
    }

    suspend fun setMirrorSwarmingEnabled(enabled: Boolean) {
        context.slipstreamDataStore.edit { it[Keys.MIRROR_SWARMING] = enabled }
    }

    suspend fun setThermalGuardEnabled(enabled: Boolean) {
        context.slipstreamDataStore.edit { it[Keys.THERMAL_GUARD] = enabled }
    }

    suspend fun setAutoResumeOnBoot(enabled: Boolean) {
        context.slipstreamDataStore.edit { it[Keys.AUTO_RESUME_BOOT] = enabled }
    }

    suspend fun setAutoExtractArchives(enabled: Boolean) {
        context.slipstreamDataStore.edit { it[Keys.AUTO_EXTRACT_ARCHIVES] = enabled }
    }

    suspend fun setCategorySubfoldersEnabled(enabled: Boolean) {
        context.slipstreamDataStore.edit { it[Keys.CATEGORY_SUBFOLDERS] = enabled }
    }

    suspend fun setCookieSyncEnabled(enabled: Boolean) {
        context.slipstreamDataStore.edit { it[Keys.COOKIE_SYNC] = enabled }
    }

    suspend fun setGrabberAdBlockEnabled(enabled: Boolean) {
        context.slipstreamDataStore.edit { it[Keys.GRABBER_ADBLOCK] = enabled }
    }

    suspend fun setProxyConfig(
        type: ProxyType,
        host: String,
        port: Int,
        username: String,
        password: String,
        bypassHosts: String
    ) {
        context.slipstreamDataStore.edit {
            it[Keys.PROXY_TYPE] = type.key
            it[Keys.PROXY_HOST] = host.trim()
            it[Keys.PROXY_PORT] = port.coerceIn(1, 65535)
            it[Keys.PROXY_USERNAME] = username.trim()
            it[Keys.PROXY_PASSWORD] = password
            it[Keys.PROXY_BYPASS_HOSTS] = bypassHosts.trim()
        }
    }
}
