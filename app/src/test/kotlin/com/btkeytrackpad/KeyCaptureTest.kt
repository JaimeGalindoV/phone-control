package com.btkeytrackpad

import android.app.Activity
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import com.btkeytrackpad.core.InputSession
import com.btkeytrackpad.core.InputSink
import com.btkeytrackpad.core.InputUi
import com.btkeytrackpad.core.Key
import com.btkeytrackpad.core.KeyFrame
import com.btkeytrackpad.core.LayoutId
import com.btkeytrackpad.core.Mod
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The phone's keyboard as the app sees it: InputConnection calls in, key presses out. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35])
class KeyCaptureTest {
    private lateinit var view: KeyCaptureView
    private lateinit var ime: InputConnection
    private val sent = StringBuilder()

    @Before fun setUp() {
        view = KeyCaptureView(Robolectric.buildActivity(Activity::class.java).setup().get())
        val sink = object : InputSink {
            override fun keys(frames: List<KeyFrame>) {
                for (f in frames) if (f.key != 0) sent.append(name(f))
            }
            override fun heldModifiers(mods: Int) = Unit
            override fun move(dx: Int, dy: Int) = Unit
            override fun scroll(wheel: Int, pan: Int) = Unit
            override fun button(button: Int, down: Boolean) = Unit
            override fun releaseAll() = Unit
            override fun releaseMouse() = Unit
        }
        val ui = object : InputUi {
            override fun resetBuffer() = view.clearBuffer()
            override fun cantType(codePoints: List<Int>) = Unit
            override fun modifiersChanged() = Unit
        }
        view.session = InputSession(LayoutId.US, sink, ui).apply { onConnected(true) }
        ime = view.onCreateInputConnection(EditorInfo())
    }

    /** Letters as themselves, < for Backspace, the rest by name; ^ marks Ctrl. */
    private fun name(f: KeyFrame): String = (if (f.mods and Mod.CTRL != 0) "^" else "") + when (f.key) {
        in 4..29 -> ('a' + f.key - 4).toString()
        Key.SPACE -> "_"
        Key.BACKSPACE -> "<"
        Key.ENTER -> "[enter]"
        Key.LEFT -> "[left]"
        else -> "[${f.key}]"
    }

    private fun sends(expected: String, act: () -> Unit) {
        sent.setLength(0)
        act()
        assertEquals(expected, sent.toString())
    }

    private fun press(code: Int, meta: Int = 0) = ime.sendKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, 0, meta))

    @Test fun `composing text goes out as it changes and is corrected`() {
        sends("t") { ime.setComposingText("t", 1) }
        sends("eh") { ime.setComposingText("teh", 1) }
        sends("<<he_") { ime.commitText("the ", 1) }
        sends("") { ime.finishComposingText() }
    }

    @Test fun `a batch is sent once`() = sends("ab") {
        ime.beginBatchEdit()
        ime.commitText("abc", 1)
        ime.deleteSurroundingText(1, 0)
        assertEquals("", sent.toString())
        ime.endBatchEdit()
    }

    @Test fun `deleting more than the buffer holds`() {
        sends("ab") { ime.commitText("ab", 1) }
        sends("<<<") { ime.deleteSurroundingText(3, 0) }
        sends("<") { ime.deleteSurroundingText(1, 0) }
        sends("<<") { ime.deleteSurroundingTextInCodePoints(2, 0) }
    }

    @Test fun `deleting around a word in progress`() {
        ime.commitText("a ", 1)
        ime.setComposingText("hola", 1)
        sends("<<<<<hola") { ime.deleteSurroundingText(1, 0) }
        sends("<<<<<hola") { ime.deleteSurroundingText(5, 0) }
        assertEquals("hola", view.buffer.toString())
    }

    @Test fun `backspace key, also with nothing before the caret`() {
        sends("<") { press(KeyEvent.KEYCODE_DEL) }
        ime.commitText("ab", 1)
        sends("<") { press(KeyEvent.KEYCODE_DEL) }
        assertEquals("a", view.buffer.toString())
        sends("[left]") { ime.setSelection(0, 0) }
        sends("<") { press(KeyEvent.KEYCODE_DEL) }
        assertEquals("a", view.buffer.toString())
    }

    @Test fun `selecting sends nothing and backspace deletes the selection`() {
        ime.commitText("hola", 1)
        sends("") { ime.setSelection(1, 4) }
        sends("<<<") { press(KeyEvent.KEYCODE_DEL) }
    }

    @Test fun `enter empties the buffer`() {
        sends("a[enter]") { ime.commitText("a\n", 1) }
        assertEquals("", view.buffer.toString())
        sends("b[enter]") { ime.commitText("b", 1); ime.performEditorAction(EditorInfo.IME_ACTION_DONE) }
        assertEquals("", view.buffer.toString())
    }

    @Test fun `key events inside a batch keep their order`() = sends("ab[enter]") {
        ime.beginBatchEdit()
        ime.commitText("ab", 1)
        press(KeyEvent.KEYCODE_ENTER)
        ime.endBatchEdit()
    }

    @Test fun `physical keyboard`() {
        sends("a") { press(KeyEvent.KEYCODE_A) }
        sends("^c") { press(KeyEvent.KEYCODE_C, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON) }
        sends("^<") { press(KeyEvent.KEYCODE_DEL, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON) }
        assertEquals(false, view.handleKey(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP)))
    }

    @Test fun `on-screen Ctrl`() {
        view.session.tapModifier(Mod.CTRL)
        sends("^c") { ime.setComposingText("c", 1) }
        assertEquals("", view.buffer.toString())
        sends("d") { ime.setComposingText("d", 1) }
    }
}
