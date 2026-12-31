package com.btkeytrackpad.core

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

/** AC-7 (counting) and AC-8. */
class TextMirrorTest {
    /** Text field on the laptop; receives only what can be typed. */
    private class Field {
        val sb = StringBuilder(); var caret = 0
        fun apply(ops: List<EditOp>) = ops.forEach { op ->
            when (op) {
                is EditOp.Backspace -> { assertTrue("zero op", op.n > 0); assertTrue("Backspace(${op.n}) eats text outside the buffer", op.n <= caret)
                    sb.delete(caret - op.n, caret); caret -= op.n }
                is EditOp.Left -> { assertTrue("zero op", op.n > 0); assertTrue("Left too far", op.n <= caret); caret -= op.n }
                is EditOp.Right -> { assertTrue("zero op", op.n > 0); assertTrue("Right too far", caret + op.n <= sb.length); caret += op.n }
                is EditOp.Insert -> { assertTrue("empty insert", op.text.isNotEmpty())
                    assertTrue("split surrogate pair", wellFormed(op.text))
                    val r = keep(op.text); sb.insert(caret, r); caret += r.length }
            }
        }
    }
    companion object {
        fun keep(s: String) = buildString { s.codePoints().forEach { if (SpecTables.typable(it)) appendCodePoint(it) } }
        fun wellFormed(s: String) = s.codePoints().noneMatch { it in 0xD800..0xDFFF }
    }
    private fun check(m: TextMirror, f: Field, new: String, caret: Int): List<EditOp> {
        val old = "'${m.text}'@${m.caret} -> '$new'@$caret"
        val ops = m.update(new, caret)
        try { f.apply(ops) } catch (e: AssertionError) { throw AssertionError("$old $ops: ${e.message}") }
        assertEquals("$old $ops", keep(new), f.sb.toString())
        assertEquals("$old $ops caret", keep(new.substring(0, caret)).length, f.caret)
        assertEquals(new, m.text); assertEquals(caret, m.caret)
        return ops
    }

    @Test fun `typing, autocorrect and suggestions at the end`() {
        val m = TextMirror(); val f = Field()
        assertEquals(listOf(EditOp.Insert("t")), check(m, f, "t", 1))
        assertEquals(listOf(EditOp.Insert("eh")), check(m, f, "teh", 3))
        assertEquals(listOf(EditOp.Backspace(2), EditOp.Insert("he ")), check(m, f, "the ", 4))
        assertEquals(listOf(EditOp.Backspace(1)), check(m, f, "the", 3))
        assertEquals(emptyList<EditOp>(), check(m, f, "the", 3))
        check(m, f, "", 0)
    }

    @Test fun `caret moves`() {
        val m = TextMirror(); val f = Field(); check(m, f, "hola 😀 mundo", 13)
        assertEquals(listOf(EditOp.Left(5)), check(m, f, "hola 😀 mundo", 8))
        assertEquals("the emoji never arrived, so only the spaces count", listOf(EditOp.Left(2)), check(m, f, "hola 😀 mundo", 4))
        assertEquals("nothing to cross", emptyList<EditOp>(), check(m, f, "hola 😀 mundo", 4))
        assertEquals(listOf(EditOp.Right(1)), check(m, f, "hola 😀 mundo", 5))
        assertEquals("only an emoji between", emptyList<EditOp>(), check(m, f, "hola 😀 mundo", 7))
    }

    @Test fun `edits in the middle`() {
        val m = TextMirror(); val f = Field(); check(m, f, "abcd", 4)
        assertEquals(listOf(EditOp.Left(2), EditOp.Backspace(1), EditOp.Insert("X")), check(m, f, "aXcd", 2))
        assertEquals(listOf(EditOp.Insert("Y")), check(m, f, "aXYcd", 3))
        assertEquals("caret to the end after a middle fix", listOf(EditOp.Backspace(1), EditOp.Right(2)), check(m, f, "aXcd", 4))
    }

    @Test fun `AC-7 emoji are passed on for the notice but never backspaced`() {
        val m = TextMirror(); val f = Field(); check(m, f, "a", 1)
        val ops = check(m, f, "a😀", 3)
        assertTrue("translator must see it to report it", ops.any { it is EditOp.Insert && "😀" in it.text })
        assertEquals("same high surrogate", 0, check(m, f, "a😁", 3).count { it is EditOp.Backspace })
        assertEquals(emptyList<EditOp>(), check(m, f, "a", 1))
        assertEquals(listOf(EditOp.Backspace(1)), check(m, f, "", 0))
    }

    @Test fun `reset is silent and starts from nothing`() {
        val m = TextMirror(); m.update("hello", 5); m.reset()
        assertEquals("", m.text); assertEquals(0, m.caret)
        assertEquals(listOf(EditOp.Insert("x")), m.update("x", 1))
    }

    @Test fun `AC-8 random edits`() {
        val alphabet = listOf("a", "b", "a", "ñ", "á", " ", "\n", "😀", "😁", "🎉", "中", "\u0301", "€", "aa", "ab", "\r")
        repeat(3000) { seed ->
            val r = Random(seed); val m = TextMirror(); val f = Field(); val b = StringBuilder(); var c = 0
            fun snap(i: Int) = if (i in 1 until b.length && b[i].isLowSurrogate() && b[i - 1].isHighSurrogate()) i - 1 else i
            try { repeat(40) {
                when (r.nextInt(7)) {
                    0, 1 -> { val s = alphabet.random(r); b.insert(c, s); c += s.length }
                    2 -> { val a = snap(r.nextInt(c + 1)); b.delete(a, c); c = a }                       // delete before the caret
                    3 -> c = snap(r.nextInt(b.length + 1))
                    4 -> { val a = snap(r.nextInt(b.length + 1)); val e = maxOf(a, snap(r.nextInt(b.length + 1)))  // replace any range
                        val s = List(r.nextInt(4)) { alphabet.random(r) }.joinToString(""); b.replace(a, e, s); c = a + s.length }
                    5 -> { val a = snap(r.nextInt(b.length + 1)); val s = alphabet.random(r); b.insert(a, s); c = b.length }
                    6 -> c = b.length
                }
                check(m, f, b.toString(), c)
                if (r.nextInt(60) == 0) { m.reset(); b.setLength(0); c = 0; f.sb.setLength(0); f.caret = 0 }
            } } catch (e: Throwable) { throw AssertionError("seed $seed: ${e.message}", e) }
        }
    }

    @Test fun `custom typable predicate is honoured`() {
        val m = TextMirror { it != 'z'.code }
        m.update("azb", 3)
        assertEquals(listOf(EditOp.Backspace(2)), m.update("", 0))
    }
}
