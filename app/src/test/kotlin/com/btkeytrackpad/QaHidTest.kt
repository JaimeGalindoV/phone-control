package com.btkeytrackpad

import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppQosSettings
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Intent
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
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
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import java.time.Duration
import java.util.concurrent.Executor

/** Android's side of the HID profile, with a laptop that records what it gets. */
@Implements(BluetoothHidDevice::class)
class FakeHid {
    companion object {
        var callback: BluetoothHidDevice.Callback? = null; var executor: Executor? = null; var acceptSend = true; var registerOk = true
        val calls = ArrayList<String>(); val reports = ArrayList<Triple<Long, Int, ByteArray>>()
        fun reset() { callback = null; acceptSend = true; registerOk = true; calls.clear(); reports.clear() }
        fun state(d: BluetoothDevice, s: Int) = executor!!.execute { callback!!.onConnectionStateChanged(d, s) }
    }
    @Implementation fun registerApp(sdp: BluetoothHidDeviceAppSdpSettings, i: BluetoothHidDeviceAppQosSettings?, o: BluetoothHidDeviceAppQosSettings?, e: Executor, c: BluetoothHidDevice.Callback): Boolean {
        calls += "register"; if (!registerOk) return false; callback = c; executor = e; e.execute { c.onAppStatusChanged(null, true) }; return true }
    @Implementation fun unregisterApp(): Boolean { calls += "unregister"; return true }
    @Implementation fun connect(d: BluetoothDevice): Boolean { calls += "connect"; return true }
    @Implementation fun disconnect(d: BluetoothDevice): Boolean { calls += "disconnect"; return true }
    @Implementation fun sendReport(d: BluetoothDevice, id: Int, data: ByteArray): Boolean { reports += Triple(SystemClock.uptimeMillis(), id, data.copyOf()); return acceptSend }
    @Implementation fun replyReport(d: BluetoothDevice, type: Byte, id: Byte, data: ByteArray) = true
    @Implementation fun reportError(d: BluetoothDevice, error: Byte) = true
}

