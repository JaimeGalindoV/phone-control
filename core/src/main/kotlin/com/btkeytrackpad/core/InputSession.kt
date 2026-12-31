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
        if (connected) sink.releaseAll()
        forgetInput()
    }

    /** Starts a new text buffer. Call it too when the typing mode changes. */
    fun reset() {
        mirror.reset()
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
            if (text.isNotEmpty()) reset()
            return
        }
        var startOver = !composing && text.length > MAX_BUFFER
        val ops = mirror.update(text, caret)
        val onlyDeletes = ops.none { it is EditOp.Insert }
        for (op in ops) {
            when (op) {
                is EditOp.Backspace -> {
                    startOver = startOver || (onlyDeletes && latch.active() != 0)
                    if (onlyDeletes) keyWithModifiers(Key.BACKSPACE, 0, op.n) else send(translator.key(Key.BACKSPACE, count = op.n))
                }
                is EditOp.Left -> send(translator.key(Key.LEFT, count = op.n))
                is EditOp.Right -> send(translator.key(Key.RIGHT, count = op.n))
                is EditOp.Insert -> startOver = insert(op.text) || startOver
            }
        }
        if (startOver) reset()
    }

    /** Backspaces that reach text the phone's buffer does not hold. */
    fun backspace(count: Int) {
        if (!connected || count <= 0) return
        val shortcut = latch.active() != 0
        keyWithModifiers(Key.BACKSPACE, 0, count.coerceAtMost(MAX_EXTRA_BACKSPACES))
        if (shortcut) reset()
    }

    /** Enter, arrows, Esc and the like. [mods] are those held on a physical keyboard. */
    fun specialKey(usage: Int, mods: Int = 0) {
        if (!connected) return
        keyWithModifiers(usage, mods, 1)
        reset()
    }

    /** A character typed on a physical keyboard while holding [mods]. */
    fun chord(codePoint: Int, mods: Int) {
        if (!connected) return
        val frames = translator.chord(codePoint, mods or latch.active())
        if (frames != null) send(frames) else ui.cantType(listOf(codePoint))
        useUpModifiers()
        reset()
    }

    /** Types [text] as it is, for checking the layout. */
    fun type(text: String) {
        if (!connected) return
        latch.consumeOnce()
        ui.modifiersChanged()
        plain(text)
        reset()
    }

    /** True when the phone's buffer has to start again. */
    private fun insert(text: String): Boolean {
        if (latch.active() == 0) {
            plain(text)
            return '\n' in text
        }
        var rest = text
        while (rest.isNotEmpty() && latch.active() != 0) {
            val cp = rest.codePointAt(0)
            rest = rest.substring(Character.charCount(cp))
            withModifiers(cp)
            useUpModifiers()
        }
        if (rest.isNotEmpty()) plain(rest)
        return true
    }

    private fun withModifiers(cp: Int) {
        val mods = latch.active()
        if (mods == Mod.SHIFT && Character.isLetter(cp)) { // á and ñ need the capital, not one key plus Shift
            val upper = Character.toUpperCase(cp).takeIf { Typable.isTypable(it) } ?: cp
            val locked = latch.locked()
            if (locked != 0) sink.heldModifiers(0)
            plain(String(Character.toChars(upper)))
            if (locked != 0) sink.heldModifiers(locked)
            return
        }
        val frames = translator.chord(cp, mods)
        if (frames != null) send(frames) else ui.cantType(listOf(cp))
    }

    private fun plain(text: String) {
        val t = translator.text(text)
        send(t.frames)
        if (t.skipped.isNotEmpty()) ui.cantType(t.skipped)
    }

    private fun keyWithModifiers(usage: Int, mods: Int, count: Int) {
        send(translator.key(usage, mods or latch.active(), count))
        useUpModifiers()
    }

    private fun send(frames: List<KeyFrame>) {
        if (frames.isEmpty()) return
        run(recognizer.endTapWindow())
        sink.keys(frames)
    }

    // --- key row ---

    fun tapModifier(mod: Int) {
        if (!connected) return
        val alone = latch.tap(mod)
        sink.heldModifiers(latch.locked())
        if (alone) {
            send(listOf(KeyFrame(mod, 0), KeyFrame(0, 0)))
            reset()
        }
        ui.modifiersChanged()
    }

    fun lockModifier(mod: Int) {
        if (!connected) return
        latch.longPress(mod)
        sink.heldModifiers(latch.locked())
        ui.modifiersChanged()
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
