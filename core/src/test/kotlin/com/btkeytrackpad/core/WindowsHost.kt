package com.btkeytrackpad.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail

const val SH = 0x02
const val AG = 0x40

/** One physical position: usage + Shift/AltGr. */
data class Pos(val mods: Int, val usage: Int)

/** The tables of DESIGN.md 4.2, typed again here. Never read them from the code under test. */
object SpecTables {
    class Table(val chars: Map<Pos, Char>, val dead: Map<Pos, Char>)

    // "usage base shift altgr"; "." = nothing; a trailing D marks a dead key.
    private val US = """
        1E 1 ! .
        1F 2 @ .
        20 3 # .
        21 4 $ .
        22 5 % .
        23 6 ^ .
        24 7 & .
        25 8 * .
        26 9 ( .
        27 0 ) .
        2D - _ .
        2E = + .
        2F [ { .
        30 ] } .
        31 \ | .
        33 ; : .
        34 ' " .
        35 ` ~ .
        36 , < .
        37 DOT > .
        38 / ? ."""
    private val LATAM = """
        35 | ° ¬
        1E 1 ! .
        1F 2 " .
        20 3 # .
        21 4 $ .
        22 5 % .
        23 6 & .
        24 7 / .
        25 8 ( .
        26 9 ) .
        27 0 = .
        2D ' ? \
        2E ¿ ¡ .
        14 . . @
        2F ´D ¨D .
        30 + * ~
        33 ñ Ñ .
        34 { [ ^D
        31 } ] `D
        64 < > .
        36 , ; .
        37 DOT : .
        38 - _ ."""
    private val ES = """
        35 º ª \
        1E 1 ! |
        1F 2 " @
        20 3 · #
        21 4 $ .
        22 5 % .
        23 6 & ¬
        24 7 / .
        25 8 ( .
        26 9 ) .
        27 0 = .
        2D ' ? .
        2E ¡ ¿ .
        08 . . €
        2F `D ^D [
        30 + * ]
        33 ñ Ñ .
        34 ´D ¨D {
        31 ç Ç }
        64 < > .
        36 , ; .
        37 DOT : .
        38 - _ ."""

    private fun build(src: String): Table {
        val chars = LinkedHashMap<Pos, Char>(); val dead = LinkedHashMap<Pos, Char>()
        for (i in 0 until 26) { chars[Pos(0, 4 + i)] = 'a' + i; chars[Pos(SH, 4 + i)] = 'A' + i }
        for (line in src.lines().map { it.trim() }.filter { it.isNotEmpty() }) {
            val c = line.split(" ")
            check(c.size == 4) { line }
            val usage = c[0].toInt(16)
            for ((i, m) in listOf(0, SH, AG).withIndex()) {
                val cell = c[i + 1]
                when {
                    cell == "." -> {}
                    cell == "DOT" -> chars[Pos(m, usage)] = '.'
                    cell.length == 2 -> { check(cell[1] == 'D'); dead[Pos(m, usage)] = cell[0] }
                    else -> chars[Pos(m, usage)] = cell.single()
                }
            }
        }
        return Table(chars, dead)
    }

    private val tables = mapOf(LayoutId.US to build(US), LayoutId.ES_LATAM to build(LATAM), LayoutId.ES_ES to build(ES))
    fun of(l: LayoutId) = tables.getValue(l)

    private const val VOWELS = "aeiouAEIOU"
    val composed: Map<Char, String> = mapOf(
        '´' to "áéíóúÁÉÍÓÚ", '`' to "àèìòùÀÈÌÒÙ", '^' to "âêîôûÂÊÎÔÛ", '¨' to "äëïöüÄËÏÖÜ")
    fun compose(accent: Char, base: Char): Char? =
        VOWELS.indexOf(base).takeIf { it >= 0 }?.let { composed.getValue(accent)[it] }

    /** Expected strokes for a character, or null when it needs an Alt code / cannot be typed. */
    fun strokes(l: LayoutId, c: Char): List<KeyStroke>? {
        when (c) {
            '\n' -> return listOf(KeyStroke(0, 0x28)); '\t' -> return listOf(KeyStroke(0, 0x2B))
            ' ', '\u00A0' -> return listOf(KeyStroke(0, 0x2C))
        }
        val t = of(l)
        t.chars.entries.firstOrNull { it.value == c }?.let {
            return listOf(KeyStroke(it.key.mods, it.key.usage, c in 'a'..'z' || c in 'A'..'Z' || c in "ñÑçÇ"))
        }
        for ((p, a) in t.dead) {
            if (a == c) return listOf(KeyStroke(p.mods, p.usage), KeyStroke(0, 0x2C))
            val i = composed.getValue(a).indexOf(c)
            if (i >= 0) {
                val v = VOWELS[i]
                return listOf(KeyStroke(p.mods, p.usage), KeyStroke(if (v.isUpperCase()) SH else 0, 4 + (v.lowercaseChar() - 'a'), true))
            }
        }
        return null
    }

