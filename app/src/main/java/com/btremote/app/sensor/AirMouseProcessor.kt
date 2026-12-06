package com.btremote.app.sensor

import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Pure-Kotlin LG Magic Remote–style Air Mouse signal processing pipeline.
 *
 * Stages:
 * 1. Auto-adaptive static gyro bias tracking (eliminates temperature drift).
 * 2. Gravity-compensated 3D angular-velocity projection onto world-vertical (yaw)
 *    and horizontal-right (pitch) axes — zero gimbal lock, zero roll coupling.
 * 3. Adaptive 1€ (One-Euro) filtering of yaw & pitch rates (kills 8–12 Hz hand tremor
 *    with near-zero lag on fast flicks).
 * 4. C¹-continuous radial soft dead zone (no hard step jump, no axis sticking).
 * 5. Exact `dt` integration with speed-adaptive pointer curve (rate-independent across 50–400 Hz).
 * 6. Click stabilization (60–90 ms press-down micro-movement damping with instant drag breakout).
 * 7. Sub-pixel fractional residual accumulator (no `.toInt()` truncation loss).
 */
class AirMouseProcessor {

    data class Output(
        var dx: Int = 0,
        var dy: Int = 0,
        var visualX: Float = 0f,
        var visualY: Float = 0f,
        /** Signed world-horizontal yaw step in radians (> 0 = turning right, < 0 = turning left). */
        var yawDeltaRightRad: Float = 0f
    )

    data class AbsoluteOutput(
        var valid: Boolean = false,
        /** Normalized horizontal screen coordinate clamped to [0, 1] (0 = left, 1 = right). */
        var x: Float = 0.5f,
        /** Normalized vertical screen coordinate clamped to [0, 1] (0 = top, 1 = bottom). */
        var y: Float = 0.5f,
        /** Signed unclamped coordinates (for testing/diagnostics). */
        var unclampedX: Float = 0.5f,
        var unclampedY: Float = 0.5f
    )

    // World UP unit vector in device coordinates (default ~30° handheld remote grip)
    private var upX = 0f
    private var upY = 0.5f
    private var upZ = 0.8660254f

    // Cached horizontal right axis (used if device approaches pure ±90° sideways roll)
    private var lastRightX = 1f
    private var lastRightY = 0f
    private var lastRightZ = 0f

    // Learned static gyro bias in device body frame (rad/s)
    var biasX: Float = 0f
        private set
    var biasY: Float = 0f
        private set
    var biasZ: Float = 0f
        private set

    private var hasPrevRaw = false
    private var prevRawX = 0f
    private var prevRawY = 0f
    private var prevRawZ = 0f
    private var stationaryTimeSec = 0f
    private var fastCalibrateRemainingSec = 0f

    private val yawFilter = OneEuroFilter(minCutoff = 2.2f, beta = 0.72f, dCutoff = 1.2f)
    private val pitchFilter = OneEuroFilter(minCutoff = 2.2f, beta = 0.72f, dCutoff = 1.2f)

    private var lastTimestampNs = 0L

    // Sub-pixel fractional accumulators
    private var residualX = 0f
    private var residualY = 0f

    // Click stabilization state
    private var lastSeenPressNanos = 0L
    private var lastSeenReleaseNanos = 0L
    private var stabilizeUntilNanos = 0L
    private var stabilizeIsPress = false
    private var stabilizeMovedCounts = 0f

    // Absolute laser-pointer orientation state (virtual laser beam anchored at Center Mouse)
    private var hasAbsoluteHome = false
    private var recenterAbsolutePending = true
    private var homeRightX = 1f
    private var homeRightY = 0f
    private var homeFwdX = 0f
    private var homeFwdY = 1f
    private var homeLaserDevX = 0f
    private var homeLaserDevY = 1f
    private var homeLaserDevZ = 0f
    private var lastAbsTimestampNs = 0L
    private val absYawFilter = OneEuroFilter(minCutoff = 1.6f, beta = 12.0f, dCutoff = 1.2f)
    private val absPitchFilter = OneEuroFilter(minCutoff = 1.6f, beta = 12.0f, dCutoff = 1.2f)
    private var absFrozenX = 0.5f
    private var absFrozenY = 0.5f
    private var absStabilizing = false

    fun updateGravity(gx: Float, gy: Float, gz: Float) {
        val norm = sqrt(gx * gx + gy * gy + gz * gz)
        if (norm < 1e-3f || !norm.isFinite()) return
        upX = gx / norm
        upY = gy / norm
        upZ = gz / norm
    }

