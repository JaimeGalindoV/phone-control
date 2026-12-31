package com.btkeytrackpad.core

import com.btkeytrackpad.core.PointerAction.ButtonDown
import com.btkeytrackpad.core.PointerAction.ButtonUp
import com.btkeytrackpad.core.PointerAction.Move
import com.btkeytrackpad.core.PointerAction.Scroll
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

/** AC-10 and AC-11. */
class GesturesTest {
    /** Fingers on glass: keeps the points that are down. */
    private class Pad(val g: GestureRecognizer = GestureRecognizer()) {
        val pts = LinkedHashMap<Int, TouchPoint>()
        fun down(t: Long, id: Int, x: Float, y: Float): List<PointerAction> {
            pts[id] = TouchPoint(id, x, y)
            return g.onTouch(TouchEvent(if (pts.size == 1) TouchType.DOWN else TouchType.POINTER_DOWN, t, pts.values.toList(), id))
        }
        fun move(t: Long, vararg p: TouchPoint): List<PointerAction> {
            p.forEach { pts[it.id] = it }
            return g.onTouch(TouchEvent(TouchType.MOVE, t, pts.values.toList(), -1))
        }
        fun up(t: Long, id: Int): List<PointerAction> {
            val all = pts.values.toList(); pts.remove(id)
            return g.onTouch(TouchEvent(if (pts.isEmpty()) TouchType.UP else TouchType.POINTER_UP, t, all, id))
        }
        fun cancel(t: Long): List<PointerAction> {
            val all = pts.values.toList(); pts.clear()
            return g.onTouch(TouchEvent(TouchType.CANCEL, t, all, -1))
        }
        fun tap(t: Long) = down(t, 0, 50f, 50f) + up(t + 50, 0)
    }
    private fun p(id: Int, x: Float, y: Float) = TouchPoint(id, x, y)
    private val none = emptyList<PointerAction>()

    @Test fun `tap time threshold`() {
        for ((ms, tap) in listOf(199L to true, 200L to true, 201L to false)) {
            val f = Pad(); f.down(1000, 0, 10f, 10f)
            assertEquals("$ms", if (tap) listOf(ButtonDown(1)) else none, f.up(1000 + ms, 0))
            assertEquals(if (tap) 1000 + ms + 180 else null, f.g.deadline())
        }
    }

    @Test fun `tap distance threshold`() {
        for ((d, tap) in listOf(5.9f to true, 6f to true, 6.1f to false)) {
            val f = Pad(); f.down(0, 0, 0f, 0f)
            assertEquals(none, f.move(50, p(0, d, 0f)))
            assertEquals("$d", if (tap) listOf(ButtonDown(1)) else none, f.up(60, 0))
        }
    }

    @Test fun `late slop threshold`() {
        for ((d, moves) in listOf(1.4f to false, 1.5f to false, 1.6f to true)) {
            val f = Pad(); f.down(0, 0, 0f, 0f)
            assertEquals("the crossing event itself does not move", none, f.move(250, p(0, d, 0f)))
            assertEquals("$d", if (moves) 1 else 0, f.move(260, p(0, d + 0.05f - if (moves) 0f else 0.05f, 0f)).size)
        }
    }

    @Test fun `movement starts without a jump and reports real travel`() {
        val f = Pad(); f.down(0, 0, 0f, 0f)
        assertEquals(none, f.move(10, p(0, 40f, 0f)))
        assertEquals(listOf(Move(3f, -2f, 8)), f.move(18, p(0, 43f, -2f)))
        assertEquals(none, f.move(26, p(0, 43f, -2f)))
        assertEquals(listOf(Move(1f, 0f, 8)), f.move(34, p(0, 44f, -2f)))
        assertEquals(none, f.up(40, 0)); assertNull(f.g.deadline())
    }

    @Test fun `click is released after the drag window`() {
        val f = Pad(); assertEquals(listOf(ButtonDown(1)), f.tap(0))
        assertEquals(none, f.g.onTimeout(229)); assertEquals(listOf(ButtonUp(1)), f.g.onTimeout(230))
        assertEquals(none, f.g.onTimeout(500)); assertNull(f.g.deadline())
    }

    @Test fun `double and triple click`() {
        val f = Pad(); f.tap(0)
        assertEquals(listOf(ButtonUp(1), ButtonDown(1)), f.tap(100))
        assertEquals(listOf(ButtonUp(1), ButtonDown(1)), f.tap(200))
        assertEquals(430L, f.g.deadline())
    }

    @Test fun `drag window threshold also without a timeout call`() {
        for ((ms, drag) in listOf(179L to true, 180L to false, 181L to false)) {
            val f = Pad(); f.tap(0) // up at 50
            assertEquals("$ms", if (drag) none else listOf(ButtonUp(1)), f.down(50 + ms, 0, 0f, 0f))
            f.move(300, p(0, 20f, 0f))
            assertEquals(listOf(Move(5f, 0f, 10)), f.move(310, p(0, 25f, 0f)))
            assertEquals(if (drag) listOf(ButtonUp(1)) else none, f.up(400, 0))
        }
    }

