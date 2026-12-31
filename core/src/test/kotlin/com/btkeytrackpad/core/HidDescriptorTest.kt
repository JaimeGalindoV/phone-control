package com.btkeytrackpad.core

import org.junit.Assert.*
import org.junit.Test

/** AC-1. Bytes are typed from DESIGN.md 2.2. */
class HidDescriptorTest {
    private val spec = """
        05 01 09 06 A1 01 85 01
        05 07 19 E0 29 E7 15 00 25 01
        75 01 95 08 81 02
        75 08 95 01 81 01
        05 08 19 01 29 05 75 01 95 05 91 02
        75 03 95 01 91 01
        05 07 19 00 29 65 15 00 25 65
        75 08 95 06 81 00
        C0
        05 01 09 02 A1 01 85 02 09 01 A1 00
        05 09 19 01 29 03 15 00 25 01 75 01 95 03 81 02
        75 05 95 01 81 01
        05 01 09 30 09 31 09 38 15 81 25 7F 75 08 95 03 81 06
        05 0C 0A 38 02 15 81 25 7F 75 08 95 01 81 06
        C0 C0
    """.trim().split(Regex("\\s+")).map { it.toInt(16).toByte() }.toByteArray()

    private data class Field(
        val report: Int, val output: Boolean, val flags: Int, val bitOffset: Int, val size: Int, val count: Int,
        val page: Int, val usages: List<Int>, val min: Int, val max: Int,
    )

    /** Small HID 1.11 short-item parser. */
    private fun parse(b: ByteArray): List<Field> {
        val out = ArrayList<Field>()
        val bits = HashMap<Pair<Int, Boolean>, Int>()
        var page = 0; var id = 0; var size = 0; var count = 0; var min = 0; var max = 0; var depth = 0
        var usages = ArrayList<Int>(); var uMin = -1
        var i = 0
        while (i < b.size) {
            val head = b[i++].toInt() and 0xFF
            val len = intArrayOf(0, 1, 2, 4)[head and 3]
            assertTrue("item at ${i - 1} runs past the end", i + len <= b.size)
            var u = 0
            for (k in 0 until len) u = u or ((b[i + k].toInt() and 0xFF) shl (8 * k))
            val s = when (len) { 1 -> u.toByte().toInt(); 2 -> u.toShort().toInt(); else -> u }
            i += len
            when (head and 0xFC) {
                0x04 -> page = u
                0x14 -> min = s
                0x24 -> max = s
                0x74 -> size = u
                0x84 -> { id = u; assertTrue(id != 0) }
                0x94 -> count = u
                0x08 -> usages.add(u)
                0x18 -> uMin = u
                0x28 -> usages.addAll(uMin..u)
                0xA0 -> { depth++; usages = ArrayList() }
                0xC0 -> { depth--; assertTrue("unbalanced end collection", depth >= 0) }
                0x80, 0x90 -> {
                    val output = head and 0xFC == 0x90
                    assertTrue("field outside a collection", depth > 0)
                    val off = bits.getOrDefault(id to output, 0)
                    out.add(Field(id, output, u, off, size, count, page, usages, min, max))
                    bits[id to output] = off + size * count
                    usages = ArrayList()
                }
                else -> fail("unexpected item %02X".format(head))
            }
        }
        assertEquals("collections balanced", 0, depth)
        return out
    }

    private fun bytes(f: List<Field>, id: Int, output: Boolean): Int {
        val bits = f.filter { it.report == id && it.output == output }.sumOf { it.size * it.count }
        assertEquals("whole bytes", 0, bits % 8)
        return bits / 8
    }

    @Test fun `bytes equal the spec`() = assertArrayEquals(spec, HidDescriptor.BYTES)

    @Test fun `report ids and sizes`() {
        val f = parse(HidDescriptor.BYTES)
        assertEquals(1, HidDescriptor.ID_KEYBOARD)
        assertEquals(2, HidDescriptor.ID_MOUSE)
        assertEquals(setOf(1, 2), f.map { it.report }.toSet())
        assertEquals(8, bytes(f, 1, false))
        assertEquals(1, bytes(f, 1, true))
        assertEquals(5, bytes(f, 2, false))
        assertEquals(0, bytes(f, 2, true))
        assertEquals(Reports.keyboard(0, 0).size, bytes(f, 1, false))
        assertEquals(Reports.mouse(0, 0, 0, 0, 0).size, bytes(f, 2, false))
    }

    @Test fun `field layout matches the report tables`() {
        val f = parse(HidDescriptor.BYTES)
        val mods = f.first { it.report == 1 && !it.output && it.page == 7 && it.size == 1 }
        assertEquals((0xE0..0xE7).toList(), mods.usages); assertEquals(0, mods.bitOffset)
        val keys = f.first { it.report == 1 && !it.output && it.page == 7 && it.size == 8 && it.flags and 1 == 0 }
        assertEquals(16, keys.bitOffset); assertEquals(6, keys.count); assertEquals(0x65, keys.max)
        val xyw = f.first { it.report == 2 && 0x30 in it.usages }
        assertEquals(listOf(0x30, 0x31, 0x38), xyw.usages)
        assertEquals(8, xyw.bitOffset); assertEquals(-127, xyw.min); assertEquals(127, xyw.max)
        assertEquals("relative", 6, xyw.flags)
        val pan = f.last { it.report == 2 }
        assertEquals(0x0C, pan.page); assertEquals(listOf(0x238), pan.usages); assertEquals(32, pan.bitOffset)
        assertEquals("relative", 6, pan.flags)
    }

    @Test fun `every usage the app can send fits the key array`() {
        for (l in LayoutId.values()) for (cp in 0..0xFFFF)
            Layouts.strokes(l, cp)?.forEach { assertTrue("U+%04X".format(cp), it.usage in 1..0x65) }
        assertTrue(Key.KP_0 <= 0x65 && Key.F1 + 11 <= 0x65)
    }
}
