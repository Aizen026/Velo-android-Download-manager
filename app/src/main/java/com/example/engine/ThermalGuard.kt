package com.example.engine

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.min

enum class ThermalSeverity(val label: String, val maxLaneCap: Int) {
    NOMINAL("Cool", 64),
    LIGHT("Warm", 16),
    MODERATE("Hot", 4),
    SEVERE("Throttled", 2),
    CRITICAL("Critical", 1)
}

data class ThermalState(
    val severity: ThermalSeverity = ThermalSeverity.NOMINAL,
    val batteryTempCelsius: Float = 0f,
    val batteryPercent: Int = 100,
    val isCharging: Boolean = false,
    val isPowerSaveMode: Boolean = false
) {
    val summaryLabel: String
        get() {
            val tempStr = if (batteryTempCelsius > 0f) {
                "%.1f°C".format(batteryTempCelsius)
            } else {
                severity.label
            }
            return "${severity.label} • $tempStr"
        }

    fun maxRecommendedLanes(requested: Int, guardEnabled: Boolean): Int {
        if (!guardEnabled) return requested.coerceAtLeast(1)
        var cap = severity.maxLaneCap
        if (isPowerSaveMode && !isCharging) {
            cap = min(cap, 3)
        }
        if (batteryPercent in 1..15 && !isCharging) {
            cap = min(cap, 2)
        }
        return min(requested.coerceAtLeast(1), cap.coerceAtLeast(1))
    }
}

/**
 * Monitors device thermal state (PowerManager thermal listener on API 29+) and battery
 * temperature / level / power-save state so the transfer engine can gracefully scale down
 * concurrent lanes before Android kills sockets or throttles CPU/radio.
 */
class ThermalGuard(private val context: Context) {
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val _state = MutableStateFlow(ThermalState())
    val state: StateFlow<ThermalState> = _state.asStateFlow()

    @Volatile
    private var apiThermalSeverity: ThermalSeverity = ThermalSeverity.NOMINAL

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent == null) return
            updateFromBatteryIntent(intent)
        }
    }

    init {
        registerMonitors()
    }

    private fun registerMonitors() {
        runCatching {
            val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            val sticky = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(batteryReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                context.registerReceiver(batteryReceiver, filter)
            }
            if (sticky != null) {
                updateFromBatteryIntent(sticky)
            }
        }

        val pm = powerManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && pm != null) {
            runCatching {
                apiThermalSeverity = mapPowerManagerStatus(pm.currentThermalStatus)
                recomputeState()
                pm.addThermalStatusListener { status ->
                    apiThermalSeverity = mapPowerManagerStatus(status)
                    recomputeState()
                }
            }
        }
    }

    private fun updateFromBatteryIntent(intent: Intent) {
        val rawTemp = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)
        val tempC = if (rawTemp > 0) rawTemp / 10f else 0f
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, 100)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val percent = ((level * 100f) / scale).toInt().coerceIn(0, 100)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val powerSave = powerManager?.isPowerSaveMode == true

        val tempSeverity = when {
            tempC >= 46f -> ThermalSeverity.CRITICAL
            tempC >= 43f -> ThermalSeverity.SEVERE
            tempC >= 40f -> ThermalSeverity.MODERATE
            tempC >= 37.5f -> ThermalSeverity.LIGHT
            else -> ThermalSeverity.NOMINAL
        }
        val effectiveSeverity = maxOf(apiThermalSeverity, tempSeverity)

        _state.update {
            it.copy(
                severity = effectiveSeverity,
                batteryTempCelsius = tempC,
                batteryPercent = percent,
                isCharging = charging,
                isPowerSaveMode = powerSave
            )
        }
    }

    private fun recomputeState() {
        val powerSave = powerManager?.isPowerSaveMode == true
        _state.update { current ->
            val tempSeverity = when {
                current.batteryTempCelsius >= 46f -> ThermalSeverity.CRITICAL
                current.batteryTempCelsius >= 43f -> ThermalSeverity.SEVERE
                current.batteryTempCelsius >= 40f -> ThermalSeverity.MODERATE
                current.batteryTempCelsius >= 37.5f -> ThermalSeverity.LIGHT
                else -> ThermalSeverity.NOMINAL
            }
            current.copy(
                severity = maxOf(apiThermalSeverity, tempSeverity),
                isPowerSaveMode = powerSave
            )
        }
    }

    private fun mapPowerManagerStatus(status: Int): ThermalSeverity {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return ThermalSeverity.NOMINAL
        return when (status) {
            PowerManager.THERMAL_STATUS_NONE -> ThermalSeverity.NOMINAL
            PowerManager.THERMAL_STATUS_LIGHT -> ThermalSeverity.LIGHT
            PowerManager.THERMAL_STATUS_MODERATE -> ThermalSeverity.MODERATE
            PowerManager.THERMAL_STATUS_SEVERE -> ThermalSeverity.SEVERE
            PowerManager.THERMAL_STATUS_CRITICAL,
            PowerManager.THERMAL_STATUS_EMERGENCY,
            PowerManager.THERMAL_STATUS_SHUTDOWN -> ThermalSeverity.CRITICAL
            else -> ThermalSeverity.NOMINAL
        }
    }

    fun maxRecommendedLanes(requested: Int, guardEnabled: Boolean): Int {
        return _state.value.maxRecommendedLanes(requested, guardEnabled)
    }
}
