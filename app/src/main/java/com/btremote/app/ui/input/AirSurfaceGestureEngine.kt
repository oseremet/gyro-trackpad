package com.btremote.app.ui.input

import kotlin.math.abs
import kotlin.math.hypot

/**
 * Pure-Kotlin gesture state machine for the eyes-free Trackpad-style Air Mouse surface.
 *
 * Since the gyroscope moves the pointer, the entire touch surface is freed up for:
 * - 1-finger vertical drag (up/down)    -> Smooth vertical scroll (zero dead-start + inertia)
 * - 1-finger horizontal swipe (L/R)     -> Browser Forward (left) / Browser Back (right)
 * - 1-finger quick tap                  -> Left Click
 * - 1-finger hold (200 ms) / 2x-hold    -> Hold Left button (drag / text highlight with gyro)
 * - 1-finger quick double-tap           -> Double-Click
 * - 2-finger tap                        -> Right Click
 * - 2-finger drag                       -> Smooth scroll (horizontal / vertical with axis lock)
 * - 3-finger swipe UP / DOWN / L / R    -> Mission Control / App Exposé / Next Space / Prev Space
 * - 3-finger tap                        -> Middle Click (open link in new tab)
 */
class AirSurfaceGestureEngine {

    enum class Mode {
        IDLE,
        PENDING_SINGLE,
        HOLDING_LEFT,
        SCROLLING_1F,
        SWIPING_1F_H,
        MULTI_2F,
        SCROLLING_2F,
        MULTI_3F
    }

    sealed class Event {
        object LeftTap : Event()
        object RightTap : Event()
        object MiddleTap : Event()
        object LeftHoldStart : Event()
        object LeftHoldEnd : Event()
        object ScrollStart : Event()
        data class ScrollDelta(val dxDp: Float, val dyDp: Float) : Event()
        data class ScrollEnd(val allowInertia: Boolean) : Event()
        object BrowserBack : Event()
        object BrowserForward : Event()
        object MissionControl : Event()
        object AppExpose : Event()
        object NextSpace : Event()
        object PrevSpace : Event()
    }

    var mode: Mode = Mode.IDLE
        private set

    private var downTimeMs: Long = 0L
    private var lastSingleTapEndMs: Long = 0L
    private var maxPointersSeen: Int = 0
    private var singleDistDp: Float = 0f
    private var pendingDxDp: Float = 0f
    private var pendingDyDp: Float = 0f

    private var swipe1HDxDp: Float = 0f
    private var swipe1HFired: Boolean = false

    private var multiStartTimeMs: Long = 0L
    private var multiSumDxDp: Float = 0f
    private var multiSumDyDp: Float = 0f
    private var multiDistDp: Float = 0f
    private var multiActionFired: Boolean = false

    private val axisLock = TwoFingerAxisLock()

    fun onFirstDown(nowMs: Long): List<Event> {
        downTimeMs = nowMs
        maxPointersSeen = 1
        singleDistDp = 0f
        pendingDxDp = 0f
        pendingDyDp = 0f
        swipe1HDxDp = 0f
        swipe1HFired = false
        multiSumDxDp = 0f
        multiSumDyDp = 0f
        multiDistDp = 0f
        multiActionFired = false
        axisLock.reset()

        if (lastSingleTapEndMs != 0L && (nowMs - lastSingleTapEndMs) < DOUBLE_TAP_WINDOW_MS) {
            mode = Mode.HOLDING_LEFT
            lastSingleTapEndMs = 0L
            return listOf(Event.LeftHoldStart)
        }

        mode = Mode.PENDING_SINGLE
        return emptyList()
    }

    fun onHoldTimeout(): List<Event> {
        if (mode == Mode.PENDING_SINGLE && maxPointersSeen == 1 && singleDistDp < HOLD_MAX_DRIFT_DP) {
            mode = Mode.HOLDING_LEFT
            return listOf(Event.LeftHoldStart)
        }
        return emptyList()
    }

