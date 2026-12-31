package com.btkeytrackpad.core

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

/** C-5, C-6 and C-7. */
class ControllerSessionTest {
    private val sizes = listOf(640f to 360f, 800f to 360f, 844f to 380f, 915f to 412f, 960f to 600f)
    private val scaled = listOf(PadLayout(640f, 360f), PadLayout(915f, 412f), PadLayout(960f, 600f))

    private class Rig(layout: PadLayout = PadLayout(640f, 360f)) : PadSink, PadUi {
        var out = PadState(); var shown = PadState(); var sent = 0; var releases = 0; var buzz = 0; var now = 0L
        val down = LinkedHashMap<Int, TouchPoint>()
        val s = ControllerSession(this, this).also { it.layout = layout; it.onConnected(true) }
        init { releases = 0 }
        override fun pad(state: PadState) { out = state; sent++ }
        override fun releasePad() { out = PadState(); releases++ }
        override fun padChanged(state: PadState) { shown = state }
        override fun pressed() { buzz++ }
        fun down(id: Int, x: Float, y: Float): Rig {
            down[id] = TouchPoint(id, x, y)
            s.onTouch(TouchEvent(if (down.size == 1) TouchType.DOWN else TouchType.POINTER_DOWN, now, down.values.toList(), id)); return this
        }
        fun down(id: Int, c: PadControl) = s.layout.center(c).let { down(id, it.first, it.second) }
        fun move(id: Int, x: Float, y: Float): Rig { down[id] = TouchPoint(id, x, y); s.onTouch(TouchEvent(TouchType.MOVE, now, down.values.toList(), -1)); return this }
        fun up(id: Int): Rig {
            s.onTouch(TouchEvent(if (down.size == 1) TouchType.UP else TouchType.POINTER_UP, now, down.values.toList(), id)); down.remove(id); return this
        }
        fun has(vararg b: PadButton) { assertEquals(b.toSet(), PadButton.values().filter { out.has(it) }.toSet()); assertEquals(out, shown) }
    }

    // --- layout ---

    @Test fun `everything fits and nothing drawn overlaps`() {
        for ((w, h) in sizes) {
            val l = PadLayout(w, h); val m = "$w x $h"
            assertTrue(m, l.k <= 1.35f)
            val boxes = PadControl.values().filter { it != PadControl.FACE }.map { c ->
                val (x, y) = l.center(c)
                when (c) {
                    PadControl.LT, PadControl.LB, PadControl.RB, PadControl.RT -> Shape(x, y, 44f * l.k, 24f * l.k, 0f)
                    PadControl.KEYBOARD, PadControl.MORE -> Shape(x, y, 24f * l.k, 24f * l.k, 0f)
                    PadControl.DPAD -> Shape(x, y, 0f, 0f, 60f * l.k)
                    PadControl.LEFT_STICK, PadControl.RIGHT_STICK -> Shape(x, y, 0f, 0f, 64f * l.k)
                    else -> Shape(x, y, 0f, 0f, 24f * l.k)
                }
            } + listOf(PadButton.A, PadButton.B, PadButton.X, PadButton.Y).map { l.faceCenter(it).let { (x, y) -> Shape(x, y, 0f, 0f, 28f * l.k) } }
            for (b in boxes) assertTrue(m, b.x - b.w - b.r >= 0 && b.x + b.w + b.r <= w && b.y - b.h - b.r >= 0 && b.y + b.h + b.r <= h)
            for (i in boxes.indices) for (j in 0 until i) assertTrue("$m: $i over $j", boxes[i].gap(boxes[j]) >= -0.01f)
        }
        val tall = PadLayout(960f, 600f)
        assertEquals("centred", 600 - tall.center(PadControl.DPAD).second - 90 * 1.35f, tall.center(PadControl.LT).second - 36 * 1.35f, 0.01f)
    }

