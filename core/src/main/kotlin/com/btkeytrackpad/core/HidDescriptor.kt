package com.btkeytrackpad.core

/** HID report descriptor (DESIGN.md 2.2): report 1 is the keyboard, report 2 the mouse. */
object HidDescriptor {
    const val ID_KEYBOARD = 1
    const val ID_MOUSE = 2

    val BYTES: ByteArray = """
        05 01 09 06 A1 01 85 01
        05 07 19 E0 29 E7 15 00 25 01
        75 01 95 08 81 02
        75 08 95 01 81 01
        05 08 19 01 29 05 75 01 95 05 91 02
        75 03 95 01 91 01
        05 07 19 00 29 65 15 00 25 65
        75 08 95 06 81 00
        C0
        05 01 09 02 A1 01 85 02 09 01 A1 00
        05 09 19 01 29 03 15 00 25 01 75 01 95 03 81 02
        75 05 95 01 81 01
        05 01 09 30 09 31 09 38 15 81 25 7F 75 08 95 03 81 06
        05 0C 0A 38 02 15 81 25 7F 75 08 95 01 81 06
        C0 C0
    """.trim().split(Regex("\\s+")).map { it.toInt(16).toByte() }.toByteArray()
}
