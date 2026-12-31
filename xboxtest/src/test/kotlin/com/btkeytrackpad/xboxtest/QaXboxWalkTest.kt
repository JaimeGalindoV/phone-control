package com.btkeytrackpad.xboxtest

import android.bluetooth.*
import android.bluetooth.le.AdvertiseCallback
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import com.btkeytrackpad.core.PadState
import com.btkeytrackpad.core.XboxReport
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import kotlin.random.Random

/** QA: random laptops, watches, answers and exits against the server, with the rules of DESIGN_XBOX_TEST.md 4.4 checked at every call. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QaXboxWalkTest {
    private class Rules : GattRadio {
        var cb: BluetoothGattServerCallback? = null; val services = ArrayList<BluetoothGattService>(); var advertising = false; var open = false; var accept = true
        val asked = HashMap<Int, Int>(); val waiting = ArrayDeque<Pair<BluetoothDevice, ByteArray>>(); var lastAt = -1_000L; var lastAnswered = true
        var laptop: String? = null; val bonded = HashSet<String>(); val subscribed = HashSet<String>(); var arrived = NEUTRAL; var notifies = 0; val connects = ArrayList<String>(); val problems = ArrayList<String>()
        private fun rule(ok: Boolean, what: String) { if (!ok) problems += what }
        override val canAdvertise = true
        override fun open(callback: BluetoothGattServerCallback): Boolean { rule(!open, "opened twice"); open = true; services.clear(); cb = callback; return true }
        override fun addService(service: BluetoothGattService): Boolean { services += service; cb!!.onServiceAdded(0, service); return true }
        override fun respond(device: BluetoothDevice, requestId: Int, status: Int, offset: Int, value: ByteArray?): Boolean { asked.merge(requestId, 1, Int::plus); return true }
        override fun notify(device: BluetoothDevice, characteristic: BluetoothGattCharacteristic, value: ByteArray): Boolean {
            val now = SystemClock.uptimeMillis(); notifies++
            rule(device.address == laptop, "report to ${device.address}, laptop $laptop"); rule(device.address in bonded && device.address in subscribed, "report before being ready")
            rule(lastAnswered || now - lastAt >= 500, "two in flight, ${now - lastAt} ms"); rule(value.size == 16, "size ${value.size}")
            if (!accept) { lastAnswered = true; return false }
            lastAt = now; lastAnswered = false; waiting += device to value; return true
        }
        override fun connect(device: BluetoothDevice, autoConnect: Boolean) { rule(autoConnect, "direct connect"); rule(device.address == laptop, "connect ${device.address}, laptop $laptop"); connects += device.address }
        override fun cancel(device: BluetoothDevice) { rule(device.address == laptop, "cancel ${device.address}, laptop $laptop"); laptop = null; reset() }
        fun reset() { waiting.clear(); lastAnswered = true; arrived = NEUTRAL }
        override fun close() { rule(!advertising, "closed while advertising"); open = false; laptop = null; reset() }
        override fun advertise(withName: Boolean, callback: AdvertiseCallback) { rule(open, "advertising while closed"); rule(!advertising, "advertised twice"); advertising = true; callback.onStartSuccess(null) }
        override fun stopAdvertising(callback: AdvertiseCallback) { advertising = false }
    }

    @Test fun `random links keep every rule`() {
        val app = RuntimeEnvironment.getApplication(); val adapter = app.getSystemService(BluetoothManager::class.java).adapter; shadowOf(adapter).setEnabled(true)
        val devices = listOf("00:11:22:33:44:55", "66:77:88:99:AA:BB").map(adapter::getRemoteDevice); val seen = HashMap<String, Int>()
        for (seed in 0 until 60) {
            val rnd = Random(seed); val r = Rules(); val linked = HashSet<String>()
            devices.forEach { shadowOf(it).setBondState(BluetoothDevice.BOND_NONE) }
            val s = XboxServer(r, object : XboxServer.Subscriptions { override fun contains(address: String) = address in r.subscribed; override fun add(address: String) { r.subscribed += address }; override fun remove(address: String) { r.subscribed -= address } }, XboxLog {}, { 50 }, {})
            val t = XboxServer::class.java.getDeclaredField("thread").apply { isAccessible = true }.get(s) as HandlerThread
            fun settle() = repeat(3) { shadowOf(t.looper).idle() }
            fun wait(ms: Long) = repeat((ms / 8).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(8)); settle() }
            var id = 0; val requests = ArrayList<Int>(); val history = ArrayDeque<String>(); var stopped = false
            fun check() { val where = "seed $seed ${history.takeLast(12)}"; assertTrue("$where ${r.problems}", r.problems.isEmpty()); assertEquals(where, r.open && r.laptop == null, r.advertising); assertTrue("$where answers ${r.asked}", requests.all { r.asked[it] == 1 }) }
            fun answer(ok: Boolean) { val (d, v) = r.waiting.removeFirstOrNull() ?: return; if (r.waiting.isEmpty()) r.lastAnswered = true; if (ok) r.arrived = v; r.cb!!.onNotificationSent(d, if (ok) 0 else 133); settle() }
            s.start(); settle(); check()
            repeat(250) {
                val d = devices[if (rnd.nextInt(3) == 0) 1 else 0]; val a = d.address; val hid = r.services.firstOrNull(); var act = ""
                fun uses() { if (r.laptop == null) r.laptop = a }
                fun known() = shadowOf(d).run { d.bondState == BluetoothDevice.BOND_BONDED } && a in r.subscribed
                when (rnd.nextInt(16)) {
                    0, 1 -> if (r.open && !stopped) { act = if (a in linked) "down" else "up"
                        if (linked.add(a)) { if (r.laptop == null && known()) r.laptop = a; r.cb!!.onConnectionStateChange(d, 0, 2) }
                        else if (rnd.nextInt(3) == 0) { linked -= a; if (r.laptop == a) { r.laptop = null; r.reset() }; r.cb!!.onConnectionStateChange(d, 0, 0) } }
                    2, 3 -> if (a in linked && r.open && !stopped) { act = "read"; uses(); val c = hid!!.characteristics.random(rnd); requests += ++id; r.cb!!.onCharacteristicReadRequest(d, id, listOf(0, 1, 283, 284).random(rnd), c) }
                    4, 5 -> if (a in linked && r.open && !stopped) { act = "subscribe"; uses(); requests += ++id; val on = rnd.nextInt(5) > 0; val c = hid!!.characteristics.first { it.properties and 16 != 0 }
                        r.cb!!.onDescriptorWriteRequest(d, id, c.getDescriptor(XboxServices.SUBSCRIPTION), false, true, 0, if (on) byteArrayOf(1, 0) else byteArrayOf(0, 0)) }
                    6 -> if (a in linked && r.open && !stopped) { act = "battery"; requests += ++id; r.cb!!.onCharacteristicReadRequest(d, id, 0, r.services[2].characteristics[0]) }
                    7 -> { act = "bond"; val on = rnd.nextInt(5) > 0; shadowOf(d).setBondState(if (on) 12 else 10); if (on) r.bonded += a else r.bonded -= a; s.onBondChanged(d, if (on) 12 else 10) }
                    8, 9, 10, 11 -> { act = "pad"; s.pad(PadState(lx = rnd.nextInt(3) * 100, buttons = rnd.nextInt(4))) }
                    12 -> { act = "release"; s.releasePad() }
                    13 -> { act = "accept"; r.accept = rnd.nextInt(4) > 0 }
                    14 -> if (rnd.nextInt(5) == 0) { act = "leave"; stopped = true; s.stop(); settle(); if (rnd.nextBoolean()) wait(112) }
                    15 -> if (stopped) { act = "return"; stopped = false; linked.clear(); s.start() }
                }
                if (act != "") { history += act; seen.merge(act, 1, Int::plus) }
                settle(); if (rnd.nextInt(6) > 0) while (r.waiting.isNotEmpty()) answer(rnd.nextInt(10) > 0)
                if (!stopped) check(); wait(if (rnd.nextInt(12) == 0) 560 else 16); if (!stopped) check()
            }
            r.accept = true; if (stopped) { s.start(); stopped = false; settle() }
            s.releasePad(); settle(); repeat(400) { while (r.waiting.isNotEmpty()) answer(true); wait(8) }
            check(); // a laptop that has unsubscribed or lost its bond can no longer be told
            if (r.laptop != null && r.laptop in r.bonded && r.laptop in r.subscribed) { assertArrayEquals("seed $seed ${history.takeLast(12)}", NEUTRAL, r.arrived); seen.merge("ended neutral", 1, Int::plus) }
            seen.merge("reports", r.notifies, Int::plus)
            s.close(); settle(); shadowOf(t.looper).idleFor(Duration.ofMillis(200)); t.join(2_000)
        }
        println("walked: $seen"); assertTrue(seen.getValue("reports") > 500 && seen.getValue("ended neutral") > 10)
    }

    private companion object { val NEUTRAL = XboxReport.of(PadState()) }
}
