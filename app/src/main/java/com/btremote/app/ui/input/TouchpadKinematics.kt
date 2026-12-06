package com.btremote.app.ui.input

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sign

/**
 * Pure-Kotlin dp-normalized touchpad pointer acceleration curve with sub-pixel accumulator.
 *
 * Ensures consistent pointer feel across screen densities (e.g., Pixel 10 Pro XL ~3.2x density
 * vs 2.0x devices): fine precision at low finger speed, comfortable single-swipe sweep across
 * a TV display at high finger speed.
 */
class TouchpadPointerTracker {
    private var smoothedSpeedDpPerSec = 0f
    private var residualX = 0f
    private var residualY = 0f

    fun reset() {
        smoothedSpeedDpPerSec = 0f
        residualX = 0f
        residualY = 0f
    }

    /**
     * Converts a density-independent touch delta ([dxDp], [dyDp]) over [dtSeconds] into integer
     * HID mouse counts.
     */
    fun processDeltaDp(
        dxDp: Float,
        dyDp: Float,
        dtSeconds: Float,
        pointerSpeed: Int
    ): Pair<Int, Int> {
        if (dxDp == 0f && dyDp == 0f) return 0 to 0

        val clampedDt = dtSeconds.coerceIn(0.002f, 0.08f)
        val distDp = hypot(dxDp, dyDp)
        val instantSpeed = distDp / clampedDt
        smoothedSpeedDpPerSec = if (smoothedSpeedDpPerSec == 0f) {
            instantSpeed
        } else {
            SPEED_EMA_ALPHA * instantSpeed + (1f - SPEED_EMA_ALPHA) * smoothedSpeedDpPerSec
        }

        val accel = computeAcceleration(smoothedSpeedDpPerSec)
        val baseCountsPerDp = pointerSpeed.coerceIn(1, 20) * BASE_COUNTS_PER_DP_PER_LEVEL
        val scale = baseCountsPerDp * accel

        residualX += dxDp * scale
        residualY += dyDp * scale

        val ix = residualX.toInt()
        val iy = residualY.toInt()
        residualX -= ix
        residualY -= iy
        return ix to iy
    }

    companion object {
        private const val SPEED_EMA_ALPHA = 0.45f
        private const val BASE_COUNTS_PER_DP_PER_LEVEL = 0.28f
        private const val SLOW_SPEED_DP_S = 35f
        private const val FAST_SPEED_SPAN_DP_S = 415f
        private const val MIN_ACCEL = 0.80f
        private const val ACCEL_RANGE = 1.80f

        fun computeAcceleration(speedDpPerSec: Float): Float {
            if (speedDpPerSec <= SLOW_SPEED_DP_S) return MIN_ACCEL
            val t = ((speedDpPerSec - SLOW_SPEED_DP_S) / FAST_SPEED_SPAN_DP_S).coerceIn(0f, 1f)
            return MIN_ACCEL + ACCEL_RANGE * t.pow(0.85f)
        }
    }
}

/**
 * Locks two-finger scroll to either vertical or horizontal axis early in the gesture so
 * vertical scrolling never triggers accidental sideways page-back gestures on macOS.
 */
class TwoFingerAxisLock {
    enum class Axis { UNLOCKED, VERTICAL, HORIZONTAL }

    var lockedAxis: Axis = Axis.UNLOCKED
        private set

    private var accumAbsX = 0f
    private var accumAbsY = 0f

    fun reset() {
        lockedAxis = Axis.UNLOCKED
        accumAbsX = 0f
        accumAbsY = 0f
    }

    /** Filters a two-finger delta in dp according to the locked axis. */
    fun filterDeltaDp(dxDp: Float, dyDp: Float): Pair<Float, Float> {
        if (lockedAxis == Axis.UNLOCKED) {
            accumAbsX += abs(dxDp)
            accumAbsY += abs(dyDp)
            val travel = hypot(accumAbsX, accumAbsY)
            if (travel >= LOCK_THRESHOLD_DP) {
                lockedAxis = when {
                    accumAbsY >= accumAbsX * AXIS_DOMINANCE_RATIO -> Axis.VERTICAL
                    accumAbsX >= accumAbsY * AXIS_DOMINANCE_RATIO -> Axis.HORIZONTAL
                    travel >= FALLBACK_LOCK_DP ->
                        if (accumAbsY >= accumAbsX) Axis.VERTICAL else Axis.HORIZONTAL
                    else -> Axis.UNLOCKED
                }
            }
        }

        return when (lockedAxis) {
            Axis.VERTICAL -> 0f to dyDp
            Axis.HORIZONTAL -> dxDp to 0f
            Axis.UNLOCKED -> {
                // Before lock completes, suppress minor cross-axis jitter
                if (abs(dyDp) >= abs(dxDp)) 0f to dyDp else dxDp to 0f
            }
        }
    }

