package com.btremote.app.ui.input

import com.btremote.app.network.MacCompanionClient
import kotlin.math.max
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Dual-mode scroll controller:
 * - When [macCompanion] (`LinkpadHelper.app`) is connected: streams continuous pixel-unit
 *   scroll phases directly to macOS for 100% native 120 Hz MacBook trackpad scrolling + elastic bounce.
 * - When [macCompanion] is NOT connected: seamlessly uses the default Bluetooth Classic HID
 *   [SmoothScrollAxisEngine] with zero dead-start, anti-burst pacing, and inertia.
 */
class SmoothScrollController(
    private val scope: CoroutineScope,
    private val onVerticalScroll: (Int) -> Unit,
    private val onHorizontalScroll: ((Int) -> Unit)? = null,
    private val resolutionMultiplierProvider: () -> Int = { 1 },
    private val macCompanion: MacCompanionClient? = null,
    private val invertProvider: () -> Boolean = { false }
) {
    private data class NativeSample(val timeNs: Long, val dxPx: Float, val dyPx: Float)

    private val verticalEngine = SmoothScrollAxisEngine()
    private val horizontalEngine = SmoothScrollAxisEngine()
    private var tickJob: Job? = null

    // Native macOS pixel-stream state when LinkpadHelper is connected
    private var usingMacNative = false
    private val nativeSamples = ArrayDeque<NativeSample>(16)

    fun onTouchDown() {
        val companion = macCompanion
        if (companion != null && companion.isConnected.value) {
            // Cancel any leftover HID state and begin a native macOS trackpad scroll session
            verticalEngine.cancel()
            horizontalEngine.cancel()
            usingMacNative = true
            nativeSamples.clear()
            companion.sendScrollBegin()
            return
        }

        usingMacNative = false
        nativeSamples.clear()
        val nowSec = nowSeconds()
        val mult = resolutionMultiplierProvider()
        verticalEngine.onTouchDown(nowSec, mult)
        horizontalEngine.onTouchDown(nowSec, mult)
        ensureTickerRunning()
    }

    fun onVerticalDeltaDp(signedDeltaDp: Float, scrollSpeed: Int, dtSec: Float) {
        if (signedDeltaDp == 0f) return
        val effectiveDelta = if (invertProvider()) -signedDeltaDp else signedDeltaDp
        if (usingMacNative) {
            val companion = macCompanion
            if (companion != null && companion.isConnected.value) {
                // macOS continuous CGEvent pixel scroll uses opposite sign from HID Wheel so that
                // LinkpadHelper matches the exact same natural scroll direction as BT HID mode.
                val dyPx = (-effectiveDelta * pixelsPerDp(scrollSpeed))
                    .coerceIn(-MAX_NATIVE_DELTA_PX, MAX_NATIVE_DELTA_PX)
                companion.sendScrollDelta(0f, dyPx)
                recordNativeSample(0f, dyPx)
            }
            // Never fall through mid-gesture into an uninitialized BT HID engine if socket drops
            return
        }

        val mult = resolutionMultiplierProvider()
        verticalEngine.onScrollDeltaDp(effectiveDelta, scrollSpeed, dtSec, nowSeconds(), mult)
        val immediate = verticalEngine.step(0f)
        if (immediate != 0) onVerticalScroll(immediate)
        ensureTickerRunning()
    }

    fun onHorizontalDeltaDp(signedDeltaDp: Float, scrollSpeed: Int, dtSec: Float) {
        if (signedDeltaDp == 0f) return
        val effectiveDelta = if (invertProvider()) -signedDeltaDp else signedDeltaDp
        if (usingMacNative) {
            val companion = macCompanion
            if (companion != null && companion.isConnected.value) {
                val dxPx = (-effectiveDelta * pixelsPerDp(scrollSpeed))
                    .coerceIn(-MAX_NATIVE_DELTA_PX, MAX_NATIVE_DELTA_PX)
                companion.sendScrollDelta(dxPx, 0f)
                recordNativeSample(dxPx, 0f)
            }
            return
        }

        val hCallback = onHorizontalScroll ?: return
        val mult = resolutionMultiplierProvider()
        horizontalEngine.onScrollDeltaDp(effectiveDelta, scrollSpeed, dtSec, nowSeconds(), mult)
        val immediate = horizontalEngine.step(0f)
        if (immediate != 0) hCallback(immediate)
        ensureTickerRunning()
    }

    fun onTouchUp() {
        if (usingMacNative) {
            val companion = macCompanion
            if (companion != null && companion.isConnected.value) {
                val (vx, vy) = computeWindowedNativeVelocity(System.nanoTime())
                companion.sendScrollEnd(vx, vy)
            }
            usingMacNative = false
            nativeSamples.clear()
            return
        }

        val nowSec = nowSeconds()
        verticalEngine.onTouchUp(nowSec)
        horizontalEngine.onTouchUp(nowSec)
        if (verticalEngine.isActive || horizontalEngine.isActive) {
            ensureTickerRunning()
        }
    }

    fun cancel() {
        val companion = macCompanion
        if (companion != null && companion.isConnected.value) {
            companion.sendScrollCancel()
        }
        usingMacNative = false
        nativeSamples.clear()
        verticalEngine.cancel()
        horizontalEngine.cancel()
        tickJob?.cancel()
        tickJob = null
    }

    private fun recordNativeSample(dxPx: Float, dyPx: Float) {
        val nowNs = System.nanoTime()
        nativeSamples.addLast(NativeSample(nowNs, dxPx, dyPx))
        val cutoffNs = nowNs - VELOCITY_WINDOW_NS
        while (nativeSamples.size > 1 && nativeSamples.first().timeNs < cutoffNs) {
            nativeSamples.removeFirst()
        }
        while (nativeSamples.size > MAX_VELOCITY_SAMPLES) {
            nativeSamples.removeFirst()
        }
    }

    /**
     * Windowed velocity estimate over the last ~80 ms of finger travel.
     * Immune to single-frame 1-4 ms MotionEvent batching spikes on lift-off.
     */
    private fun computeWindowedNativeVelocity(nowNs: Long): Pair<Float, Float> {
        if (nativeSamples.size < 2) return 0f to 0f
        val newest = nativeSamples.last()
        if ((nowNs - newest.timeNs) > PAUSE_CANCEL_FLING_NS) return 0f to 0f

        val cutoffNs = newest.timeNs - VELOCITY_WINDOW_NS
        var firstTimeNs = Long.MAX_VALUE
        var sumDx = 0f
        var sumDy = 0f
        var count = 0
        for (sample in nativeSamples) {
            if (sample.timeNs >= cutoffNs) {
                if (sample.timeNs < firstTimeNs) firstTimeNs = sample.timeNs
                sumDx += sample.dxPx
                sumDy += sample.dyPx
                count++
            }
        }
        if (count < 2) return 0f to 0f

        val spanSec = max((newest.timeNs - firstTimeNs) * 1e-9f, MIN_VELOCITY_SPAN_SEC)
        val vx = (sumDx / spanSec).coerceIn(-MAX_NATIVE_VEL_PX_S, MAX_NATIVE_VEL_PX_S)
        val vy = (sumDy / spanSec).coerceIn(-MAX_NATIVE_VEL_PX_S, MAX_NATIVE_VEL_PX_S)
        return vx to vy
    }

    private fun pixelsPerDp(scrollSpeed: Int): Float =
        scrollSpeed.coerceIn(1, 10) * NATIVE_PX_PER_DP_PER_LEVEL

    private fun ensureTickerRunning() {
        if (tickJob?.isActive == true) return
        tickJob = scope.launch {
            var lastNs = System.nanoTime()
            while (isActive && (verticalEngine.isActive || horizontalEngine.isActive)) {
                delay(TICK_DELAY_MS)
                val nowNs = System.nanoTime()
                val dtSec = ((nowNs - lastNs) * 1e-9f).coerceIn(0.001f, 0.05f)
                lastNs = nowNs

                val vTick = verticalEngine.step(dtSec)
                if (vTick != 0) onVerticalScroll(vTick)

                val hCallback = onHorizontalScroll
                if (hCallback != null) {
                    val hTick = horizontalEngine.step(dtSec)
                    if (hTick != 0) hCallback(hTick)
                }
            }
            tickJob = null
        }
    }

    private fun nowSeconds(): Double = System.nanoTime() * 1e-9

    companion object {
        private const val TICK_DELAY_MS = 7L
        // At default scrollSpeed = 5 -> 3.6 macOS points/dp (feels 1:1 with MacBook trackpad)
        private const val NATIVE_PX_PER_DP_PER_LEVEL = 0.72f
        private const val MAX_NATIVE_DELTA_PX = 140f
        private const val MAX_NATIVE_VEL_PX_S = 3200f
        private const val VELOCITY_WINDOW_NS = 80_000_000L
        private const val MIN_VELOCITY_SPAN_SEC = 0.032f
        private const val MAX_VELOCITY_SAMPLES = 24
        private const val PAUSE_CANCEL_FLING_NS = 85_000_000L
    }
}
