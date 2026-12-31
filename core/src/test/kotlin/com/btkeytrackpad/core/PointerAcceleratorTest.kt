package com.btkeytrackpad.core

import org.junit.Assert.*
import org.junit.Test

/** AC-12. */
class PointerAcceleratorTest {
    private fun one(dx: Float, dy: Float, dt: Long, s: Float = 1f) = PointerAccelerator().apply { sensitivity = s }.apply(dx, dy, dt)

    @Test fun gains() {
        assertEquals("slow 1.2", IntDelta(3, 0), one(2.5f, 0f, 50)); assertEquals("fast 3.2", IntDelta(160, 0), one(50f, 0f, 50))
        assertEquals("middle 2.2", IntDelta(22, 0), one(10f, 0f, 19)) // v = 0.526
    }
    @Test fun `dt is clamped`() {
        assertEquals(IntDelta(32, 0), one(10f, 0f, 0)); assertEquals(one(10f, 0f, 50), one(10f, 0f, 500))
    }
    @Test fun `speed is smoothed`() {
        val a = PointerAccelerator(); a.apply(0f, 0f, 10) // v = 0
        // new sample 1.05, smoothed 0.525, gain 2.2
        assertEquals(IntDelta(23, 0), a.apply(10.5f, 0f, 10))
    }
    @Test fun `remainder is carried and cleared`() {
        val a = PointerAccelerator(); var sum = 0
        repeat(100) { sum += a.apply(0.1f, 0f, 10).dx }
        assertTrue("$sum", sum in 11..12)
        a.apply(0.7f, 0f, 50); a.reset(); assertEquals(IntDelta(0, 0), a.apply(0.8f, 0f, 50))
    }
    @Test fun `direction and sensitivity`() {
        for (s in listOf(0.5f, 0.75f, 1f, 1.5f, 2f)) {
            assertEquals(IntDelta((320 * s).toInt(), (-160 * s).toInt()), one(100f, -50f, 1, s))
            assertEquals(IntDelta(0, (-320 * s).toInt()), one(0f, -100f, 1, s))
        }
    }
}
