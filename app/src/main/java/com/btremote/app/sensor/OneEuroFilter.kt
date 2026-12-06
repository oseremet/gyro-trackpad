package com.btremote.app.sensor

import kotlin.math.PI
import kotlin.math.abs

/**
 * Adaptive 1€ (One-Euro) low-pass filter (Casiez et al., CHI 2012).
 *
 * Strongly attenuates 8–12 Hz hand tremor when pointing slowly or hovering to click,
 * while dynamically raising the cutoff frequency on fast wrist flicks for near-zero lag.
 *
 * @param minCutoff Minimum cutoff frequency in Hz at zero speed (lower = steadier slow aim).
 * @param beta      Speed coefficient (higher = faster cutoff ramp / lower lag on flicks).
 * @param dCutoff   Cutoff frequency in Hz for derivative smoothing.
 */
class OneEuroFilter(
    private val minCutoff: Float = 1.6f,
    private val beta: Float = 0.45f,
    private val dCutoff: Float = 1.0f
) {
    private var initialized = false
    private var xPrev = 0f
    private var dxPrev = 0f

    fun filter(value: Float, dtSeconds: Float): Float {
        if (dtSeconds <= 0f || !value.isFinite()) return xPrev
        if (!initialized) {
            initialized = true
            xPrev = value
            dxPrev = 0f
            return value
        }

        val dx = (value - xPrev) / dtSeconds
        val alphaD = smoothingFactor(dtSeconds, dCutoff)
        val edx = alphaD * dx + (1f - alphaD) * dxPrev
        dxPrev = edx

        val cutoff = minCutoff + beta * abs(edx)
        val alpha = smoothingFactor(dtSeconds, cutoff)
        val filtered = alpha * value + (1f - alpha) * xPrev
        xPrev = filtered
        return filtered
    }

    fun reset() {
        initialized = false
        xPrev = 0f
        dxPrev = 0f
    }

    private fun smoothingFactor(dtSeconds: Float, cutoffHz: Float): Float {
        val r = (2.0 * PI * cutoffHz.toDouble() * dtSeconds.toDouble()).toFloat()
        return r / (r + 1f)
    }
}
