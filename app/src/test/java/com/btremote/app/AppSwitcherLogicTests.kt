package com.btremote.app

import com.btremote.app.bluetooth.AppSwitcherYawStepper
import com.btremote.app.bluetooth.AppSwitcherYawStepper.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppSwitcherLogicTests {

    @Test
    fun yawStepperFiresNextAndPrevWithDebounce() {
        val stepper = AppSwitcherYawStepper(
            stepThresholdRad = 0.20f,
            cooldownNs = 120_000_000L
        )
        var t = 1_000_000_000L

        // Below threshold -> NONE
        assertEquals(Step.NONE, stepper.onYawDeltaRad(0.10f, t))
        t += 10_000_000L
        // Crosses +0.20 rad -> NEXT
        assertEquals(Step.NEXT, stepper.onYawDeltaRad(0.12f, t))

        // During 120ms cooldown -> ignored even with large delta
        t += 50_000_000L
        assertEquals(Step.NONE, stepper.onYawDeltaRad(0.30f, t))

        // After cooldown -> left turn crosses -0.20 rad -> PREV
        t += 100_000_000L
        assertEquals(Step.PREV, stepper.onYawDeltaRad(-0.22f, t))
    }

    @Test
    fun velocityAdaptiveStepperTriggersMoreAppsOnFastTurnThanSlowTurn() {
        fun countSteps(totalRad: Float, durationMs: Long): Int {
            val stepper = AppSwitcherYawStepper()
            val frames = (durationMs / 5L).toInt().coerceAtLeast(1)
            val deltaPerFrame = totalRad / frames
            var t = 1_000_000_000L
            var steps = 0
            for (i in 0 until frames) {
                t += 5_000_000L // 200 Hz
                if (stepper.onYawDeltaRad(deltaPerFrame, t) == Step.NEXT) {
                    steps++
                }
            }
            return steps
        }

        // Same 18° (0.314 rad) wrist turn: slow (1200 ms) vs brisk flick (180 ms)
        val slowSteps = countSteps(totalRad = 0.314f, durationMs = 1200L)
        val fastSteps = countSteps(totalRad = 0.314f, durationMs = 180L)

        assertTrue("Slow 18° turn should advance at least 2 apps (was ~1 before), got $slowSteps", slowSteps >= 2)
        assertTrue("Fast flick ($fastSteps) should advance more apps than slow turn ($slowSteps)", fastSteps > slowSteps)
    }
}
