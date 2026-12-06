package com.btremote.app.sensor

import com.btremote.app.bluetooth.AppSwitcherController
import com.btremote.app.bluetooth.HidReportSender
import com.btremote.app.data.PreferencesRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Application-scoped air mouse controller (Singleton).
 *
 * Keeps the high-rate gravity-compensated gyro running regardless of which screen is active,
 * avoids unnecessary sensor restarts when unrelated preferences change, updates sensitivity/invert
 * live without losing learned gyro bias, pauses cleanly during auto-landscape typing, and routes
 * horizontal yaw to [AppSwitcherController] while the macOS `Cmd+Tab` switcher is open.
 */
@Singleton
class AirMouseController @Inject constructor(
    private val sensor: AirMouseSensor,
    private val reportSender: HidReportSender,
    private val prefs: PreferencesRepository,
    private val appSwitcherController: AppSwitcherController
) {
    private data class AirMouseConfig(
        val sensitivity: Int,
        val invert: Boolean,
        val gameMode: Boolean
    )

    private data class EffectiveConfig(
        val shouldRunSensor: Boolean,
        val allowCursorOutput: Boolean,
        val sensitivity: Int,
        val invert: Boolean,
        val gameMode: Boolean
    )

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var prefWatchJob: Job? = null

    private val sessionLock = Any()
    private var activeSession: AirMouseSensor.Session? = null
    private var activeGameMode: Boolean = true

    private val airScreenVisible = MutableStateFlow(false)
    private val appInForeground = MutableStateFlow(true)
    private val temporarilyPaused = MutableStateFlow(false)
    @Volatile
    private var allowCursorOutput: Boolean = false

    private val _tilt = MutableStateFlow(0f to 0f)
    /** Live (visualX, visualY) velocity for the crosshair display in AirMouseScreen (~60 Hz). */
    val tilt: StateFlow<Pair<Float, Float>> = _tilt.asStateFlow()

    @Volatile
    private var lastUiUpdateNs: Long = 0L

    val isGameModeAvailable: Boolean get() = sensor.isGameModeAvailable()
    val isSensorAvailable: Boolean get() = sensor.isAvailable()

    /** Automatically enables gyro while on the Air tab and stops it immediately upon leaving. */
    fun setAirScreenVisible(visible: Boolean) {
        airScreenVisible.value = visible
    }

    /** Stops gyro when app is backgrounded so pocketing/setting down the phone never drifts cursor. */
    fun setAppInForeground(foreground: Boolean) {
        appInForeground.value = foreground
    }

    /** Temporarily pauses cursor movement (e.g. while inline quick keyboard is open). */
    fun setTemporarilyPaused(paused: Boolean) {
        temporarilyPaused.value = paused
    }

    /**
     * Call once at app start. Watches air-mouse preferences + Air tab visibility + pause/switcher
     * state with distinctUntilChanged() so leaving the Air tab immediately shuts down the sensor.
     */
    fun startWatching() {
        if (prefWatchJob?.isActive == true) return
        prefWatchJob = scope.launch {
            val baseConfig = prefs.preferences
                .map { p ->
                    AirMouseConfig(
                        sensitivity = p.airMouseSensitivity,
                        invert = p.airMouseInvert,
                        gameMode = p.airMouseGameMode
                    )
                }
                .distinctUntilChanged()

            val activeGate = combine(
                airScreenVisible,
                appInForeground,
                temporarilyPaused,
                appSwitcherController.isActive
            ) { onAirTab, foreground, paused, switcherActive ->
                val cursorAllowed = onAirTab && foreground && !paused && !switcherActive
                val sensorNeeded = (onAirTab && foreground && !paused) || switcherActive
                sensorNeeded to cursorAllowed
            }.distinctUntilChanged()

            combine(baseConfig, activeGate) { cfg, (sensorNeeded, cursorAllowed) ->
                EffectiveConfig(
                    shouldRunSensor = sensorNeeded,
                    allowCursorOutput = cursorAllowed,
                    sensitivity = cfg.sensitivity,
                    invert = cfg.invert,
                    gameMode = cfg.gameMode
                )
            }
                .distinctUntilChanged()
                .collect { effective ->
                    applyConfig(effective)
                }
        }
    }

    private fun applyConfig(cfg: EffectiveConfig) {
        synchronized(sessionLock) {
            allowCursorOutput = cfg.allowCursorOutput

            if (!cfg.shouldRunSensor || !sensor.isAvailable()) {
                stopSessionLocked()
                return
            }

            val existing = activeSession
            if (existing != null && activeGameMode == cfg.gameMode) {
                existing.updateConfig(cfg.sensitivity, cfg.invert)
                return
            }

            stopSessionLocked()
            activeGameMode = cfg.gameMode
            lastUiUpdateNs = 0L
            activeSession = sensor.startSession(
                sensitivity = cfg.sensitivity,
                invert = cfg.invert,
                gravityCompensated = cfg.gameMode,
                lastButtonPressNanosProvider = reportSender::getLastButtonPressNanos,
                lastButtonReleaseNanosProvider = reportSender::getLastButtonReleaseNanos
            ) { dx, dy, visualX, visualY, yawDeltaRightRad ->
                if (appSwitcherController.isActive.value) {
                    // Steer macOS Cmd+Tab App Switcher with horizontal wrist turn (suppress cursor!)
                    appSwitcherController.onGyroYawDelta(yawDeltaRightRad)
                } else if (allowCursorOutput && (dx != 0 || dy != 0) && reportSender.isReady()) {
                    reportSender.queueMouseMove(dx, dy)
                }

                // Throttle UI crosshair updates to ~60 Hz so 400 Hz gyro never floods Compose
                val nowNs = System.nanoTime()
                if (nowNs - lastUiUpdateNs >= UI_UPDATE_INTERVAL_NS) {
                    lastUiUpdateNs = nowNs
                    _tilt.value = if (allowCursorOutput) (visualX to visualY) else (0f to 0f)
                }
            }
        }
    }

    private fun stopSessionLocked() {
        activeSession?.stop()
        activeSession = null
        _tilt.value = 0f to 0f
    }

    /** Re-zero gyro bias & filter state without tearing down the hardware sensor. */
    fun calibrate() {
        synchronized(sessionLock) {
            activeSession?.calibrate()
            _tilt.value = 0f to 0f
        }
    }

    companion object {
        private const val UI_UPDATE_INTERVAL_NS = 16_000_000L // ~60 Hz
    }
}
