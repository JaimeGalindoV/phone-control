package com.btkeytrackpad.core

import org.junit.Assert.*
import org.junit.Test

/** AC-9, AC-14 and AC-21 on a simulated laptop: session, scheduler and Windows together. */
class InputSessionTest {
    private class Rig(layout: LayoutId = LayoutId.ES_LATAM) : InputSink, InputUi {
        val host = WindowsHost(layout); val queue = ReportScheduler(); val cant = ArrayList<Int>()
        var resets = 0; var releases = 0; var latchCalls = 0; val clicks = ArrayList<Pair<Int, String>>(); var button = 0; val clickMods = ArrayList<Int>(); var lastMods = 0
        var x = 0; var wheel = 0; val rows = ArrayList<OutReport>(); var now = 0L
        val s = InputSession(layout, this, this).apply { onConnected(true) }
        var buf = ""
        override fun keys(frames: List<KeyFrame>) = queue.keys(frames)
        override fun heldModifiers(mods: Int) = queue.setHeldModifiers(mods)
        override fun move(dx: Int, dy: Int) = queue.move(dx, dy)
        override fun scroll(wheel: Int, pan: Int) = queue.scroll(wheel, pan)
        override fun button(button: Int, down: Boolean) = queue.button(button, down)
        override fun releaseAll() { releases++; if (s.connected) queue.releaseAll().forEach { deliver(it); queue.onSendResult(it.id, true) } }
        override fun releaseMouse() = queue.releaseMouse().forEach { deliver(it); queue.onSendResult(it.id, true) }
        override fun resetBuffer() { resets++; buf = "" }
        override fun cantType(codePoints: List<Int>) { cant += codePoints }
        override fun modifiersChanged() { latchCalls++ }
        fun deliver(r: OutReport) {
            rows += r
            if (r.id == 1) { lastMods = r.data[0].toInt(); host.keyboard(r.data) } else {
                val b = r.data[0].toInt(); if (b and button.inv() != 0) { clicks += (b and button.inv()) to host.text; clickMods += lastMods }; button = b; x += r.data[1]; wheel += r.data[3] }
        }
        fun drain() { while (queue.hasWork()) { queue.tick(now).forEach(::deliver); now += 8 } }
        fun ime(text: String, caret: Int = text.length, composing: Boolean = true) { buf = text; s.onBuffer(text, caret, composing) }
        fun add(t: String) = ime(buf + t)
        fun tap(t: Long, id: Int = 0) { touch(TouchType.DOWN, t); touch(TouchType.UP, t + 40) }
        fun touch(type: TouchType, t: Long, x: Float = 0f) = s.onTouch(TouchEvent(type, t, listOf(TouchPoint(0, x, 0f)), 0))
    }

    @Test fun `typing, autocorrect and emoji`() {
        val r = Rig(); r.add("t"); r.add("eh"); r.ime("the "); r.ime("the 😀"); r.ime("the "); r.ime("the ñandú"); r.drain()
        assertEquals("the ñandú", r.host.text); assertEquals(listOf(0x1F600), r.cant)
    }

    @Test fun `AC-9 backspace beyond the buffer`() {
        val r = Rig(); r.add("hola"); r.s.reset(); r.s.backspace(1); r.s.backspace(2); r.drain(); assertEquals("h", r.host.text)
        r.s.backspace(100); r.drain(); assertEquals(1 + 2 + 32, r.host.downs.count { it.usage == Key.BACKSPACE })
    }

    @Test fun `enter resets the buffer and special keys too`() {
        val r = Rig(); val n = r.resets; r.add("a\n"); assertEquals(n + 1, r.resets); r.add("b"); r.s.specialKey(Key.ENTER); r.add("c"); r.drain()
        assertEquals("a\nb\nc", r.host.text)
        r.ime("x".repeat(1001), composing = true); assertEquals(1001, r.buf.length); r.ime("x".repeat(1002), composing = false); assertEquals("", r.buf)
    }

