package com.btkeytrackpad.core

enum class LatchState { OFF, ONCE, LOCKED }

/** On-screen Ctrl, Alt, Win and Shift: tap = next key only, long press = locked. */
class ModifierLatch {
    private var once = 0
    private var held = 0

    fun state(mod: Int): LatchState = when {
        held and mod != 0 -> LatchState.LOCKED
        once and mod != 0 -> LatchState.ONCE
        else -> LatchState.OFF
    }

    /** True = the caller sends the Win key alone. */
    fun tap(mod: Int): Boolean = when (state(mod)) {
        LatchState.OFF -> { once = once or mod; false }
        LatchState.ONCE -> { once = once and mod.inv(); mod == Mod.WIN }
        LatchState.LOCKED -> { held = held and mod.inv(); false }
    }

    fun longPress(mod: Int) {
        once = once and mod.inv()
        held = held or mod
    }

    fun active(): Int = once or held
    fun locked(): Int = held
    fun consumeOnce() { once = 0 }

    fun clear() {
        once = 0
        held = 0
    }
}
