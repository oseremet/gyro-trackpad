package com.btremote.app

import com.btremote.app.ui.input.SmoothScrollAxisEngine
import com.btremote.app.ui.input.TouchpadPointerTracker
import com.btremote.app.ui.input.TwoFingerAxisLock
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchpadKinematicsTests {

    @Test
    fun touchpadAccelerationIncreasesSmoothlyWithSpeed() {
        val slowAccel = TouchpadPointerTracker.computeAcceleration(20f)
        val mediumAccel = TouchpadPointerTracker.computeAcceleration(200f)
        val fastAccel = TouchpadPointerTracker.computeAcceleration(500f)

        assertTrue("Medium ($mediumAccel) should exceed slow ($slowAccel)", mediumAccel > slowAccel)
        assertTrue("Fast ($fastAccel) should exceed medium ($mediumAccel)", fastAccel > mediumAccel)

        // Same 40 dp distance moved slowly vs quickly should yield more counts when moved quickly
        val slowTracker = TouchpadPointerTracker()
        var slowTotal = 0
        repeat(40) {
            val (dx, _) = slowTracker.processDeltaDp(1f, 0f, dtSeconds = 0.04f, pointerSpeed = 8)
            slowTotal += dx
        }

        val fastTracker = TouchpadPointerTracker()
        var fastTotal = 0
        repeat(8) {
            val (dx, _) = fastTracker.processDeltaDp(5f, 0f, dtSeconds = 0.01f, pointerSpeed = 8)
            fastTotal += dx
        }

        assertTrue("Fast swipe ($fastTotal) must travel farther than slow creep ($slowTotal)", fastTotal > slowTotal * 1.8)
    }

    @Test
    fun twoFingerAxisLockPreventsCrossAxisBleed() {
        val lock = TwoFingerAxisLock()
        // Slightly diagonal vertical scroll
        lock.filterDeltaDp(1f, 4f)
        val (dx, dy) = lock.filterDeltaDp(1.5f, 5f)
        assertEquals(TwoFingerAxisLock.Axis.VERTICAL, lock.lockedAxis)
        assertEquals(0f, dx, 1e-6f)
        assertEquals(5f, dy, 1e-6f)

        // Subsequent sideways jitter stays suppressed while locked vertically
        val (dx2, dy2) = lock.filterDeltaDp(4f, 2f)
        assertEquals(0f, dx2, 1e-6f)
        assertEquals(2f, dy2, 1e-6f)

        lock.reset()
        lock.filterDeltaDp(5f, 1f)
        val (hdx, hdy) = lock.filterDeltaDp(4f, 1f)
        assertEquals(TwoFingerAxisLock.Axis.HORIZONTAL, lock.lockedAxis)
        assertEquals(4f, hdx, 1e-6f)
        assertEquals(0f, hdy, 1e-6f)
    }

    @Test
    fun smoothScrollEnginePacesTicksAndAvoidsLargeBursts() {
        val engine = SmoothScrollAxisEngine()
        engine.onTouchDown(0.0)
        // Feed a big 60 dp drag in one chunk (at speed 5 -> ~5.4 ticks)
        engine.onScrollDeltaDp(60f, scrollSpeed = 5, dtSec = 0.016f, nowSec = 0.016)

        val emitted = mutableListOf<Int>()
        for (i in 0 until 20) {
            val tick = engine.step(0.008f)
            if (tick != 0) emitted.add(tick)
        }

        assertTrue("Should emit multiple paced ticks, got $emitted", emitted.size >= 4)
        assertTrue("No single packet should burst > 2 ticks, got $emitted", emitted.all { abs(it) <= 2 })
    }

    @Test
    fun smoothScrollEngineCoastsWithInertiaAndCancelsOnCatchOrPause() {
        val engine = SmoothScrollAxisEngine()
        var t = 0.0
        engine.onTouchDown(t)
        // Brisk flick upward (15 dp every 16 ms for 5 frames)
        repeat(5) {
            t += 0.016
            engine.onScrollDeltaDp(15f, scrollSpeed = 5, dtSec = 0.016f, nowSec = t)
            engine.step(0.016f)
        }
        engine.onTouchUp(t)
        assertTrue("Inertia should be active after brisk flick", engine.isActive)

        var coastTicks = 0
        repeat(100) {
            coastTicks += engine.step(0.008f)
        }
        assertTrue("Inertia should emit extra coasting ticks (> 3), got $coastTicks", coastTicks > 3)

        // Catching with finger down cancels inertia immediately
        t = 10.0
        engine.onTouchDown(t)
        repeat(5) {
            t += 0.016
            engine.onScrollDeltaDp(15f, scrollSpeed = 5, dtSec = 0.016f, nowSec = t)
        }
        engine.onTouchUp(t)
        assertTrue(engine.isActive)
        engine.onTouchDown(t + 0.02)
        assertEquals("Touch-down catch must zero pending ticks", 0, engine.step(0.008f))

        // Pausing finger for 120ms before lifting should NOT engage inertia
        t = 20.0
        engine.onTouchDown(t)
        engine.onScrollDeltaDp(15f, scrollSpeed = 5, dtSec = 0.016f, nowSec = t + 0.016)
        engine.onTouchUp(t + 0.150) // paused > 90ms
        // Drain any remaining drag tick, then verify inertia does not continue
        repeat(5) { engine.step(0.016f) }
        assertFalse("Pausing before lift must not engage inertia", engine.isActive)
    }

    @Test
    fun smoothScrollEngineRespondsImmediatelyWithoutDeadStartAndScalesInHiResMode() {
        // 1x standard mode: 3.5 dp initial drag must emit first tick immediately (zero 16dp lag)
        val std = SmoothScrollAxisEngine()
        std.onTouchDown(0.0, resolutionMultiplier = 1)
        std.onScrollDeltaDp(3.5f, scrollSpeed = 5, dtSec = 0.016f, nowSec = 0.016, resolutionMultiplier = 1)
        assertEquals("First small drag must emit immediately on step(0f)", 1, std.step(0f))

        // 12x hi-res mode: small 2 dp drag emits fine micro-steps (> 1 micro-step)
        val hires = SmoothScrollAxisEngine()
        hires.onTouchDown(0.0, resolutionMultiplier = 12)
        hires.onScrollDeltaDp(2.0f, scrollSpeed = 5, dtSec = 0.016f, nowSec = 0.016, resolutionMultiplier = 12)
        val microStep = hires.step(0f)
        assertTrue("12x hi-res mode should emit fine micro-steps (>= 2), got $microStep", microStep >= 2)
    }
}
