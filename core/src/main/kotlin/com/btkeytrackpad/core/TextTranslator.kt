package com.btkeytrackpad.core

/** One keyboard report. [key] 0 = only modifiers held. */
data class KeyFrame(val mods: Int, val key: Int)

/** [skipped] holds the code points that cannot be typed on the laptop. */
data class Translation(val frames: List<KeyFrame>, val skipped: List<Int>)

/** Text and keys to keyboard frames for the layout selected in Windows (DESIGN.md 4). */
class TextTranslator(var layout: LayoutId) {
    private var leds: HostLeds? = null

    /** Null on disconnect: the state of the lights is unknown again. */
    fun onLeds(leds: HostLeds?) {
        this.leds = leds
    }

    fun text(s: String): Translation {
        val frames = ArrayList<KeyFrame>()
        val skipped = ArrayList<Int>()
        s.codePoints().forEach { cp ->
            val strokes = Layouts.strokes(layout, cp)
            val byte = Cp1252.byteOf(cp)
            when {
                cp == '\r'.code -> Unit
                strokes != null -> strokes.forEach { frames.tap(withCaps(it), it.usage) }
                byte != null -> frames.altCode(byte)
                else -> skipped.add(cp)
            }
        }
        return Translation(frames, skipped)
    }

    fun key(usage: Int, mods: Int = 0, count: Int = 1): List<KeyFrame> =
        ArrayList<KeyFrame>().apply { repeat(count) { tap(mods, usage) } }

    /** Null = the character has no single stroke in this layout. */
    fun chord(codePoint: Int, mods: Int): List<KeyFrame>? {
        val stroke = Layouts.strokes(layout, codePoint)?.singleOrNull() ?: return null
        return key(stroke.usage, if (stroke.letter) mods else mods or stroke.mods)
    }

    private fun withCaps(s: KeyStroke): Int =
        if (s.letter && leds?.caps == true) s.mods xor Mod.SHIFT else s.mods

    private fun MutableList<KeyFrame>.tap(mods: Int, usage: Int) {
        add(KeyFrame(mods, usage))
        add(KeyFrame(0, 0))
    }

    /** Alt stays held from the first digit to the last; releasing it types the character. */
    private fun MutableList<KeyFrame>.altCode(byte: Int) {
        val known = leds
        if (known != null && !known.num) {
            tap(0, Key.NUM_LOCK)
            leds = known.copy(num = true)
        }
        add(KeyFrame(Mod.ALT, 0))
        for (digit in intArrayOf(0, byte / 100, byte / 10 % 10, byte % 10)) {
            add(KeyFrame(Mod.ALT, if (digit == 0) Key.KP_0 else Key.KP_1 + digit - 1))
            add(KeyFrame(Mod.ALT, 0))
        }
        add(KeyFrame(0, 0))
    }
}
