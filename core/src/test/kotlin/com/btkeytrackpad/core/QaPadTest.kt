package com.btkeytrackpad.core

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

/** QA: the controller against a second reading of DESIGN_CONTROLLER.md 6.1, 6.2 and 3.3, written apart from the code. */
class QaPadTest {
    private class Down(val area: String, val cx: Double, val cy: Double, val t: Long, val click: Boolean) { var x = 0.0; var y = 0.0; var still = true }

    /** The expected state, straight from the tables. Works in unscaled dp. */
    private class Model(val w: Double, val h: Double) {
        val k = min(min(w / 640, h / 360), 1.35); val top = (h - 360 * k) / 2; val r = w / k
        val fingers = LinkedHashMap<Int, Down>(); val taps = HashMap<String, Long>()
        fun u(p: TouchPoint) = p.x / k to (p.y - top) / k
        private fun box(x: Double, y: Double, cx: Double, cy: Double, a: Double, b: Double) = abs(x - cx) <= a && abs(y - cy) <= b
        fun area(x: Double, y: Double): String? = when {
            box(x, y, 60.0, 36.0, 44.0, 24.0) -> "LT"; box(x, y, 156.0, 36.0, 44.0, 24.0) -> "LB"
            box(x, y, r - 156, 36.0, 44.0, 24.0) -> "RB"; box(x, y, r - 60, 36.0, 44.0, 24.0) -> "RT"
            box(x, y, r / 2 - 28, 36.0, 24.0, 24.0) || box(x, y, r / 2 + 28, 36.0, 24.0, 24.0) -> "VIEWS"
            hypot(x - r / 2 + 64, y - 100) <= 28 -> "VIEW"; hypot(x - r / 2, y - 100) <= 28 -> "GUIDE"; hypot(x - r / 2 - 64, y - 100) <= 28 -> "MENU"
            hypot(x - 56, y - 262) <= 28 -> "L3"; hypot(x - r + 56, y - 262) <= 28 -> "R3"
            hypot(x - r + 112, y - 150) <= 86 -> "FACE"; hypot(x - 236, y - 270) <= 72 -> "DPAD"
            x in 16.0..200.0 && y in 76.0..232.0 -> "LS"; hypot(x - r + 236, y - 270) <= 76 -> "RS"; else -> null
        }
        private fun off(f: Down) = hypot(f.x - f.cx, f.y - f.cy) / 56
        fun down(id: Int, p: TouchPoint, t: Long) {
            val (x, y) = u(p); val a = area(x, y) ?: return
            if (a == "VIEWS" || a in setOf("LS", "RS", "DPAD") && fingers.values.any { it.area == a }) return
            val hi = h / k - top / k; val f = Down(a, x.coerceIn(56.0, r - 56), y.coerceIn(56 - top / k, hi - 56), t, taps.remove(a)?.let { t - it <= 250 } == true)
            f.x = x; f.y = y; f.still = off(f) <= 0.08; fingers[id] = f
        }
        fun move(ps: List<TouchPoint>) = ps.forEach { p -> fingers[p.id]?.let { f -> u(p).let { f.x = it.first; f.y = it.second }; if (off(f) > 0.08) f.still = false } }
        fun up(id: Int, t: Long) { val f = fingers.remove(id) ?: return; if ((f.area == "LS" || f.area == "RS") && f.still && t - f.t <= 200) taps[f.area] = t }
        fun state(): PadState {
            var s = PadState(); fun press(b: PadButton) { s = s.copy(buttons = s.buttons or (1 shl b.ordinal)) }
            for (f in fingers.values) when (f.area) {
                "LT" -> s = s.copy(lt = true); "RT" -> s = s.copy(rt = true)
                "FACE" -> for ((b, dx, dy) in listOf(Triple(PadButton.A, 0, 46), Triple(PadButton.B, 46, 0), Triple(PadButton.X, -46, 0), Triple(PadButton.Y, 0, -46))) if (hypot(f.x - (r - 112 + dx), f.y - (150 + dy)) <= 40) press(b)
                "DPAD" -> { val dx = f.x - 236; val dy = f.y - 270
                    if (hypot(dx, dy) > 12) s = s.copy(hat = (((atan2(dx, -dy) * 180 / PI + 360 + 22.5) % 360) / 45).toInt() + 1) }
                "LS", "RS" -> { val d = off(f); val p = if (d <= 0.08) 0.0 else min(1.0, (d - 0.08) / 0.92) * 32767
                    val x = if (p == 0.0) 0 else ((f.x - f.cx) / (56 * d) * p).roundToInt(); val y = if (p == 0.0) 0 else ((f.y - f.cy) / (56 * d) * p).roundToInt()
                    s = if (f.area == "LS") s.copy(lx = x, ly = y) else s.copy(rx = x, ry = y); if (f.click) press(if (f.area == "LS") PadButton.L3 else PadButton.R3) }
                else -> press(PadButton.valueOf(f.area))
            }
            return s
        }
    }

    private fun same(a: PadState, b: PadState) = a.copy(lx = 0, ly = 0, rx = 0, ry = 0) == b.copy(lx = 0, ly = 0, rx = 0, ry = 0) &&
        abs(a.lx - b.lx) <= 3 && abs(a.ly - b.ly) <= 3 && abs(a.rx - b.rx) <= 3 && abs(a.ry - b.ry) <= 3

