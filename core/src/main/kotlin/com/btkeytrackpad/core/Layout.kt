package com.btkeytrackpad.core

/** The keyboard layout selected in Windows. */
enum class LayoutId {
    US, ES_LATAM, ES_ES;

    companion object {
        fun forLocale(language: String, country: String): LayoutId = when {
            !language.equals("es", ignoreCase = true) -> US
            country.equals("ES", ignoreCase = true) -> ES_ES
            else -> ES_LATAM
        }
    }
}

/** [letter] marks strokes that Caps Lock changes. */
data class KeyStroke(val mods: Int, val usage: Int, val letter: Boolean = false)

/** Characters to key strokes (DESIGN.md 4.2 and 4.3). */
object Layouts {
    private const val VOWELS = "aeiouAEIOU"
    private const val CASED_LETTERS = "ñÑçÇ"
    private val ACCENTED = mapOf(
        '´' to "áéíóúÁÉÍÓÚ",
        '`' to "àèìòùÀÈÌÒÙ",
        '^' to "âêîôûÂÊÎÔÛ",
        '¨' to "äëïöüÄËÏÖÜ",
    )

    /** Builds one layout: letters and control keys first, then the rows of its table. */
    private class Builder {
        val map = HashMap<Int, List<KeyStroke>>()

        init {
            for (i in 0 until 26) {
                map['a'.code + i] = listOf(KeyStroke(0, 0x04 + i, letter = true))
                map['A'.code + i] = listOf(KeyStroke(Mod.SHIFT, 0x04 + i, letter = true))
            }
            map['\n'.code] = listOf(KeyStroke(0, Key.ENTER))
            map['\t'.code] = listOf(KeyStroke(0, Key.TAB))
            map[' '.code] = listOf(KeyStroke(0, Key.SPACE))
            map[0xA0] = listOf(KeyStroke(0, Key.SPACE))
        }

        fun row(usage: Int, base: Char? = null, shift: Char? = null, altGr: Char? = null) {
            for ((mods, c) in listOf(0 to base, Mod.SHIFT to shift, Mod.ALTGR to altGr)) {
                if (c != null) map[c.code] = listOf(KeyStroke(mods, usage, letter = c in CASED_LETTERS))
            }
        }

        /** The digit row, from 1 to 0, with its Shift characters. */
        fun digits(shifted: String) {
            "1234567890".forEachIndexed { i, c -> row(0x1E + i, c, shifted[i]) }
        }

        fun dead(accent: Char, mods: Int, usage: Int) {
            val stroke = KeyStroke(mods, usage)
            map[accent.code] = listOf(stroke, KeyStroke(0, Key.SPACE))
            ACCENTED.getValue(accent).forEachIndexed { i, c ->
                map[c.code] = listOf(stroke) + map.getValue(VOWELS[i].code)
            }
        }
    }

    private fun build(block: Builder.() -> Unit): Map<Int, List<KeyStroke>> = Builder().apply(block).map

    private val us = build {
        digits("!@#$%^&*()")
        row(0x2D, '-', '_')
        row(0x2E, '=', '+')
        row(0x2F, '[', '{')
        row(0x30, ']', '}')
        row(0x31, '\\', '|')
        row(0x33, ';', ':')
        row(0x34, '\'', '"')
        row(0x35, '`', '~')
        row(0x36, ',', '<')
        row(0x37, '.', '>')
        row(0x38, '/', '?')
    }

    private val latam = build {
        digits("!\"#$%&/()=")
        row(0x35, '|', '°', '¬')
        row(0x2D, '\'', '?', '\\')
        row(0x2E, '¿', '¡')
        row(0x14, altGr = '@')
        dead('´', 0, 0x2F)
        dead('¨', Mod.SHIFT, 0x2F)
        row(0x30, '+', '*', '~')
        row(0x33, 'ñ', 'Ñ')
        row(0x34, '{', '[')
        dead('^', Mod.ALTGR, 0x34)
        row(0x31, '}', ']')
        dead('`', Mod.ALTGR, 0x31)
        row(0x64, '<', '>')
        row(0x36, ',', ';')
        row(0x37, '.', ':')
        row(0x38, '-', '_')
    }

    private val spain = build {
        digits("!\"·$%&/()=")
        row(0x1E, altGr = '|')
        row(0x1F, altGr = '@')
        row(0x20, altGr = '#')
        row(0x23, altGr = '¬')
        row(0x35, 'º', 'ª', '\\')
        row(0x2D, '\'', '?')
        row(0x2E, '¡', '¿')
        row(0x08, altGr = '€')
        dead('`', 0, 0x2F)
        dead('^', Mod.SHIFT, 0x2F)
        row(0x2F, altGr = '[')
        row(0x30, '+', '*', ']')
        row(0x33, 'ñ', 'Ñ')
        dead('´', 0, 0x34)
        dead('¨', Mod.SHIFT, 0x34)
        row(0x34, altGr = '{')
        row(0x31, 'ç', 'Ç', '}')
        row(0x64, '<', '>')
        row(0x36, ',', ';')
        row(0x37, '.', ':')
        row(0x38, '-', '_')
    }

    /** Null = needs an Alt code or cannot be typed. */
    fun strokes(layout: LayoutId, codePoint: Int): List<KeyStroke>? = when (layout) {
        LayoutId.US -> us
        LayoutId.ES_LATAM -> latam
        LayoutId.ES_ES -> spain
    }[codePoint]
}

object Cp1252 {
    /** Bytes 80..9F; NUL marks the undefined ones. */
    private const val HIGH = "€\u0000‚ƒ„…†‡ˆ‰Š‹Œ\u0000Ž\u0000\u0000‘’“”•–—˜™š›œ\u0000žŸ"

    /** The Windows-1252 byte of a printable character, or null. */
    fun byteOf(codePoint: Int): Int? = when (codePoint) {
        in 0x20..0x7E, in 0xA0..0xFF -> codePoint
        in 0x100..0xFFFF -> HIGH.indexOf(codePoint.toChar()).takeIf { it >= 0 }?.plus(0x80)
        else -> null
    }
}

object Typable {
    fun isTypable(codePoint: Int): Boolean =
        codePoint == '\n'.code || codePoint == '\t'.code || Cp1252.byteOf(codePoint) != null
}
