package com.btkeytrackpad.core

import org.junit.Assert.*
import org.junit.Test

/** AC-2, AC-3 and the CP1252 table. */
class LayoutsTest {
    @Test fun `every BMP code point gives exactly the listed strokes`() {
        for (l in LayoutId.values()) for (cp in 0..0xFFFF) {
            if (cp == 13) continue // \r is covered by TextTranslatorTest
            assertEquals("$l U+%04X '%c'".format(cp, cp), SpecTables.strokes(l, cp.toChar()), Layouts.strokes(l, cp))
        }
        for (l in LayoutId.values()) assertNull(Layouts.strokes(l, 0x1F600))
    }

    @Test fun `spec tables map no character or position twice`() {
        for (l in LayoutId.values()) {
            val t = SpecTables.of(l)
            val all = t.chars.values + t.dead.values
            assertEquals("$l", all.size, all.toSet().size)
            assertTrue(t.chars.keys.intersect(t.dead.keys).isEmpty())
        }
    }

    @Test fun `no two characters share the same strokes`() {
        for (l in LayoutId.values()) {
            val seen = HashMap<List<Pair<Int, Int>>, Int>()
            for (cp in 0x21..0xFFFF) {
                if (cp == 0xA0) continue // same key as space by rule 2
                val s = Layouts.strokes(l, cp) ?: continue
                val old = seen.put(s.map { it.mods to it.usage }, cp)
                assertNull("$l: U+%04X and U+%04X".format(cp, old ?: 0), old)
            }
        }
    }

    @Test fun `only usages Windows types are used, never AltGr on US`() {
        for (cp in 0..0xFFFF) Layouts.strokes(LayoutId.US, cp)?.forEach { assertEquals(0, it.mods and Mod.ALTGR) }
    }

    @Test fun `cp1252`() {
        assertEquals(32, SpecTables.c1.length)
        for (cp in 0..0x10FFFF) assertEquals("U+%04X".format(cp), SpecTables.cp1252(cp), Cp1252.byteOf(cp))
        assertEquals(0x80, Cp1252.byteOf('€'.code)); assertEquals(0xF1, Cp1252.byteOf('ñ'.code))
        assertEquals(0x9F, Cp1252.byteOf('Ÿ'.code)); assertEquals(0x91, Cp1252.byteOf('‘'.code))
    }

    @Test fun `typable`() {
        for (cp in 0..0x10FFFF) assertEquals("U+%04X".format(cp), SpecTables.typable(cp), Typable.isTypable(cp))
    }

    @Test fun `printable ascii typable everywhere`() {
        for (l in LayoutId.values()) for (c in 32..126) {
            val r = TextTranslator(l).text(c.toChar().toString())
            assertTrue(r.skipped.isEmpty())
            val h = WindowsHost(l); h.play(r.frames); h.assertIdle()
            assertEquals("$l", c.toChar().toString(), h.text)
        }
    }

    @Test fun `default layout`() {
        assertEquals(LayoutId.ES_ES, LayoutId.forLocale("es", "ES"))
        for (c in listOf("MX", "AR", "US", "419", "")) assertEquals(LayoutId.ES_LATAM, LayoutId.forLocale("es", c))
        for ((a, b) in listOf("en" to "US", "en" to "GB", "ca" to "ES", "pt" to "BR", "" to "")) assertEquals(LayoutId.US, LayoutId.forLocale(a, b))
    }
}