    @Test fun `long still second touch holds the button until it lifts`() {
        val f = Pad(); f.tap(0); assertEquals(none, f.down(100, 0, 0f, 0f)); assertNull(f.g.deadline())
        assertEquals(none, f.move(900, p(0, 1f, 0f))); assertEquals(listOf(ButtonUp(1)), f.up(1000, 0)); assertNull(f.g.deadline())
    }

    private val right = listOf(ButtonDown(2), ButtonUp(2))

    @Test fun `right click thresholds`() {
        for ((ms, ok) in listOf(299L to true, 300L to true, 301L to false)) {
            val f = Pad(); f.down(0, 0, 0f, 0f); assertEquals(none, f.down(40, 1, 60f, 0f))
            assertEquals(none, f.up(ms - 5, 1)); assertEquals("$ms", if (ok) right else none, f.up(ms, 0))
        }
        for ((d, ok) in listOf(7.9f to true, 8f to true, 8.1f to false)) {
            val f = Pad(); f.down(0, 0, 0f, 0f); f.down(10, 1, 60f, 0f); f.move(50, p(1, 60f, d))
            f.up(80, 0); assertEquals("$d", if (ok) right else none, f.up(90, 1))
        }
    }

    @Test fun `no right click after moving or with a third finger`() {
        val f = Pad(); f.down(0, 0, 0f, 0f); f.move(20, p(0, 10f, 0f)); f.down(40, 1, 60f, 0f); f.up(60, 1); assertEquals(none, f.up(70, 0))
        val g = Pad(); g.down(0, 0, 0f, 0f); g.down(10, 1, 60f, 0f); g.down(20, 2, 90f, 0f)
        assertEquals(none, g.move(30, p(0, 0f, 90f), p(1, 60f, 90f), p(2, 90f, 90f)))
        g.up(40, 2); assertEquals(none, g.move(50, p(0, 0f, 200f), p(1, 60f, 200f))); g.up(60, 1); assertEquals(none, g.up(70, 0))
        assertEquals("next touch is normal", listOf(ButtonDown(1)), g.tap(1000))
    }

    @Test fun `second finger in the drag window and during a drag`() {
        val f = Pad(); f.tap(0); f.down(100, 0, 0f, 0f)
        assertEquals(listOf(ButtonUp(1)), f.down(120, 1, 60f, 0f)); f.up(150, 1); assertEquals(right, f.up(160, 0))
        val g = Pad(); g.tap(0); g.down(100, 0, 0f, 0f); g.move(120, p(0, 20f, 0f))
        assertEquals(listOf(ButtonUp(1)), g.down(130, 1, 60f, 0f)); g.up(150, 1); assertEquals(none, g.up(160, 0))
    }

    private fun scroll(natural: Boolean, dx: Float, dy: Float): List<PointerAction> {
        val f = Pad(); f.g.naturalScroll = natural; f.down(0, 0, 0f, 0f); f.down(10, 1, 60f, 0f)
        // Cross the slop on the chosen axis first: that part is dropped.
        val sx = if (abs(dx) > abs(dy)) 9f * Math.signum(dx) else 0f; val sy = if (sx == 0f) 9f * Math.signum(dy) else 0f
        assertEquals(none, f.move(20, p(0, sx, sy), p(1, 60 + sx, sy)))
        return f.move(30, p(0, sx + dx, sy + dy), p(1, 60 + sx + dx, sy + dy))
    }

    @Test fun `scroll direction and notches`() {
        assertEquals(listOf(Scroll(1, 0)), scroll(true, 0f, 20f)); assertEquals(listOf(Scroll(-2, 0)), scroll(true, 0f, -40f))
        assertEquals(listOf(Scroll(0, -1)), scroll(true, 30f, 0f)); assertEquals(listOf(Scroll(0, 2)), scroll(true, -60f, 0f))
        assertEquals(listOf(Scroll(-1, 0)), scroll(false, 0f, 20f)); assertEquals(listOf(Scroll(0, 1)), scroll(false, 30f, 0f))
        assertEquals(none, scroll(true, 0f, 19.9f)); assertEquals(none, scroll(true, 29.9f, 0f)); assertEquals(1, scroll(true, 0f, 20.1f).size)
    }