    fun onPointerMove(
        activePointers: Int,
        avgDxDp: Float,
        avgDyDp: Float,
        nowMs: Long
    ): List<Event> {
        if (mode == Mode.IDLE || activePointers <= 0) return emptyList()

        // Never interrupt an active Left-button hold drag if palm/second finger grazes screen
        if (mode == Mode.HOLDING_LEFT) {
            return emptyList()
        }

        val events = mutableListOf<Event>()

        if (activePointers > maxPointersSeen) {
            maxPointersSeen = activePointers
        }

        // Transitions into 3-finger mode
        if (activePointers >= 3 && mode != Mode.MULTI_3F) {
            if (mode == Mode.SCROLLING_1F || mode == Mode.SCROLLING_2F) {
                events.add(Event.ScrollEnd(allowInertia = false))
            }
            mode = Mode.MULTI_3F
            multiStartTimeMs = nowMs
            multiSumDxDp = 0f
            multiSumDyDp = 0f
            multiDistDp = 0f
            multiActionFired = false
            return events
        }

        // Transitions into 2-finger mode
        if (activePointers == 2 && mode != Mode.MULTI_2F && mode != Mode.SCROLLING_2F && mode != Mode.MULTI_3F) {
            if (mode == Mode.SCROLLING_1F) {
                events.add(Event.ScrollEnd(allowInertia = false))
            }
            mode = Mode.MULTI_2F
            multiStartTimeMs = nowMs
            multiSumDxDp = 0f
            multiSumDyDp = 0f
            multiDistDp = 0f
            multiActionFired = false
            axisLock.reset()
            return events
        }

        when (mode) {
            Mode.PENDING_SINGLE -> {
                pendingDxDp += avgDxDp
                pendingDyDp += avgDyDp
                singleDistDp += hypot(avgDxDp, avgDyDp)
                if (singleDistDp >= SCROLL_START_SLOP_DP) {
                    if (abs(pendingDxDp) > abs(pendingDyDp) * HORIZONTAL_SWIPE_DOMINANCE) {
                        // 1-finger horizontal swipe -> Back / Forward
                        mode = Mode.SWIPING_1F_H
                        swipe1HDxDp = pendingDxDp
                        pendingDxDp = 0f
                        pendingDyDp = 0f
                        checkOneFingerHorizontalSwipe(events)
                    } else {
                        // 1-finger vertical drag -> Smooth vertical scroll (zero dead-start)
                        mode = Mode.SCROLLING_1F
                        events.add(Event.ScrollStart)
                        val dy = pendingDyDp
                        pendingDxDp = 0f
                        pendingDyDp = 0f
                        if (dy != 0f) {
                            events.add(Event.ScrollDelta(0f, dy))
                        }
                    }
                }
            }

            Mode.SWIPING_1F_H -> {
                if (activePointers == 1 && !swipe1HFired) {
                    swipe1HDxDp += avgDxDp
                    checkOneFingerHorizontalSwipe(events)
                }
            }

            Mode.SCROLLING_1F -> {
                if (activePointers == 1 && avgDyDp != 0f) {
                    // Locked cleanly to vertical scrolling during 1-finger drag
                    events.add(Event.ScrollDelta(0f, avgDyDp))
                }
            }

            Mode.MULTI_2F -> {
                if (activePointers == 2) {
                    multiSumDxDp += avgDxDp
                    multiSumDyDp += avgDyDp
                    multiDistDp += hypot(avgDxDp, avgDyDp)
                    // 2-finger drag past tap threshold becomes 2-finger smooth scroll (including horizontal pan)
                    if (multiDistDp >= TWO_FINGER_SCROLL_SLOP_DP) {
                        mode = Mode.SCROLLING_2F
                        events.add(Event.ScrollStart)
                        val (lx, ly) = axisLock.filterDeltaDp(multiSumDxDp, multiSumDyDp)
                        if (lx != 0f || ly != 0f) {
                            events.add(Event.ScrollDelta(lx, ly))
                        }
                    }
                }
            }

            Mode.SCROLLING_2F -> {
                if (activePointers == 2 && (avgDxDp != 0f || avgDyDp != 0f)) {
                    val (lx, ly) = axisLock.filterDeltaDp(avgDxDp, avgDyDp)
                    if (lx != 0f || ly != 0f) {
                        events.add(Event.ScrollDelta(lx, ly))
                    }
                }
            }

            Mode.MULTI_3F -> {
                if (activePointers >= 3 && !multiActionFired) {
                    multiSumDxDp += avgDxDp
                    multiSumDyDp += avgDyDp
                    multiDistDp += hypot(avgDxDp, avgDyDp)
                    val netDist = hypot(multiSumDxDp, multiSumDyDp)
                    if (netDist >= THREE_FINGER_SWIPE_DP) {
                        multiActionFired = true
                        if (abs(multiSumDyDp) >= abs(multiSumDxDp)) {
                            if (multiSumDyDp < 0f) {
                                events.add(Event.MissionControl)
                            } else {
                                events.add(Event.AppExpose)
                            }
                        } else {
                            if (multiSumDxDp < 0f) {
                                events.add(Event.NextSpace)
                            } else {
                                events.add(Event.PrevSpace)
                            }
                        }
                    }
                }
            }

            Mode.HOLDING_LEFT, Mode.IDLE -> Unit
        }

        return events
    }

