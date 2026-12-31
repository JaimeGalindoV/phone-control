package com.btkeytrackpad.core

import org.junit.Assert.*
import org.junit.Test

class HidReportsTest {
    private fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test fun `keyboard report`() =
        assertArrayEquals(b(0x42, 0, 0x14, 0, 0, 0, 0, 0), Reports.keyboard(Mod.ALTGR or Mod.SHIFT, 0x14))

    @Test fun `mouse report order, sign and clamp`() {
        assertArrayEquals(b(5, 1, -2, 3, -4), Reports.mouse(5, 1, -2, 3, -4))
        assertArrayEquals(b(0, 127, -127, 127, -127), Reports.mouse(0, 127, -127, 127, -127))
        assertArrayEquals(b(0, 127, -127, 127, -127), Reports.mouse(0, 128, -128, 9999, -9999))
    }

    @Test fun `led parsing`() {
        assertNull(HostLeds.parse(b()))
        assertEquals(HostLeds(false, false, false), HostLeds.parse(b(0)))
        assertEquals("one byte 01 is a value, not a report id", HostLeds(true, false, false), HostLeds.parse(b(1)))
        assertEquals(HostLeds(false, true, false), HostLeds.parse(b(2)))
        assertEquals(HostLeds(false, false, true), HostLeds.parse(b(4)))
        assertEquals(HostLeds(false, true, false), HostLeds.parse(b(1, 2)))
        assertEquals(HostLeds(true, true, true), HostLeds.parse(b(1, 7, 0)))
        assertEquals("high bits are padding", HostLeds(false, false, false), HostLeds.parse(b(0xF8)))
    }

    @Test fun `key constants`() {
        assertEquals(listOf(0x28, 0x29, 0x2A, 0x2B, 0x2C), listOf(Key.ENTER, Key.ESC, Key.BACKSPACE, Key.TAB, Key.SPACE))
        assertEquals(listOf(0x3A, 0x4A, 0x4B, 0x4C, 0x4D, 0x4E), listOf(Key.F1, Key.HOME, Key.PAGE_UP, Key.DELETE, Key.END, Key.PAGE_DOWN))
        assertEquals(listOf(0x4F, 0x50, 0x51, 0x52), listOf(Key.RIGHT, Key.LEFT, Key.DOWN, Key.UP))
        assertEquals(listOf(0x53, 0x59, 0x62), listOf(Key.NUM_LOCK, Key.KP_1, Key.KP_0))
        assertEquals(listOf(1, 2, 4, 8, 0x40), listOf(Mod.CTRL, Mod.SHIFT, Mod.ALT, Mod.WIN, Mod.ALTGR))
    }
}
