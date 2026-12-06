package com.btremote.app.bluetooth

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Controls macOS `Cmd+Tab` App Switcher via Volume-Down + Gyro horizontal yaw (or touch swipe).
 *
 * Interaction modes:
 * 1. **Single press Volume-Down (<240 ms):** Immediately opens `Cmd+Tab`, then releases `Cmd`
 *    after a short double-press window (260 ms) -> switches cleanly to the last used app.
 * 2. **Press-and-hold Volume-Down (>=240 ms):** Keeps `Cmd` held while button is held. Turn wrist
 *    left/right to step through apps (`Shift+Tab` / `Tab`) with haptic detents. Release Volume-Down
 *    to confirm and release `Cmd`.
 * 3. **Double-press Volume-Down (2nd press within 260 ms):** Latches `Cmd` open hands-free so you
 *    can tilt the phone (or swipe Air surface) to pick an app, then press Volume-Down/Up or tap
 *    the Air surface to confirm and release `Cmd`.
 */
@Singleton
class AppSwitcherController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val reportSender: HidReportSender
) {
    private enum class Mode {
        IDLE,
        HOLD_PENDING,       // 1st Vol-Down currently held (< 240 ms)
        WAIT_DOUBLE_PRESS,  // 1st Vol-Down released quickly; waiting 260 ms for possible 2nd press
        ACTIVE_HOLD,        // Held >= 240 ms; gyro steers until Vol-Down released
        ACTIVE_LATCHED      // Double-pressed; gyro/touch steers until tap/Vol press/timeout
    }

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val lock = Any()
    private val yawStepper = AppSwitcherYawStepper()

    private var mode: Mode = Mode.IDLE
    private var holdTimerJob: Job? = null
    private var doublePressTimerJob: Job? = null
    private var safetyTimeoutJob: Job? = null

    private val _isActive = MutableStateFlow(false)
    /** True while interactive gyro/touch selection mode (HOLD or LATCHED) is open. */
    val isActive: StateFlow<Boolean> = _isActive.asStateFlow()

    /** True whenever `Cmd` (Left GUI) is currently held on the host (including brief double-press window). */
    val isCmdHeld: Boolean
        get() = synchronized(lock) { mode != Mode.IDLE }

    fun onVolumeDownPress() {
        if (!reportSender.isReady()) return
        synchronized(lock) {
            when (mode) {
                Mode.IDLE -> {
                    mode = Mode.HOLD_PENDING
                    yawStepper.reset()
                    sendCmdDownAndTab()
                    scheduleSafetyTimeoutLocked()
                    holdTimerJob?.cancel()
                    holdTimerJob = scope.launch {
                        delay(HOLD_ACTIVATE_MS)
                        synchronized(lock) {
                            if (mode == Mode.HOLD_PENDING) {
                                mode = Mode.ACTIVE_HOLD
                                _isActive.value = true
                                yawStepper.reset()
                                vibrateDetent(strong = true)
                            }
                        }
                    }
                }

                Mode.WAIT_DOUBLE_PRESS -> {
                    // 2nd press within window -> latch open hands-free!
                    doublePressTimerJob?.cancel()
                    doublePressTimerJob = null
                    mode = Mode.ACTIVE_LATCHED
                    _isActive.value = true
                    yawStepper.reset()
                    sendTabStep(reverse = false)
                    vibrateDetent(strong = true)
                    scheduleSafetyTimeoutLocked()
                }

                Mode.ACTIVE_LATCHED -> {
                    // Confirm selection and release Cmd
                    confirmAndCloseLocked()
                }

                Mode.HOLD_PENDING, Mode.ACTIVE_HOLD -> Unit
            }
        }
    }

    fun onVolumeDownRelease() {
        synchronized(lock) {
            holdTimerJob?.cancel()
            holdTimerJob = null

            when (mode) {
                Mode.HOLD_PENDING -> {
                    // Quick release: hold Cmd briefly in case user double-presses
                    mode = Mode.WAIT_DOUBLE_PRESS
                    doublePressTimerJob?.cancel()
                    doublePressTimerJob = scope.launch {
                        delay(DOUBLE_PRESS_WINDOW_MS)
                        synchronized(lock) {
                            if (mode == Mode.WAIT_DOUBLE_PRESS) {
                                confirmAndCloseLocked()
                            }
                        }
                    }
                }

                Mode.ACTIVE_HOLD -> {
                    // Release after hold-to-select confirms the highlighted app!
                    confirmAndCloseLocked()
                }

                Mode.ACTIVE_LATCHED, Mode.WAIT_DOUBLE_PRESS, Mode.IDLE -> Unit
            }
        }
    }

    /** Called by AirMouseController with signed horizontal yaw delta in radians (>0 right, <0 left). */
    fun onGyroYawDelta(deltaRightRad: Float, nowNs: Long = System.nanoTime()) {
        val active = synchronized(lock) { mode == Mode.ACTIVE_HOLD || mode == Mode.ACTIVE_LATCHED }
        if (!active) return

        val step = synchronized(lock) { yawStepper.onYawDeltaRad(deltaRightRad, nowNs) }
        when (step) {
            AppSwitcherYawStepper.Step.NEXT -> {
                sendTabStep(reverse = false)
                vibrateDetent(strong = false)
                synchronized(lock) { scheduleSafetyTimeoutLocked() }
            }
            AppSwitcherYawStepper.Step.PREV -> {
                sendTabStep(reverse = true)
                vibrateDetent(strong = false)
                synchronized(lock) { scheduleSafetyTimeoutLocked() }
            }
            AppSwitcherYawStepper.Step.NONE -> Unit
        }
    }

    /** Optional touch swipe step while switcher is latched open. */
    fun stepByTouch(next: Boolean) {
        val active = synchronized(lock) { mode == Mode.ACTIVE_HOLD || mode == Mode.ACTIVE_LATCHED }
        if (!active) return
        sendTabStep(reverse = !next)
        vibrateDetent(strong = false)
        synchronized(lock) { scheduleSafetyTimeoutLocked() }
    }

    /** Confirms current highlighted app and releases Cmd (e.g., on Air surface tap or Vol-Up). */
    fun confirmAndClose() {
        synchronized(lock) {
            if (mode != Mode.IDLE) {
                confirmAndCloseLocked()
            }
        }
    }

    /** Force-releases Cmd on pause, focus loss, or disconnect so modifier never sticks. */
    fun cancel() {
        synchronized(lock) {
            if (mode != Mode.IDLE) {
                confirmAndCloseLocked()
            }
        }
    }

    private fun confirmAndCloseLocked() {
        holdTimerJob?.cancel(); holdTimerJob = null
        doublePressTimerJob?.cancel(); doublePressTimerJob = null
        safetyTimeoutJob?.cancel(); safetyTimeoutJob = null
        mode = Mode.IDLE
        _isActive.value = false
        yawStepper.reset()
        scope.launch {
            reportSender.keyUp(HidKeyCode.NONE, MODIFIER_LEFT_GUI)
        }
    }

    private fun scheduleSafetyTimeoutLocked() {
        safetyTimeoutJob?.cancel()
        safetyTimeoutJob = scope.launch {
            delay(SAFETY_TIMEOUT_MS)
            synchronized(lock) {
                if (mode != Mode.IDLE) {
                    confirmAndCloseLocked()
                }
            }
        }
    }

    private fun sendCmdDownAndTab() {
        scope.launch {
            reportSender.keyDown(HidKeyCode.TAB, MODIFIER_LEFT_GUI)
            delay(15L)
            // Release TAB key only — keep MODIFIER_LEFT_GUI (Cmd) held!
            reportSender.keyUp(HidKeyCode.TAB, modifierMask = 0)
        }
    }

    private fun sendTabStep(reverse: Boolean) {
        scope.launch {
            val shiftMask = if (reverse) MODIFIER_LEFT_SHIFT else 0
            reportSender.keyDown(HidKeyCode.TAB, shiftMask)
            delay(15L)
            reportSender.keyUp(HidKeyCode.TAB, shiftMask)
        }
    }

    private fun vibrateDetent(strong: Boolean) {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return
            if (!vibrator.hasVibrator()) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val effect = VibrationEffect.createPredefined(
                    if (strong) VibrationEffect.EFFECT_CLICK else VibrationEffect.EFFECT_TICK
                )
                vibrator.vibrate(effect)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(
                    VibrationEffect.createOneShot(if (strong) 18L else 8L, VibrationEffect.DEFAULT_AMPLITUDE)
                )
            }
        }
    }

    companion object {
        private const val HOLD_ACTIVATE_MS = 240L
        private const val DOUBLE_PRESS_WINDOW_MS = 260L
        private const val SAFETY_TIMEOUT_MS = 12_000L
    }
}
