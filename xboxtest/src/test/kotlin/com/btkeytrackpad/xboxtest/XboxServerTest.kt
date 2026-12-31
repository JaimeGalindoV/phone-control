package com.btkeytrackpad.xboxtest

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.content.ClipboardManager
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
import android.widget.Switch
import android.widget.TextView
import com.btkeytrackpad.ControllerView
import com.btkeytrackpad.R
import com.btkeytrackpad.core.PadControl
import com.btkeytrackpad.core.PadLayout
import com.btkeytrackpad.core.PadState
import com.btkeytrackpad.core.XboxHid
import com.btkeytrackpad.core.XboxReport
import org.junit.After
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
import java.io.File
import java.time.Duration

/** Android's side of a GATT server. Answers to notifications come from the test, or at once with [answer]. */
class FakeRadio : GattRadio {
    override var canAdvertise = true
    var accept = true; var answer = true; var nameFits = true; var serviceStatus = BluetoothGatt.GATT_SUCCESS
    /** Thrown by answers, or by starting to advertise. */
    var broken: RuntimeException? = null; var advertiseBroken: RuntimeException? = null
    var cb: BluetoothGattServerCallback? = null; var adv: AdvertiseCallback? = null
    val calls = ArrayList<String>(); val services = ArrayList<BluetoothGattService>(); val answers = ArrayList<Triple<Int, Int, ByteArray?>>(); val reports = ArrayList<Pair<Long, ByteArray>>()
    override fun open(callback: BluetoothGattServerCallback): Boolean { calls += "open"; services.clear(); cb = callback; return true }
    override fun addService(service: BluetoothGattService): Boolean { services += service; calls += "add"; cb!!.onServiceAdded(serviceStatus, service); return true }
    override fun respond(device: BluetoothDevice, requestId: Int, status: Int, offset: Int, value: ByteArray?): Boolean { answers += Triple(requestId, status, value); calls += "answer"; broken?.let { throw it }; return true }
    override fun notify(device: BluetoothDevice, characteristic: BluetoothGattCharacteristic, value: ByteArray): Boolean {
        reports += SystemClock.uptimeMillis() to value; if (accept && answer) cb!!.onNotificationSent(device, BluetoothGatt.GATT_SUCCESS); return accept
    }
    override fun connect(device: BluetoothDevice, autoConnect: Boolean) { calls += "connect ${device.address} $autoConnect" }
    override fun cancel(device: BluetoothDevice) { calls += "cancel ${device.address}" }
    override fun close() { calls += "close" }
    override fun advertise(withName: Boolean, callback: AdvertiseCallback) {
        calls += "advertise $withName"; advertiseBroken?.let { throw it }; adv = callback
        if (withName && !nameFits) callback.onStartFailure(AdvertiseCallback.ADVERTISE_FAILED_DATA_TOO_LARGE) else callback.onStartSuccess(null)
    }
    override fun stopAdvertising(callback: AdvertiseCallback) { calls += "stop advertising"; adv = null }
}

