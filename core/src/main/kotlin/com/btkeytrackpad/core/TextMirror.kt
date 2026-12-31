package com.btkeytrackpad.core

sealed interface EditOp {
    data class Backspace(val n: Int) : EditOp
    data class Insert(val text: String) : EditOp
    data class Left(val n: Int) : EditOp
    data class Right(val n: Int) : EditOp
}

/**
 * Follows the phone's text buffer and says which keys bring the laptop to the same text (DESIGN.md 5).
 * Counts only code points the laptop received, so a skipped emoji is never backspaced.
 */
class TextMirror(private val isTypable: (Int) -> Boolean = Typable::isTypable) {
    var text: String = ""
        private set

    /** UTF-16 index. */
    var caret: Int = 0
        private set

    fun update(newText: String, newCaret: Int): List<EditOp> {
        val old = text
        val oldCaret = caret
        text = newText
        caret = newCaret

        val ops = ArrayList<EditOp>()
        if (old == newText) {
            ops.move(old, oldCaret, newCaret)
            return ops
        }
        val atEnd = oldCaret == old.length && newCaret == newText.length
        val prefix = commonPrefix(old, newText)
        val suffix = if (atEnd) 0 else commonSuffix(old, newText, prefix)
        val oldEnd = old.length - suffix
        val newEnd = newText.length - suffix

        ops.move(old, oldCaret, oldEnd)
        val removed = received(old, prefix, oldEnd)
        if (removed > 0) ops.add(EditOp.Backspace(removed))
        if (newEnd > prefix) ops.add(EditOp.Insert(newText.substring(prefix, newEnd)))
        ops.move(newText, newEnd, newCaret)
        return ops
    }

    fun reset() {
        text = ""
        caret = 0
    }

    private fun MutableList<EditOp>.move(s: String, from: Int, to: Int) {
        val n = received(s, minOf(from, to), maxOf(from, to))
        if (n > 0) add(if (to < from) EditOp.Left(n) else EditOp.Right(n))
    }

    private fun received(s: String, from: Int, to: Int): Int =
        s.substring(from, to).codePoints().filter { isTypable(it) }.count().toInt()

    private fun commonPrefix(a: String, b: String): Int {
        var p = 0
        while (p < a.length && p < b.length && a[p] == b[p]) p++
        return if (splitsPair(a, p) || splitsPair(b, p)) p - 1 else p
    }

    private fun commonSuffix(a: String, b: String, prefix: Int): Int {
        val max = minOf(a.length, b.length) - prefix
        var s = 0
        while (s < max && a[a.length - 1 - s] == b[b.length - 1 - s]) s++
        return if (splitsPair(a, a.length - s) || splitsPair(b, b.length - s)) s - 1 else s
    }

    private fun splitsPair(s: String, i: Int): Boolean =
        i in 1 until s.length && s[i - 1].isHighSurrogate() && s[i].isLowSurrogate()
}