    @Test fun `AC-21 one-shot and locked modifiers`() {
        val r = Rig(); r.add("w"); r.s.tapModifier(Mod.CTRL); r.add("c"); r.add("d"); r.drain()
        assertEquals(listOf(Pos(1, 6)), r.host.chords); assertEquals("wd", r.host.text); assertEquals(LatchState.OFF, r.s.modifier(Mod.CTRL))
        r.s.lockModifier(Mod.ALT); r.s.specialKey(Key.TAB); r.s.specialKey(Key.TAB); r.drain()
        assertEquals("Alt stays down between Tabs", 4, r.lastMods); assertEquals(listOf(Pos(4, 0x2B), Pos(4, 0x2B)), r.host.chords.drop(1))
        r.s.tapModifier(Mod.ALT); r.drain(); r.host.assertIdle()
        r.s.tapModifier(Mod.WIN); r.s.tapModifier(Mod.WIN); r.drain(); assertTrue(r.rows.any { it.id == 1 && it.data[0].toInt() == Mod.WIN && it.data[2].toInt() == 0 }); r.host.assertIdle()
        assertEquals("wd", r.host.text)
    }

    @Test fun `G-10 modifiers with backspace, enter and accents`() {
        val r = Rig(); r.add("hola"); r.s.tapModifier(Mod.CTRL); assertFalse(r.s.backspaceKey()); r.s.tapModifier(Mod.CTRL); r.s.backspace(1)
        r.s.tapModifier(Mod.ALT); r.s.specialKey(Key.ENTER); r.drain()
        assertEquals(listOf(Pos(1, 0x2A), Pos(1, 0x2A), Pos(4, 0x28)), r.host.chords)
        val u = Rig(); u.s.tapModifier(Mod.SHIFT); u.add("á"); u.add("é"); u.s.lockModifier(Mod.SHIFT); u.add("ñ"); u.add("ó"); u.add("1"); u.s.tapModifier(Mod.SHIFT); u.add("1"); u.drain()
        assertEquals("ÁéÑÓ!1", u.host.text); u.host.assertIdle()
        val c = Rig(); c.s.tapModifier(Mod.CTRL); c.add("á"); c.drain(); assertEquals(listOf('á'.code), c.cant); assertEquals("", c.host.text)
    }

    @Test fun `type, tap, type and the button is up before the next key`() {
        val r = Rig(); r.add("ab"); r.tap(0); assertNotNull(r.s.deadline()); r.add("cd"); assertNull(r.s.deadline()); r.drain()
        assertEquals(listOf(1 to "ab"), r.clicks); assertEquals("abcd", r.host.text)
        val up = r.rows.indexOfLast { it.id == 2 }; val c = r.rows.indexOfFirst { it.id == 1 && it.data[2].toInt() == 6 }; assertTrue(up < c); assertEquals(0, r.button)
    }

    @Test fun `clicks take locked modifiers and leave one-shot ones`() {
        val r = Rig(); r.s.lockModifier(Mod.CTRL); r.s.tapModifier(Mod.SHIFT); r.s.click(1); r.drain()
        assertEquals(listOf(Mod.CTRL), r.clickMods); assertEquals(LatchState.ONCE, r.s.modifier(Mod.SHIFT))
    }

    @Test fun `AC-14 release all and touch cancel`() {
        val r = Rig(); r.s.lockModifier(Mod.CTRL); r.add("abc"); r.tap(0); repeat(3) { r.queue.tick(r.now).forEach(r::deliver) }
        r.s.releaseAll(); r.drain(); r.host.assertIdle(); assertEquals(0, r.button); assertEquals(LatchState.OFF, r.s.modifier(Mod.CTRL)); assertNull(r.s.deadline())
        val sent = r.rows.size; r.touch(TouchType.MOVE, 200, 80f); r.touch(TouchType.UP, 220); assertEquals(sent, r.rows.size)
        r.touch(TouchType.CANCEL, 230); r.drain(); r.tap(1000); r.drain(); assertEquals(1, r.button); r.touch(TouchType.DOWN, 1100); r.touch(TouchType.CANCEL, 1120); assertEquals(0, r.button)
    }

    @Test fun `nothing is sent or kept while disconnected`() {
        val r = Rig(); r.s.onConnected(false); r.ime("hola"); r.s.specialKey(Key.ENTER); r.s.tapModifier(Mod.CTRL); r.s.backspace(1); r.s.click(1); r.tap(0); r.s.type("x"); r.s.releaseAll()
        assertFalse(r.queue.hasWork()); assertTrue(r.rows.isEmpty()); r.s.onConnected(true); r.ime("a"); r.drain(); assertEquals("a", r.host.text)
    }

