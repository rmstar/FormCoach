package com.example.formcoach.pipeline

import android.content.Context
import android.os.PowerManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * PRD Section 5.1 (CAM-8) & Section 14 (NFR-3):
 * Thermal degradation ladder:
 * - NONE / LIGHT / MODERATE -> NORMAL (1280x720 analysis + pose_landmarker_full.task + VideoCapture)
 * - SEVERE -> SWITCH_TO_LITE_960x540 (pose_landmarker_lite.task + 960x540 analysis)
 * - CRITICAL / EMERGENCY / SHUTDOWN -> STOP_RECORDING_KEEP_COACHING (stop VideoCapture, keep live coaching + notify)
 */
enum class ThermalDegradationAction {
    NORMAL,
    SWITCH_TO_LITE_960x540,
    STOP_RECORDING_KEEP_COACHING
}

data class ThermalStateSnapshot(
    val rawStatus: Int = PowerManager.THERMAL_STATUS_NONE,
    val statusName: String = "NONE",
    val action: ThermalDegradationAction = ThermalDegradationAction.NORMAL
)

object ThermalDegradationLadder {
    fun evaluate(rawStatus: Int): ThermalStateSnapshot {
        val name = when (rawStatus) {
            PowerManager.THERMAL_STATUS_NONE -> "NONE"
            PowerManager.THERMAL_STATUS_LIGHT -> "LIGHT"
            PowerManager.THERMAL_STATUS_MODERATE -> "MODERATE"
            PowerManager.THERMAL_STATUS_SEVERE -> "SEVERE"
            PowerManager.THERMAL_STATUS_CRITICAL -> "CRITICAL"
            PowerManager.THERMAL_STATUS_EMERGENCY -> "EMERGENCY"
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "SHUTDOWN"
            else -> "UNKNOWN($rawStatus)"
        }
        val action = when {
            rawStatus >= PowerManager.THERMAL_STATUS_CRITICAL ->
                ThermalDegradationAction.STOP_RECORDING_KEEP_COACHING
            rawStatus == PowerManager.THERMAL_STATUS_SEVERE ->
                ThermalDegradationAction.SWITCH_TO_LITE_960x540
            else ->
                ThermalDegradationAction.NORMAL
        }
        return ThermalStateSnapshot(
            rawStatus = rawStatus,
            statusName = name,
            action = action
        )
    }
}

interface ThermalMonitor {
    val thermalStateFlow: StateFlow<ThermalStateSnapshot>
    fun start()
    fun stop()
}

class AndroidThermalMonitor(context: Context) : ThermalMonitor {
    private val appContext = context.applicationContext
    private val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val _thermalStateFlow = MutableStateFlow(
        ThermalDegradationLadder.evaluate(powerManager?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE)
    )
    override val thermalStateFlow: StateFlow<ThermalStateSnapshot> = _thermalStateFlow.asStateFlow()

    private var registered = false
    private val listener = PowerManager.OnThermalStatusChangedListener { status ->
        _thermalStateFlow.value = ThermalDegradationLadder.evaluate(status)
    }

    override fun start() {
        val pm = powerManager ?: return
        if (!registered) {
            runCatching {
                _thermalStateFlow.value = ThermalDegradationLadder.evaluate(pm.currentThermalStatus)
                pm.addThermalStatusListener(appContext.mainExecutor, listener)
                registered = true
            }
        }
    }

    override fun stop() {
        val pm = powerManager ?: return
        if (registered) {
            runCatching { pm.removeThermalStatusListener(listener) }
            registered = false
        }
    }
}

class FakeThermalMonitor(
    initialStatus: Int = PowerManager.THERMAL_STATUS_NONE
) : ThermalMonitor {
    private val _thermalStateFlow = MutableStateFlow(ThermalDegradationLadder.evaluate(initialStatus))
    override val thermalStateFlow: StateFlow<ThermalStateSnapshot> = _thermalStateFlow.asStateFlow()
    var isStarted: Boolean = false
        private set

    fun emitThermalStatus(rawStatus: Int) {
        _thermalStateFlow.value = ThermalDegradationLadder.evaluate(rawStatus)
    }

    override fun start() {
        isStarted = true
    }

    override fun stop() {
        isStarted = false
    }
}