    @Test fun `random play matches a second reading of the design`() {
        val seen = HashMap<String, Int>()
        for (seed in 0 until 4_000) {
            val rnd = Random(seed); val (w, h) = listOf(640 to 360, 800 to 360, 844 to 380, 915 to 412, 960 to 600, 740 to 340)[seed % 6]
            var got = PadState(); var releases = 0
            val s = ControllerSession(object : PadSink { override fun pad(state: PadState) { got = state }; override fun releasePad() { got = PadState(); releases++ } },
                object : PadUi { override fun padChanged(state: PadState) {}; override fun pressed() {} })
            s.layout = PadLayout(w.toFloat(), h.toFloat()); s.onConnected(true)
            val m = Model(w.toDouble(), h.toDouble()); val down = LinkedHashMap<Int, TouchPoint>(); var t = 0L; var last: TouchPoint? = null
            repeat(60) { step ->
                t += listOf(8, 40, 120, 200, 250)[rnd.nextInt(5)]
                val free = (0..4).firstOrNull { it !in down }
                when (val action = rnd.nextInt(10)) {
                    in 0..3 -> if (free != null) {
                        val again = last; val p = if (again != null && rnd.nextInt(2) == 0) TouchPoint(free, again.x, again.y) else TouchPoint(free, rnd.nextFloat() * w, rnd.nextFloat() * h)
                        val first = down.isEmpty(); down[free] = p; m.down(free, p, t)
                        s.onTouch(TouchEvent(if (first) TouchType.DOWN else TouchType.POINTER_DOWN, t, down.values.toList(), free))
                    }
                    in 4..6 -> if (down.isNotEmpty()) {
                        val reach = listOf(3f, 30f, 200f)[rnd.nextInt(3)]
                        for ((id, p) in down.toList()) down[id] = TouchPoint(id, (p.x + (rnd.nextFloat() - .5f) * reach).coerceIn(0f, w.toFloat()), (p.y + (rnd.nextFloat() - .5f) * reach).coerceIn(0f, h.toFloat()))
                        m.move(down.values.toList()); s.onTouch(TouchEvent(TouchType.MOVE, t, down.values.toList(), -1))
                    }
                    in 7..8 -> if (down.isNotEmpty()) {
                        val id = down.keys.random(rnd); val all = down.values.toList(); last = down.remove(id); m.up(id, t)
                        s.onTouch(TouchEvent(if (down.isEmpty()) TouchType.UP else TouchType.POINTER_UP, t, all, id))
                    }
                    else -> if (rnd.nextInt(4) == 0) { m.fingers.clear(); m.taps.clear(); val before = releases
                        when (rnd.nextInt(3)) { 0 -> s.releaseAll(); 1 -> s.onConnected(true); else -> s.layout = PadLayout(w.toFloat(), h.toFloat()) }
                        assertEquals(before + 1, releases) }
                    else action
                }
                val want = m.state(); m.fingers.values.forEach { seen.merge(it.area + if (it.click) "+click" else "", 1, Int::plus) }
                assertTrue("seed $seed step $step ${w}x$h\nwant $want\ngot  $got", same(want, got))
            }
        }
        println("controls exercised: $seen"); assertEquals(seen.toString(), 15, seen.size)
    }

    /** Session and scheduler together, with failures and interruptions: what the laptop has at the end is neutral, and no press is too short. */
    @Test fun `from fingers to the laptop`() = repeat(2_000) { seed ->
        val rnd = Random(seed); val sched = PadScheduler(); var now = 0L; var ok = true; val got = ArrayList<Pair<Long, ByteArray>>(); val cuts = ArrayList<Long>()
        fun send(r: OutReport) { if (ok) got += now to r.data; assertEquals(SendOutcome.NONE, sched.onSendResult(ok)) }
        val s = ControllerSession(object : PadSink { override fun pad(state: PadState) = sched.submit(state); override fun releasePad() { cuts += now; send(sched.releaseAll()) } },
            object : PadUi { override fun padChanged(state: PadState) {}; override fun pressed() {} })
        s.onConnected(true); val l = s.layout; var p = TouchPoint(0, 0f, 0f); var isDown = false
        fun ev(type: TouchType) = s.onTouch(TouchEvent(type, now, listOf(p), 0))
        val places = listOf(PadControl.LT, PadControl.LB, PadControl.MENU, PadControl.L3, PadControl.LEFT_STICK).map(l::center) + l.faceCenter(PadButton.A) + (236f to 220f)
        repeat(150) {
            repeat(rnd.nextInt(3)) {
                if (isDown) { if (rnd.nextInt(3) == 0) { p = TouchPoint(0, p.x + 20, p.y); ev(TouchType.MOVE) } else { ev(if (rnd.nextInt(9) == 0) TouchType.CANCEL else TouchType.UP); isDown = false } }
                else { places.random(rnd).let { p = TouchPoint(0, it.first, it.second) }; ev(TouchType.DOWN); isDown = true }
            }
            if (rnd.nextInt(30) == 0) { s.releaseAll(); isDown = false }
            ok = rnd.nextInt(6) > 0; now += 8; sched.tick(now)?.let(::send)
        }
        ok = true; if (isDown) ev(TouchType.UP); var guard = 0
        while (sched.hasWork()) { now += 8; sched.tick(now)?.let(::send); assertTrue("seed $seed", guard++ < 5_000) }
        assertArrayEquals("seed $seed", ByteArray(13), got.last().second)
        fun bits(d: ByteArray) = List(11) { d[11 + it / 8].toInt() shr it % 8 and 1 } + (d[8].toInt() and 1) + (d[9].toInt() and 1) + d[10].toInt()
        for (i in 0..13) { var v = 0; var at = -1_000L
            for ((t, d) in got) { val n = bits(d)[i]; if (n == v) continue
                if (n == 0) assertTrue("seed $seed input $i up after ${t - at}", t - at >= 32 || cuts.any { it in at..t })
                if (v == 0) assertTrue("seed $seed input $i pressed again after ${t - at}", t - at >= 16)
                v = n; at = t } }
    }
}