    @Test fun `backspace key`() {
        val r = Rig(); assertFalse(r.s.backspaceKey()); assertTrue(r.s.backspaceKey(selection = true)); r.add("ab"); assertTrue(r.s.backspaceKey())
        r.ime("ab", 0); assertFalse("caret at the start", r.s.backspaceKey()); r.drain(); assertEquals(2, r.host.downs.count { it.usage == Key.BACKSPACE })
        r.ime("ab", 2); assertFalse(r.s.backspaceKey(Mod.CTRL)); assertEquals("", r.buf); r.drain(); assertEquals(Pos(1, 0x2A), r.host.chords.single())
        r.s.onConnected(false); assertFalse(r.s.backspaceKey()); assertFalse(r.s.backspaceKey(selection = true))
    }

    @Test fun `a whole word with Ctrl active sends nothing`() {
        val r = Rig(); r.s.tapModifier(Mod.CTRL); r.add("copiar"); assertFalse(r.queue.hasWork() && run { r.drain(); r.host.downs.isNotEmpty() })
        assertEquals("", r.buf); assertEquals(LatchState.ONCE, r.s.modifier(Mod.CTRL)); r.add("c"); r.drain(); assertEquals(listOf(Pos(1, 6)), r.host.chords)
    }

    @Test fun `only shift is text`() {
        val r = Rig(LayoutId.ES_ES); r.s.tapModifier(Mod.SHIFT); r.add("árbol"); r.s.tapModifier(Mod.SHIFT); r.add("@"); r.s.tapModifier(Mod.SHIFT); r.add("ß"); r.drain(); assertEquals("Árbol@ß", r.host.text)
        r.s.tapModifier(Mod.SHIFT); r.add("\n"); r.drain(); assertEquals(Pos(2, 0x28), r.host.downs.last())
        val c = Rig(); c.host.caps = true; c.s.onLeds(c.host.leds); c.s.lockModifier(Mod.SHIFT); c.add("ñandú 1€"); c.s.tapModifier(Mod.SHIFT); c.add("x"); c.drain(); assertEquals("ÑANDÚ !€x", c.host.text)
    }

    @Test fun `a held key keeps the modifiers of its first press`() {
        val r = Rig(); r.s.tapModifier(Mod.CTRL); r.s.specialKey(Key.LEFT); r.s.specialKey(Key.LEFT, repeat = true); r.s.specialKey(Key.LEFT, repeat = true); r.drain()
        assertEquals(List(3) { Pos(1, Key.LEFT) }, r.host.chords); val n = r.resets; r.s.tapModifier(Mod.CTRL); r.s.tapModifier(Mod.CTRL)
        r.s.specialKey(Key.TAB); assertEquals("empty buffer: the keyboard is not restarted", n, r.resets)
    }

    @Test fun `modifier right after a tap lets go of the button first`() {
        for (lock in listOf(false, true)) { val r = Rig(); r.tap(0); if (lock) r.s.lockModifier(Mod.CTRL) else r.s.tapModifier(Mod.CTRL); r.s.specialKey(Key.TAB); r.drain()
            val up = r.rows.indexOfLast { it.id == 2 }; assertEquals(0, r.rows[up].data[0].toInt()); assertTrue(up < r.rows.indexOfFirst { it.id == 1 && it.data[0].toInt() != 0 }) }
    }

    @Test fun `release all forgets the NumLock tap and the test line turns modifiers off`() {
        val r = Rig(LayoutId.US); r.s.onLeds(HostLeds(false, false, false)); r.add("ñ"); r.s.releaseAll(); r.add("ñ"); r.drain(); assertEquals(1, r.rows.count { it.id == 1 && it.data[2].toInt() == 0x53 })
        val c = Rig(); c.s.lockModifier(Mod.CTRL); c.s.type("hola"); c.drain(); assertEquals("hola", c.host.text); assertEquals(LatchState.OFF, c.s.modifier(Mod.CTRL)); c.host.assertIdle()
    }

    @Test fun `test line arrives in every layout`() {
        for (l in LayoutId.values()) { val r = Rig(l); val line = "ñ Ñ á ü ¿? ¡! @ # / ( ) [ ] { }"; r.s.type(line); r.drain(); assertEquals(line, r.host.text) }
    }

    @Test fun `trackpad moves the pointer`() {
        val r = Rig(); r.touch(TouchType.DOWN, 0); assertFalse(r.touch(TouchType.MOVE, 10, 20f)); assertTrue(r.touch(TouchType.MOVE, 20, 30f)); r.drain(); assertEquals(32, r.x)
    }
}
