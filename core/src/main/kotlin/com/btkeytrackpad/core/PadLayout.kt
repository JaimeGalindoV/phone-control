package com.btkeytrackpad.core

import kotlin.math.abs
import kotlin.math.hypot

enum class PadControl { LT, LB, RB, RT, VIEW, GUIDE, MENU, L3, R3, FACE, DPAD, LEFT_STICK, RIGHT_STICK, KEYBOARD, MORE }

/**
 * Where each control is and which one a finger lands on, in dp of a safe area of [width] x [height]
 * (DESIGN_CONTROLLER.md 6.1). Everything grows with [k]; the block is centred when height is left over.
 */
class PadLayout(val width: Float, val height: Float) {
    val k: Float = minOf(width / BASE_WIDTH, height / BASE_HEIGHT, MAX_SCALE)
    private val top = (height - BASE_HEIGHT * k) / 2

    fun center(c: PadControl): Pair<Float, Float> = when (c) {
        PadControl.LT -> left(60f, 36f)
        PadControl.LB -> left(156f, 36f)
        PadControl.RB -> right(156f, 36f)
        PadControl.RT -> right(60f, 36f)
        PadControl.KEYBOARD -> middle(-28f, 36f)
        PadControl.MORE -> middle(28f, 36f)
        PadControl.VIEW -> middle(-64f, 100f)
        PadControl.GUIDE -> middle(0f, 100f)
        PadControl.MENU -> middle(64f, 100f)
        PadControl.LEFT_STICK -> left(112f, 150f)
        PadControl.FACE -> right(112f, 150f)
        PadControl.DPAD -> left(236f, 270f)
        PadControl.RIGHT_STICK -> right(236f, 270f)
        PadControl.L3 -> left(56f, 262f)
        PadControl.R3 -> right(56f, 262f)
    }

    /** Only A, B, X and Y. */
    fun faceCenter(b: PadButton): Pair<Float, Float> {
        val (x, y) = center(PadControl.FACE)
        val d = FACE_OFFSET * k
        return when (b) {
            PadButton.A -> x to y + d
            PadButton.B -> x + d to y
            PadButton.X -> x - d to y
            PadButton.Y -> x to y - d
            else -> throw IllegalArgumentException("$b is not in the group")
        }
    }

    /** The control a finger lands on. Where two areas overlap, the first of [HIT_ORDER] wins. */
    fun hit(x: Float, y: Float): PadControl? = HIT_ORDER.firstOrNull { touches(it, x, y) }

    private fun touches(c: PadControl, x: Float, y: Float): Boolean {
        val (cx, cy) = center(c)
        val dx = (x - cx) / k
        val dy = (y - cy) / k
        return when (c) {
            PadControl.LT, PadControl.LB, PadControl.RB, PadControl.RT -> inBox(dx, dy, SHOULDER_WIDTH / 2, SHOULDER_HEIGHT / 2)
            PadControl.KEYBOARD, PadControl.MORE -> inBox(dx, dy, TOP_BUTTON / 2, TOP_BUTTON / 2)
            PadControl.VIEW, PadControl.GUIDE, PadControl.MENU, PadControl.L3, PadControl.R3 -> within(dx, dy, SMALL_TOUCH)
            PadControl.FACE -> within(dx, dy, FACE_TOUCH)
            PadControl.DPAD -> within(dx, dy, DPAD_TOUCH)
            PadControl.RIGHT_STICK -> within(dx, dy, RIGHT_STICK_TOUCH)
            PadControl.LEFT_STICK -> dx >= -96 - EPS && dx <= 88 + EPS && dy >= -74 - EPS && dy <= 82 + EPS // x 16..200, y 76..232
        }
    }

    private fun left(x: Float, y: Float) = x * k to top + y * k
    private fun right(x: Float, y: Float) = width - x * k to top + y * k
    private fun middle(x: Float, y: Float) = width / 2 + x * k to top + y * k

    companion object {
        private const val BASE_WIDTH = 640f
        private const val BASE_HEIGHT = 360f
        private const val MAX_SCALE = 1.35f

        /** Room for rounding, so that a limit includes its exact value. */
        internal const val EPS = 0.001f

        // Sizes as drawn, before scaling.
        const val SHOULDER_WIDTH = 88f
        const val SHOULDER_HEIGHT = 48f
        const val TOP_BUTTON = 48f
        const val SMALL_RADIUS = 24f
        const val FACE_RADIUS = 28f
        const val DPAD_RADIUS = 60f
        const val STICK_RADIUS = 64f

        private const val FACE_OFFSET = 46f
        const val SMALL_TOUCH = 28f
        const val FACE_TOUCH = 86f
        const val DPAD_TOUCH = 72f
        const val RIGHT_STICK_TOUCH = 76f

        private val HIT_ORDER = listOf(
            PadControl.LT, PadControl.LB, PadControl.RB, PadControl.RT, PadControl.KEYBOARD, PadControl.MORE,
            PadControl.VIEW, PadControl.GUIDE, PadControl.MENU, PadControl.L3, PadControl.R3,
            PadControl.FACE, PadControl.DPAD, PadControl.LEFT_STICK, PadControl.RIGHT_STICK,
        )

        private fun within(dx: Float, dy: Float, radius: Float) = hypot(dx, dy) <= radius + EPS
        private fun inBox(dx: Float, dy: Float, x: Float, y: Float) = abs(dx) <= x + EPS && abs(dy) <= y + EPS
    }
}