    /** Updates world-UP directly from row 3 of SensorManager.getRotationMatrixFromVector(). */
    fun updateWorldUp(ux: Float, uy: Float, uz: Float) {
        updateGravity(ux, uy, uz)
    }

    fun requestCalibration() {
        yawFilter.reset()
        pitchFilter.reset()
        absYawFilter.reset()
        absPitchFilter.reset()
        recenterAbsolutePending = true
        absStabilizing = false
        residualX = 0f
        residualY = 0f
        stationaryTimeSec = 0f
        fastCalibrateRemainingSec = FAST_CALIBRATE_DURATION_SEC
    }

    fun reset() {
        yawFilter.reset()
        pitchFilter.reset()
        absYawFilter.reset()
        absPitchFilter.reset()
        hasAbsoluteHome = false
        recenterAbsolutePending = true
        lastAbsTimestampNs = 0L
        absStabilizing = false
        lastTimestampNs = 0L
        hasPrevRaw = false
        stationaryTimeSec = 0f
        fastCalibrateRemainingSec = 0f
        residualX = 0f
        residualY = 0f
        stabilizeUntilNanos = 0L
        stabilizeMovedCounts = 0f
    }

    /**
     * Maps a 3x3 row-major device->world rotation matrix (from TYPE_GAME_ROTATION_VECTOR)
     * into normalized absolute screen coordinates [0, 1] x [0, 1] relative to the last
     * Center Mouse orientation.
     *
     * Because orientation is tracked continuously even past screen edges, moving outside
     * the display and returning restores the exact physical center with zero sideways drift.
     */
    fun processAbsoluteOrientation(
        rotMatrix: FloatArray,
        sensorTimestampNs: Long,
        sensitivity: Int,
        invert: Boolean,
        nowSystemNanos: Long = sensorTimestampNs,
        lastButtonPressNanos: Long = 0L,
        lastButtonReleaseNanos: Long = 0L,
        out: AbsoluteOutput = AbsoluteOutput()
    ): AbsoluteOutput {
        out.valid = false
        if (rotMatrix.size < 9) return out
        for (i in 0 until 9) {
            if (!rotMatrix[i].isFinite()) return out
        }

        updateClickStabilization(nowSystemNanos, lastButtonPressNanos, lastButtonReleaseNanos)

        if (!hasAbsoluteHome || recenterAbsolutePending) {
            captureAbsoluteHome(rotMatrix)
            lastAbsTimestampNs = sensorTimestampNs
            absYawFilter.reset()
            absPitchFilter.reset()
            absFrozenX = 0.5f
            absFrozenY = 0.5f
            absStabilizing = false
            out.valid = true
            out.x = 0.5f
            out.y = 0.5f
            out.unclampedX = 0.5f
            out.unclampedY = 0.5f
            return out
        }

        val dtNs = sensorTimestampNs - lastAbsTimestampNs
        if (dtNs <= 0L) return out
        lastAbsTimestampNs = sensorTimestampNs
        val dt = (dtNs * 1e-9f).coerceAtMost(MAX_VALID_DT_SEC)

        // Transform the body-fixed virtual laser beam into current world coordinates: f = R * f_dev
        val fx = rotMatrix[0] * homeLaserDevX + rotMatrix[1] * homeLaserDevY + rotMatrix[2] * homeLaserDevZ
        val fy = rotMatrix[3] * homeLaserDevX + rotMatrix[4] * homeLaserDevY + rotMatrix[5] * homeLaserDevZ
        val fz = rotMatrix[6] * homeLaserDevX + rotMatrix[7] * homeLaserDevY + rotMatrix[8] * homeLaserDevZ

        // Project onto home horizontal-right, horizontal-forward, and world-UP basis
        val cRight = fx * homeRightX + fy * homeRightY
        val cFwd = fx * homeFwdX + fy * homeFwdY
        val cUp = fz

        val rawYawRight = atan2(cRight, cFwd)
        val rawPitchUp = atan2(cUp, hypot(cRight, cFwd))

        val filteredYaw = absYawFilter.filter(rawYawRight, dt)
        val filteredPitch = absPitchFilter.filter(rawPitchUp, dt)

        val dir = if (invert) -1f else 1f
        val halfFovX = computeAbsoluteHalfFovXRad(sensitivity)
        val halfFovY = halfFovX * ABS_VERTICAL_ASPECT_RATIO

        val unclampedX = 0.5f + dir * (filteredYaw / halfFovX)
        val unclampedY = 0.5f - dir * (filteredPitch / halfFovY)
        var x = unclampedX.coerceIn(0f, 1f)
        var y = unclampedY.coerceIn(0f, 1f)

        // Click stabilization: gently hold cursor steady during tap impact unless user drags
        if (nowSystemNanos < stabilizeUntilNanos) {
            if (!absStabilizing) {
                absStabilizing = true
                absFrozenX = x
                absFrozenY = y
            }
            val dist = hypot(x - absFrozenX, y - absFrozenY)
            if (stabilizeIsPress && dist >= ABS_DRAG_BREAKOUT_NORM) {
                stabilizeUntilNanos = 0L
                absStabilizing = false
            } else {
                val damp = if (stabilizeIsPress) PRESS_DAMP_FACTOR else RELEASE_DAMP_FACTOR
                x = absFrozenX + (x - absFrozenX) * damp
                y = absFrozenY + (y - absFrozenY) * damp
            }
        } else {
            absStabilizing = false
            absFrozenX = x
            absFrozenY = y
        }

        out.valid = true
        out.x = x
        out.y = y
        out.unclampedX = unclampedX
        out.unclampedY = unclampedY
        return out
    }

