package com.example.engine

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import com.example.data.prefs.AppPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Calendar

data class DeviceEnvironmentState(
    val isConnected: Boolean = true,
    val isUnmeteredWifi: Boolean = true,
    val networkLabel: String = "Online",
    val isCharging: Boolean = false,
    val batteryPercent: Int = 100,
    val availableStorageBytes: Long = 0L,
    val totalStorageBytes: Long = 0L
)

/**
 * Live Android network, battery/charging, storage, and off-peak schedule monitor.
 */
class NetworkPowerMonitor(
    private val context: Context,
    private val onEnvironmentChanged: (DeviceEnvironmentState) -> Unit
) {
    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val _state = MutableStateFlow(readCurrentSnapshot())
    val state: StateFlow<DeviceEnvironmentState> = _state.asStateFlow()

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { refresh() }
        override fun onLost(network: Network) { refresh() }
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) { refresh() }
    }

    init {
        runCatching {
            connectivityManager?.registerDefaultNetworkCallback(networkCallback)
        }
    }

    fun refresh(): DeviceEnvironmentState {
        val snapshot = readCurrentSnapshot()
        val prev = _state.value
        _state.value = snapshot
        if (prev.isConnected != snapshot.isConnected ||
            prev.isUnmeteredWifi != snapshot.isUnmeteredWifi ||
            prev.isCharging != snapshot.isCharging
        ) {
            onEnvironmentChanged(snapshot)
        }
        return snapshot
    }

    fun evaluateBlockingReason(prefs: AppPreferences): String? {
        val env = readCurrentSnapshot().also { _state.value = it }
        if (!env.isConnected) return "Waiting for network connection"
        if (prefs.wifiOnly && !env.isUnmeteredWifi) return "Paused: Wi-Fi only mode enabled"
        if (prefs.chargeOnly && !env.isCharging) return "Paused: Waiting for charger"
        if (prefs.scheduleEnabled && !isWithinScheduleWindow(prefs.scheduleStartHour, prefs.scheduleEndHour)) {
            return "Scheduled: Window ${prefs.scheduleStartHour}:00–${prefs.scheduleEndHour}:00"
        }
        return null
    }

    fun isWithinScheduleWindow(startHour: Int, endHour: Int): Boolean {
        val currentHour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return if (startHour == endHour) {
            true
        } else if (startHour < endHour) {
            currentHour in startHour until endHour
        } else {
            // Overnight window e.g. 23:00 -> 07:00
            currentHour >= startHour || currentHour < endHour
        }
    }

    private fun readCurrentSnapshot(): DeviceEnvironmentState {
        val activeNetwork = connectivityManager?.activeNetwork
        val caps = activeNetwork?.let { connectivityManager?.getNetworkCapabilities(it) }
        val connected = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val isWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true ||
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
        val isCellular = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
        val label = when {
            !connected -> "Offline"
            isWifi -> "Wi-Fi"
            isCellular -> "Cellular"
            else -> "Online"
        }

        val batteryIntent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) ((level * 100) / scale).coerceIn(0, 100) else 100

        val (availStorage, totalStorage) = StorageGuard.inspectDeviceStorage(context)

        return DeviceEnvironmentState(
            isConnected = connected,
            isUnmeteredWifi = isWifi,
            networkLabel = label,
            isCharging = charging,
            batteryPercent = pct,
            availableStorageBytes = availStorage,
            totalStorageBytes = totalStorage
        )
    }
}