    companion object {
        internal const val LOCK_THRESHOLD_DP = 6f
        internal const val FALLBACK_LOCK_DP = 10f
        private const val AXIS_DOMINANCE_RATIO = 1.25f
    }
}

/**
 * macOS-tuned smooth scroll engine with density-independent scaling, zero dead-start pre-charge,
 * HID Resolution Multiplier (1x standard / 12x hi-res) support, anti-burst pacing, and
 * exponential trackpad-like momentum/inertia decay on finger lift.
 */
class SmoothScrollAxisEngine {
    private var pendingTicks = 0f
    private var velocityTicksPerSec = 0f
    private var isDragging = false
    private var isFlinging = false
    private var hasReceivedFirstDelta = false
    private var activeMultiplier = 1
    private var lastMoveTimeSec = -1.0
    private var timeSinceLastEmitSec = 1.0f

    val isActive: Boolean get() = isDragging || isFlinging || abs(pendingTicks) >= 1f

    /** Call immediately on finger down to catch and stop any active inertia glide. */
    fun onTouchDown(nowSec: Double, resolutionMultiplier: Int = 1) {
        isDragging = true
        isFlinging = false
        hasReceivedFirstDelta = false
        activeMultiplier = resolutionMultiplier.coerceAtLeast(1)
        velocityTicksPerSec = 0f
        pendingTicks = 0f
        lastMoveTimeSec = nowSec
        // Ready to emit the very first tick with zero artificial delay
        timeSinceLastEmitSec = 1.0f
    }

    /**
     * Feeds a signed scroll delta in dp (already oriented to desired HID wheel sign).
     * Positive delta produces positive HID scroll ticks.
     */
    fun onScrollDeltaDp(
        signedDeltaDp: Float,
        scrollSpeed: Int,
        dtSec: Float,
        nowSec: Double,
        resolutionMultiplier: Int = activeMultiplier
    ) {
        if (!isDragging || signedDeltaDp == 0f) return
        val mult = resolutionMultiplier.coerceAtLeast(1)
        activeMultiplier = mult
        val ticksPerDp = scrollSpeed.coerceIn(1, 10) * TICKS_PER_DP_PER_LEVEL * mult
        val deltaTicks = signedDeltaDp * ticksPerDp

        // Pre-charge fractional accumulator on the very first movement so the screen reacts
        // immediately instead of waiting ~11+ dp for the first integer tick.
        if (!hasReceivedFirstDelta) {
            hasReceivedFirstDelta = true
            val precharge = if (mult > 1) INITIAL_PRECHARGE_HIRES else INITIAL_PRECHARGE_STANDARD
            pendingTicks += sign(deltaTicks) * precharge
        }

        // Reverse direction cancels opposing backlog immediately for crisp response
        if (pendingTicks != 0f && sign(deltaTicks) != sign(pendingTicks)) {
            pendingTicks = sign(deltaTicks) * (if (mult > 1) INITIAL_PRECHARGE_HIRES else INITIAL_PRECHARGE_STANDARD)
            velocityTicksPerSec = 0f
        }
        pendingTicks += deltaTicks

        val safeDt = dtSec.coerceIn(0.004f, 0.08f)
        val maxVel = MAX_VELOCITY_TICKS_S * mult
        val instantVel = (deltaTicks / safeDt).coerceIn(-maxVel, maxVel)
        velocityTicksPerSec = if (velocityTicksPerSec == 0f) {
            instantVel
        } else {
            VEL_EMA_ALPHA * instantVel + (1f - VEL_EMA_ALPHA) * velocityTicksPerSec
        }
        lastMoveTimeSec = nowSec
    }

