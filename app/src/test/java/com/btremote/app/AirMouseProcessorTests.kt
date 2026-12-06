package com.btremote.app

import com.btremote.app.sensor.AirMouseProcessor
import com.btremote.app.sensor.OneEuroFilter
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AirMouseProcessorTests {

    @Test
    fun oneEuroFilterAttenuates10HzTremorAndTracksFastStep() {
        val filter = OneEuroFilter(minCutoff = 1.6f, beta = 0.45f, dCutoff = 1.0f)
        val dt = 1f / 400f
        var maxTremorOut = 0f
        // 10 Hz hand tremor with amplitude 0.08 rad/s
        for (i in 0 until 400) {
            val t = i * dt
            val tremor = 0.08f * sin(2.0 * PI * 10.0 * t).toFloat()
            val out = filter.filter(tremor, dt)
            if (i >= 100) {
                maxTremorOut = maxOf(maxTremorOut, abs(out))
            }
        }
        assertTrue("Expected 10Hz tremor attenuated below 0.03, got $maxTremorOut", maxTremorOut < 0.03f)

        // Now apply a fast 2.0 rad/s flick — filter should reach >90% within 40 ms
        var flickOut = 0f
        for (i in 0 until 16) { // 16 * 2.5ms = 40ms
            flickOut = filter.filter(2.0f, dt)
        }
        assertTrue("Expected fast flick response > 1.75 within 40ms, got $flickOut", flickOut > 1.75f)
    }

    @Test
    fun gravityCompensatedProjectionMatchesAcrossFlatAndUprightOrientations() {
        fun integrateTurnRight(gx: Float, gy: Float, gz: Float, wx: Float, wy: Float, wz: Float): Pair<Int, Int> {
            val p = AirMouseProcessor()
            p.updateGravity(gx, gy, gz)
            var sumX = 0
            var sumY = 0
            val dtNs = 2_500_000L // 400 Hz
            val out = AirMouseProcessor.Output()
            for (i in 0..200) {
                p.processGyro(
                    rawWx = wx, rawWy = wy, rawWz = wz,
                    sensorTimestampNs = 1_000_000_000L + i * dtNs,
                    sensitivity = 8,
                    invert = false,
                    gravityCompensated = true,
                    out = out
                )
                sumX += out.dx
                sumY += out.dy
            }
            return sumX to sumY
        }

        // Flat remote (screen up): turning right = negative wz
        val (flatDx, flatDy) = integrateTurnRight(0f, 0f, 9.81f, 0f, 0f, -1.0f)
        // Tilted 45° remote grip: turning right = equal -wy and -wz
        val c45 = 0.70710677f
        val (tiltedDx, tiltedDy) = integrateTurnRight(0f, 9.81f * c45, 9.81f * c45, 0f, -c45, -c45)
        // Upright phone: turning right = negative wy
        val (upDx, upDy) = integrateTurnRight(0f, 9.81f, 0f, 0f, -1.0f, 0f)

        assertTrue("Flat right turn should move +X, got $flatDx", flatDx > 400)
        assertEquals("Flat right turn should have 0 Y drift", 0, flatDy)
        assertEquals("Flat and tilted world-yaw turn should match", flatDx, tiltedDx)
        assertEquals("Tilted right turn should have 0 Y drift", 0, tiltedDy)
        assertEquals("Flat and upright world-yaw turn should match", flatDx, upDx)
        assertEquals("Upright right turn should have 0 Y drift", 0, upDy)
    }

    @Test
    fun pointerAccelerationIsPrecisionAtLowSpeedAndHighReachAtFastFlick() {
        val slow = AirMouseProcessor.computePointerAcceleration(0.15f)
        val medium = AirMouseProcessor.computePointerAcceleration(1.2f)
        val fast = AirMouseProcessor.computePointerAcceleration(3.5f)
        assertTrue("Slow precision gain should stay near 0.9x..1.05x, got $slow", slow in 0.88f..1.05f)
        assertTrue("Medium speed ($medium) should exceed slow ($slow)", medium > slow * 1.25f)
        assertTrue("Fast flick ($fast) should strongly exceed medium ($medium)", fast > medium * 1.4f)
        assertTrue("Fast flick should reach > 2.4x for effortless TV travel, got $fast", fast > 2.4f)
    }

    @Test
    fun gravityCompensatedProjectionHasZeroRollCoupling() {
        // Phone held flat and rolled 35° clockwise (right edge dipped down)
        val rollRad = Math.toRadians(35.0)
        val ux = -sin(rollRad).toFloat()
        val uy = 0f
        val uz = cos(rollRad).toFloat()

        // Horizontal right axis orthogonal to u: (cos 35°, 0, sin 35°)
        val rx = cos(rollRad).toFloat()
        val ry = 0f
        val rz = sin(rollRad).toFloat()

        // 1. Pure world pitch (lifting nose straight UP around horizontal right axis r)
        val pPitch = AirMouseProcessor()
        pPitch.updateGravity(ux * 9.81f, uy * 9.81f, uz * 9.81f)
        var sumX = 0
        var sumY = 0
        val out = AirMouseProcessor.Output()
        for (i in 0..200) {
            pPitch.processGyro(
                rawWx = 1.0f * rx, rawWy = 1.0f * ry, rawWz = 1.0f * rz,
                sensorTimestampNs = 1_000_000_000L + i * 2_500_000L,
                sensitivity = 8, invert = false, gravityCompensated = true, out = out
            )
            sumX += out.dx
            sumY += out.dy
        }
        assertEquals("Rolled pure pitch must have zero horizontal coupling", 0, sumX)
        assertTrue("Rolled upward pitch must move cursor UP (negative dy), got $sumY", sumY < -400)

        // 2. Pure wrist roll around pointing axis (0, 1, 0) -> orthogonal to both u and r
        val pRoll = AirMouseProcessor()
        pRoll.updateGravity(ux * 9.81f, uy * 9.81f, uz * 9.81f)
        sumX = 0; sumY = 0
        for (i in 0..200) {
            pRoll.processGyro(
                rawWx = 0f, rawWy = 1.5f, rawWz = 0f,
                sensorTimestampNs = 1_000_000_000L + i * 2_500_000L,
                sensitivity = 8, invert = false, gravityCompensated = true, out = out
            )
            sumX += out.dx
            sumY += out.dy
        }
        assertEquals("Pure wrist roll must produce 0 dx", 0, sumX)
        assertEquals("Pure wrist roll must produce 0 dy", 0, sumY)
    }

    @Test
    fun dtIntegrationIsRateIndependentAcross50HzAnd400Hz() {
        fun sweepAtRate(hz: Int): Int {
            val p = AirMouseProcessor()
            p.updateGravity(0f, 0f, 9.81f)
            val dtNs = 1_000_000_000L / hz
            val steps = hz / 2 // 0.5 seconds
            var totalDx = 0
            val out = AirMouseProcessor.Output()
            for (i in 0..steps) {
                p.processGyro(
                    rawWx = 0f, rawWy = 0f, rawWz = -1.0f,
                    sensorTimestampNs = 1_000_000_000L + i * dtNs,
                    sensitivity = 8, invert = false, gravityCompensated = true, out = out
                )
                totalDx += out.dx
            }
            return totalDx
        }

        val dx50 = sweepAtRate(50)
        val dx400 = sweepAtRate(400)
        val diffRatio = abs(dx400 - dx50).toFloat() / dx400.toFloat()
        assertTrue("Expected < 5% difference between 50Hz ($dx50) and 400Hz ($dx400)", diffRatio < 0.05f)
    }

    @Test
    fun softDeadZoneIsSmoothAndContinuous() {
        assertEquals(0f, AirMouseProcessor.applySoftDeadZone(0f), 1e-6f)
        assertEquals(0f, AirMouseProcessor.applySoftDeadZone(AirMouseProcessor.INNER_DEAD_ZONE_RAD_S), 1e-6f)

        val knee = AirMouseProcessor.KNEE_DEAD_ZONE_RAD_S
        val belowKnee = AirMouseProcessor.applySoftDeadZone(knee - 0.0001f)
        val atKnee = AirMouseProcessor.applySoftDeadZone(knee)
        val aboveKnee = AirMouseProcessor.applySoftDeadZone(knee + 0.0001f)
        assertEquals("No discontinuity across dead zone knee", atKnee, belowKnee, 0.0002f)
        assertEquals("No discontinuity above dead zone knee", atKnee, aboveKnee, 0.0002f)
        assertTrue(aboveKnee > atKnee && atKnee > belowKnee)
    }

    @Test
    fun autoBiasTrackingEliminatesStaticDrift() {
        val p = AirMouseProcessor()
        p.updateGravity(0f, 0f, 9.81f)
        val dtNs = 5_000_000L // 200 Hz
        val out = AirMouseProcessor.Output()
        // Hold still with 0.03 rad/s constant gyro drift for 3 seconds
        for (i in 0..600) {
            p.processGyro(
                rawWx = 0.02f, rawWy = -0.015f, rawWz = 0.03f,
                sensorTimestampNs = 1_000_000_000L + i * dtNs,
                sensitivity = 8, invert = false, gravityCompensated = true, out = out
            )
        }
        assertEquals(0.02f, p.biasX, 0.005f)
        assertEquals(-0.015f, p.biasY, 0.005f)
        assertEquals(0.03f, p.biasZ, 0.005f)
    }

    @Test
    fun subPixelAccumulatorPreservesSlowAimingAt400Hz() {
        val p = AirMouseProcessor()
        p.updateGravity(0f, 0f, 9.81f)
        val dtNs = 2_500_000L // 400 Hz
        val out = AirMouseProcessor.Output()
        var totalDx = 0
        // Slow angular velocity (0.12 rad/s) produces < 0.35 counts per 2.5ms frame
        for (i in 0..400) {
            p.processGyro(
                rawWx = 0f, rawWy = 0f, rawWz = -0.12f,
                sensorTimestampNs = 1_000_000_000L + i * dtNs,
                sensitivity = 8, invert = false, gravityCompensated = true, out = out
            )
            totalDx += out.dx
        }
        assertTrue("Sub-pixel accumulator must emit smooth slow motion (> 40 counts), got $totalDx", totalDx > 40)
    }

    @Test
    fun clickStabilizationDampensPressJitterAndBreaksOutOnDrag() {
        val pNormal = AirMouseProcessor()
        val pClick = AirMouseProcessor()
        pNormal.updateGravity(0f, 0f, 9.81f)
        pClick.updateGravity(0f, 0f, 9.81f)

        val dtNs = 2_500_000L // 400 Hz
        val pressNs = 1_000_005_000L
        var normalDx = 0
        var clickDx = 0
        val out = AirMouseProcessor.Output()

        // 40 ms of small press-down tremor (0.18 rad/s) -> should stay heavily damped
        for (i in 0..16) {
            val t = 1_000_000_000L + i * dtNs
            pNormal.processGyro(0f, 0f, -0.18f, t, 8, false, true, nowSystemNanos = t, out = out)
            normalDx += out.dx

            pClick.processGyro(
                0f, 0f, -0.18f, t, 8, false, true,
                nowSystemNanos = t, lastButtonPressNanos = pressNs, out = out
            )
            clickDx += out.dx
        }
        assertTrue("Normal motion should move (> 3), got $normalDx", normalDx > 3)
        assertTrue("Click-stabilized jitter ($clickDx) should be much smaller than normal ($normalDx)", clickDx <= normalDx / 3 + 1)

        // Now perform a deliberate drag sweep (1.5 rad/s) while button is still held -> must break out immediately
        var dragDx = 0
        for (i in 17..35) {
            val t = 1_000_000_000L + i * dtNs
            pClick.processGyro(
                0f, 0f, -1.5f, t, 8, false, true,
                nowSystemNanos = t, lastButtonPressNanos = pressNs, out = out
            )
            dragDx += out.dx
        }
        assertTrue("Intentional drag should break out of stabilization (> 40), got $dragDx", dragDx > 40)
    }

    private fun rotZ(angleRad: Float): FloatArray {
        val c = kotlin.math.cos(angleRad)
        val s = kotlin.math.sin(angleRad)
        return floatArrayOf(
            c, -s, 0f,
            s, c, 0f,
            0f, 0f, 1f
        )
    }

    private fun rotX(angleRad: Float): FloatArray {
        val c = kotlin.math.cos(angleRad)
        val s = kotlin.math.sin(angleRad)
        return floatArrayOf(
            1f, 0f, 0f,
            0f, c, -s,
            0f, s, c
        )
    }

    private fun rotY(angleRad: Float): FloatArray {
        val c = kotlin.math.cos(angleRad)
        val s = kotlin.math.sin(angleRad)
        return floatArrayOf(
            c, 0f, s,
            0f, 1f, 0f,
            -s, 0f, c
        )
    }

    private fun matMul(a: FloatArray, b: FloatArray): FloatArray {
        val r = FloatArray(9)
        for (row in 0 until 3) {
            for (col in 0 until 3) {
                r[row * 3 + col] =
                    a[row * 3 + 0] * b[0 * 3 + col] +
                    a[row * 3 + 1] * b[1 * 3 + col] +
                    a[row * 3 + 2] * b[2 * 3 + col]
            }
        }
        return r
    }

    @Test
    fun absoluteModeOvershootAndReturnRestoresExactCenter() {
        val p = AirMouseProcessor()
        val out = AirMouseProcessor.AbsoluteOutput()
        val dtNs = 8_000_000L // 125 Hz
        var t = 1_000_000_000L

        // Anchor home at flat identity orientation
        val home = rotZ(0f)
        p.processAbsoluteOrientation(home, t, sensitivity = 8, invert = false, out = out)
        assertTrue(out.valid)
        assertEquals(0.5f, out.x, 1e-4f)
        assertEquals(0.5f, out.y, 1e-4f)

        // Rotate far past the right screen edge (+40° clockwise = -40° around +Z)
        val overshootRight = rotZ(Math.toRadians(-40.0).toFloat())
        for (i in 1..60) {
            t += dtNs
            p.processAbsoluteOrientation(overshootRight, t, sensitivity = 8, invert = false, out = out)
        }
        assertEquals("Cursor should clamp at right edge (1.0)", 1.0f, out.x, 1e-4f)
        assertTrue("Unclamped X should track past screen edge (> 1.5), got ${out.unclampedX}", out.unclampedX > 1.5f)
        assertEquals(0.5f, out.y, 0.02f)

        // Return to exact home (0°) — must land back at 0.5, NOT shifted sideways!
        for (i in 1..120) {
            t += dtNs
            p.processAbsoluteOrientation(home, t, sensitivity = 8, invert = false, out = out)
        }
        assertEquals("Returning from overshoot must restore exact center X", 0.5f, out.x, 0.01f)
        assertEquals("Returning from overshoot must restore exact center Y", 0.5f, out.y, 0.01f)
    }

    @Test
    fun absoluteModePitchAndRollInvarianceAndUprightHold() {
        val p = AirMouseProcessor()
        val out = AirMouseProcessor.AbsoluteOutput()
        val dtNs = 8_000_000L
        var t = 1_000_000_000L

        // Start held completely upright (90° around X so rear camera points forward)
        val uprightHome = rotX(Math.toRadians(90.0).toFloat())
        p.processAbsoluteOrientation(uprightHome, t, sensitivity = 8, invert = false, out = out)
        assertEquals(0.5f, out.x, 1e-4f)
        assertEquals(0.5f, out.y, 1e-4f)

        // Pure roll around the pointing axis (world Y) -> zero cursor movement
        val rolled = matMul(rotY(Math.toRadians(35.0).toFloat()), uprightHome)
        for (i in 1..60) {
            t += dtNs
            p.processAbsoluteOrientation(rolled, t, sensitivity = 8, invert = false, out = out)
        }
        assertEquals("Pure roll should not move X", 0.5f, out.x, 0.01f)
        assertEquals("Pure roll should not move Y", 0.5f, out.y, 0.01f)

        // Pitch up by 6° around world X -> Y must move up (< 0.5)
        val pitchedUp = matMul(rotX(Math.toRadians(6.0).toFloat()), uprightHome)
        for (i in 1..80) {
            t += dtNs
            p.processAbsoluteOrientation(pitchedUp, t, sensitivity = 8, invert = false, out = out)
        }
        assertTrue("Pitching up should move cursor upward (y < 0.35), got ${out.y}", out.y < 0.35f)
        assertEquals("Pitching up should not shift X", 0.5f, out.x, 0.01f)
    }
}
