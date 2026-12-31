package com.btkeytrackpad.core

import org.junit.Assert.*
import org.junit.Test

/** AC-21. */
class ModifierLatchTest {
    private val all = listOf(Mod.CTRL, Mod.SHIFT, Mod.ALT, Mod.WIN)

    @Test fun `tap, use, off`() {
        for (m in all) {
            val l = ModifierLatch()
            assertEquals(LatchState.OFF, l.state(m)); assertFalse(l.tap(m)); assertEquals(LatchState.ONCE, l.state(m))
            assertEquals(m, l.active()); assertEquals(0, l.locked())
            l.consumeOnce(); assertEquals(LatchState.OFF, l.state(m)); assertEquals(0, l.active())
        }
    }

    @Test fun `second tap turns off and only Win asks to be sent alone`() {
        for (m in all) { val l = ModifierLatch(); l.tap(m); assertEquals(m == Mod.WIN, l.tap(m)); assertEquals(LatchState.OFF, l.state(m)) }
    }

    @Test fun `long press locks until tapped`() {
        for (m in all) for (once in listOf(false, true)) {
            val l = ModifierLatch(); if (once) l.tap(m); l.longPress(m)
            assertEquals(LatchState.LOCKED, l.state(m)); assertEquals(m, l.locked()); assertEquals(m, l.active())
            l.consumeOnce(); assertEquals(LatchState.LOCKED, l.state(m))
            assertFalse("unlocking Win does not open Start", l.tap(m)); assertEquals(LatchState.OFF, l.state(m))
        }
    }

    @Test fun `combinations and clear`() {
        val l = ModifierLatch(); l.tap(Mod.CTRL); l.longPress(Mod.SHIFT)
        assertEquals(3, l.active()); assertEquals(2, l.locked()); l.consumeOnce(); assertEquals(2, l.active())
        l.tap(Mod.ALT); l.clear(); assertEquals(0, l.active()); assertEquals(0, l.locked())
    }
}
