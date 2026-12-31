package com.btkeytrackpad.core

/** What an Xbox Series controller says about itself over Bluetooth LE (DESIGN_XBOX_TEST.md 4). */
object XboxHid {
    val REPORT_MAP: ByteArray = """
        05 01 09 05 A1 01 85 01 09 01 A1 00 09 30 09 31 15 00 27 FF FF 00 00 95
        02 75 10 81 02 C0 09 01 A1 00 09 32 09 35 15 00 27 FF FF 00 00 95 02 75
        10 81 02 C0 05 02 09 C5 15 00 26 FF 03 95 01 75 0A 81 02 15 00 25 00 75
        06 95 01 81 03 05 02 09 C4 15 00 26 FF 03 95 01 75 0A 81 02 15 00 25 00
        75 06 95 01 81 03 05 01 09 39 15 01 25 08 35 00 46 3B 01 66 14 00 75 04
        95 01 81 42 75 04 95 01 15 00 25 00 35 00 45 00 65 00 81 03 05 09 19 01
        29 0F 15 00 25 01 75 01 95 0F 81 02 15 00 25 00 75 01 95 01 81 03 05 0C
        0A B2 00 15 00 25 01 95 01 75 01 81 02 15 00 25 00 75 07 95 01 81 03 05
        0F 09 21 85 03 A1 02 09 97 15 00 25 01 75 04 95 01 91 02 15 00 25 00 75
        04 95 01 91 03 09 70 15 00 25 64 75 08 95 04 91 02 09 50 66 01 10 55 0E
        15 00 26 FF 00 75 08 95 01 91 02 09 A7 15 00 26 FF 00 75 08 95 01 91 02
        65 00 55 00 09 7C 15 00 26 FF 00 75 08 95 01 91 02 C0 C0
    """.trim().split(Regex("\\s+")).map { it.toInt(16).toByte() }.toByteArray()

    const val OUTPUT_SIZE = 8
}

/** Input report 1, without its ID. */
object XboxReport {
    const val SIZE = 16
    private const val TRIGGER_MAX = 1023
    private const val AXIS_CENTRE = 32768

    /** Bit of each button in the two button bytes. */
    private val BITS = mapOf(
        PadButton.A to 0, PadButton.B to 1, PadButton.X to 3, PadButton.Y to 4, PadButton.LB to 6, PadButton.RB to 7,
        PadButton.VIEW to 10, PadButton.MENU to 11, PadButton.GUIDE to 12, PadButton.L3 to 13, PadButton.R3 to 14,
    )

    fun of(state: PadState): ByteArray {
        val r = ByteArray(SIZE)
        fun put(at: Int, v: Int) {
            r[at] = v.toByte()
            r[at + 1] = (v shr 8).toByte()
        }
        listOf(state.lx, state.ly, state.rx, state.ry).forEachIndexed { i, axis ->
            put(2 * i, axis.coerceIn(-PadState.MAX_AXIS, PadState.MAX_AXIS) + AXIS_CENTRE)
        }
        put(8, if (state.lt) TRIGGER_MAX else 0)
        put(10, if (state.rt) TRIGGER_MAX else 0)
        r[12] = state.hat.toByte()
        put(13, BITS.entries.fold(0) { bits, (b, bit) -> if (state.has(b)) bits or (1 shl bit) else bits })
        return r
    }
}
