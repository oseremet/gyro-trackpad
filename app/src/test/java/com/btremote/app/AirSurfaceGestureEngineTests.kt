package com.btremote.app

import com.btremote.app.ui.input.AirSurfaceGestureEngine
import com.btremote.app.ui.input.AirSurfaceGestureEngine.Event
import com.btremote.app.ui.input.AirSurfaceGestureEngine.Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AirSurfaceGestureEngineTests {

    @Test
    fun singleFingerTapFiresLeftClick() {
        val engine = AirSurfaceGestureEngine()
        assertTrue(engine.onFirstDown(1000L).isEmpty())
        assertTrue(engine.onPointerMove(1, 1f, 1f, 1040L).isEmpty())
        val up = engine.onAllUp(1080L)
        assertEquals(listOf(Event.LeftTap), up)
        assertEquals(Mode.IDLE, engine.mode)
    }

    @Test
    fun singleFingerLongPressHoldsLeftForGyroDragAndReleasesOnLift() {
        val engine = AirSurfaceGestureEngine()
        engine.onFirstDown(1000L)
        engine.onPointerMove(1, 1f, 0.5f, 1050L)
        val hold = engine.onHoldTimeout()
        assertEquals(listOf(Event.LeftHoldStart), hold)
        assertEquals(Mode.HOLDING_LEFT, engine.mode)

        // Thumb wiggle while dragging with gyro must NOT switch into scrolling
        assertTrue(engine.onPointerMove(1, 20f, 15f, 1300L).isEmpty())
        assertEquals(Mode.HOLDING_LEFT, engine.mode)

        val up = engine.onAllUp(1500L)
        assertEquals(listOf(Event.LeftHoldEnd), up)
    }

    @Test
    fun slowScrollDriftPreventsAccidentalLongPressHold() {
        val engine = AirSurfaceGestureEngine()
        engine.onFirstDown(1000L)
        // Small slow scroll drift (2.1 dp) before scroll slop (2.4 dp) — must block hold timeout!
        assertTrue(engine.onPointerMove(1, 0f, -2.1f, 1250L).isEmpty())
        assertTrue(engine.onHoldTimeout().isEmpty())
        assertEquals(Mode.PENDING_SINGLE, engine.mode)

        // Continuing slow scroll enters SCROLLING_1F cleanly
        val scroll = engine.onPointerMove(1, 0f, -0.6f, 1380L)
        assertEquals(Mode.SCROLLING_1F, engine.mode)
        assertTrue(scroll.any { it is Event.ScrollStart })
    }

    @Test
    fun doubleTapAndHoldEngagesImmediateLeftHold() {
        val engine = AirSurfaceGestureEngine()
        engine.onFirstDown(1000L)
        assertEquals(listOf(Event.LeftTap), engine.onAllUp(1070L))

        val secondDown = engine.onFirstDown(1200L)
        assertEquals(listOf(Event.LeftHoldStart), secondDown)
        assertEquals(Mode.HOLDING_LEFT, engine.mode)

        assertEquals(listOf(Event.LeftHoldEnd), engine.onAllUp(1260L))
    }

    @Test
    fun singleFingerVerticalDragScrollsWithZeroDeadStartAndInertia() {
        val engine = AirSurfaceGestureEngine()
        engine.onFirstDown(1000L)
        // Small initial frame below 3.2 dp slop is preserved, not dropped!
        assertTrue(engine.onPointerMove(1, 0.5f, -2f, 1010L).isEmpty())
        val move2 = engine.onPointerMove(1, 0.5f, -3f, 1020L)
        assertEquals(Mode.SCROLLING_1F, engine.mode)
        assertTrue(move2.first() is Event.ScrollStart)
        val delta = move2.filterIsInstance<Event.ScrollDelta>().single()
        assertEquals(0f, delta.dxDp, 1e-5f)
        assertEquals(-5f, delta.dyDp, 1e-5f) // -2 + -3 preserved!

        val up = engine.onAllUp(1060L)
        assertEquals(listOf(Event.ScrollEnd(allowInertia = true)), up)
    }

    @Test
    fun singleFingerHorizontalSwipeFiresBrowserBackAndForward() {
        val engine = AirSurfaceGestureEngine()

        // 1-finger swipe right -> BrowserBack
        engine.onFirstDown(2000L)
        assertTrue(engine.onPointerMove(1, 10f, 1f, 2020L).isEmpty())
        assertEquals(Mode.SWIPING_1F_H, engine.mode)
        val backEvents = engine.onPointerMove(1, 24f, 1f, 2050L)
        assertEquals(listOf(Event.BrowserBack), backEvents)
        // Further movement in same swipe does not double-fire
        assertTrue(engine.onPointerMove(1, 20f, 0f, 2080L).isEmpty())
        assertTrue(engine.onAllUp(2100L).isEmpty())

        // 1-finger swipe left -> BrowserForward
        engine.onFirstDown(3000L)
        val fwdEvents = engine.onPointerMove(1, -35f, -2f, 3040L)
        assertEquals(listOf(Event.BrowserForward), fwdEvents)
        assertTrue(engine.onAllUp(3090L).isEmpty())
    }

    @Test
    fun twoFingerTapFiresRightClickAndTwoFingerDragScrollsHorizontally() {
        val engine = AirSurfaceGestureEngine()
        engine.onFirstDown(1000L)
        engine.onPointerMove(2, 0f, 0f, 1020L)
        engine.onPointerMove(2, 1f, -1f, 1060L)
        assertEquals(listOf(Event.RightTap), engine.onAllUp(1110L))

        // 2-finger horizontal drag -> horizontal scroll
        engine.onFirstDown(2000L)
        engine.onPointerMove(2, 0f, 0f, 2010L)
        val hScroll = engine.onPointerMove(2, 14f, 1f, 2040L)
        assertEquals(Mode.SCROLLING_2F, engine.mode)
        assertTrue(hScroll.any { it is Event.ScrollStart })
        val delta = hScroll.filterIsInstance<Event.ScrollDelta>().single()
        assertEquals(14f, delta.dxDp, 1e-5f)
        assertEquals(0f, delta.dyDp, 1e-5f)
        assertEquals(listOf(Event.ScrollEnd(allowInertia = true)), engine.onAllUp(2090L))
    }

    @Test
    fun threeFingerSwipesFireMacTrackpadGesturesAndTapFiresMiddleClick() {
        val engine = AirSurfaceGestureEngine()

        fun swipe3(dx: Float, dy: Float): List<Event> {
            engine.onFirstDown(1000L)
            engine.onPointerMove(3, 0f, 0f, 1010L)
            val ev = engine.onPointerMove(3, dx, dy, 1070L)
            engine.onAllUp(1120L)
            return ev
        }

        assertEquals(listOf(Event.MissionControl), swipe3(2f, -40f))
        assertEquals(listOf(Event.AppExpose), swipe3(-2f, 40f))
        assertEquals(listOf(Event.NextSpace), swipe3(-40f, 3f))
        assertEquals(listOf(Event.PrevSpace), swipe3(40f, -3f))

        engine.onFirstDown(5000L)
        engine.onPointerMove(3, 0f, 0f, 5015L)
        engine.onPointerMove(3, 1f, 1f, 5050L)
        assertEquals(listOf(Event.MiddleTap), engine.onAllUp(5110L))
    }

    @Test
    fun cancelReleasesHeldLeftButton() {
        val engine = AirSurfaceGestureEngine()
        engine.onFirstDown(1000L)
        engine.onHoldTimeout()
        assertEquals(Mode.HOLDING_LEFT, engine.mode)
        assertEquals(listOf(Event.LeftHoldEnd), engine.onCancel())
        assertEquals(Mode.IDLE, engine.mode)
    }
}