    /** A box of half size [w] x [h] with a round border of [r]. */
    private class Shape(val x: Float, val y: Float, val w: Float, val h: Float, val r: Float) {
        fun gap(o: Shape) = hypot((abs(x - o.x) - w - o.w).coerceAtLeast(0f), (abs(y - o.y) - h - o.h).coerceAtLeast(0f)) - r - o.r
    }

    @Test fun `touch areas and who wins where they overlap`() {
        for (l in scaled) {
            for (c in PadControl.values()) { val (x, y) = l.center(c); assertEquals(c, l.hit(x, y)) }
            fun edge(c: PadControl, dx: Float, dy: Float): PadControl? = l.center(c).let { (x, y) -> l.hit(x + dx * l.k, y + dy * l.k) }
            assertEquals(PadControl.LT, edge(PadControl.LT, -44f, -24f)); assertNull(edge(PadControl.LT, -44.1f, 0f))
            assertEquals(PadControl.GUIDE, edge(PadControl.GUIDE, 0f, 28f)); assertNull(edge(PadControl.GUIDE, 0f, 28.1f))
            assertEquals(PadControl.DPAD, edge(PadControl.DPAD, 0f, 72f)); assertNull(edge(PadControl.DPAD, 0f, 72.1f))
            assertEquals(PadControl.RIGHT_STICK, edge(PadControl.RIGHT_STICK, 76f, 0f)); assertNull(edge(PadControl.RIGHT_STICK, 76.1f, 0f))
            assertEquals(PadControl.FACE, edge(PadControl.FACE, 0f, -86f)); assertNull(edge(PadControl.FACE, 86.1f, 0f))
            assertEquals(PadControl.LEFT_STICK, edge(PadControl.LEFT_STICK, -96f, -74f)); assertNull(edge(PadControl.LEFT_STICK, 0f, -74.1f))
        }
        val l = PadLayout(640f, 360f)
        assertEquals("D-pad over the left stick", PadControl.DPAD, l.hit(195f, 225f))
        assertEquals("L3 over the left stick", PadControl.L3, l.hit(56f, 234f))
        assertEquals("A over the right stick", PadControl.FACE, l.hit(480f, 218f))
    }

    // --- touch ---

    @Test fun `A, both, B and nothing in the middle`() {
        for (l in scaled) {
            val r = Rig(l); val (gx, gy) = l.center(PadControl.FACE); val (ax, ay) = l.faceCenter(PadButton.A); val (bx, by) = l.faceCenter(PadButton.B)
            r.down(1, gx, gy).has(); r.move(1, ax, ay).has(PadButton.A); r.move(1, (ax + bx) / 2, (ay + by) / 2).has(PadButton.A, PadButton.B)
            r.move(1, bx, by).has(PadButton.B); assertEquals(2, r.buzz); r.up(1).has()
            r.down(1, ax, ay + 39.9f * l.k).has(PadButton.A); r.move(1, ax, ay + 40f * l.k).has(PadButton.A); r.move(1, ax, ay + 40.1f * l.k).has()
        }
        val r = Rig(); val (gx, gy) = r.s.layout.center(PadControl.FACE); r.down(1, gx, gy)
        for (x in -90..90 step 3) for (y in -90..90 step 3) { r.move(1, gx + x, gy + y); assertFalse(r.out.has(PadButton.A) && r.out.has(PadButton.Y) || r.out.has(PadButton.X) && r.out.has(PadButton.B)) }
    }

    @Test fun `the directional pad`() {
        for (l in scaled) {
            val r = Rig(l); val (cx, cy) = l.center(PadControl.DPAD)
            fun hat(deg: Double, d: Float): Int { val a = Math.toRadians(deg); r.move(1, cx + (sin(a) * d * l.k).toFloat(), cy - (cos(a) * d * l.k).toFloat()); return r.out.hat }
            r.down(1, cx, cy); assertEquals(0, r.out.hat)
            assertEquals(0, hat(0.0, 11.9f)); assertEquals(0, hat(90.0, 12f)); assertEquals(3, hat(90.0, 12.1f))
            for (i in 0..7) for (far in listOf(40f, 200f)) {
                assertEquals(i + 1, hat(i * 45.0, far)); assertEquals(i + 1, hat(i * 45 + 22.4, far)); assertEquals((i + 1) % 8 + 1, hat(i * 45 + 22.6, far))
            }
            r.up(1); assertEquals(0, r.out.hat)
        }
    }

