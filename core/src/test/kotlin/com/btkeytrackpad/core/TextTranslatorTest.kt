package com.btkeytrackpad.core

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

/** AC-4..AC-7, AC-9 and the chord part of AC-21. */
class TextTranslatorTest {
    private fun downs(f: List<KeyFrame>): List<Pos> {
        var last = 0; val r = ArrayList<Pos>()
        for (x in f) { if (x.key != 0 && x.key != last) r.add(Pos(x.mods, x.key)); last = x.key }
        assertEquals("ends with everything released", KeyFrame(0, 0), f.last())
        return r
    }
    private fun p(mods: Int, usage: Int) = Pos(mods, usage)
    private fun alt(digits: String) = digits.map { p(4, if (it == '0') 0x62 else 0x58 + (it - '0')) }

    @Test fun `AC-4 spec characters give the exact key presses`() {
        fun low(c: Char) = 4 + (c - 'a')
        val vowels = listOf('a' to 'á', 'e' to 'é', 'i' to 'í', 'o' to 'ó', 'u' to 'ú')
        val latam = LinkedHashMap<Char, List<Pos>>(); val es = LinkedHashMap<Char, List<Pos>>()
        for ((v, a) in vowels) {
            latam[a] = listOf(p(0, 0x2F), p(0, low(v))); latam[a.uppercaseChar()] = listOf(p(0, 0x2F), p(2, low(v)))
            es[a] = listOf(p(0, 0x34), p(0, low(v))); es[a.uppercaseChar()] = listOf(p(0, 0x34), p(2, low(v)))
        }
        latam += mapOf('ü' to listOf(p(2, 0x2F), p(0, 0x18)), 'Ü' to listOf(p(2, 0x2F), p(2, 0x18)),
            'ñ' to listOf(p(0, 0x33)), 'Ñ' to listOf(p(2, 0x33)), '¿' to listOf(p(0, 0x2E)), '¡' to listOf(p(2, 0x2E)),
            '@' to listOf(p(0x40, 0x14)), '#' to listOf(p(2, 0x20)), '€' to alt("0128"),
            '^' to listOf(p(0x40, 0x34), p(0, 0x2C)), 'ç' to alt("0231"))
        es += mapOf('ü' to listOf(p(2, 0x34), p(0, 0x18)), 'Ü' to listOf(p(2, 0x34), p(2, 0x18)),
            'ñ' to listOf(p(0, 0x33)), 'Ñ' to listOf(p(2, 0x33)), '¿' to listOf(p(2, 0x2E)), '¡' to listOf(p(0, 0x2E)),
            '@' to listOf(p(0x40, 0x1F)), '#' to listOf(p(0x40, 0x20)), '€' to listOf(p(0x40, 0x08)), '~' to alt("0126"))
        val us = mapOf('á' to alt("0225"), 'é' to alt("0233"), 'í' to alt("0237"), 'ó' to alt("0243"), 'ú' to alt("0250"),
            'ü' to alt("0252"), 'ñ' to alt("0241"), 'Á' to alt("0193"), 'É' to alt("0201"), 'Í' to alt("0205"),
            'Ó' to alt("0211"), 'Ú' to alt("0218"), 'Ü' to alt("0220"), 'Ñ' to alt("0209"), '¿' to alt("0191"),
            '¡' to alt("0161"), '@' to listOf(p(2, 0x1F)), '#' to listOf(p(2, 0x20)), '€' to alt("0128"))
        for ((l, m) in listOf(LayoutId.US to us, LayoutId.ES_LATAM to latam, LayoutId.ES_ES to es)) for ((c, exp) in m)
            assertEquals("$l $c", exp, downs(TextTranslator(l).text(c.toString()).frames))
    }

    @Test fun `simple tap is a press frame and a release frame`() {
        assertEquals(listOf(KeyFrame(0, 4), KeyFrame(0, 0), KeyFrame(2, 4), KeyFrame(0, 0)), TextTranslator(LayoutId.US).text("aA").frames)
        assertEquals(listOf(KeyFrame(0, 0x0F), KeyFrame(0, 0), KeyFrame(0, 0x0F), KeyFrame(0, 0)), TextTranslator(LayoutId.US).text("ll").frames)
    }

    @Test fun `control characters`() {
        assertEquals(listOf(p(0, 0x28), p(0, 0x2B), p(0, 0x2C), p(0, 0x2C)), downs(TextTranslator(LayoutId.US).text("\r\n\t \u00A0").frames))
        val cr = TextTranslator(LayoutId.ES_ES).text("\r")
        assertTrue(cr.frames.isEmpty()); assertTrue("ignored, not reported", cr.skipped.isEmpty())
    }

    @Test fun `AC-5 caps lock flips only letter strokes`() {
        for (l in LayoutId.values()) for (c in SpecTables.allTypable) {
            val st = SpecTables.strokes(l, c) ?: continue
            val t = TextTranslator(l); t.onLeds(HostLeds(true, true, false))
            assertEquals("$l $c", st.map { p(if (it.letter) it.mods xor 2 else it.mods, it.usage) }, downs(t.text(c.toString()).frames))
            t.onLeds(null)
            assertEquals("unknown = off", st.map { p(it.mods, it.usage) }, downs(t.text(c.toString()).frames))
        }
    }

    @Test fun `AC-6 alt held through all digits and released once`() {
        for (l in LayoutId.values()) for (c in SpecTables.allTypable) {
            if (SpecTables.strokes(l, c) != null) continue
            val f = TextTranslator(l).text(c.toString()).frames
            assertEquals("$l $c", alt("%04d".format(SpecTables.cp1252(c.code))), downs(f))
            assertEquals(KeyFrame(0, 0), f.last())
            assertTrue("Alt in every frame before the last", f.dropLast(1).all { it.mods == 4 })
        }
    }