    @Test fun `scroll slop and axis lock`() {
        for ((d, locked) in listOf(7.9f to false, 8f to false, 8.1f to true)) {
            val f = Pad(); f.down(0, 0, 0f, 0f); f.down(10, 1, 60f, 0f); f.move(20, p(0, 0f, d), p(1, 60f, d))
            assertEquals("$d", if (locked) listOf(Scroll(1, 0)) else none, f.move(30, p(0, 0f, d + 20), p(1, 60f, d + 20)))
        }
        for ((dx, horizontal) in listOf(15f to false, 15.1f to true)) {
            val f = Pad(); f.down(0, 0, 0f, 0f); f.down(10, 1, 60f, 0f); f.move(20, p(0, dx, 10f), p(1, 60 + dx, 10f))
            val a = f.move(30, p(0, dx + 30, 40f), p(1, 90 + dx, 40f))
            assertEquals(listOf(if (horizontal) Scroll(0, -1) else Scroll(1, 0)), a)
        }
    }

    @Test fun `small scroll steps add up exactly`() {
        val f = Pad(); f.down(0, 0, 0f, 0f); f.down(10, 1, 60f, 0f); f.move(20, p(0, 0f, 10f), p(1, 60f, 10f))
        var sum = 0
        for (i in 1..200) f.move(20L + i, p(0, 0f, 10 + i.toFloat()), p(1, 60f, 10 + i.toFloat())).forEach { sum += (it as Scroll).wheel }
        assertEquals(10, sum)
    }

    @Test fun `two to one finger is silent and scrolling resumes from a new baseline`() {
        for (first in 0..1) {
            val f = Pad(); f.down(0, 0, 0f, 0f); f.down(10, 1, 60f, 0f); f.move(20, p(0, 0f, 10f), p(1, 60f, 10f))
            f.move(30, p(0, 0f, 25f), p(1, 60f, 25f)) // 15 of 20 dp
            assertEquals(none, f.up(40, first)); val rest = 1 - first
            assertEquals(none, f.move(50, p(rest, 200f, 200f)))
            assertEquals(none, f.down(60, first, 10f, 10f))
            assertEquals(none, f.move(70, p(rest, 200f, 204f), p(first, 10f, 14f)))
            assertEquals("the 15 dp carry over", listOf(Scroll(1, 0)), f.move(80, p(rest, 200f, 206f), p(first, 10f, 16f)))
            f.up(90, 0); assertEquals(none, f.up(95, 1))
        }
    }

    @Test fun `cancel leaves nothing held`() {
        val f = Pad(); f.tap(0); assertEquals(listOf(ButtonUp(1)), f.cancel(60)); assertNull(f.g.deadline())
        f.tap(1000); f.down(1100, 0, 0f, 0f); f.move(1120, p(0, 30f, 0f)); assertEquals(listOf(ButtonUp(1)), f.cancel(1130))
        f.down(2000, 0, 0f, 0f); f.down(2010, 1, 60f, 0f); assertEquals(none, f.cancel(2020))
        assertEquals(listOf(ButtonDown(1)), f.tap(3000))
    }

    @Test fun `end of the tap window on demand`() {
        val f = Pad(); assertEquals(none, f.g.endTapWindow()); f.tap(0)
        assertEquals(listOf(ButtonUp(1)), f.g.endTapWindow()); assertNull(f.g.deadline())
    }

    @Test fun `random touches always pair the buttons and never jump`() {
        repeat(2000) { seed ->
            val r = Random(seed); val f = Pad(); var t = 0L; val held = HashSet<Int>()
            fun take(a: List<PointerAction>, travel: Float) = a.forEach {
                when (it) {
                    is ButtonDown -> assertTrue("seed $seed", held.add(it.button)); is ButtonUp -> assertTrue("seed $seed", held.remove(it.button))
                    is Move -> assertTrue("seed $seed", maxOf(abs(it.dx), abs(it.dy)) <= travel + 0.001f); is Scroll -> {}
                }
            }
            repeat(60) {
                t += r.nextLong(1, 150)
                when (r.nextInt(6)) {
                    0, 1 -> (0..3).firstOrNull { it !in f.pts }?.let { take(f.down(t, it, r.nextFloat() * 300, r.nextFloat() * 300), 0f) }
                    2, 3 -> if (f.pts.isNotEmpty()) { val m = f.pts.values.map { p(it.id, it.x + r.nextFloat() * 20 - 10, it.y + r.nextFloat() * 20 - 10) }; take(f.move(t, *m.toTypedArray()), 10f) }
                    4 -> f.pts.keys.randomOrNull(r)?.let { take(f.up(t, it), 0f) }
                    5 -> if (r.nextInt(5) == 0 && f.pts.isNotEmpty()) take(f.cancel(t), 0f) else take(f.g.onTimeout(t), 0f)
                }
            }
            while (f.pts.isNotEmpty()) { t += 5; take(f.up(t, f.pts.keys.first()), 0f) }
            take(f.g.onTimeout(t + 1000), 0f); assertTrue("seed $seed", held.isEmpty())
        }
    }
}
