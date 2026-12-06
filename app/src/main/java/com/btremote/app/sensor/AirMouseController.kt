package com.btremote.app.sensor

import com.btremote.app.bluetooth.AppSwitcherController
import com.btremote.app.bluetooth.HidReportSender
import com.btremote.app.data.PreferencesRepository
import com.btremote.app.network.MacCompanionClient
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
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
    private val macCompanionClient: MacCompanionClient,
    private val prefs: PreferencesRepository,
    private val appSwitcherController: AppSwitcherController
) {
    private data class AirMouseConfig(
        val sensitivity: Int,
        val invert: Boolean,
        val gameMode: Boolean,
        val absoluteMode: Boolean
    )

    private data class EffectiveConfig(
        val shouldRunSensor: Boolean,
        val allowCursorOutput: Boolean,
        val sensitivity: Int,
        val invert: Boolean,
        val gameMode: Boolean,
        val useAbsoluteCursor: Boolean
    )

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var prefWatchJob: Job? = null

    private val sessionLock = Any()
    private var activeSession: AirMouseSensor.Session? = null
    private var activeGameMode: Boolean = true
    private var activeAbsoluteTracking: Boolean = false

    private val airScreenVisible = MutableStateFlow(false)
    private val appInForeground = MutableStateFlow(true)
    private val temporarilyPaused = MutableStateFlow(false)
    @Volatile
    private var allowCursorOutput: Boolean = false
    @Volatile
    private var useAbsoluteCursor: Boolean = false

    private val _tilt = MutableStateFlow(0f to 0f)
    /** Live (visualX, visualY) velocity for the crosshair display in AirMouseScreen (~60 Hz). */
    val tilt: StateFlow<Pair<Float, Float>> = _tilt.asStateFlow()

    @Volatile
    private var lastUiUpdateNs: Long = 0L
    @Volatile
    private var lastAbsSendNs: Long = 0L
    @Volatile
    private var lastSentAbsX: Float = Float.NaN
    @Volatile
    private var lastSentAbsY: Float = Float.NaN

    val isGameModeAvailable: Boolean get() = sensor.isGameModeAvailable()
    val isAbsoluteModeAvailable: Boolean get() = sensor.isAbsoluteModeAvailable()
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
                        gameMode = p.airMouseGameMode,
                        absoluteMode = p.airMouseAbsoluteMode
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

            combine(baseConfig, activeGate, macCompanionClient.isConnected) { cfg, (sensorNeeded, cursorAllowed), macConnected ->
                EffectiveConfig(
                    shouldRunSensor = sensorNeeded,
                    allowCursorOutput = cursorAllowed,
                    sensitivity = cfg.sensitivity,
                    invert = cfg.invert,
                    gameMode = cfg.gameMode,
                    useAbsoluteCursor = cfg.absoluteMode && macConnected && sensor.isAbsoluteModeAvailable()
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
            val wasAbsolute = useAbsoluteCursor
            allowCursorOutput = cfg.allowCursorOutput
            useAbsoluteCursor = cfg.useAbsoluteCursor

            if (!cfg.shouldRunSensor || !sensor.isAvailable()) {
                stopSessionLocked()
                return
            }

            val existing = activeSession
            if (existing != null &&
                activeGameMode == cfg.gameMode &&
                activeAbsoluteTracking == cfg.useAbsoluteCursor
            ) {
                existing.updateConfig(cfg.sensitivity, cfg.invert)
                if (!wasAbsolute && cfg.useAbsoluteCursor) {
                    lastSentAbsX = Float.NaN
                    lastSentAbsY = Float.NaN
                    existing.calibrate()
                }
                return
            }

            stopSessionLocked()
            activeGameMode = cfg.gameMode
            activeAbsoluteTracking = cfg.useAbsoluteCursor
            lastUiUpdateNs = 0L
            lastAbsSendNs = 0L
            lastSentAbsX = Float.NaN
            lastSentAbsY = Float.NaN
            activeSession = sensor.startSession(
                sensitivity = cfg.sensitivity,
                invert = cfg.invert,
                gravityCompensated = cfg.gameMode,
                absoluteTracking = cfg.useAbsoluteCursor,
                lastButtonPressNanosProvider = reportSender::getLastButtonPressNanos,
                lastButtonReleaseNanosProvider = reportSender::getLastButtonReleaseNanos,
                onAbsolutePosition = { x, y ->
                    if (useAbsoluteCursor && allowCursorOutput && !appSwitcherController.isActive.value) {
                        val nowNs = System.nanoTime()
                        val changed = lastSentAbsX.isNaN() ||
                            abs(x - lastSentAbsX) >= ABS_MIN_DELTA_NORM ||
                            abs(y - lastSentAbsY) >= ABS_MIN_DELTA_NORM
                        if (changed && nowNs - lastAbsSendNs >= ABS_SEND_INTERVAL_NS) {
                            lastAbsSendNs = nowNs
                            lastSentAbsX = x
                            lastSentAbsY = y
                            macCompanionClient.sendAbsoluteCursor(x, y)
                        }
                    }
                }
            ) { dx, dy, visualX, visualY, yawDeltaRightRad ->
                if (appSwitcherController.isActive.value) {
                    // Steer macOS Cmd+Tab App Switcher with horizontal wrist turn (suppress cursor!)
                    appSwitcherController.onGyroYawDelta(yawDeltaRightRad)
                } else if (!useAbsoluteCursor && allowCursorOutput && (dx != 0 || dy != 0) && reportSender.isReady()) {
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
        activeAbsoluteTracking = false
        lastSentAbsX = Float.NaN
        lastSentAbsY = Float.NaN
        _tilt.value = 0f to 0f
    }

    /** Re-zero gyro bias & filter state without tearing down the hardware sensor. */
    fun calibrate() {
        synchronized(sessionLock) {
            lastSentAbsX = Float.NaN
            lastSentAbsY = Float.NaN
            activeSession?.calibrate()
            _tilt.value = 0f to 0f
        }
    }

    companion object {
        private const val UI_UPDATE_INTERVAL_NS = 16_000_000L // ~60 Hz
        private const val ABS_SEND_INTERVAL_NS = 8_000_000L   // ~125 Hz over local TCP
        private const val ABS_MIN_DELTA_NORM = 0.00015f
    }
}