    @Test fun `sticks reach full strength from any landing point without leaving the screen`() {
        for (l in scaled) for (c in listOf(PadControl.LEFT_STICK, PadControl.RIGHT_STICK)) {
            for (px in 0..l.width.toInt() step 7) for (py in 0..l.height.toInt() step 7) {
                val x = px.toFloat(); val y = py.toFloat(); if (l.hit(x, y) != c) continue
                val r = Rig(l); r.down(1, x, y); val room = 56 * l.k
                val ox = x.coerceIn(room, l.width - room); val oy = y.coerceIn(room, l.height - room)
                fun axes() = if (c == PadControl.LEFT_STICK) r.out.lx to r.out.ly else r.out.rx to r.out.ry
                if (ox == x && oy == y) assertEquals(0 to 0, axes())
                for (i in 0..7) {
                    val a = Math.toRadians(i * 45.0); val tx = ox + (cos(a) * room).toFloat(); val ty = oy + (sin(a) * room).toFloat()
                    assertTrue(tx in -0.01f..l.width + 0.01f && ty in -0.01f..l.height + 0.01f)
                    r.move(1, tx, ty); val (ax, ay) = axes()
                    assertEquals(cos(a) * 32767, ax.toDouble(), 2.0); assertEquals(sin(a) * 32767, ay.toDouble(), 2.0)
                }
                r.up(1); assertEquals(PadState(), r.out)
            }
        }
    }

    @Test fun `stick strength around its limits`() {
        for (l in scaled) {
            val r = Rig(l); val (x, y) = l.center(PadControl.LEFT_STICK); r.down(1, x, y); val full = 56 * l.k
            fun at(t: Float): Int { r.move(1, x + t * full, y); assertEquals(0, r.out.ly); return r.out.lx }
            assertEquals(0, at(0.079f)); assertEquals(0, at(0.08f)); assertTrue(at(0.082f) in 1..100)
            assertEquals(16383.5, at(0.54f).toDouble(), 2.0); assertTrue(at(0.99f) < 32767); assertEquals(32767, at(1f)); assertEquals(32767, at(3f))
            r.move(1, x, y - full); assertEquals("up is negative", -32767, r.out.ly)
        }
    }

    @Test fun `two sticks and two buttons at once, lifted in any order`() {
        for (order in listOf(listOf(1, 2, 3, 4), listOf(4, 3, 2, 1), listOf(2, 4, 1, 3))) {
            val r = Rig(); val l = r.s.layout; val (lx, ly) = l.center(PadControl.LEFT_STICK); val (rx, ry) = l.center(PadControl.RIGHT_STICK)
            r.down(1, lx, ly).down(2, rx, ry).down(3, PadControl.LT).down(4, PadControl.RB)
            r.move(1, lx + 80, ly).move(2, rx, ry + 80)
            assertEquals(PadState(lx = 32767, ry = 32767, lt = true, buttons = 1 shl PadButton.RB.ordinal), r.out)
            r.down(5, lx, ly - 30); assertEquals("a second finger is ignored", 32767, r.out.lx); r.move(5, lx - 60, ly); assertEquals(32767, r.out.lx); r.up(5)
            r.move(3, 300f, 300f); assertTrue("still pressed after sliding off", r.out.lt)
            order.forEach { r.up(it) }; assertEquals(PadState(), r.out)
        }
    }