    private fun captureAbsoluteHome(rotMatrix: FloatArray) {
        // Horizontal-right vector in world coordinates from device +X (column 0 of R)
        var rx = rotMatrix[0]
        var ry = rotMatrix[3]
        var rLen = hypot(rx, ry)
        if (rLen < RIGHT_AXIS_MIN_NORM) {
            // Fallback if device was rolled ~90° sideways: use device +Y or default East
            rx = -rotMatrix[4]
            ry = rotMatrix[1]
            rLen = hypot(rx, ry)
        }
        if (rLen > 1e-4f) {
            homeRightX = rx / rLen
            homeRightY = ry / rLen
        } else {
            homeRightX = 1f
            homeRightY = 0f
        }
        // Horizontal-forward = worldUp(0,0,1) x homeRight = (-homeRightY, homeRightX, 0)
        homeFwdX = -homeRightY
        homeFwdY = homeRightX

        // Virtual laser beam in device body coordinates: f_dev = R^T * homeFwd
        homeLaserDevX = rotMatrix[0] * homeFwdX + rotMatrix[3] * homeFwdY
        homeLaserDevY = rotMatrix[1] * homeFwdX + rotMatrix[4] * homeFwdY
        homeLaserDevZ = rotMatrix[2] * homeFwdX + rotMatrix[5] * homeFwdY
        val fLen = sqrt(homeLaserDevX * homeLaserDevX + homeLaserDevY * homeLaserDevY + homeLaserDevZ * homeLaserDevZ)
        if (fLen > 1e-4f) {
            homeLaserDevX /= fLen
            homeLaserDevY /= fLen
            homeLaserDevZ /= fLen
        } else {
            homeLaserDevX = 0f; homeLaserDevY = 1f; homeLaserDevZ = 0f
        }
        hasAbsoluteHome = true
        recenterAbsolutePending = false
    }