/** X-3, X-5, X-6, X-9 to X-11 and X-13 to X-16. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [28, 35], qualifiers = "es-w400dp-h800dp-xhdpi")
class XboxServerTest {
    private val radio = FakeRadio()
    private lateinit var c: ActivityController<XboxActivity>
    private lateinit var pc: BluetoothDevice
    private lateinit var watch: BluetoothDevice
    private val app get() = RuntimeEnvironment.getApplication()
    private var request = 0

    @Before fun setUp() {
        val adapter = app.getSystemService(BluetoothManager::class.java).adapter
        shadowOf(adapter).setEnabled(true)
        shadowOf(app).grantPermissions("android.permission.BLUETOOTH_CONNECT", "android.permission.BLUETOOTH_ADVERTISE")
        pc = adapter.getRemoteDevice("00:11:22:33:44:55"); watch = adapter.getRemoteDevice("66:77:88:99:AA:BB")
        shadowOf(pc).setName("Thunderobot"); shadowOf(watch).setName("Reloj")
        shadowOf(watch).setBondState(BluetoothDevice.BOND_BONDED); shadowOf(adapter).setBondedDevices(setOf(watch, pc))
        XboxActivity.radioFactory = { radio }
        c = Robolectric.buildActivity(XboxActivity::class.java).setup(); settle()
    }

    @After fun tearDown() { val t = thread; if (!c.get().isDestroyed) c.close(); settle(t); shadowOf(t.looper).idleFor(Duration.ofMillis(200)); t.join(2_000) }

    private fun <T> field(o: Any, name: String): T = o.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(o).let { @Suppress("UNCHECKED_CAST") (it as T) }
    private val server get() = field<XboxServer>(c.get(), "server")
    private val thread get() = field<HandlerThread>(server, "thread")
    private fun settle(t: HandlerThread = thread) = repeat(6) { shadowOf(t.looper).idle(); shadowOf(Looper.getMainLooper()).idle() }
    private fun run(ms: Long) = repeat((ms / 8).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(8)); settle() }
    private fun state(d: BluetoothDevice, on: Boolean) { radio.cb!!.onConnectionStateChange(d, 0, if (on) BluetoothProfile.STATE_CONNECTED else BluetoothProfile.STATE_DISCONNECTED); settle() }
    private fun ch(id: Int, output: Boolean = false) = radio.services.flatMap { it.characteristics }.first { it.uuid == XboxServices.id(id) && (it.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) == output }
    private fun answer(ask: (Int) -> Unit): Pair<Int, ByteArray?> {
        val before = radio.answers.size; val id = ++request; ask(id); settle()
        assertEquals("one answer", listOf(id), radio.answers.drop(before).map { it.first }); return radio.answers.last().let { it.second to it.third }
    }
    private fun read(c: BluetoothGattCharacteristic, offset: Int = 0, d: BluetoothDevice = pc) = answer { radio.cb!!.onCharacteristicReadRequest(d, it, offset, c) }
    private fun subscribe(vararg v: Byte, d: BluetoothDevice = pc, prepared: Boolean = false) =
        answer { radio.cb!!.onDescriptorWriteRequest(d, it, ch(0x2A4D).getDescriptor(XboxServices.SUBSCRIPTION), prepared, true, 0, v) }.first
    private fun bond(state: Int, d: BluetoothDevice = pc) {
        shadowOf(d).setBondState(state); app.sendBroadcast(Intent(BluetoothDevice.ACTION_BOND_STATE_CHANGED).putExtra(BluetoothDevice.EXTRA_DEVICE, d).putExtra(BluetoothDevice.EXTRA_BOND_STATE, state)); settle()
    }
    private fun paired() { state(pc, true); bond(BluetoothDevice.BOND_BONDED); subscribe(1, 0); run(80); radio.reports.clear() }
    private fun line(k: Check) = field<XboxLog>(c.get(), "log").lines().getValue(k)
    private val neutral = XboxReport.of(PadState())

    private val root get() = c.get().findViewById<ViewGroup>(android.R.id.content)
    private fun views(v: View = root): List<View> = if (v.visibility != View.VISIBLE) emptyList() else listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    private fun tap(id: Int) { val s = c.get().getString(id); views().first { it.contentDescription?.toString() == s || (it as? TextView)?.text?.toString() == s }.performClick(); settle() }
    private fun shoot(name: String) {
        val m = root.resources.displayMetrics; val dir = System.getenv("SCREENSHOTS")
        root.measure(View.MeasureSpec.makeMeasureSpec(m.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(m.heightPixels, View.MeasureSpec.EXACTLY)); root.layout(0, 0, m.widthPixels, m.heightPixels)
        if (dir == null) return
        val b = Bitmap.createBitmap(m.widthPixels, m.heightPixels, Bitmap.Config.ARGB_8888); root.draw(Canvas(b)); File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun `services in order with their permissions and values`() {
        assertEquals(listOf("open", "add", "add", "add", "advertise true"), radio.calls)
        assertEquals(listOf(0x1812, 0x180A, 0x180F).map(XboxServices::id), radio.services.map { it.uuid })
        assertEquals(listOf(0x2A4A, 0x2A4B, 0x2A4E, 0x2A4C, 0x2A4D, 0x2A4D).map(XboxServices::id), radio.services[0].characteristics.map { it.uuid })
        val r = BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED; val w = BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED
        assertEquals(listOf(r, r, r or w, w, r, r or w), radio.services[0].characteristics.map { it.permissions })
        assertEquals(listOf(2, 2, 2 or 4, 4, 2 or 16, 2 or 8 or 4), radio.services[0].characteristics.map { it.properties })
        assertEquals(BluetoothGattCharacteristic.PERMISSION_READ, ch(0x2A50).permissions); assertEquals(r, ch(0x2A19).permissions)
        fun hex(id: Int) = read(ch(id)).second!!.joinToString(" ") { "%02X".format(it) }
        assertEquals("11 01 00 01", hex(0x2A4A)); assertEquals("01", hex(0x2A4E)); assertEquals("02 5E 04 13 0B 09 05", hex(0x2A50))
        assertArrayEquals(neutral, read(ch(0x2A4D)).second); assertArrayEquals(ByteArray(8), read(ch(0x2A4D, output = true)).second); assertTrue(read(ch(0x2A19)).second!![0] in 0..100)
        for ((c, want) in listOf(ch(0x2A4D) to byteArrayOf(1, 1), ch(0x2A4D, true) to byteArrayOf(3, 2)))
            assertArrayEquals(want, answer { radio.cb!!.onDescriptorReadRequest(pc, it, 0, c.getDescriptor(XboxServices.REPORT_REFERENCE)) }.second)
    }

    @Test fun `the map can be read in pieces of any size`() {
        for (piece in listOf(1, 22, 512)) {
            val got = ArrayList<Byte>()
            while (true) { val (status, v) = read(ch(0x2A4B), got.size); assertEquals(BluetoothGatt.GATT_SUCCESS, status); if (v!!.isEmpty()) break; got += v.take(piece) }
            assertArrayEquals(XboxHid.REPORT_MAP, got.toByteArray())
        }
        assertEquals(BluetoothGatt.GATT_INVALID_OFFSET, read(ch(0x2A4B), 284).first); assertEquals(Mark.OK, line(Check.MAP).mark)
    }

    @Test fun `the map line says what was offered`() {
        state(pc, true); read(ch(0x2A4B)); assertEquals(MapRead(283, 0, null), line(Check.MAP).map); radio.cb!!.onMtuChanged(pc, 185); read(ch(0x2A4B), 184); assertEquals(MapRead(99, 184, 185), line(Check.MAP).map)
        assertTrue(views().any { (it as? TextView)?.text?.contains("99 bytes desde el 184, MTU 185") == true })
    }

    private fun walk() { state(pc, true); radio.services.flatMap { it.characteristics }.filter { it.properties and 2 != 0 }.forEach { read(it) }; bond(BluetoothDevice.BOND_BONDING); bond(BluetoothDevice.BOND_BONDED); subscribe(1, 0); server.pad(PadState(buttons = 1)); run(80) }
    private fun connects() = radio.calls.filter { it.startsWith("connect") }

    @Test fun `without Keep link nothing connects`() { walk(); state(pc, false); walk(); assertTrue(radio.reports.size > 2); assertEquals(emptyList<String>(), connects()) }

    @Test fun `Keep link connects once per connection, after bonding`() {
        views().first { it is Switch }.performClick(); settle(); state(watch, true); read(ch(0x2A19), d = watch); state(pc, true); read(ch(0x2A4B)); assertEquals(emptyList<String>(), connects())
        walk(); assertEquals(listOf("connect ${pc.address} true"), connects()); state(pc, false); walk(); assertEquals(2, connects().size)
        c.recreate(); settle(); assertTrue("saved", (views().first { it is Switch } as Switch).isChecked)
    }

    @Test fun `the answer goes out before anything else`() {
        views().first { it is Switch }.performClick(); settle(); shadowOf(pc).setBondState(BluetoothDevice.BOND_BONDED); state(pc, true); radio.calls.clear(); read(ch(0x2A4B))
        assertEquals(listOf("answer", "stop advertising", "connect ${pc.address} true"), radio.calls)
    }

    @Test fun `what throws is said and still answered once`() {
        val log = XboxLog {}; val other = FakeRadio(); val subs = object : XboxServer.Subscriptions { override fun contains(address: String): Boolean = throw IllegalStateException(); override fun add(address: String) {}; override fun remove(address: String) {} }
        val s = XboxServer(other, subs, log, { throw IllegalArgumentException() }, {}); val t = field<HandlerThread>(s, "thread"); s.start(); settle(t)
        fun ask(c: BluetoothGattCharacteristic) { other.cb!!.onCharacteristicReadRequest(pc, 1, 0, c); settle(t) }
        ask(other.services[2].characteristics[0]); assertEquals(listOf(Triple(1, BluetoothGatt.GATT_FAILURE, null)), other.answers)
        other.answers.clear(); other.cb!!.onDescriptorReadRequest(pc, 2, 0, other.services[0].characteristics[4].getDescriptor(XboxServices.SUBSCRIPTION)); settle(t); assertEquals(listOf(Triple(2, BluetoothGatt.GATT_FAILURE, null)), other.answers)
        for (e in listOf(SecurityException(), IllegalStateException())) { other.broken = e; other.answers.clear(); ask(other.services[0].characteristics[0]); assertEquals(1, other.answers.size); assertTrue(log.events().last().endsWith("sending threw ${e.javaClass.simpleName}")) }
        assertTrue(log.events().toString(), log.events().any { it.endsWith("IllegalArgumentException") }); s.close(); settle(t); shadowOf(t.looper).idleFor(Duration.ofMillis(200)); t.join(2_000)
    }

    @Test fun `Bluetooth going off while starting is said`() {
        for (e in listOf(IllegalStateException(), SecurityException())) {
            radio.advertiseBroken = e; c.pause().stop(); settle(); c.restart().resume(); settle(); assertEquals(Mark.FAILED, line(Check.ADVERTISING).mark)
            assertTrue(field<XboxLog>(c.get(), "log").events().any { it.endsWith(e.javaClass.simpleName) })
        }
        radio.advertiseBroken = null; c.pause().stop(); settle(); c.restart().resume(); settle(); assertEquals(Mark.OK, line(Check.ADVERTISING).mark)
    }

    @Test fun `a laptop whose link outlives the cancel is taken again`() {
        paired(); radio.answer = false; server.pad(PadState(buttons = 1)); run(2_600); assertEquals("cancel ${pc.address}", radio.calls.first { it.startsWith("cancel") }); radio.answer = true; assertEquals(Mark.PENDING, line(Check.LAPTOP).mark)
        run(2_000); assertEquals(Mark.OK, line(Check.LAPTOP).mark); assertArrayEquals(neutral, radio.reports.last().second); assertTrue(field<XboxLog>(c.get(), "log").events().any { "still connected 2 s after cancel" in it })
    }

    @Test fun `a laptop whose link ended is not taken again`() { paired(); radio.answer = false; server.pad(PadState(buttons = 1)); run(2_600); state(pc, false); run(2_400); assertEquals(Mark.PENDING, line(Check.LAPTOP).mark); assertNotNull(radio.adv) }

    @Test fun `the trace has each request with its answer in order`() {
        state(watch, true); state(pc, true); radio.cb!!.onMtuChanged(pc, 517); read(ch(0x2A4B)); read(ch(0x2A4B), 300); read(ch(0x2A19)); read(ch(0x2A19)); subscribe(1, 0); radio.cb!!.onCharacteristicWriteRequest(pc, 9, ch(0x2A4C), false, false, 0, byteArrayOf(0)); read(ch(0x2A4A), d = watch); bond(BluetoothDevice.BOND_BONDED); state(pc, false)
        val seen = field<XboxLog>(c.get(), "log").events().map { it.substringAfter(" s ") }.filter { it.startsWith("A ") || it.startsWith("B ") }
        assertEquals(listOf(
            "A connected, status 0", "B connected, status 0", "B MTU 517", "B read 2A4B offset 0: status 0, 283 bytes, sent true", "B read 2A4B offset 300: status 7, 0 bytes, sent true", "B read 2A19 offset 0: status 0, 1 bytes, sent true x2",
            "B write 2A4D in 2902 on offset 0: status 0, 0 bytes, sent true", "B write 2A4C offset 0: status 0, 0 bytes, no answer wanted", "A read 2A4A offset 0: status 257, 0 bytes, sent true", "B bonded", "B disconnected, status 0",
        ), seen)
    }

    @Test fun `the first 200 events of each opening and the newest 100 are kept`() {
        val log = XboxLog {}; repeat(2) { log.opened(); for (i in 1..500) log.event("e$i") }; val e = log.events().map { it.substringAfter(" s ") }
        val once: List<String> = (1..199).map { "e$it" } + "... 201 left out" + (401..500).map { "e$it" }
        assertEquals(listOf("server open 1") + once + "server open 2" + once, e)
    }

    @Test fun `Show controller and the line on it follow ready`() {
        val a = c.get()
        fun shown(id: Int) = views().any { (it as? TextView)?.text?.toString() == a.getString(id) }
        fun show() = views().first { (it as? TextView)?.text?.toString() == a.getString(R.string.xbox_show) }
        assertFalse(show().isEnabled); assertTrue(shown(R.string.xbox_show_wait)); paired(); assertTrue(show().isEnabled); assertFalse(shown(R.string.xbox_show_wait))
        tap(R.string.xbox_show); assertFalse(shown(R.string.xbox_not_receiving)); state(pc, false); assertTrue(shown(R.string.xbox_not_receiving))
        RuntimeEnvironment.setQualifiers("es-w800dp-h360dp-land-xhdpi"); c.configurationChange(app.resources.configuration); settle(); shoot("xbox-sin-laptop"); state(pc, true); run(16); assertFalse(shown(R.string.xbox_not_receiving))
        state(pc, false); tap(R.string.pad_to_keyboard); assertFalse(shown(R.string.xbox_not_receiving)); assertFalse(show().isEnabled)
    }

    @Test fun `writes`() {
        assertEquals("prepared", BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, subscribe(1, 0, prepared = true)); assertEquals(BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, subscribe(2, 0))
        assertEquals(BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, answer { radio.cb!!.onExecuteWrite(pc, it, true) }.first)
        val before = radio.answers.size; radio.cb!!.onCharacteristicWriteRequest(pc, 99, ch(0x2A4C), false, false, 0, byteArrayOf(0)); settle(); assertEquals("asks for none", before, radio.answers.size)
        val rumble = ByteArray(8) { it.toByte() }
        assertEquals(0, answer { radio.cb!!.onCharacteristicWriteRequest(pc, it, ch(0x2A4D, true), false, true, 0, rumble) }.first); assertArrayEquals(rumble, read(ch(0x2A4D, true)).second); assertEquals(Mark.OK, line(Check.RUMBLE).mark)
    }

    @Test fun `nothing goes out before pairing, and one neutral on being ready`() {
        state(pc, true); read(ch(0x2A4B)); subscribe(1, 0); server.pad(PadState(buttons = 1)); run(100); assertTrue(radio.reports.isEmpty())
        bond(BluetoothDevice.BOND_BONDED); run(100); assertEquals(1, radio.reports.size); assertArrayEquals(neutral, radio.reports[0].second)
        server.pad(PadState(buttons = 1)); run(16); assertArrayEquals(XboxReport.of(PadState(buttons = 1)), radio.reports[1].second)
        subscribe(0, 0); radio.reports.clear(); server.pad(PadState(buttons = 2)); run(100); assertTrue(radio.reports.isEmpty()); assertEquals(Mark.PENDING, line(Check.SUBSCRIBED).mark)
    }

    @Test fun `the subscription is remembered for a bonded laptop until its bond ends`() {
        paired(); state(pc, false); radio.calls.clear(); state(pc, true); run(16)
        assertEquals(listOf("stop advertising"), radio.calls); assertArrayEquals(neutral, radio.reports.last().second)
        c.pause().stop(); settle(); run(120); c.restart().resume(); settle(); radio.reports.clear(); state(pc, true); run(16); assertEquals("after closing the server", 1, radio.reports.size)
        bond(BluetoothDevice.BOND_NONE); state(pc, false); radio.reports.clear(); radio.calls.clear(); state(pc, true); run(16); assertTrue(radio.calls.isEmpty() && radio.reports.isEmpty())
    }

    @Test fun `a watch is never taken for the laptop`() {
        state(watch, true); read(ch(0x2A50), d = watch); read(ch(0x2A19), d = watch); assertFalse("stop advertising" in radio.calls); assertEquals(Mark.PENDING, line(Check.LAPTOP).mark); assertEquals(Mark.PENDING, line(Check.PNP).mark)
        read(ch(0x2A50)); paired(); assertEquals(Mark.OK, line(Check.PNP).mark)
        val other = app.getSystemService(BluetoothManager::class.java).adapter.getRemoteDevice("CC:CC:CC:CC:CC:CC"); state(other, true)
        assertEquals(BluetoothGatt.GATT_FAILURE, read(ch(0x2A4B), d = watch).first); assertEquals(BluetoothGatt.GATT_FAILURE, subscribe(1, 0, d = other))
        state(watch, false); server.pad(PadState(buttons = 1)); run(16); assertEquals(1, radio.reports.size)
        radio.accept = false; run(2_200); radio.accept = true; c.pause().stop(); run(200)
        assertEquals(setOf("cancel ${pc.address}"), radio.calls.filter { ':' in it }.toSet())
    }

    @Test fun `two seconds without sending cancel the link and offer it again`() {
        paired(); radio.calls.clear(); radio.answer = false; server.pad(PadState(buttons = 1)); run(3_000)
        assertEquals(listOf("cancel ${pc.address}", "advertise true"), radio.calls); assertEquals(Mark.PENDING, line(Check.LAPTOP).mark)
        state(pc, false); radio.answer = true; radio.reports.clear(); state(pc, true); server.pad(PadState(buttons = 2)); run(40); assertArrayEquals(XboxReport.of(PadState(buttons = 2)), radio.reports.last().second)
    }

    @Test fun `leaving waits for neutral, but 100 ms at most`() {
        paired(); server.pad(PadState(buttons = 1)); run(16); radio.calls.clear(); c.pause().stop(); settle()
        assertArrayEquals(neutral, radio.reports.last().second); assertEquals(listOf("cancel ${pc.address}", "close"), radio.calls)
        c.restart().resume(); settle(); state(pc, true); run(80); radio.answer = false; server.pad(PadState(buttons = 1)); run(16); radio.calls.clear()
        c.pause().stop(); settle(); assertTrue(radio.calls.isEmpty()); run(88); assertTrue(radio.calls.isEmpty()); run(16); assertEquals(listOf("cancel ${pc.address}", "close"), radio.calls)
    }

    @Test fun `coming back at once opens a new server`() {
        paired(); radio.answer = false; server.pad(PadState(buttons = 1)); run(16); radio.calls.clear(); c.pause().stop(); settle(); c.restart().resume(); settle(); run(200)
        assertEquals(listOf("cancel ${pc.address}", "close", "open", "add", "add", "add", "advertise true"), radio.calls)
    }

    @Test fun `showing the controller keeps the activity and the server`() {
        paired(); val a = c.get(); radio.calls.clear(); tap(R.string.xbox_show); assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, a.requestedOrientation); run(80); shoot("xbox-control-vertical")
        RuntimeEnvironment.setQualifiers("es-w800dp-h360dp-land-xhdpi"); c.configurationChange(app.resources.configuration); settle(); assertSame(a, c.get())
        shoot("xbox-control"); run(80); radio.reports.clear()
        val v = views().first { it is ControllerView }; val d = v.resources.displayMetrics.density; val (x, y) = PadLayout(v.width / d, v.height / d).center(PadControl.RT); val t = SystemClock.uptimeMillis()
        v.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x * d, y * d, 0)); run(40); assertArrayEquals(XboxReport.of(PadState(rt = true)), radio.reports.last().second)
        assertTrue("no menu", views().none { it.contentDescription == a.getString(R.string.menu) })
        tap(R.string.pad_to_keyboard); run(40); assertArrayEquals(neutral, radio.reports.last().second); assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, a.requestedOrientation)
        assertSame(a, c.get()); assertTrue(radio.calls.toString(), radio.calls.isEmpty())
    }

    @Test fun `a name that does not fit`() {
        radio.nameFits = false; radio.calls.clear(); c.pause().stop(); settle(); c.restart().resume(); settle()
        assertEquals(listOf("advertise true", "advertise false"), radio.calls.takeLast(2)); assertEquals(Detail.NO_NAME, line(Check.ADVERTISING).detail); assertEquals(Mark.OK, line(Check.ADVERTISING).mark)
    }

    @Test fun `what this phone cannot do is said`() {
        radio.serviceStatus = 133; radio.calls.clear(); c.pause().stop(); settle(); c.restart().resume(); settle()
        assertEquals(133, line(Check.HID).code); assertFalse(radio.calls.any { it.startsWith("advertise") })
        radio.canAdvertise = false; c.pause().stop(); settle(); c.restart().resume(); settle(); assertEquals(Mark.FAILED, line(Check.LE).mark)
    }

    @Test fun `the report says nothing private`() {
        shoot("xbox-lista-inicio"); paired(); read(ch(0x2A50)); read(ch(0x2A4B), 270); server.pad(PadState(lx = 5)); run(1_100); shoot("xbox-lista"); tap(R.string.xbox_copy)
        val text = app.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString(); System.getenv("SCREENSHOTS")?.let { File(it, "report.txt").writeText(text) }
        for (secret in listOf(pc.address, watch.address, "Thunderobot", "Reloj", "44:55")) assertFalse(secret, secret in text)
        for (id in listOf(R.string.check_map, R.string.check_subscribed)) assertTrue(text, "✓  " + c.get().getString(id) in text); assertTrue(text, "2A4D=" in text)
    }

    @Test fun `without permission or Bluetooth it says what to do`() {
        c.pause().stop(); settle(); shadowOf(app.getSystemService(BluetoothManager::class.java).adapter).setEnabled(false); radio.calls.clear(); c.restart().resume(); settle()
        assertTrue(radio.calls.isEmpty()); tap(R.string.bt_turn_on); assertEquals(BluetoothAdapter.ACTION_REQUEST_ENABLE, shadowOf(c.get()).nextStartedActivity.action)
        shadowOf(app.getSystemService(BluetoothManager::class.java).adapter).setEnabled(true); app.sendBroadcast(Intent(BluetoothAdapter.ACTION_STATE_CHANGED).putExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.STATE_ON)); settle(); assertEquals("open", radio.calls.first())
        shadowOf(app.getSystemService(BluetoothManager::class.java).adapter).setEnabled(false); app.sendBroadcast(Intent(BluetoothAdapter.ACTION_STATE_CHANGED).putExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.STATE_TURNING_OFF)); settle(); assertEquals("close", radio.calls.last())
    }
}
