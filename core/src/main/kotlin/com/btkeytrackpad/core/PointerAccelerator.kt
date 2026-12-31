package com.btkeytrackpad.core

import kotlin.math.hypot

data class IntDelta(val dx: Int, val dy: Int)

/** Finger travel in dp to mouse counts: slow movements are precise, fast ones go far (DESIGN.md 6). */
class PointerAccelerator {
    var sensitivity: Float = 1f

    private var speed: Double? = null
    private var restX = 0.0
    private var restY = 0.0

    fun apply(dx: Float, dy: Float, dtMs: Long): IntDelta {
        val sample = hypot(dx.toDouble(), dy.toDouble()) / dtMs.coerceIn(1, 50)
        val v = speed?.let { 0.5 * it + 0.5 * sample } ?: sample
        speed = v
        val scale = gain(v) * sensitivity
        val x = dx * scale + restX
        val y = dy * scale + restY
        val out = IntDelta(x.toInt(), y.toInt())
        restX = x - out.dx
        restY = y - out.dy
        return out
    }

    /** Call when the finger lifts. */
    fun reset() {
        speed = null
        restX = 0.0
        restY = 0.0
    }

    private fun gain(v: Double): Double = when {
        v <= SLOW -> GAIN_SLOW
        v >= FAST -> GAIN_FAST
        else -> GAIN_SLOW + (GAIN_FAST - GAIN_SLOW) * (v - SLOW) / (FAST - SLOW)
    }

    private companion object {
        const val SLOW = 0.05
        const val FAST = 1.0
        const val GAIN_SLOW = 1.2
        const val GAIN_FAST = 3.2
    }
}