    /**
     * Processes one gyroscope sample in device coordinates (rad/s) and writes integer HID deltas
     * and framerate-independent crosshair coordinates into [out].
     */
    fun processGyro(
        rawWx: Float,
        rawWy: Float,
        rawWz: Float,
        sensorTimestampNs: Long,
        sensitivity: Int,
        invert: Boolean,
        gravityCompensated: Boolean,
        nowSystemNanos: Long = sensorTimestampNs,
        lastButtonPressNanos: Long = 0L,
        lastButtonReleaseNanos: Long = 0L,
        out: Output = Output()
    ): Output {
        out.dx = 0
        out.dy = 0
        out.visualX = 0f
        out.visualY = 0f
        out.yawDeltaRightRad = 0f

        if (!rawWx.isFinite() || !rawWy.isFinite() || !rawWz.isFinite()) return out

        if (lastTimestampNs == 0L) {
            lastTimestampNs = sensorTimestampNs
            prevRawX = rawWx; prevRawY = rawWy; prevRawZ = rawWz
            hasPrevRaw = true
            return out
        }

        val dtNs = sensorTimestampNs - lastTimestampNs
        if (dtNs <= 0L) return out
        lastTimestampNs = sensorTimestampNs

        val dt = dtNs * 1e-9f
        if (dt > MAX_VALID_DT_SEC) {
            // Gap after pause/sleep — reset filter history to avoid cursor teleport
            yawFilter.reset()
            pitchFilter.reset()
            residualX = 0f
            residualY = 0f
            prevRawX = rawWx; prevRawY = rawWy; prevRawZ = rawWz
            return out
        }

        // 1. Update click stabilization window if a new press/release occurred
        updateClickStabilization(nowSystemNanos, lastButtonPressNanos, lastButtonReleaseNanos)

        // 2. Auto-adaptive static gyro bias tracking
        updateGyroBias(rawWx, rawWy, rawWz, dt)

        val wx = rawWx - biasX
        val wy = rawWy - biasY
        val wz = rawWz - biasZ

        // 3. Project angular velocity into world-aligned (yaw, pitch) axes
        val rawOmegaYaw: Float
        val rawOmegaPitch: Float
        if (gravityCompensated) {
            // World yaw = angular velocity around world-UP vector (completely roll- & pitch-invariant)
            rawOmegaYaw = wx * upX + wy * upY + wz * upZ

            // Horizontal right axis = device +X projected onto plane perpendicular to world UP
            var rx = 1f - upX * upX
            var ry = -upX * upY
            var rz = -upX * upZ
            val rLen = sqrt(rx * rx + ry * ry + rz * rz)
            if (rLen > RIGHT_AXIS_MIN_NORM) {
                val inv = 1f / rLen
                rx *= inv; ry *= inv; rz *= inv
                lastRightX = rx; lastRightY = ry; lastRightZ = rz
            } else {
                // Near ±90° sideways roll: orthogonalize previous right vector against current UP
                val dot = lastRightX * upX + lastRightY * upY + lastRightZ * upZ
                rx = lastRightX - dot * upX
                ry = lastRightY - dot * upY
                rz = lastRightZ - dot * upZ
                val fallbackLen = sqrt(rx * rx + ry * ry + rz * rz)
                if (fallbackLen > 1e-3f) {
                    val inv = 1f / fallbackLen
                    rx *= inv; ry *= inv; rz *= inv
                    lastRightX = rx; lastRightY = ry; lastRightZ = rz
                } else {
                    rx = 0f; ry = -upZ; rz = upY
                }
            }
            // World pitch = angular velocity around horizontal right axis (zero roll coupling)
            rawOmegaPitch = wx * rx + wy * ry + wz * rz
        } else {
            rawOmegaYaw = wy
            rawOmegaPitch = wx
        }

        // 4. Adaptive 1€ filter (attenuates 8–12 Hz hand tremor, minimal lag on fast flicks)
        val filteredYaw = yawFilter.filter(rawOmegaYaw, dt)
        val filteredPitch = pitchFilter.filter(rawOmegaPitch, dt)

        // Expose raw world-horizontal yaw angle step for gyro gestures (e.g. macOS Cmd+Tab switcher)
        out.yawDeltaRightRad = -filteredYaw * dt

        // 5. C¹-continuous radial soft dead zone
        val mag = hypot(filteredYaw, filteredPitch)
        val effMag = applySoftDeadZone(mag)
        if (effMag <= 0f) {
            if (stationaryTimeSec > RESIDUAL_DECAY_STILL_SEC) {
                residualX = 0f
                residualY = 0f
            }
            return out
        }

        val scale = effMag / mag
        val effYaw = filteredYaw * scale
        val effPitch = filteredPitch * scale

        // 6. Rate-independent pointer acceleration curve (smooth precision at low speed,
        //    high reach on quick wrist flicks — LG Magic Remote / trackpad feel)
        // Turning right gives negative omegaYaw -> positive dx when invert=false
        // Tilting nose up gives positive omegaPitch -> negative dy when invert=false
        val dir = if (invert) 1f else -1f
        val basePixelsPerRad = sensitivity.coerceIn(1, 20) * BASE_COUNTS_PER_RAD_PER_LEVEL
        val accelMultiplier = computePointerAcceleration(effMag)
        val gain = basePixelsPerRad * accelMultiplier

        var dxFloat = dir * effYaw * gain * dt
        var dyFloat = dir * effPitch * gain * dt

        // 7. Click stabilization damping (with smooth breakout into drag)
        if (nowSystemNanos < stabilizeUntilNanos) {
            val stepMag = hypot(dxFloat, dyFloat)
            stabilizeMovedCounts += stepMag
            if (stabilizeIsPress && stabilizeMovedCounts >= DRAG_BREAKOUT_COUNTS) {
                // Intentional drag detected -> immediately release stabilization
                stabilizeUntilNanos = 0L
            } else {
                val damp = if (stabilizeIsPress) PRESS_DAMP_FACTOR else RELEASE_DAMP_FACTOR
                dxFloat *= damp
                dyFloat *= damp
            }
        }

        // 8. Sub-pixel fractional residual accumulator
        residualX += dxFloat
        residualY += dyFloat
        val ix = residualX.toInt()
        val iy = residualY.toInt()
        residualX -= ix
        residualY -= iy

        out.dx = ix
        out.dy = iy
        // Framerate-independent crosshair visual offset
        out.visualX = dir * effYaw * VISUAL_SCALE
        out.visualY = dir * effPitch * VISUAL_SCALE
        return out
    }