/** QA: the whole app against a fake HID profile. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35], shadows = [FakeHid::class])
class QaHidTest {
    private lateinit var adapter: BluetoothAdapter
    private lateinit var pc: BluetoothDevice
    private lateinit var c: ActivityController<MainActivity>

    @Before fun setUp() {
        FakeHid.reset()
        val app = RuntimeEnvironment.getApplication()
        adapter = app.getSystemService(BluetoothManager::class.java).adapter
        shadowOf(adapter).setEnabled(true)
        offerProfile()
        shadowOf(app).grantPermissions("android.permission.BLUETOOTH_CONNECT", "android.permission.BLUETOOTH_ADVERTISE")
        pc = adapter.getRemoteDevice("00:11:22:33:44:55"); shadowOf(pc).setName("Thunderobot")
        shadowOf(pc).setBondState(BluetoothDevice.BOND_BONDED); shadowOf(adapter).setBondedDevices(setOf(pc))
    }

    /** Robolectric forgets the profile when the app closes it; Android does not. */
    private fun offerProfile() = shadowOf(adapter).setProfileProxy(BluetoothProfile.HID_DEVICE, Shadow.newInstanceOf(BluetoothHidDevice::class.java))

    private fun hidLooper(): Looper {
        val hid = MainActivity::class.java.getDeclaredField("hid").apply { isAccessible = true }.get(c.get())
        return (HidController::class.java.getDeclaredField("thread").apply { isAccessible = true }.get(hid) as HandlerThread).looper
    }
    private fun settle() = repeat(6) { shadowOf(hidLooper()).idle(); shadowOf(Looper.getMainLooper()).idle() }
    private fun run(ms: Long) { repeat((ms / 8).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(8)); shadowOf(hidLooper()).idle(); shadowOf(Looper.getMainLooper()).idle() } }
    private fun open(remembered: Boolean = true) {
        if (remembered) Prefs(RuntimeEnvironment.getApplication()).remembered = com.btkeytrackpad.core.Host(pc.address, "Thunderobot")
        c = Robolectric.buildActivity(MainActivity::class.java).setup(); settle()
    }
    private fun connected() { open(); FakeHid.state(pc, BluetoothProfile.STATE_CONNECTED); settle(); FakeHid.reports.clear() }
    private inline fun <reified T : View> find(v: View = c.get().window.decorView): T? {
        if (v is T) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findIn(v.getChildAt(i), T::class.java)?.let { return it as T }
        return null
    }
    private fun findIn(v: View, k: Class<*>): View? {
        if (k.isInstance(v)) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findIn(v.getChildAt(i), k)?.let { return it }
        return null
    }
    private fun ic(): InputConnection = find<KeyCaptureView>()!!.onCreateInputConnection(EditorInfo())!!
    private fun keys() = FakeHid.reports.filter { it.second == 1 }.map { it.third[0].toInt() to it.third[2].toInt() }

    @Test fun `relaunch connects by itself, types and sends the right bytes`() {
        open(); assertEquals(listOf("register", "connect"), FakeHid.calls)
        FakeHid.state(pc, BluetoothProfile.STATE_CONNECTED); settle(); FakeHid.reports.clear()
        ic().commitText("Hi", 1); run(100)
        assertEquals(listOf(2 to 0x0B, 0 to 0, 0 to 0x0C, 0 to 0, 0 to 0), keys())
    }

    @Test fun `first pairing takes one tap`() {
        open(remembered = false); assertTrue(FakeHid.calls.isEmpty())
        MainActivity::class.java.getDeclaredMethod("dispatch", com.btkeytrackpad.core.ConnEvent::class.java).apply { isAccessible = true }.invoke(c.get(), com.btkeytrackpad.core.ConnEvent.ConnectTapped)
        settle(); val asked = shadowOf(c.get()).nextStartedActivityForResult
        assertEquals(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE, asked.intent.action); assertNull(shadowOf(c.get()).nextStartedActivityForResult)
        shadowOf(c.get()).receiveResult(asked.intent, 300, null as Intent?); settle()
        FakeHid.state(pc, BluetoothProfile.STATE_CONNECTED); settle()
        assertEquals(pc.address, Prefs(c.get()).remembered?.address); assertEquals(listOf("register"), FakeHid.calls)
    }

    @Test fun `leaving releases first and then disconnects`() {
        connected(); ic().commitText("a", 1); shadowOf(hidLooper()).idle(); FakeHid.reports.clear()
        c.pause().stop(); settle()
        assertTrue(FakeHid.reports.all { r -> r.third.all { it.toInt() == 0 } } && FakeHid.reports.map { it.second }.toSet() == setOf(1, 2))
        assertEquals(listOf("disconnect", "unregister"), FakeHid.calls.takeLast(2))
        offerProfile(); c.start().resume(); settle(); assertEquals(listOf("register", "connect"), FakeHid.calls.takeLast(2))
    }

    @Test fun `reports are at least 8 ms apart`() {
        connected(); val pad = find<TrackpadView>()!!; val t0 = SystemClock.uptimeMillis()
        fun ev(a: Int, t: Long, x: Float) = MotionEvent.obtain(t0, t0 + t, a, x, 50f, 0)
        pad.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, 0, 0f)); pad.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, 4, 30f)); settle()
        // One frame of a 240 Hz touch screen: four samples in a single event.
        val m = ev(MotionEvent.ACTION_MOVE, 8, 40f); m.addBatch(t0 + 12, 50f, 50f, 1f, 1f, 0); m.addBatch(t0 + 16, 60f, 50f, 1f, 1f, 0); m.addBatch(t0 + 20, 70f, 50f, 1f, 1f, 0)
        pad.dispatchTouchEvent(m); run(80)
        val times = FakeHid.reports.filter { it.second == 2 }.map { it.first }
        assertTrue("sent at ${times.map { it - t0 }}", times.zipWithNext().all { (a, b) -> b - a >= 8 })
    }

    @Test fun `a laptop that stops taking reports ends in reconnection`() {
        connected(); FakeHid.acceptSend = false; ic().commitText("a", 1); run(2600)
        assertTrue(FakeHid.calls.toString(), "disconnect" in FakeHid.calls)
        FakeHid.acceptSend = true; run(1200); assertEquals("connect", FakeHid.calls.last())
    }

    @Test fun `one failed report is not lost`() {
        connected(); FakeHid.acceptSend = false; ic().commitText("ab", 1); settle(); FakeHid.acceptSend = true; run(120)
        assertEquals(listOf(0 to 4, 0 to 4, 0 to 0, 0 to 5, 0 to 0, 0 to 0), keys())
    }

    @Test fun `deleting before a word in progress does not eat the word`() {
        connected(); val i = ic(); i.setComposingText("hola", 1); run(150); FakeHid.reports.clear()
        i.deleteSurroundingText(1, 0); run(100)
        // The buffer still says "hola", so the laptop must too.
        assertEquals("hola", find<KeyCaptureView>()!!.buffer.toString()); assertFalse("Backspace sent", keys().any { it.second == 0x2A })
    }

    @Test fun `quick leave and return with the old unregister arriving late`() {
        connected(); c.pause().stop(); settle(); offerProfile(); c.start().resume(); settle()
        // Android delivers the end of the old registration to the new callback.
        val cb = FakeHid.callback!!; FakeHid.executor!!.execute { cb.onAppStatusChanged(null, false) }; settle(); run(3000)
        FakeHid.state(pc, BluetoothProfile.STATE_CONNECTED); settle(); FakeHid.reports.clear(); ic().commitText("a", 1); run(60)
        assertTrue(keys().contains(0 to 4))
    }
}
