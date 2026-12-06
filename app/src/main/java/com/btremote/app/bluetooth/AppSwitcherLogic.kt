package com.btremote.app.bluetooth

import kotlin.math.abs

/**
 * Pure-Kotlin velocity-adaptive gyro yaw detent stepper for the macOS Cmd+Tab App Switcher.
 *
 * Mirrors the intuitive pointer acceleration curve of the Air Mouse:
 * - Slow, deliberate wrist turns step cleanly one app at a time (~5° per detent, 95 ms debounce)
 *   for effortless precision.
 * - Quick wrist flicks smoothly scale up gain (up to ~2.35×) and shorten debounce (down to 40 ms)
 *   so you can breeze across 4–6 open apps without twisting your wrist far.
 */
class AppSwitcherYawStepper(
    private val stepThresholdRad: Float = DEFAULT_STEP_THRESHOLD_RAD,
    private val minCooldownNs: Long = DEFAULT_MIN_COOLDOWN_NS,
    private val maxCooldownNs: Long = DEFAULT_MAX_COOLDOWN_NS,
    private val velocityAccelEnabled: Boolean = true
) {
    /** Secondary constructor keeping compatibility with fixed-cooldown unit tests. */
    constructor(
        stepThresholdRad: Float,
        cooldownNs: Long
    ) : this(
        stepThresholdRad = stepThresholdRad,
        minCooldownNs = cooldownNs,
        maxCooldownNs = cooldownNs,
        velocityAccelEnabled = false
    )

    enum class Step { NONE, NEXT, PREV }

    private var yawAccumRad: Float = 0f
    private var lastStepNs: Long = 0L
    private var lastEventNs: Long = 0L
    private var smoothedSpeedRadS: Float = 0f

    fun reset() {
        yawAccumRad = 0f
        lastStepNs = 0L
        lastEventNs = 0L
        smoothedSpeedRadS = 0f
    }

    /**
     * Feeds a signed horizontal yaw angle delta in radians (`> 0` = turning right -> NEXT,
     * `< 0` = turning left -> PREV).
     */
    fun onYawDeltaRad(deltaRightRad: Float, nowNs: Long): Step {
        if (!deltaRightRad.isFinite() || deltaRightRad == 0f) return Step.NONE

        // Track smoothed angular speed (rad/s) for velocity-adaptive acceleration
        if (lastEventNs != 0L && nowNs > lastEventNs) {
            val dtSec = ((nowNs - lastEventNs) * 1e-9f).coerceIn(0.002f, 0.1f)
            val instSpeed = (abs(deltaRightRad) / dtSec).coerceAtMost(MAX_SPEED_RAD_S)
            smoothedSpeedRadS = 0.35f * instSpeed + 0.65f * smoothedSpeedRadS
        }
        lastEventNs = nowNs

        val accelFactor = if (velocityAccelEnabled) {
            computeSpeedFactor(smoothedSpeedRadS)
        } else {
            1f
        }
        val effectiveCooldownNs = if (velocityAccelEnabled) {
            val t = ((smoothedSpeedRadS - ACCEL_LOW_RAD_S) / (ACCEL_HIGH_RAD_S - ACCEL_LOW_RAD_S))
                .coerceIn(0f, 1f)
            (maxCooldownNs - ((maxCooldownNs - minCooldownNs) * t).toLong())
                .coerceIn(minCooldownNs, maxCooldownNs)
        } else {
            maxCooldownNs
        }

        // If user reverses direction cleanly, don't fight stale opposite accumulation
        if ((yawAccumRad > 0f && deltaRightRad < 0f) || (yawAccumRad < 0f && deltaRightRad > 0f)) {
            yawAccumRad *= 0.35f
        }

        val scaledDelta = deltaRightRad * accelFactor
        if (lastStepNs != 0L && (nowNs - lastStepNs) < effectiveCooldownNs) {
            // During debounce window: preserve fast wrist travel up to one queued detent so rapid
            // flicks breeze across multiple apps instead of dropping motion, while fixed-debounce
            // test mode ignores events strictly during cooldown.
            if (velocityAccelEnabled) {
                val cap = stepThresholdRad * 1.15f
                yawAccumRad = (yawAccumRad + scaledDelta).coerceIn(-cap, cap)
            }
            return Step.NONE
        }

        yawAccumRad += scaledDelta
        return when {
            yawAccumRad >= stepThresholdRad -> {
                yawAccumRad = (yawAccumRad - stepThresholdRad).coerceIn(0f, stepThresholdRad * 0.5f)
                lastStepNs = nowNs
                Step.NEXT
            }
            yawAccumRad <= -stepThresholdRad -> {
                yawAccumRad = (yawAccumRad + stepThresholdRad).coerceIn(-stepThresholdRad * 0.5f, 0f)
                lastStepNs = nowNs
                Step.PREV
            }
            else -> Step.NONE
        }
    }

    private fun computeSpeedFactor(speedRadS: Float): Float {
        val t = ((speedRadS - ACCEL_LOW_RAD_S) / (ACCEL_HIGH_RAD_S - ACCEL_LOW_RAD_S))
            .coerceIn(0f, 1f)
        val smoothstep = t * t * (3f - 2f * t)
        return 1f + (MAX_ACCEL_MULTIPLIER - 1f) * smoothstep
    }

    companion object {
        // ~5.0 degrees per app icon at slow speed; drops to ~1.9 degrees on quick wrist flicks
        const val DEFAULT_STEP_THRESHOLD_RAD = 0.088f
        const val DEFAULT_MIN_COOLDOWN_NS = 24_000_000L   // 24 ms on fast flicks
        const val DEFAULT_MAX_COOLDOWN_NS = 95_000_000L   // 95 ms on slow precise turns
        private const val ACCEL_LOW_RAD_S = 0.35f
        private const val ACCEL_HIGH_RAD_S = 2.00f
        private const val MAX_SPEED_RAD_S = 6.0f
        private const val MAX_ACCEL_MULTIPLIER = 2.60f
    }
}