    @Test fun `double tap clicks the stick`() {
        for ((stick, button) in listOf(PadControl.LEFT_STICK to PadButton.L3, PadControl.RIGHT_STICK to PadButton.R3)) {
            fun tap(length: Long, gap: Long, slide: Float = 0f): Rig {
                val r = Rig(); val (x, y) = r.s.layout.center(stick)
                r.down(1, x, y); if (slide > 0) r.move(1, x + slide, y).move(1, x, y)
                r.now += length; r.up(1); r.now += gap; r.down(1, x, y); return r
            }
            for (length in listOf(199L, 200L)) for (gap in listOf(249L, 250L)) tap(length, gap).has(button)
            tap(201, 100).has(); tap(100, 251).has(); tap(100, 100, slide = 4.4f).has(button); tap(100, 100, slide = 4.6f).has()
            val r = tap(100, 100); val (x, y) = r.s.layout.center(stick); assertEquals(1, r.buzz)
            r.now += 5_000; r.move(1, x, y - 80).has(button); assertEquals(-32767, if (button == PadButton.L3) r.out.ly else r.out.ry); r.up(1).has()
            r.down(1, if (button == PadButton.L3) PadControl.L3 else PadControl.R3).has(button); r.up(1).has()
        }
    }

    @Test fun `everything that interrupts leaves neutral and ignores the fingers still down`() {
        val interruptions = listOf<(Rig) -> Unit>(
            { it.s.onTouch(TouchEvent(TouchType.CANCEL, 0, it.down.values.toList(), 1)) }, { it.s.releaseAll() },
            { it.s.layout = PadLayout(800f, 360f) }, { it.s.onConnected(true) }, { it.s.onConnected(false); it.s.onConnected(true) },
        )
        for (stop in interruptions) {
            val r = Rig(); val (x, y) = r.s.layout.center(PadControl.LEFT_STICK)
            r.down(1, x, y).move(1, x + 50, y).down(2, PadControl.LT); assertNotEquals(PadState(), r.out)
            stop(r); assertEquals(PadState(), r.out); assertEquals(PadState(), r.shown); assertTrue(r.releases > 0)
            r.move(1, x + 70, y); assertEquals(PadState(), r.out); r.up(1); r.down(1, PadControl.LB); r.has(PadButton.LB)
            r.up(1); r.up(2); assertEquals(PadState(), r.out)
            val t = Rig(); t.down(1, x, y).up(1); stop(t); t.down(1, x, y).has()
        }
    }

    @Test fun `nothing is sent without a laptop`() {
        val r = Rig(); r.s.onConnected(false); r.sent = 0; r.releases = 0
        r.down(1, PadControl.LT); r.s.releaseAll(); assertEquals(0, r.sent + r.releases + r.buzz)
        r.s.onConnected(true); r.move(1, 60f, 40f); assertEquals("landed before connecting", 0, r.sent)
    }

    @Test fun `the two buttons drawn above are not the session's`() {
        val r = Rig(); r.down(1, PadControl.KEYBOARD).down(2, PadControl.MORE).down(3, 320f, 180f); assertEquals(0, r.sent)
    }

    @Test fun `random fingers end in neutral`() = repeat(3_000) { seed ->
        val rnd = Random(seed); val r = Rig(scaled[seed % 3])
        fun x() = rnd.nextFloat() * r.s.layout.width
        fun y() = rnd.nextFloat() * r.s.layout.height
        repeat(60) {
            r.now += rnd.nextLong(120)
            val id = rnd.nextInt(5)
            when {
                id !in r.down -> r.down(id, x(), y())
                rnd.nextInt(3) == 0 -> r.up(id)
                rnd.nextInt(60) == 0 -> { r.s.onTouch(TouchEvent(TouchType.CANCEL, r.now, r.down.values.toList(), id)); r.down.clear(); assertEquals(PadState(), r.out) }
                else -> r.move(id, x(), y())
            }
            assertEquals(r.out, r.shown)
        }
        r.down.keys.toList().forEach { r.up(it) }
        assertEquals("seed $seed", PadState(), r.out)
    }
}
