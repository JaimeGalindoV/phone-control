package com.btkeytrackpad.core

import org.junit.Assert.*
import org.junit.Test

/** X-1 and X-2. */
class XboxReportTest {
    private data class Field(val report: Int, val output: Boolean, val offset: Int, val size: Int, val count: Int, val page: Int, val usages: List<Int>, val max: Int, val constant: Boolean)

    private fun parse(b: ByteArray): List<Field> {
        val out = ArrayList<Field>(); val bits = HashMap<Pair<Int, Boolean>, Int>()
        var i = 0; var page = 0; var id = 0; var size = 0; var count = 0; var max = 0; var depth = 0; var from = 0; var usages = emptyList<Int>()
        while (i < b.size) {
            val head = b[i++].toInt() and 0xFF; val len = intArrayOf(0, 1, 2, 4)[head and 3]
            assertTrue("runs past the end", i + len <= b.size)
            val v = (0 until len).fold(0) { a, k -> a or ((b[i + k].toInt() and 0xFF) shl 8 * k) }; i += len
            when (head and 0xFC) {
                0x04 -> page = v; 0x24 -> max = v; 0x74 -> size = v; 0x84 -> id = v; 0x94 -> count = v
                0x08 -> usages = usages + v; 0x18 -> from = v; 0x28 -> usages = usages + (from..v)
                0xA0 -> { depth++; usages = emptyList() }; 0xC0 -> { depth--; assertTrue(depth >= 0) }
                0x80, 0x90 -> {
                    val output = head and 0xFC == 0x90; val at = bits[id to output] ?: 0
                    out += Field(id, output, at, size, count, page, usages, max, v and 1 != 0); bits[id to output] = at + size * count; usages = emptyList()
                }
                0x14, 0x34, 0x44, 0x54, 0x64 -> Unit
                else -> fail("unexpected item %02X".format(head))
            }
        }
        assertEquals("collections balanced", 0, depth)
        return out
    }

    @Test fun `the map has the sizes and places of the report`() {
        assertEquals(283, XboxHid.REPORT_MAP.size)
        val f = parse(XboxHid.REPORT_MAP); val input = f.filter { !it.output }; val output = f.filter { it.output }
        assertEquals(setOf(1), input.map { it.report }.toSet()); assertEquals(setOf(3), output.map { it.report }.toSet())
        assertEquals(8 * XboxReport.SIZE, input.sumOf { it.size * it.count }); assertEquals(8 * XboxHid.OUTPUT_SIZE, output.sumOf { it.size * it.count })
        val fields = input.filter { !it.constant }.associate { it.usages to (it.offset to it.max) }
        assertEquals(0 to 65535, fields[listOf(0x30, 0x31)]); assertEquals(32 to 65535, fields[listOf(0x32, 0x35)])
        assertEquals("brake is LT", 64 to 1023, fields[listOf(0xC5)]); assertEquals("accelerator is RT", 80 to 1023, fields[listOf(0xC4)])
        assertEquals(96 to 8, fields[listOf(0x39)]); assertEquals(104 to 1, fields[(1..15).toList()]); assertEquals(120 to 1, fields[listOf(0xB2)])
    }

    @Test fun `every field is in its place`() {
        val neutral = intArrayOf(0, 0x80, 0, 0x80, 0, 0x80, 0, 0x80, 0, 0, 0, 0, 0, 0, 0, 0)
        fun check(p: PadState, vararg bytes: Pair<Int, Int>) {
            val want = neutral.copyOf(); bytes.forEach { want[it.first] = it.second }
            assertArrayEquals("$p", want, XboxReport.of(p).map { it.toInt() and 0xFF }.toIntArray())
        }
        check(PadState())
        val axes = listOf<(Int) -> PadState>({ PadState(lx = it) }, { PadState(ly = it) }, { PadState(rx = it) }, { PadState(ry = it) })
        axes.forEachIndexed { i, axis -> for ((v, lo, hi) in listOf(Triple(32767, 0xFF, 0xFF), Triple(-32767, 1, 0), Triple(-40000, 1, 0), Triple(40000, 0xFF, 0xFF), Triple(1, 1, 0x80), Triple(-1, 0xFF, 0x7F))) check(axis(v), 2 * i to lo, 2 * i + 1 to hi) }
        check(PadState(lt = true), 8 to 0xFF, 9 to 3); check(PadState(rt = true), 10 to 0xFF, 11 to 3)
        for (h in 0..8) check(PadState(hat = h), 12 to h)
        val bits = mapOf(PadButton.A to 0, PadButton.B to 1, PadButton.X to 3, PadButton.Y to 4, PadButton.LB to 6, PadButton.RB to 7, PadButton.VIEW to 10, PadButton.MENU to 11, PadButton.GUIDE to 12, PadButton.L3 to 13, PadButton.R3 to 14)
        assertEquals(PadButton.values().toSet(), bits.keys)
        for ((b, bit) in bits) check(PadState(buttons = 1 shl b.ordinal), 13 + bit / 8 to (1 shl bit % 8))
    }
}
