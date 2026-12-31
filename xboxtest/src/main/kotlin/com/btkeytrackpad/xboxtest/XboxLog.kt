package com.btkeytrackpad.xboxtest

import android.os.SystemClock
import com.btkeytrackpad.R
import java.util.Locale

/** The lines of the list, in order. */
enum class Check(val label: Int) {
    LE(R.string.check_le),
    HID(R.string.check_hid),
    INFO(R.string.check_info),
    BATTERY(R.string.check_battery),
    ADVERTISING(R.string.check_advertising),
    LAPTOP(R.string.check_laptop),
    PAIRED(R.string.check_paired),
    PNP(R.string.check_pnp),
    MAP(R.string.check_map),
    SUBSCRIBED(R.string.check_subscribed),
    RUMBLE(R.string.check_rumble),
}

enum class Mark { PENDING, OK, FAILED }
enum class Detail { NO_NAME, REFUSED, GONE }

/** [code] is Android's error number. */
data class Line(val mark: Mark = Mark.PENDING, val detail: Detail? = null, val code: Int? = null, val atMs: Long = 0, val map: MapRead? = null)

/** What was offered at the last read of the report map. How much of it the laptop got depends on the [mtu], null = unknown. */
data class MapRead(val bytes: Int, val offset: Int, val mtu: Int?)

/**
 * What has happened since the app started, for the screen and for the copied report. It never gets an address, a name
 * or anything typed. Written on the Bluetooth thread and read on the main one.
 */
class XboxLog(private val onChange: () -> Unit) {
    private val startedAt = SystemClock.elapsedRealtime()
    private val lines = Check.values().associateWith { Line() }.toMutableMap()
    private val openings = ArrayDeque(listOf(Events()))
    private var opens = 0

    private fun elapsed() = SystemClock.elapsedRealtime() - startedAt

    @Synchronized fun lines(): Map<Check, Line> = lines.toMap()
    @Synchronized fun events(): List<String> = openings.flatMap { it.lines() }

    fun ok(c: Check, detail: Detail? = null) = set(c, Line(Mark.OK, detail, null, elapsed()))
    fun failed(c: Check, code: Int?) = set(c, Line(Mark.FAILED, if (code == null) Detail.REFUSED else null, code, elapsed()))
    fun pending(c: Check) = set(c, Line())

    fun map(read: MapRead) {
        ok(Check.MAP)
        synchronized(this) { lines[Check.MAP] = lines.getValue(Check.MAP).copy(map = read) }
        onChange()
    }

    private fun set(c: Check, line: Line) {
        synchronized(this) {
            val old = lines.getValue(c)
            if (old.mark == line.mark && old.detail == line.detail && old.code == line.code) return
            lines[c] = line
            note(c.name.lowercase() + " " + line.mark.name.lowercase() + (line.code?.let { " code $it" } ?: line.detail?.let { " ${it.name.lowercase()}" } ?: ""))
        }
        onChange()
    }

    fun event(text: String) {
        synchronized(this) { note(text) }
        onChange()
    }

    private fun note(text: String) = openings.last().add(text, elapsed())

    /** The events since one opening of the server: the first ones, which tell most, and the newest. */
    private class Events {
        private class Event(val text: String, val atMs: Long) { var count = 1 }

        private val first = ArrayList<Event>()
        private val newest = ArrayDeque<Event>()
        private var leftOut = 0

        fun add(text: String, atMs: Long) {
            val last = newest.lastOrNull() ?: first.lastOrNull()
            if (last?.text == text) {
                last.count++
                return
            }
            val e = Event(text, atMs)
            if (first.size < FIRST_EVENTS) {
                first += e
                return
            }
            if (newest.size == NEWEST_EVENTS) {
                newest.removeFirst()
                leftOut++
            }
            newest += e
        }

        fun lines() = first.map(::line) + (if (leftOut > 0) listOf("... $leftOut left out") else emptyList()) + newest.map(::line)

        private fun line(e: Event) = seconds(e.atMs) + " s " + e.text + if (e.count > 1) " x${e.count}" else ""
    }

    fun opened() {
        synchronized(this) {
            for (c in SERVER_CHECKS) lines[c] = Line()
            if (openings.size == MAX_OPENINGS) openings.removeFirst()
            openings += Events()
        }
        event("server open ${++opens}")
    }

    fun instances(ids: List<String>) = event("instances $opens: " + ids.joinToString(" "))

    fun closed() {
        gone()
        event("server closed")
    }

    /** Pairing, reading and rumble keep their mark: they did happen. */
    fun gone() {
        if (lines().getValue(Check.LAPTOP).mark == Mark.OK) set(Check.LAPTOP, Line(Mark.PENDING, Detail.GONE, null, elapsed()))
        synchronized(this) {
            lines[Check.SUBSCRIBED] = Line()
            lines[Check.ADVERTISING] = Line()
        }
        onChange()
    }

    companion object {
        private const val FIRST_EVENTS = 200
        private const val NEWEST_EVENTS = 100
        private const val MAX_OPENINGS = 10 // more would not fit on the clipboard
        private val SERVER_CHECKS = listOf(Check.LE, Check.HID, Check.INFO, Check.BATTERY, Check.ADVERTISING)
        fun seconds(ms: Long): String = String.format(Locale.ROOT, "%.1f", ms / 1000.0)
    }
}
