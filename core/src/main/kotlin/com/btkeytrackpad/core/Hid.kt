package com.btkeytrackpad.core

/** Modifier bits of the keyboard report. */
object Mod {
    const val CTRL = 0x01
    const val SHIFT = 0x02
    const val ALT = 0x04
    const val WIN = 0x08
    const val ALTGR = 0x40
}

/** HID keyboard usages. F2..F12 = F1 + n. */
object Key {
    const val ENTER = 0x28
    const val ESC = 0x29
    const val BACKSPACE = 0x2A
    const val TAB = 0x2B
    const val SPACE = 0x2C
    const val F1 = 0x3A
    const val HOME = 0x4A
    const val PAGE_UP = 0x4B
    const val DELETE = 0x4C
    const val END = 0x4D
    const val PAGE_DOWN = 0x4E
    const val RIGHT = 0x4F
    const val LEFT = 0x50
    const val DOWN = 0x51
    const val UP = 0x52
    const val NUM_LOCK = 0x53
    const val KP_1 = 0x59
    const val KP_0 = 0x62
}

/** Keyboard lights as reported by the laptop. */
data class HostLeds(val num: Boolean, val caps: Boolean, val scroll: Boolean) {
    companion object {
        /** Accepts the LED byte alone or preceded by report ID 1. Null when there is nothing to read. */
        fun parse(data: ByteArray): HostLeds? {
            if (data.isEmpty()) return null
            val v = (if (data.size >= 2 && data[0].toInt() == HidDescriptor.ID_KEYBOARD) data[1] else data[0]).toInt()
            return HostLeds(num = v and 1 != 0, caps = v and 2 != 0, scroll = v and 4 != 0)
        }
    }
}

object Reports {
    const val MAX_DELTA = 127

    fun keyboard(mods: Int, key: Int): ByteArray =
        byteArrayOf(mods.toByte(), 0, key.toByte(), 0, 0, 0, 0, 0)

    fun mouse(buttons: Int, dx: Int, dy: Int, wheel: Int, pan: Int): ByteArray =
        byteArrayOf(buttons.toByte(), clamp(dx), clamp(dy), clamp(wheel), clamp(pan))

    private fun clamp(v: Int): Byte = v.coerceIn(-MAX_DELTA, MAX_DELTA).toByte()
}
