package com.btkeytrackpad

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import com.btkeytrackpad.core.*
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
import org.robolectric.shadow.api.Shadow
import java.time.Duration
import kotlin.random.Random

/** QA: the whole app in both modes, with fingers entering through the window as on a phone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35], shadows = [FakeHid::class], qualifiers = "w800dp-h360dp-land-xhdpi")
class QaPadAppTest {
    private lateinit var adapter: BluetoothAdapter
    private lateinit var pc: BluetoothDevice
    private lateinit var c: ActivityController<MainActivity>
    private val app get() = RuntimeEnvironment.getApplication()
    private val prefs get() = Prefs(app)

    @Before fun setUp() {
        FakeHid.reset(); adapter = app.getSystemService(BluetoothManager::class.java).adapter
        shadowOf(adapter).setEnabled(true); offerProfile()
        shadowOf(app).grantPermissions("android.permission.BLUETOOTH_CONNECT", "android.permission.BLUETOOTH_ADVERTISE")
        pc = adapter.getRemoteDevice("00:11:22:33:44:55"); shadowOf(pc).setName("PC"); shadowOf(pc).setBondState(BluetoothDevice.BOND_BONDED); shadowOf(adapter).setBondedDevices(setOf(pc))
        prefs.remembered = Host(pc.address, "PC")
    }
    private fun offerProfile() = shadowOf(adapter).setProfileProxy(BluetoothProfile.HID_DEVICE, Shadow.newInstanceOf(BluetoothHidDevice::class.java))
    private fun get(o: Any, name: String): Any? = o.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(o)
    private val state get() = get(c.get(), "state") as ConnState
    private fun settle() { val l = (get(get(c.get(), "hid")!!, "thread") as HandlerThread).looper; repeat(5) { shadowOf(l).idle(); shadowOf(Looper.getMainLooper()).idle() } }
    private fun run(ms: Long) = repeat((ms / 8).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(8)); settle() }
    private fun open(mode: Mode, known: Boolean = true) { prefs.mode = mode; prefs.padLaptops = if (known) mapOf(pc.address to 2) else emptyMap(); c = Robolectric.buildActivity(MainActivity::class.java).setup(); settle() }
    private fun link(on: Boolean) { FakeHid.state(pc, if (on) BluetoothProfile.STATE_CONNECTED else BluetoothProfile.STATE_DISCONNECTED); settle() }
    private val root get() = c.get().window.decorView as ViewGroup
    private fun layOut() { val m = root.resources.displayMetrics
        root.measure(View.MeasureSpec.makeMeasureSpec(m.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(m.heightPixels, View.MeasureSpec.EXACTLY)); root.layout(0, 0, m.widthPixels, m.heightPixels) }
    private fun views(v: View = root): List<View> = if (v.visibility != View.VISIBLE) emptyList() else listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    private fun named(id: Int) = c.get().getString(id).let { s -> views().firstOrNull { it.contentDescription?.toString() == s || (it as? android.widget.TextView)?.text?.toString() == s } }
    private val pad get() = views().filterIsInstance<ControllerView>().firstOrNull()

    private var t0 = 0L
    private fun touch(action: Int, vararg at: Pair<Int, Pair<Float, Float>>) {
        val v = pad!!; val at0 = IntArray(2).also(v::getLocationInWindow); val d = v.resources.displayMetrics.density
        if (action == MotionEvent.ACTION_DOWN) t0 = SystemClock.uptimeMillis()
        root.dispatchTouchEvent(MotionEvent.obtain(t0, SystemClock.uptimeMillis(), action, at.size, Array(at.size) { i -> MotionEvent.PointerProperties().apply { id = at[i].first } },
            Array(at.size) { i -> MotionEvent.PointerCoords().apply { x = at[i].second.first * d + at0[0]; y = at[i].second.second * d + at0[1] } }, 0, 0, 1f, 1f, 0, 0, 0, 0)); settle()
    }
    private val layout get() = pad!!.let { PadLayout(it.width / it.resources.displayMetrics.density, it.height / it.resources.displayMetrics.density) }
    private fun lastPad() = FakeHid.reports.lastOrNull { it.second == 3 }?.third
    private fun second(i: Int, a: Int) = a or (i shl 8)

    @Test fun `fingers through the window, the keyboard button under a held trigger, and reports 8 ms apart`() {
        open(Mode.CONTROLLER); link(true); layOut(); run(80); FakeHid.reports.clear()
        val rt = layout.center(PadControl.RT); val a = layout.faceCenter(PadButton.A); val stick = layout.center(PadControl.LEFT_STICK); val key = layout.center(PadControl.KEYBOARD)
        touch(MotionEvent.ACTION_DOWN, 0 to rt); touch(second(1, MotionEvent.ACTION_POINTER_DOWN), 0 to rt, 1 to a); touch(second(2, MotionEvent.ACTION_POINTER_DOWN), 0 to rt, 1 to a, 2 to stick)
        for (i in 1..20) { touch(MotionEvent.ACTION_MOVE, 0 to rt, 1 to a, 2 to (stick.first - 3f * i to stick.second)); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(3)); settle() }
        run(16); assertArrayEquals(PadState(lx = -32767, rt = true, buttons = 1).toReport(), lastPad())
        val times = FakeHid.reports.filter { it.second == 3 }.map { it.first }; assertTrue("$times", times.zipWithNext().all { (x, y) -> y - x >= 8 })
        val end = stick.first - 60f to stick.second
        touch(second(1, MotionEvent.ACTION_POINTER_UP), 0 to rt, 1 to a, 2 to end); touch(second(1, MotionEvent.ACTION_POINTER_DOWN), 0 to rt, 1 to key, 2 to end); run(48)
        assertArrayEquals("a finger on the keyboard button changes nothing yet", PadState(lx = -32767, rt = true).toReport(), lastPad())
        touch(second(1, MotionEvent.ACTION_POINTER_UP), 0 to rt, 1 to key, 2 to end); run(80)
        assertEquals(Mode.KEYBOARD, prefs.mode); assertTrue(lastPad()!!.all { it.toInt() == 0 }); assertFalse("disconnect" in FakeHid.calls)
    }

    @Test fun `random use never breaks the rules of the modes`() {
        val seen = HashSet<String>()
        for (seed in 0 until 12) {
            val rnd = Random(seed); setUp(); open(if (seed % 2 == 0) Mode.CONTROLLER else Mode.KEYBOARD, known = seed % 3 != 0); layOut(); var stopped = false
            repeat(70) { n ->
                var act = ""
                when (rnd.nextInt(11)) {
                    0, 1, 2 -> if (!stopped && state.registered && FakeHid.callback != null) { act = "link"; link(rnd.nextInt(3) > 0) }
                    3 -> named(if (rnd.nextBoolean()) R.string.mode_keyboard else R.string.mode_controller)?.let { act = "switch"; it.performClick() }
                    4 -> named(R.string.pad_to_keyboard)?.let { act = "back to keyboard"; it.performClick() }
                    5 -> { act = "bond"; val b = rnd.nextBoolean(); app.sendBroadcast(Intent(BluetoothDevice.ACTION_BOND_STATE_CHANGED).putExtra(BluetoothDevice.EXTRA_DEVICE, pc)
                        .putExtra(BluetoothDevice.EXTRA_BOND_STATE, if (b) BluetoothDevice.BOND_BONDED else BluetoothDevice.BOND_NONE).putExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, BluetoothDevice.BOND_BONDING)) }
                    6, 7 -> if (pad != null && !stopped) { act = "touch"; layOut(); touch(MotionEvent.ACTION_DOWN, 0 to (rnd.nextFloat() * layout.width to rnd.nextFloat() * layout.height)); if (pad != null && rnd.nextBoolean()) touch(MotionEvent.ACTION_CANCEL, 0 to (1f to 1f)) }
                    8 -> named(R.string.pad_step_done)?.let { act = "already did"; it.performClick() }
                    9 -> if (stopped) { act = "return"; offerProfile(); c.restart().resume(); stopped = false } else if (rnd.nextInt(3) == 0) { act = "leave"; c.pause().stop(); stopped = true }
                    10 -> { act = "focus"; if (!stopped) { c.get().onWindowFocusChanged(false); settle(); c.get().onWindowFocusChanged(true) } }
                }
                settle(); layOut(); run(if (rnd.nextInt(8) == 0) 3_200 else 80); if (act != "") seen += act
                val on = !stopped && state.started && state.phase == Phase.CONNECTED; val gaming = prefs.mode == Mode.CONTROLLER; val known = (state.target ?: state.remembered)?.let { prefs.knowsPad(it.address) } == true
                val where = "seed $seed step $n after $act: ${state.phase} mode ${prefs.mode} known $known"
                val step = named(R.string.pad_step_title) != null; if (step) seen += "panel in ${state.phase}"
                assertEquals("controller, $where", on && gaming && known, pad != null)
                if (on) assertEquals("panel, $where", gaming && !known, step)
                if (!gaming) assertFalse("panel, $where", step)
                if (gaming) assertFalse("phone keyboard, $where", shadowOf(app.getSystemService(InputMethodManager::class.java)).isSoftInputVisible)
                val turned = c.get().requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                if (on) assertEquals("sideways, $where", gaming && known, turned)
                if (!gaming || state.phase == Phase.SETUP) assertFalse("sideways, $where", turned)
                if (pad == null) lastPad()?.let { assertTrue("held, $where", it.all { b -> b.toInt() == 0 }) }
                if (on && !gaming) assertTrue(FakeHid.reports.filter { it.second == 3 }.takeLast(1).all { r -> r.third.all { it.toInt() == 0 } })
            }
            val old = get(get(c.get(), "hid")!!, "thread") as HandlerThread; c.close(); old.join(2_000) // its last calls must not land in the next round
            FakeHid.reset(); prefs.mode = Mode.KEYBOARD
        }
        println("walked: $seen"); assertTrue(seen.toString(), seen.containsAll(listOf("link", "switch", "touch", "already did", "return", "panel in CONNECTED", "panel in CONNECTING")))
    }
}