    /** Call when fingers lift. Engages exponential inertia if lifted while moving. */
    fun onTouchUp(nowSec: Double) {
        isDragging = false
        val pauseSinceLastMove = if (lastMoveTimeSec >= 0.0) (nowSec - lastMoveTimeSec) else 1.0
        val minFlingVel = MIN_FLING_VELOCITY_TICKS_S * activeMultiplier
        if (pauseSinceLastMove <= PAUSE_CANCEL_FLING_SEC && abs(velocityTicksPerSec) >= minFlingVel) {
            isFlinging = true
        } else {
            velocityTicksPerSec = 0f
            isFlinging = false
        }
    }

    /** Cancels all pending ticks and inertia immediately. */
    fun cancel() {
        isDragging = false
        isFlinging = false
        hasReceivedFirstDelta = false
        velocityTicksPerSec = 0f
        pendingTicks = 0f
    }

    /**
     * Advances pacing timer and (if flinging) exponential momentum decay by [dtSec].
     * Returns the integer HID wheel delta to send right now.
     */
    fun step(dtSec: Float): Int {
        if (dtSec < 0f) return 0
        timeSinceLastEmitSec += dtSec
        val mult = activeMultiplier

        if (isFlinging && dtSec > 0f) {
            val decay = exp((-dtSec / INERTIA_TAU_SEC).toDouble()).toFloat()
            val nextVelocity = velocityTicksPerSec * decay
            pendingTicks += 0.5f * (velocityTicksPerSec + nextVelocity) * dtSec
            velocityTicksPerSec = nextVelocity
            if (abs(velocityTicksPerSec) < STOP_VELOCITY_TICKS_S * mult) {
                velocityTicksPerSec = 0f
                isFlinging = false
            }
        }

        val absPending = abs(pendingTicks)
        if (absPending < 1f) return 0

        if (mult > 1) {
            // Hi-Res mode (e.g. 12x): stream smooth micro-steps at full 133 Hz cadence
            if (timeSinceLastEmitSec < MIN_HIRES_INTERVAL_SEC) return 0
            val maxPerPacket = mult.coerceAtMost(24)
            val count = absPending.toInt().coerceIn(1, maxPerPacket)
            val emitted = if (pendingTicks > 0f) count else -count
            pendingTicks -= emitted
            timeSinceLastEmitSec = 0f
            return emitted
        }

        // Standard 1x mode: pace ticks evenly so macOS doesn't trigger jagged acceleration bursts
        val minInterval = when {
            absPending >= 4.5f -> MIN_FAST_INTERVAL_SEC
            absPending >= 2.2f -> MIN_MEDIUM_INTERVAL_SEC
            else -> MIN_NORMAL_INTERVAL_SEC
        }
        if (timeSinceLastEmitSec < minInterval) return 0

        val emitCount = if (absPending >= BURST_ALLOW_TWO_THRESHOLD) 2 else 1
        val emitted = if (pendingTicks > 0f) emitCount else -emitCount
        pendingTicks -= emitted
        timeSinceLastEmitSec = 0f
        return emitted
    }

    companion object {
        // At default scrollSpeed = 5: 0.12 standard notches/dp (~8.3 dp/notch) or 1.44 hi-res micro-steps/dp
        internal const val TICKS_PER_DP_PER_LEVEL = 0.024f
        internal const val INITIAL_PRECHARGE_STANDARD = 0.72f
        internal const val INITIAL_PRECHARGE_HIRES = 0.85f
        private const val VEL_EMA_ALPHA = 0.35f
        private const val MAX_VELOCITY_TICKS_S = 85f
        internal const val MIN_FLING_VELOCITY_TICKS_S = 4.0f
        internal const val STOP_VELOCITY_TICKS_S = 1.2f
        private const val PAUSE_CANCEL_FLING_SEC = 0.09
        private const val INERTIA_TAU_SEC = 0.26f

        private const val MIN_NORMAL_INTERVAL_SEC = 0.012f   // ~83 Hz responsive paced ticks
        private const val MIN_MEDIUM_INTERVAL_SEC = 0.009f   // ~110 Hz brisk scroll
        private const val MIN_FAST_INTERVAL_SEC = 0.0075f    // ~133 Hz fast flick
        private const val MIN_HIRES_INTERVAL_SEC = 0.0075f   // ~133 Hz hi-res micro-step stream
        private const val BURST_ALLOW_TWO_THRESHOLD = 7f
    }
}
