package com.btkeytrackpad

import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import com.btkeytrackpad.core.HidDescriptor
import com.btkeytrackpad.core.Host
import com.btkeytrackpad.core.KeyFrame
import com.btkeytrackpad.core.PadButton
import com.btkeytrackpad.core.PadControl
import com.btkeytrackpad.core.PadLayout
import com.btkeytrackpad.core.PadState
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.time.Duration

/** Controller mode against the fake HID profile: C-8, C-9, C-10 and C-14. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [28, 35], shadows = [FakeHid::class], qualifiers = "es-w800dp-h360dp-land-xhdpi")
class ControllerTest {
    private lateinit var adapter: BluetoothAdapter
    private lateinit var pc: BluetoothDevice
    private lateinit var c: ActivityController<MainActivity>
    private val app get() = RuntimeEnvironment.getApplication()
    private val prefs get() = Prefs(app)

    @Before fun setUp() {
        FakeHid.reset()
        adapter = app.getSystemService(BluetoothManager::class.java).adapter
        shadowOf(adapter).setEnabled(true)
        offerProfile()
        shadowOf(app).grantPermissions("android.permission.BLUETOOTH_CONNECT", "android.permission.BLUETOOTH_ADVERTISE")
        pc = adapter.getRemoteDevice("00:11:22:33:44:55")
        shadowOf(pc).setName("Thunderobot")
        shadowOf(pc).setBondState(BluetoothDevice.BOND_BONDED)
        shadowOf(adapter).setBondedDevices(setOf(pc))
    }

    private fun offerProfile() = shadowOf(adapter).setProfileProxy(BluetoothProfile.HID_DEVICE, Shadow.newInstanceOf(BluetoothHidDevice::class.java))
    private fun <T> field(o: Any, name: String): T = o.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(o).let { @Suppress("UNCHECKED_CAST") (it as T) }
    private val hid get() = field<HidController>(c.get(), "hid")
    private fun settle() = repeat(6) { shadowOf(field<HandlerThread>(hid, "thread").looper).idle(); shadowOf(Looper.getMainLooper()).idle() }
    private fun run(ms: Long) = repeat((ms / 8).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(8)); settle() }

    private fun open(mode: Mode, version: Int? = HidDescriptor.VERSION) {
        prefs.remembered = Host(pc.address, "Thunderobot"); prefs.mode = mode
        if (version != null) prefs.padLaptops = mapOf(pc.address to version)
        c = Robolectric.buildActivity(MainActivity::class.java).setup(); settle()
    }
    /** Waits for the old Bluetooth thread: what it does late would count for the next activity. */
    private fun shut() { val thread = field<HandlerThread>(hid, "thread"); c.close(); thread.join(2_000); assertFalse(thread.isAlive) }
    private fun link(on: Boolean) { FakeHid.state(pc, if (on) BluetoothProfile.STATE_CONNECTED else BluetoothProfile.STATE_DISCONNECTED); settle() }
    private fun playing() { open(Mode.CONTROLLER); link(true); run(80); layOut(); run(80); FakeHid.reports.clear() }
    private fun bond(now: Int, before: Int) {
        app.sendBroadcast(Intent(BluetoothDevice.ACTION_BOND_STATE_CHANGED).putExtra(BluetoothDevice.EXTRA_DEVICE, pc)
            .putExtra(BluetoothDevice.EXTRA_BOND_STATE, now).putExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, before))
        settle()
    }

    private val root get() = c.get().findViewById<ViewGroup>(android.R.id.content)
    private fun layOut(): Pair<Int, Int> {
        val w = root.resources.displayMetrics.widthPixels; val h = root.resources.displayMetrics.heightPixels
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)); root.layout(0, 0, w, h)
        return w to h
    }
    private fun shoot(name: String) {
        val (w, h) = layOut(); val dir = System.getenv("SCREENSHOTS") ?: return
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); root.draw(Canvas(b))
        File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun views(v: View = root): List<View> = if (v.visibility != View.VISIBLE) emptyList() else listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    private fun named(id: Int) = c.get().getString(id).let { s -> views().firstOrNull { it.contentDescription?.toString() == s || (it as? TextView)?.text?.toString() == s } }
    private fun tap(id: Int) { named(id)!!.performClick(); settle() }
    private val stepShown get() = named(R.string.pad_step_title) != null
    private val controllerShown get() = views().any { it is ControllerView }

    private var t0 = 0L
    private fun touch(action: Int, vararg at: Pair<Float, Float>) {
        val view = views().first { it is ControllerView }; val d = view.resources.displayMetrics.density
        if (action == MotionEvent.ACTION_DOWN) t0 = SystemClock.uptimeMillis()
        val props = Array(at.size) { i -> MotionEvent.PointerProperties().apply { id = i } }
        val coords = Array(at.size) { i -> MotionEvent.PointerCoords().apply { x = at[i].first * d; y = at[i].second * d } }
        view.dispatchTouchEvent(MotionEvent.obtain(t0, SystemClock.uptimeMillis(), action, at.size, props, coords, 0, 0, 1f, 1f, 0, 0, 0, 0)); settle()
    }
    private val layout get() = views().first { it is ControllerView }.let { PadLayout(it.width / it.resources.displayMetrics.density, it.height / it.resources.displayMetrics.density) }
    /** Left stick to the right and RT held. */
    private fun hold() {
        val (x, y) = layout.center(PadControl.LEFT_STICK); val rt = layout.center(PadControl.RT)
        touch(MotionEvent.ACTION_DOWN, x to y); touch(MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), x to y, rt); touch(MotionEvent.ACTION_MOVE, x + 90 to y, rt); run(48)
        assertArrayEquals(PadState(lx = 32767, rt = true).toReport(), last(3)); FakeHid.reports.clear()
    }
    private fun last(id: Int) = FakeHid.reports.last { it.second == id }.third
    private fun assertZeros(vararg ids: Int) { for (id in ids) assertTrue("report $id", last(id).all { it.toInt() == 0 }) }
    private val keyboardOpen get() = shadowOf(app.getSystemService(InputMethodManager::class.java)).isSoftInputVisible

    @Test fun `two fingers reach the laptop and every way out releases them`() {
        val exits = listOf<() -> Unit>(
            { tap(R.string.pad_to_keyboard) }, { tap(R.string.menu) }, { c.get().onWindowFocusChanged(false); settle() }, { c.pause(); settle() }, { c.pause().stop(); settle() },
        )
        exits.forEachIndexed { i, exit ->
            playing(); hold(); exit(); run(80); assertZeros(3)
            if (i != 1) assertZeros(1, 2) // the menu takes the focus by itself on a real phone
            if (i < 4) assertFalse("the link stays", "disconnect" in FakeHid.calls)
            shut(); setUp()
        }
    }

    @Test fun `keyboard mode sends no controller reports`() {
        open(Mode.KEYBOARD, version = null); link(true); run(80); assertTrue(FakeHid.reports.none { it.second == 3 })
        assertNotNull(named(R.string.mode_keyboard)); assertFalse(stepShown)
    }

    @Test fun `the phone keyboard opens only in keyboard mode`() {
        playing(); assertTrue(controllerShown); assertFalse(keyboardOpen)
        c.get().onWindowFocusChanged(true); settle(); link(false); link(true); assertFalse(keyboardOpen)
        tap(R.string.pad_to_keyboard); assertTrue(keyboardOpen); assertEquals(Mode.KEYBOARD, prefs.mode); assertFalse(controllerShown)
        FakeHid.reports.clear(); tap(R.string.mode_controller); run(16); assertFalse(keyboardOpen); assertTrue(controllerShown); assertZeros(3)
    }

    @Test fun `one more step for a laptop paired before`() {
        for (old in listOf(null, 1)) {
            open(Mode.CONTROLLER, version = old); assertFalse(stepShown); link(true); assertTrue(stepShown); assertNotNull(named(R.string.mode_keyboard)); shoot("control-un-paso-mas")
            assertTrue(FakeHid.reports.none { it.second == 3 })
            link(false); assertTrue("stays while the link is down", stepShown)
            link(true); tap(R.string.pad_step_done); assertFalse(stepShown); assertTrue(controllerShown); assertTrue(prefs.knowsPad(pc.address))
            shut(); prefs.padLaptops = emptyMap(); setUp()
        }
        open(Mode.CONTROLLER, version = null); link(true); FakeHid.calls.clear(); tap(R.string.pair_again)
        assertEquals(listOf("disconnect"), FakeHid.calls); assertNotNull(named(R.string.setup_button)); assertEquals(Mode.CONTROLLER, prefs.mode)
        shut(); setUp()
        open(Mode.CONTROLLER, version = null); link(true); link(false); FakeHid.calls.clear(); tap(R.string.pair_again); assertEquals("while connecting", listOf("disconnect"), FakeHid.calls)
    }

    @Test fun `pairing teaches the laptop and unpairing forgets it`() {
        open(Mode.CONTROLLER, version = null); link(true); assertTrue(stepShown)
        bond(BluetoothDevice.BOND_BONDED, BluetoothDevice.BOND_BONDING); assertFalse("the bond arrived after the link", stepShown); assertTrue(controllerShown)
        assertEquals(mapOf(pc.address to HidDescriptor.VERSION), prefs.padLaptops)
        bond(BluetoothDevice.BOND_NONE, BluetoothDevice.BOND_BONDED); assertTrue(prefs.padLaptops.isEmpty())
        // The phone's settings may forget it while the app is closed.
        prefs.padLaptops = mapOf(pc.address to 2); prefs.remembered = Host(pc.address, "Thunderobot"); c.pause().stop(); settle(); offerProfile()
        shadowOf(adapter).setBondedDevices(emptySet()); c.start().resume(); settle(); assertTrue(prefs.padLaptops.isEmpty())
    }

    @Test fun `trouble with the keyboard does not let go of the controller`() {
        playing(); hid.pad(PadState(buttons = 1)); run(48)
        FakeHid.acceptSend = false; hid.keys(listOf(KeyFrame(0, 4))); run(80); FakeHid.reports.clear(); FakeHid.acceptSend = true
        run(200); assertZeros(1); assertTrue(FakeHid.reports.filter { it.second == 3 }.all { it.third[11].toInt() == 1 }); assertFalse("disconnect" in FakeHid.calls)
    }

    @Test fun `a controller report that never arrives ends in reconnection`() {
        playing(); FakeHid.acceptSend = false; hid.pad(PadState(buttons = 1)); run(1_900); assertFalse("disconnect" in FakeHid.calls)
        run(200); assertEquals(1, FakeHid.calls.count { it == "disconnect" })
        FakeHid.acceptSend = true; run(1_200); assertEquals("connect", FakeHid.calls.last())
        FakeHid.reports.clear(); link(true); run(80); assertZeros(3)
    }

    @Test fun `boot mode has no controller`() {
        playing(); FakeHid.executor!!.execute { FakeHid.callback!!.onSetProtocol(pc, BluetoothHidDevice.PROTOCOL_BOOT_MODE) }
        FakeHid.acceptSend = false; hid.pad(PadState(buttons = 1)); run(2_500)
        assertTrue(FakeHid.reports.isEmpty()); assertFalse("disconnect" in FakeHid.calls)
    }

    @Test fun `the screen turns only for the controller`() {
        val turned = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE; val normal = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        open(Mode.CONTROLLER); assertEquals("connecting", turned, c.get().requestedOrientation); link(true); assertEquals(turned, c.get().requestedOrientation)
        repeat(4) { link(false); run(3_100) }; assertNotNull(named(R.string.unreachable_2)); assertEquals("unreachable", turned, c.get().requestedOrientation)
        link(true); tap(R.string.pad_to_keyboard); assertEquals(normal, c.get().requestedOrientation)
        prefs.padLaptops = emptyMap(); tap(R.string.mode_controller); assertTrue(stepShown); assertEquals(normal, c.get().requestedOrientation)
        tap(R.string.pair_again); assertEquals(normal, c.get().requestedOrientation)
    }

    @Test fun `coming back to a game never turns the screen`() {
        val turned = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        playing(); c.pause().stop(); settle(); assertEquals(turned, c.get().requestedOrientation)
        offerProfile(); c.start(); assertNotNull("starting", named(R.string.starting)); assertEquals(turned, c.get().requestedOrientation)
        c.resume(); settle(); assertEquals("connecting", turned, c.get().requestedOrientation); link(true); assertEquals(turned, c.get().requestedOrientation); assertTrue(controllerShown)
    }

    @Test fun `a laptop that has to pair again never turns the screen`() {
        val normal = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        for (old in listOf(null, 1)) {
            open(Mode.CONTROLLER, version = old); assertEquals("connecting", normal, c.get().requestedOrientation); link(true); assertEquals(normal, c.get().requestedOrientation)
            repeat(4) { link(false); run(3_100) }; assertEquals("unreachable", normal, c.get().requestedOrientation)
            shut(); prefs.padLaptops = emptyMap(); setUp()
        }
    }

    @Test fun `mode, vibration and laptops are kept`() {
        playing(); prefs.padVibration = false; c.pause().stop().destroy(); offerProfile()
        c = Robolectric.buildActivity(MainActivity::class.java).setup(); settle(); link(true)
        assertTrue(controllerShown); assertFalse(prefs.padVibration)
    }

    @Test fun `help explains Steam and can pair again`() {
        playing(); hold(); c.get().javaClass.getDeclaredMethod("showPadHelp").apply { isAccessible = true }.invoke(c.get()); run(48); assertZeros(3)
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.findViewById<TextView>(android.R.id.message).text.contains("Steam Input"))
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick(); settle(); assertTrue("disconnect" in FakeHid.calls); assertNotNull(named(R.string.setup_button))
    }

    @Test fun `every control has its name where it is drawn`() {
        playing(); val names = views().mapNotNull { it.contentDescription?.toString() }
        val ids = listOf(R.string.pad_lt, R.string.pad_rt, R.string.pad_lb, R.string.pad_rb, R.string.pad_left_stick, R.string.pad_right_stick, R.string.pad_l3, R.string.pad_r3,
            R.string.pad_dpad, R.string.pad_view, R.string.pad_menu, R.string.pad_guide, R.string.pad_to_keyboard, R.string.menu)
        for (n in ids.map(c.get()::getString) + listOf("A", "B", "X", "Y")) assertEquals(n, 1, names.count { it == n })
        shoot("control")
        val a = layout.faceCenter(PadButton.A); val left = layout.center(PadControl.LEFT_STICK); val d = layout.center(PadControl.DPAD)
        touch(MotionEvent.ACTION_DOWN, left); touch(MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), left, a); touch(MotionEvent.ACTION_POINTER_DOWN or (2 shl 8), left, a, d.first + 40 to d.second - 40)
        touch(MotionEvent.ACTION_MOVE, left.first + 40 to left.second - 40, a, d.first + 40 to d.second - 40); shoot("control-en-uso")
        tap(R.string.pad_to_keyboard); shoot("teclado-horizontal")
    }

    @Test @Config(sdk = [35], qualifiers = "es-w360dp-h780dp-xhdpi") fun `the switch fits a narrow phone`() {
        open(Mode.KEYBOARD); shoot("teclado-conectando"); link(true); shoot("teclado"); assertNotNull(named(R.string.mode_controller))
        for (id in listOf(R.string.mode_keyboard, R.string.mode_controller, R.string.menu)) named(id)!!.let { assertTrue(it.width >= it.dp(48) && it.height >= it.dp(48)) }
        prefs.padLaptops = emptyMap(); tap(R.string.mode_controller); shoot("un-paso-mas"); assertTrue(stepShown)
    }
}
