package com.btkeytrackpad

import android.text.Editable
import android.text.Selection
import android.view.KeyEvent
import android.view.inputmethod.BaseInputConnection
import com.btkeytrackpad.core.Key

/** What the phone's keyboard talks to. Every change ends in [KeyCaptureView.sync], once per batch. */
class CaptureInputConnection(private val view: KeyCaptureView) : BaseInputConnection(view, true) {
    private var depth = 0

    override fun getEditable(): Editable = view.buffer

    override fun beginBatchEdit(): Boolean {
        depth++
        return true
    }

    override fun endBatchEdit(): Boolean {
        if (depth == 0) return false
        if (--depth == 0) view.sync()
        return depth > 0
    }

    private inline fun edit(change: () -> Boolean): Boolean {
        beginBatchEdit()
        try {
            return change()
        } finally {
            endBatchEdit()
        }
    }

    override fun commitText(text: CharSequence, newCursorPosition: Int) = edit { super.commitText(text, newCursorPosition) }
    override fun setComposingText(text: CharSequence, newCursorPosition: Int) = edit { super.setComposingText(text, newCursorPosition) }
    override fun setComposingRegion(start: Int, end: Int) = edit { super.setComposingRegion(start, end) }
    override fun finishComposingText() = edit { super.finishComposingText() }
    override fun setSelection(start: Int, end: Int) = edit { super.setSelection(start, end) }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        val missing = beforeLength - firstDeletable()
        return delete(missing) { super.deleteSurroundingText(beforeLength, afterLength) }
    }

    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean {
        val available = Character.codePointCount(view.buffer, 0, firstDeletable())
        // The base class refuses to delete more than there is.
        return delete(beforeLength - available) { super.deleteSurroundingTextInCodePoints(minOf(beforeLength, available), afterLength) }
    }

    /** Deletes in the buffer, then on the laptop what the buffer does not hold. */
    private inline fun delete(missing: Int, change: () -> Boolean): Boolean {
        // Backspace works at the caret, so with a word in progress before it, it would eat that word instead.
        val wordInProgress = getComposingSpanStart(view.buffer).let { it >= 0 && it < Selection.getSelectionEnd(view.buffer) }
        val result = edit(change)
        if (missing > 0 && !wordInProgress) {
            flush()
            view.session.backspace(missing)
        }
        return result
    }

    /** Text before the caret and the word being composed, which deleteSurroundingText leaves alone. */
    private fun firstDeletable(): Int {
        val caret = minOf(Selection.getSelectionStart(view.buffer), Selection.getSelectionEnd(view.buffer)).coerceAtLeast(0)
        val composing = getComposingSpanStart(view.buffer)
        return if (composing in 0 until caret) composing else caret
    }

    override fun sendKeyEvent(event: KeyEvent): Boolean {
        flush()
        return view.handleKey(event) || super.sendKeyEvent(event)
    }

    /** Inside a batch, what was typed before a key goes out before it. */
    private fun flush() {
        if (depth > 0) view.sync()
    }

    override fun performEditorAction(actionCode: Int): Boolean {
        flush()
        view.session.specialKey(Key.ENTER)
        return true
    }
}