    @Test fun `AC-6 num lock`() {
        fun run(leds: HostLeds?, s: String) = TextTranslator(LayoutId.US).apply { onLeds(leds) }.text(s).frames.count { it.key == 0x53 }
        assertEquals(1, run(HostLeds(false, false, false), "ñ"))
        assertEquals("once, then treated as on", 1, run(HostLeds(false, false, false), "ñandú ¿eh?"))
        assertEquals(0, run(HostLeds(true, false, false), "ñandú"))
        assertEquals(0, run(null, "ñandú"))
        assertEquals("no Alt code, no NumLock", 0, run(HostLeds(false, false, false), "abc 123"))
        val t = TextTranslator(LayoutId.US); t.onLeds(HostLeds(false, false, false))
        assertEquals(Pos(0, 0x53), downs(t.text("ñ").frames).first())
        assertEquals("across calls", 0, t.text("ñ").frames.count { it.key == 0x53 })
        t.onLeds(HostLeds(false, false, false))
        assertEquals("a new LED report counts again", 1, t.text("ñ").frames.count { it.key == 0x53 })
        t.forgetNumLock()
        assertEquals("back to the last report, which said off", 1, t.text("ñ").frames.count { it.key == 0x53 })
        t.onLeds(null)
        assertEquals(0, t.text("ñ").frames.count { it.key == 0x53 })
    }

    @Test fun `AC-7 unsupported text is skipped and reported by code point`() {
        val r = TextTranslator(LayoutId.ES_LATAM).text("a😀b中c\u0301")
        assertEquals(listOf(0x1F600, 0x4E2D, 0x301), r.skipped)
        val h = WindowsHost(LayoutId.ES_LATAM); h.play(r.frames); h.assertIdle(); assertEquals("abc", h.text)
        val lone = TextTranslator(LayoutId.US).text("x\uD83Dy")
        val h2 = WindowsHost(LayoutId.US); h2.play(lone.frames); assertEquals("xy", h2.text)
    }

    @Test fun `round trip on a simulated Windows for each layout, caps and num state`() {
        val rnd = Random(42)
        val fixed = listOf("ñ Ñ á ü ¿? ¡! @ # / ( ) [ ] { }", "El pingüino Wenceslao hizo kilómetros bajo exhaustiva lluvia: ¿ÁÉÍÓÚ? ^a ´a `e ~n ¨ \"'<>\\|",
            SpecTables.allTypable.joinToString(""))
        for (l in LayoutId.values()) for (caps in listOf(false, true)) for (num in listOf(false, true)) {
            val texts = fixed + List(150) { String(CharArray(rnd.nextInt(1, 40)) { SpecTables.allTypable.random(rnd) }) }
            val h = WindowsHost(l, caps, num); val t = TextTranslator(l); t.onLeds(h.leds)
            var expected = ""
            for (s in texts) {
                val r = t.text(s); assertTrue(r.skipped.isEmpty())
                h.play(r.frames); h.assertIdle(); expected += SpecTables.received(s)
                assertEquals("$l caps=$caps num=$num", expected, h.text)
                if (rnd.nextInt(5) == 0) t.onLeds(h.leds)
            }
            assertTrue("NumLock is left on", h.num)
            assertEquals(caps, h.caps)
        }
    }

    @Test fun `AC-9 repeated key`() {
        val h = WindowsHost(LayoutId.US); val t = TextTranslator(LayoutId.US)
        h.play(t.text("hello").frames); h.play(t.key(Key.BACKSPACE, count = 3)); h.assertIdle()
        assertEquals("he", h.text)
        assertEquals(listOf(KeyFrame(0, 0x2A), KeyFrame(0, 0)), t.key(Key.BACKSPACE))
        assertEquals(listOf(p(4, 0x2B)), downs(t.key(Key.TAB, Mod.ALT)))
        assertTrue(t.key(Key.LEFT, 0, 0).isEmpty())
    }

    @Test fun `AC-21 chords`() {
        for (l in LayoutId.values()) {
            val t = TextTranslator(l)
            assertEquals(listOf(p(1, 6)), downs(t.chord('c'.code, Mod.CTRL)!!))
            assertEquals("capital sends the plain letter key", listOf(p(1, 6)), downs(t.chord('C'.code, Mod.CTRL)!!))
            assertEquals(listOf(p(9, 7)), downs(t.chord('d'.code, Mod.CTRL or Mod.WIN)!!))
            t.onLeds(HostLeds(true, true, false))
            assertEquals("caps does not add Shift to a shortcut", listOf(p(1, 6)), downs(t.chord('c'.code, Mod.CTRL)!!))
            assertNull(t.chord(0x1F600, Mod.CTRL))
        }
        val la = TextTranslator(LayoutId.ES_LATAM)
        assertEquals(listOf(p(0x41, 0x14)), downs(la.chord('@'.code, Mod.CTRL)!!))
        assertEquals(listOf(p(3, 0x24)), downs(la.chord('/'.code, Mod.CTRL)!!))
        assertEquals(listOf(p(1, 0x33)), downs(la.chord('ñ'.code, Mod.CTRL)!!))
        assertNull("two strokes", la.chord('á'.code, Mod.CTRL))
        assertNull("dead key + space", la.chord('´'.code, Mod.CTRL))
        assertNull("Alt code", la.chord('€'.code, Mod.CTRL))
        assertNull(TextTranslator(LayoutId.US).chord('ñ'.code, Mod.CTRL))
    }

    @Test fun `layout can change at run time`() {
        val t = TextTranslator(LayoutId.US); t.layout = LayoutId.ES_ES
        assertEquals(listOf(p(0x40, 0x1F)), downs(t.text("@").frames))
    }
}