    private fun updateClickStabilization(
        nowSystemNanos: Long,
        buttonPressNanos: Long,
        buttonReleaseNanos: Long
    ) {
        if (buttonPressNanos != 0L && buttonPressNanos != lastSeenPressNanos) {
            lastSeenPressNanos = buttonPressNanos
            stabilizeUntilNanos = nowSystemNanos + PRESS_STABILIZE_NS
            stabilizeIsPress = true
            stabilizeMovedCounts = 0f
        } else if (buttonReleaseNanos != 0L && buttonReleaseNanos != lastSeenReleaseNanos) {
            lastSeenReleaseNanos = buttonReleaseNanos
            stabilizeUntilNanos = nowSystemNanos + RELEASE_STABILIZE_NS
            stabilizeIsPress = false
            stabilizeMovedCounts = 0f
        }
    }

    private fun updateGyroBias(rawWx: Float, rawWy: Float, rawWz: Float, dt: Float) {
        val dx = rawWx - prevRawX
        val dy = rawWy - prevRawY
        val dz = rawWz - prevRawZ
        prevRawX = rawWx; prevRawY = rawWy; prevRawZ = rawWz

        val speed = sqrt(
            (rawWx - biasX) * (rawWx - biasX) +
                (rawWy - biasY) * (rawWy - biasY) +
                (rawWz - biasZ) * (rawWz - biasZ)
        )
        val rawSpeed = sqrt(rawWx * rawWx + rawWy * rawWy + rawWz * rawWz)
        val accel = if (hasPrevRaw && dt > 1e-5f) sqrt(dx * dx + dy * dy + dz * dz) / dt else 0f
        hasPrevRaw = true

        if (fastCalibrateRemainingSec > 0f) {
            fastCalibrateRemainingSec = (fastCalibrateRemainingSec - dt).coerceAtLeast(0f)
            if (rawSpeed < FAST_CAL_MAX_RAW_RAD_S && accel < STATIONARY_ACCEL_RAD_S2) {
                val alpha = (dt / (FAST_BIAS_TAU_SEC + dt)).coerceIn(0f, 1f)
                biasX += alpha * (rawWx - biasX)
                biasY += alpha * (rawWy - biasY)
                biasZ += alpha * (rawWz - biasZ)
            }
            return
        }

        if (speed < STATIONARY_SPEED_RAD_S && accel < STATIONARY_ACCEL_RAD_S2) {
            stationaryTimeSec += dt
            if (stationaryTimeSec >= STATIONARY_MIN_HOLD_SEC) {
                val alpha = (dt / (BIAS_TRACK_TAU_SEC + dt)).coerceIn(0f, 1f)
                biasX += alpha * (rawWx - biasX)
                biasY += alpha * (rawWy - biasY)
                biasZ += alpha * (rawWz - biasZ)
            }
        } else {
            stationaryTimeSec = 0f
        }
    }

