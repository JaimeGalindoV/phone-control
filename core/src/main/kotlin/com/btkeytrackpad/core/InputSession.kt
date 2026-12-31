package com.btkeytrackpad.core

/** Where input goes: the report queue of the connected laptop. */
interface InputSink {
    fun keys(frames: List<KeyFrame>)
    fun heldModifiers(mods: Int)
    fun move(dx: Int, dy: Int)
    fun scroll(wheel: Int, pan: Int)
    fun button(button: Int, down: Boolean)
    fun releaseAll()
    fun releaseMouse()
}

/** What the screen has to do. */
interface InputUi {
    /** Empty the phone's text buffer and restart its keyboard. Nothing is sent to the laptop. */
    fun resetBuffer()
    fun cantType(codePoints: List<Int>)
    fun modifiersChanged()
}

/**
 * Joins the phone's text buffer, the key row and the trackpad to the laptop (DESIGN.md 5 to 7).
 * Input is dropped while not connected. Use it from one thread.
 */
class InputSession(
    layout: LayoutId,
    private val sink: InputSink,
    private val ui: InputUi,
    gestures: GestureConfig = GestureConfig(),
) {
    private val translator = TextTranslator(layout)
    private val mirror = TextMirror()
    private val latch = ModifierLatch()
    private val recognizer = GestureRecognizer(gestures)
    private val accelerator = PointerAccelerator()

    /** The last text given to [onBuffer], to know whether the phone's buffer is empty. */
    private var buffer = ""

    /** Modifiers of the first press of a key that is being held. */
    private var heldKeyMods = 0

    var connected = false
        private set

    var layout: LayoutId
        get() = translator.layout
        set(value) {
            translator.layout = value
            reset()
        }

    var sensitivity: Float by accelerator::sensitivity
    var naturalScroll: Boolean by recognizer::naturalScroll

    fun modifier(mod: Int): LatchState = latch.state(mod)
    fun onLeds(leds: HostLeds?) = translator.onLeds(leds)

    /** Nothing is sent: when the link drops there is nobody to send to. */
    fun onConnected(connected: Boolean) {
        this.connected = connected
        translator.onLeds(null)
        forgetInput()
    }

    /** Lets go of everything on the laptop, for leaving the screen or losing the focus. */
    fun releaseAll() {
        sink.releaseAll()
        translator.forgetNumLock()
        forgetInput()
    }

    /** Starts a new text buffer. Does not bother the phone's keyboard if the buffer is already empty. */
    fun reset() {
        mirror.reset()
        if (buffer.isEmpty()) return
        buffer = ""
        ui.resetBuffer()
    }

    private fun forgetInput() {
        latch.clear()
        recognizer.reset()
        accelerator.reset()
        ui.modifiersChanged()
        reset()
    }

    // --- phone keyboard ---

    /** The phone's text buffer changed. [composing] = its keyboard is still working on a word. */
    fun onBuffer(text: String, caret: Int, composing: Boolean) {
        if (!connected) {
            if (text.isNotEmpty()) ui.resetBuffer()
            return
        }
        buffer = text
        val ops = mirror.update(text, caret)
        val shortcut = latch.active() != 0 && ops.any { it is EditOp.Insert || it is EditOp.Backspace }
        val onlyDeletes = ops.none { it is EditOp.Insert }
        for (op in ops) when (op) {
            is EditOp.Backspace -> if (onlyDeletes) key(Key.BACKSPACE, latch.active(), op.n) else send(translator.key(Key.BACKSPACE, count = op.n))
            is EditOp.Left -> send(translator.key(Key.LEFT, count = op.n))
            is EditOp.Right -> send(translator.key(Key.RIGHT, count = op.n))
            is EditOp.Insert -> insert(op.text)
        }
        val newLine = ops.any { it is EditOp.Insert && ('\n' in it.text || '\t' in it.text) }
        if (shortcut || newLine || (!composing && text.length > MAX_BUFFER)) reset()
    }

    /**
     * Backspace pressed on the phone. True = the app deletes the selection, or the character before the caret, from
     * its buffer and calls [onBuffer]. False = already handled here.
     */
    fun backspaceKey(mods: Int = 0, selection: Boolean = false): Boolean {
        if (!connected) return false
        val active = mods or latch.active()
        if (active == 0 && (selection || mirror.caret > 0)) return true
        key(Key.BACKSPACE, active, 1)
        if (active != 0) reset()
        return false
    }

    /** Backspaces that reach text the phone's buffer does not hold. */
    fun backspace(count: Int) {
        if (!connected || count <= 0) return
        val mods = latch.active()
        key(Key.BACKSPACE, mods, count.coerceAtMost(MAX_EXTRA_BACKSPACES))
        if (mods != 0) reset()
    }

    /** Enter, arrows, Esc and the like. [mods] are those held on a physical keyboard; [repeat] = the key is still down. */
    fun specialKey(usage: Int, mods: Int = 0, repeat: Boolean = false) {
        if (!connected) return
        if (!repeat) heldKeyMods = mods or latch.active()
        key(usage, heldKeyMods, 1)
        reset()
    }

    /** A character typed on a physical keyboard while holding [mods]. */
    fun chord(codePoint: Int, mods: Int) {
        if (!connected) return
        shortcut(codePoint, mods or latch.active())
        reset()
    }

    /** The test line: types [text] with every modifier off. */
    fun type(text: String) {
        if (!connected) return
        run(recognizer.endTapWindow())
        latch.clear()
        sink.heldModifiers(0)
        ui.modifiersChanged()
        send(translator.text(text))
        reset()
    }

    private fun insert(text: String) {
        val mods = latch.active()
        when {
            mods == 0 -> send(translator.text(text))
            mods == Mod.SHIFT -> insertShifted(text)
            text.codePointCount(0, text.length) == 1 -> shortcut(text.codePointAt(0), mods)
            // A whole word must not become a shortcut plus loose text: nothing is sent and the modifiers stay.
            else -> Unit
        }
    }

    /** Only Shift is active, which is still typing text. */
    private fun insertShifted(text: String) {
        val locked = latch.locked()
        if (locked != 0) {
            // A Shift that is really held would spoil dead keys and Alt codes.
            run(recognizer.endTapWindow())
            sink.heldModifiers(0)
            text.codePoints().forEach { send(translator.shifted(it)) }
            sink.heldModifiers(locked)
            return
        }
        val first = text.codePointAt(0)
        send(translator.shifted(first))
        useUpModifiers()
        send(translator.text(text.substring(Character.charCount(first))))
    }

    private fun shortcut(codePoint: Int, mods: Int) {
        val frames = translator.chord(codePoint, mods)
        if (frames != null) send(frames) else ui.cantType(listOf(codePoint))
        useUpModifiers()
    }

    private fun key(usage: Int, mods: Int, count: Int) {
        send(translator.key(usage, mods, count))
        useUpModifiers()
    }

    private fun send(t: Translation) {
        send(t.frames)
        if (t.skipped.isNotEmpty()) ui.cantType(t.skipped)
    }

    private fun send(frames: List<KeyFrame>) {
        if (frames.isEmpty()) return
        run(recognizer.endTapWindow())
        sink.keys(frames)
    }

    // --- key row ---

    fun tapModifier(mod: Int) {
        if (!connected) return
        run(recognizer.endTapWindow())
        val alone = latch.tap(mod)
        sink.heldModifiers(latch.locked())
        if (alone) send(listOf(KeyFrame(mod, 0), KeyFrame(0, 0)))
        ui.modifiersChanged()
        reset()
    }

    fun lockModifier(mod: Int) {
        if (!connected) return
        run(recognizer.endTapWindow())
        latch.longPress(mod)
        sink.heldModifiers(latch.locked())
        ui.modifiersChanged()
        reset()
    }

    private fun useUpModifiers() {
        if (latch.active() == latch.locked()) return
        latch.consumeOnce()
        ui.modifiersChanged()
    }

    // --- trackpad ---

    /** True when the touch did something on the laptop. */
    fun onTouch(e: TouchEvent): Boolean {
        if (!connected) return false
        val actions = recognizer.onTouch(e)
        run(actions)
        if (e.type == TouchType.UP || e.type == TouchType.CANCEL) accelerator.reset()
        if (e.type == TouchType.CANCEL) sink.releaseMouse()
        return actions.isNotEmpty()
    }

    /** When to call [onTimeout]; null = no need. */
    fun deadline(): Long? = recognizer.deadline()

    fun onTimeout(nowMs: Long) = run(recognizer.onTimeout(nowMs))

    /** A whole click, for accessibility services. */
    fun click(button: Int) {
        if (!connected) return
        run(recognizer.endTapWindow() + PointerAction.ButtonDown(button) + PointerAction.ButtonUp(button))
    }

    private fun run(actions: List<PointerAction>) {
        for (a in actions) when (a) {
            is PointerAction.Move -> accelerator.apply(a.dx, a.dy, a.dtMs).let { sink.move(it.dx, it.dy) }
            is PointerAction.Scroll -> sink.scroll(a.wheel, a.pan)
            is PointerAction.ButtonDown -> {
                sink.button(a.button, true)
                reset() // the click may have moved the laptop's caret
            }
            is PointerAction.ButtonUp -> sink.button(a.button, false)
        }
    }

    private companion object {
        const val MAX_BUFFER = 1000
        const val MAX_EXTRA_BACKSPACES = 32
    }
}
