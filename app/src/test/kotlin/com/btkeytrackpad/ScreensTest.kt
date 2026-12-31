package com.btkeytrackpad

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import com.btkeytrackpad.core.ConnEvent
import com.btkeytrackpad.core.Host
import com.btkeytrackpad.core.TimerId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Every phase draws its text and buttons, and nothing smaller than 48 dp can be tapped. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "es-w400dp-h800dp-xhdpi")
class ScreensTest {
    private val laptop = Host("AA:BB:CC:DD:EE:FF", "Thunderobot 911X")

    /** Android's own Bluetooth is absent here, so the connection is driven by its events. */
    private fun activity(vararg events: ConnEvent): MainActivity {
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        a.onConnEvent(ConnEvent.Started(true, true, true, null, emptyList()))
        events.forEach(a::onConnEvent)
        return a
    }

    private fun texts(v: View): List<String> = when {
        v.visibility != View.VISIBLE -> emptyList()
        v is TextView -> listOf(v.text.toString())
        v is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    private fun check(name: String, a: Activity, vararg expected: Int) {
        val root = a.findViewById<ViewGroup>(android.R.id.content)
        val w = root.resources.displayMetrics.widthPixels
        val h = root.resources.displayMetrics.heightPixels
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, w, h)
        val shown = texts(root)
        for (id in expected) assertTrue("$name: ${a.getString(id)} in $shown", shown.any { a.getString(id).substringBefore("%").substringBefore("<") in it })
        controls(root) { v -> assertTrue("$name: ${v.javaClass.simpleName} ${v.width}x${v.height}", v.width >= v.dp(48) && v.height >= v.dp(48)) }
        System.getenv("SCREENSHOTS")?.let { dir ->
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(b))
            File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private fun controls(v: View, check: (View) -> Unit) {
        if (v.visibility != View.VISIBLE) return
        if (v.isClickable) check(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) controls(v.getChildAt(i), check)
    }

    private val pairing = arrayOf(ConnEvent.ConnectTapped, ConnEvent.ProxyReady, ConnEvent.Registered(true), ConnEvent.DiscoverableResult(true, 300))
    private fun known(permission: Boolean = true, bt: Boolean = true) = ConnEvent.Started(true, permission, bt, laptop, listOf(laptop))

    @Test fun setup() = check("setup", activity(), R.string.setup_title, R.string.setup_body, R.string.setup_button)

    @Test fun `setup with a laptop already paired`() =
        check("setup-paired", activity(ConnEvent.BondedList(listOf(laptop))), R.string.already_paired, R.string.try_button)

    @Test fun permission() = check("permission", activity(known(permission = false)), R.string.permission, R.string.permission_allow)

    @Test fun `only a second refusal blocks the permission`() {
        val a = activity(known(permission = false))
        val app = shadowOf(a.application)
        val asked = arrayOf("android.permission.BLUETOOTH_CONNECT", "android.permission.BLUETOOTH_ADVERTISE")
        fun answer(mayAskAgain: Boolean) {
            shadowOf(a.packageManager).setShouldShowRequestPermissionRationale(asked[0], mayAskAgain)
            a.onRequestPermissionsResult(1, asked, intArrayOf(-1, -1))
        }
        app.denyPermissions(*asked)
        answer(false)
        check("dismissed", a, R.string.permission_allow)
        answer(true)
        check("refused", a, R.string.permission_allow)
        answer(false)
        check("blocked", a, R.string.permission_settings)
    }

    @Test fun bluetoothOff() = check("bt-off", activity(known(bt = false)), R.string.bt_off, R.string.bt_turn_on)

    @Test fun waiting() {
        val a = activity(*pairing)
        check("waiting", a, R.string.waiting_title, R.string.waiting_2, R.string.waiting_3, R.string.waiting_time, R.string.cancel)
        assertTrue(a.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0)
        a.onConnEvent(ConnEvent.CancelTapped)
        assertFalse(a.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0)
    }

    @Test fun busy() {
        val fail = arrayOf(ConnEvent.Registered(false), ConnEvent.TimerFired(TimerId.REGISTER_RETRY))
        check("busy", activity(known(), *fail, *fail, *fail, ConnEvent.Registered(false)), R.string.busy, R.string.retry)
    }

    @Test fun unsupported() = check("unsupported", activity(known(), ConnEvent.ProfileUnavailable), R.string.unsupported, R.string.retry)

    @Test fun unreachable() {
        val a = activity(known(), ConnEvent.Registered(true))
        check("connecting", a, R.string.connecting)
        repeat(3) {
            a.onConnEvent(ConnEvent.HostDisconnected(laptop.address))
            a.onConnEvent(ConnEvent.TimerFired(TimerId.CONNECT_RETRY))
        }
        check("unreachable", a, R.string.unreachable, R.string.unreachable_2, R.string.try_again, R.string.pair_again)
    }

    @Test fun removed() = check(
        "removed", activity(known(), ConnEvent.Registered(true), ConnEvent.HostConnected(laptop), ConnEvent.Unbonded(laptop.address)), R.string.setup_title,
    )

    @Test fun connected() {
        val a = activity(*pairing, ConnEvent.HostConnected(laptop))
        check("connected", a, R.string.trackpad_hint, R.string.key_ctrl)
        assertTrue(texts(a.findViewById(android.R.id.content)).contains(laptop.name))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("KeyCaptureView", a.findViewById<View>(android.R.id.content).findFocus()?.javaClass?.simpleName)
    }

    @Test @Config(qualifiers = "es-w800dp-h360dp-land-xhdpi") fun landscape() = check("landscape", activity(*pairing, ConnEvent.HostConnected(laptop)), R.string.key_ctrl)

    @Test @Config(qualifiers = "es-w800dp-h170dp-land-xhdpi") fun `little room keeps the keyboard button`() {
        val a = activity(*pairing, ConnEvent.HostConnected(laptop))
        check("little-room", a, R.string.key_ctrl)
        assertFalse("the status bar goes first", texts(a.findViewById(android.R.id.content)).contains(laptop.name))
    }
}