    companion object {
        private const val MAX_VALID_DT_SEC = 0.1f
        private const val RIGHT_AXIS_MIN_NORM = 0.15f

        // Soft continuous radial dead zone (rad/s) — narrow & transparent so micro-aim feels nimble
        internal const val INNER_DEAD_ZONE_RAD_S = 0.012f
        internal const val KNEE_DEAD_ZONE_RAD_S = 0.052f

        // Gain & smooth S-curve pointer acceleration:
        // - Slow micro-aim (< 0.35 rad/s): ~0.88x..1.00x (steady, nimble precision)
        // - Normal sweep (0.35..1.6 rad/s): smooth ramp up to ~1.75x
        // - Fast wrist flick (1.6..4.5 rad/s): up to ~2.85x (effortless cross-TV travel)
        private const val BASE_COUNTS_PER_RAD_PER_LEVEL = 135f
        private const val PRECISION_BASE_GAIN = 0.88f
        private const val ACCEL_LOW_KNEE_RAD_S = 0.25f
        private const val ACCEL_HIGH_CAP_RAD_S = 4.2f
        private const val ACCEL_LINEAR_GAIN = 0.34f
        private const val ACCEL_BOOST_MAX = 0.72f

        // Bias auto-tracking thresholds
        private const val STATIONARY_SPEED_RAD_S = 0.045f
        private const val STATIONARY_ACCEL_RAD_S2 = 1.2f
        private const val STATIONARY_MIN_HOLD_SEC = 0.25f
        private const val BIAS_TRACK_TAU_SEC = 0.8f
        private const val FAST_CALIBRATE_DURATION_SEC = 0.2f
        private const val FAST_CAL_MAX_RAW_RAD_S = 0.25f
        private const val FAST_BIAS_TAU_SEC = 0.04f
        private const val RESIDUAL_DECAY_STILL_SEC = 0.30f

        // Click stabilization windows (60–90 ms press damping + instant drag breakout)
        internal const val PRESS_STABILIZE_NS = 80_000_000L
        internal const val RELEASE_STABILIZE_NS = 45_000_000L
        internal const val DRAG_BREAKOUT_COUNTS = 14f
        internal const val PRESS_DAMP_FACTOR = 0.15f
        internal const val RELEASE_DAMP_FACTOR = 0.20f

        private const val VISUAL_SCALE = 18f

        // Absolute laser-pointer mode constants
        private const val ABS_VERTICAL_ASPECT_RATIO = 0.625f // 16:10 display aspect ratio
        private const val ABS_DRAG_BREAKOUT_NORM = 0.015f

        /**
         * Maps sensitivity (1..20) to horizontal half-FOV in radians for absolute laser-pointer mode.
         * Default sensitivity 8 -> ~19.2° half-FOV (~38.4° full left-to-right sweep).
         */
        fun computeAbsoluteHalfFovXRad(sensitivity: Int): Float {
            val s = sensitivity.coerceIn(1, 20)
            val halfDeg = (192.0 / (s + 2.0)).coerceIn(8.0, 65.0)
            return Math.toRadians(halfDeg).toFloat()
        }

        /**
         * Smooth velocity-adaptive pointer acceleration multiplier:
         * - Gentle precision gain near 0 rad/s (never sluggish or sticky)
         * - Smoothstep S-curve boost on deliberate fast wrist flicks
         */
        fun computePointerAcceleration(speedRadPerSec: Float): Float {
            val s = min(speedRadPerSec.coerceAtLeast(0f), ACCEL_HIGH_CAP_RAD_S)
            val norm = ((s - ACCEL_LOW_KNEE_RAD_S) / (ACCEL_HIGH_CAP_RAD_S - ACCEL_LOW_KNEE_RAD_S))
                .coerceIn(0f, 1f)
            val smoothstep = norm * norm * (3f - 2f * norm)
            return PRECISION_BASE_GAIN + ACCEL_LINEAR_GAIN * s + ACCEL_BOOST_MAX * smoothstep
        }

        /**
         * C¹-continuous radial soft dead zone:
         * - 0 for mag <= inner
         * - smooth quadratic knee for inner < mag < knee (value & derivative continuous at both ends)
         * - linear slope 1 for mag >= knee
         */
        fun applySoftDeadZone(mag: Float): Float {
            if (mag <= INNER_DEAD_ZONE_RAD_S) return 0f
            val span = KNEE_DEAD_ZONE_RAD_S - INNER_DEAD_ZONE_RAD_S
            if (mag < KNEE_DEAD_ZONE_RAD_S) {
                val t = (mag - INNER_DEAD_ZONE_RAD_S) / span
                return 0.5f * span * t * t
            }
            return mag - 0.5f * (INNER_DEAD_ZONE_RAD_S + KNEE_DEAD_ZONE_RAD_S)
        }
    }
}