    /** CP1252 0x80..0x9F, 0 = undefined. */
    val c1 = "€\u0000‚ƒ„…†‡ˆ‰Š‹Œ\u0000Ž\u0000\u0000‘’“”•–—˜™š›œ\u0000žŸ"
    fun cp1252(cp: Int): Int? = when {
        cp in 0x20..0x7E || cp in 0xA0..0xFF -> cp
        cp == 0 || cp > 0xFFFF -> null
        else -> c1.indexOf(cp.toChar()).takeIf { it >= 0 }?.plus(0x80)
    }
    fun typable(cp: Int) = cp == 10 || cp == 9 || cp1252(cp) != null
    val allTypable: List<Char> = (0..0xFFFF).filter { typable(it) }.map { it.toChar() }
    /** What the laptop shows for typed text. */
    fun received(s: String): String {
        val sb = StringBuilder(); var i = 0
        while (i < s.length) { val cp = s.codePointAt(i); i += Character.charCount(cp)
            if (typable(cp)) sb.append(if (cp == 0xA0) ' ' else cp.toChar()) }
        return sb.toString()
    }
}

/** A Windows laptop with a text box: takes raw report-1/report-2 payloads. */
class WindowsHost(val layout: LayoutId, var caps: Boolean = false, var num: Boolean = true) {
    val sb = StringBuilder(); var caret = 0
    val text get() = sb.toString()
    val chords = ArrayList<Pos>()          // key-downs with Ctrl/LAlt/Win held (outside Alt codes)
    val downs = ArrayList<Pos>()           // every key-down
    private var mods = 0; private var key = 0; private var dead: Char? = null
    private var alt = ""; private var altDirty = false
    var numTaps = 0
    val leds get() = HostLeds(num, caps, false)

    fun keyboard(data: ByteArray) {
        assertEquals(8, data.size); assertEquals(0, data[1].toInt())
        for (i in 3..7) assertEquals("only k1 is used", 0, data[i].toInt())
        frame(data[0].toInt() and 0xFF, data[2].toInt() and 0xFF)
    }

    fun frame(m: Int, k: Int) {
        val altWas = mods and Mod.ALT != 0; val altIs = m and Mod.ALT != 0
        mods = m
        if (k != key) { key = k; if (k != 0) press(k) }
        if (altWas && !altIs) {
            if (alt.isNotEmpty() && !altDirty) {
                assertEquals("Alt code has a leading 0 and 3 digits: $alt", 4, alt.length); assertEquals('0', alt[0])
                val byte = alt.toInt(); assertTrue("byte $byte", byte in 32..255)
                insert(if (byte in 0x80..0x9F) SpecTables.c1[byte - 0x80] else byte.toChar())
            }
            alt = ""; altDirty = false
        }
    }

    fun play(frames: List<KeyFrame>) = frames.forEach { frame(it.mods, it.key) }
    fun assertIdle() { assertEquals("modifiers stuck", 0, mods); assertEquals("key stuck", 0, key); assertEquals("dead key pending", null, dead) }

    private fun insert(c: Char) { sb.insert(caret, c); caret++ }

    private fun press(k: Int) {
        downs.add(Pos(mods, k))
        if (k == 0x53) { num = !num; numTaps++; return }
        if (mods == Mod.ALT && k in 0x59..0x62) {
            if (num) alt += ((k - 0x58) % 10).toString() else altDirty = true
            return
        }
        if (mods and (Mod.CTRL or Mod.ALT or Mod.WIN) != 0) { altDirty = true; chords.add(Pos(mods, k)); return }
        when (k) {
            0x28 -> { insert('\n'); return }
            0x2B -> { insert('\t'); return }
            0x2C -> { insert(dead ?: ' '); dead = null; return }
            0x2A -> { if (caret > 0) sb.deleteCharAt(--caret); return }
            0x4C -> { if (caret < sb.length) sb.deleteCharAt(caret); return }
            0x50 -> { assertTrue("Left past the start", caret > 0); caret--; return }
            0x4F -> { assertTrue("Right past the end", caret < sb.length); caret++; return }
        }
        val t = SpecTables.of(layout)
        var p = Pos(mods, k)
        val base = t.chars[Pos(0, k)]
        if (caps && mods and AG == 0 && base != null && base.isLetter() && base !in "ºª") p = Pos(mods xor SH, k)
        val d = t.dead[p]
        if (d != null) { check(dead == null) { "two dead keys in a row" }; dead = d; return }
        val c = t.chars[p] ?: run { fail("$layout: usage %02X mods %02X types nothing".format(k, mods)); return }
        val a = dead; dead = null
        if (a == null) insert(c) else SpecTables.compose(a, c)?.let { insert(it) } ?: run { insert(a); insert(c) }
    }
}
