package com.btkeytrackpad

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.Selection
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import com.btkeytrackpad.core.InputSession
import com.btkeytrackpad.core.Key
import com.btkeytrackpad.core.Mod

/** An invisible text field: the phone's keyboard writes here and [InputSession] repeats it on the laptop. */
@SuppressLint("ViewConstructor")
class KeyCaptureView(context: Context) : View(context) {
    lateinit var session: InputSession

    /** No suggestions or corrections, for passwords and commands. */
    var exactTyping = false

    /** Shared by all connections, so a late call on an old one still lands in the same text. */
    val buffer: Editable = Editable.Factory.getInstance().newEditable("")
    private val imm = context.getSystemService(InputMethodManager::class.java)
    private var sentText = ""
    private val restart = Runnable { imm.restartInput(this) }

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        defaultFocusHighlightEnabled = false
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        Selection.setSelection(buffer, 0)
    }

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(out: EditorInfo): InputConnection {
        out.inputType = if (exactTyping) {
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        } else {
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        out.imeOptions = EditorInfo.IME_ACTION_NONE or EditorInfo.IME_FLAG_NO_ENTER_ACTION or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN or
            EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        out.initialSelStart = Selection.getSelectionStart(buffer)
        out.initialSelEnd = Selection.getSelectionEnd(buffer)
        if (Build.VERSION.SDK_INT >= 30) out.setInitialSurroundingText(buffer)
        return CaptureInputConnection(this)
    }

    /** The keyboard has to ask again for the type of field. */
    fun setTypingMode(exact: Boolean) {
        exactTyping = exact
        session.reset()
        imm.restartInput(this)
    }

    /** Empties the text and tells the keyboard to forget it. */
    fun clearBuffer() {
        sentText = ""
        BaseInputConnection.removeComposingSpans(buffer)
        buffer.clear()
        Selection.setSelection(buffer, 0)
        removeCallbacks(restart)
        post(restart)
    }

    /** Sends the changes to the laptop and reports the caret back to the keyboard. */
    fun sync() {
        val start = Selection.getSelectionStart(buffer)
        val end = Selection.getSelectionEnd(buffer)
        val text = buffer.toString()
        // Selecting text on the phone selects nothing on the laptop.
        if (start == end || text != sentText) {
            sentText = text
            session.onBuffer(text, end.coerceAtLeast(0), BaseInputConnection.getComposingSpanStart(buffer) >= 0)
        }
        imm.updateSelection(
            this, Selection.getSelectionStart(buffer), Selection.getSelectionEnd(buffer),
            BaseInputConnection.getComposingSpanStart(buffer), BaseInputConnection.getComposingSpanEnd(buffer),
        )
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent) = handleKey(event) || super.onKeyDown(keyCode, event)
    override fun onKeyUp(keyCode: Int, event: KeyEvent) = handles(event) || super.onKeyUp(keyCode, event)

    /** Key events from a physical keyboard, or from a phone keyboard that sends them. */
    fun handleKey(event: KeyEvent): Boolean {
        if (!handles(event)) return false
        if (event.action != KeyEvent.ACTION_DOWN) return true
        val mods = shortcutMods(event)
        val special = specialKey(event.keyCode)
        when {
            event.keyCode == KeyEvent.KEYCODE_DEL -> deleteBack(mods or shift(event))
            special != null -> session.specialKey(special, mods or shift(event), repeat = event.repeatCount > 0)
            mods != 0 -> plainChar(event)?.let { session.chord(it, mods or shift(event)) }
            else -> insert(event.unicodeChar and CHARACTER_MASK)
        }
        return true
    }

    private fun handles(event: KeyEvent): Boolean = when (event.keyCode) {
        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_POWER,
        KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE -> false
        KeyEvent.KEYCODE_DEL -> true
        else -> specialKey(event.keyCode) != null || event.unicodeChar != 0 || (shortcutMods(event) != 0 && plainChar(event) != null)
    }

    private fun plainChar(event: KeyEvent): Int? = event.getUnicodeChar(0).takeIf { it > 0 }

    private fun deleteBack(mods: Int) {
        val start = Selection.getSelectionStart(buffer)
        val end = Selection.getSelectionEnd(buffer)
        if (!session.backspaceKey(mods, selection = start != end)) return
        when {
            start != end -> buffer.delete(minOf(start, end), maxOf(start, end))
            start > 0 -> buffer.delete(Character.offsetByCodePoints(buffer, start, -1), start)
        }
        sync()
    }

    private fun insert(codePoint: Int) {
        val start = Selection.getSelectionStart(buffer)
        val end = Selection.getSelectionEnd(buffer)
        buffer.replace(minOf(start, end), maxOf(start, end), String(Character.toChars(codePoint)))
        sync()
    }

    /** Right Alt is AltGr and only picks a character. */
    private fun shortcutMods(e: KeyEvent): Int {
        val altGr = e.metaState and KeyEvent.META_ALT_RIGHT_ON != 0
        return (if (e.isCtrlPressed && !altGr) Mod.CTRL else 0) or
            (if (e.isAltPressed && !altGr) Mod.ALT else 0) or
            (if (e.isMetaPressed) Mod.WIN else 0)
    }

    private fun shift(e: KeyEvent) = if (e.isShiftPressed) Mod.SHIFT else 0

    private fun specialKey(keyCode: Int): Int? = when (keyCode) {
        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> Key.ENTER
        KeyEvent.KEYCODE_TAB -> Key.TAB
        KeyEvent.KEYCODE_ESCAPE -> Key.ESC
        KeyEvent.KEYCODE_DPAD_LEFT -> Key.LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> Key.RIGHT
        KeyEvent.KEYCODE_DPAD_UP -> Key.UP
        KeyEvent.KEYCODE_DPAD_DOWN -> Key.DOWN
        KeyEvent.KEYCODE_MOVE_HOME -> Key.HOME
        KeyEvent.KEYCODE_MOVE_END -> Key.END
        KeyEvent.KEYCODE_PAGE_UP -> Key.PAGE_UP
        KeyEvent.KEYCODE_PAGE_DOWN -> Key.PAGE_DOWN
        KeyEvent.KEYCODE_FORWARD_DEL -> Key.DELETE
        in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> Key.F1 + keyCode - KeyEvent.KEYCODE_F1
        else -> null
    }

    private companion object {
        /** Drops the flag that marks a combining accent. */
        const val CHARACTER_MASK = 0x7FFFFFFF
    }
}