    private fun checkOneFingerHorizontalSwipe(events: MutableList<Event>) {
        if (swipe1HFired) return
        if (abs(swipe1HDxDp) >= ONE_FINGER_BACK_FORWARD_DP) {
            swipe1HFired = true
            if (swipe1HDxDp > 0f) {
                events.add(Event.BrowserBack)
            } else {
                events.add(Event.BrowserForward)
            }
        }
    }

    fun onAllUp(nowMs: Long): List<Event> {
        val events = mutableListOf<Event>()
        val durationMs = nowMs - downTimeMs

        when (mode) {
            Mode.HOLDING_LEFT -> {
                events.add(Event.LeftHoldEnd)
                lastSingleTapEndMs = 0L
            }

            Mode.SCROLLING_1F, Mode.SCROLLING_2F -> {
                events.add(Event.ScrollEnd(allowInertia = true))
                lastSingleTapEndMs = 0L
            }

            Mode.SWIPING_1F_H -> {
                lastSingleTapEndMs = 0L
            }

            Mode.PENDING_SINGLE -> {
                if (maxPointersSeen == 1 && singleDistDp < SINGLE_TAP_MAX_DIST_DP && durationMs < SINGLE_TAP_MAX_MS) {
                    events.add(Event.LeftTap)
                    lastSingleTapEndMs = nowMs
                } else {
                    lastSingleTapEndMs = 0L
                }
            }

            Mode.MULTI_2F -> {
                val multiDuration = nowMs - multiStartTimeMs
                if (!multiActionFired && multiDistDp < MULTI_TAP_MAX_DIST_DP && multiDuration < MULTI_TAP_MAX_MS) {
                    events.add(Event.RightTap)
                }
                lastSingleTapEndMs = 0L
            }

            Mode.MULTI_3F -> {
                val multiDuration = nowMs - multiStartTimeMs
                if (!multiActionFired && multiDistDp < THREE_FINGER_TAP_MAX_DIST_DP && multiDuration < THREE_FINGER_TAP_MAX_MS) {
                    events.add(Event.MiddleTap)
                }
                lastSingleTapEndMs = 0L
            }

            Mode.IDLE -> Unit
        }

        mode = Mode.IDLE
        return events
    }

    fun onCancel(): List<Event> {
        val events = when (mode) {
            Mode.HOLDING_LEFT -> listOf(Event.LeftHoldEnd)
            Mode.SCROLLING_1F, Mode.SCROLLING_2F -> listOf(Event.ScrollEnd(allowInertia = false))
            else -> emptyList()
        }
        mode = Mode.IDLE
        lastSingleTapEndMs = 0L
        return events
    }

    companion object {
        const val HOLD_TIMEOUT_MS = 380L
        internal const val DOUBLE_TAP_WINDOW_MS = 280L
        internal const val SCROLL_START_SLOP_DP = 2.4f
        // Strict stillness threshold so slow scrolling never accidentally triggers Left-hold drag
        internal const val HOLD_MAX_DRIFT_DP = 2.0f
        internal const val SINGLE_TAP_MAX_DIST_DP = 7.5f
        internal const val SINGLE_TAP_MAX_MS = 260L

        internal const val HORIZONTAL_SWIPE_DOMINANCE = 1.35f
        internal const val ONE_FINGER_BACK_FORWARD_DP = 30f
        internal const val TWO_FINGER_SCROLL_SLOP_DP = 10f

        internal const val THREE_FINGER_SWIPE_DP = 32f
        internal const val MULTI_TAP_MAX_DIST_DP = 12f
        internal const val MULTI_TAP_MAX_MS = 300L
        internal const val THREE_FINGER_TAP_MAX_DIST_DP = 15f
        internal const val THREE_FINGER_TAP_MAX_MS = 320L
    }
}
