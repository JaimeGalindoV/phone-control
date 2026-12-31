package com.btkeytrackpad.xboxtest

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseSettings
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import com.btkeytrackpad.core.NotifyGate
import com.btkeytrackpad.core.PadScheduler
import com.btkeytrackpad.core.PadSink
import com.btkeytrackpad.core.PadState
import com.btkeytrackpad.core.SendOutcome
import com.btkeytrackpad.core.XboxHid
import com.btkeytrackpad.core.XboxReport

/**
 * Makes the phone look like an Xbox Series controller over Bluetooth LE (DESIGN_XBOX_TEST.md 4).
 * Everything runs in order on one thread of its own; [log] and [onReady] are called on it too.
 */
@SuppressLint("MissingPermission") // every call goes through guard()
class XboxServer(
    private val radio: GattRadio,
    private val subscriptions: Subscriptions,
    private val log: XboxLog,
    private val batteryLevel: () -> Int,
    /** Whether input reaches the laptop now. */
    private val onReady: (Boolean) -> Unit,
) : PadSink {
    private val thread = HandlerThread("gatt").apply { start() }
    private val handler = Handler(thread.looper)

    // Only touched on that thread.
    private var callback: Callback? = null
    private var advertising: Advertising? = null
    private var services = XboxServices()
    private var servicesAdded = 0
    private var laptop: BluetoothDevice? = null
    private var ready = false
    private var stopping = false
    private var keepLink = false
    private var ticking = false
    private var lastTick = 0L
    private var lastOutput = ByteArray(XboxHid.OUTPUT_SIZE)

    /** Who has read the PnP ID, maybe before being known as the laptop, and the packet size of each. */
    private val pnpReaders = HashSet<String>()
    private val mtus = HashMap<String, Int>()

    /** Who has a link now, and for whom Android was already asked to keep it. */
    private val connected = HashSet<String>()
    private val kept = HashSet<String>()

    /** The laptop whose link was cancelled a moment ago. */
    private var cancelled: BluetoothDevice? = null

    /** The letters that stand for the devices in the trace. */
    private val letters = HashMap<String, String>()

    /** Subscriptions to the battery level are only remembered: it is read, never sent. */
    private val batterySubscriptions = HashSet<String>()
    private val gate = NotifyGate(PadScheduler(XboxReport::of), ::send)

    private fun now() = SystemClock.uptimeMillis()

    private fun run(block: () -> Unit) {
        handler.post { guard(block) }
    }

    /** False = Android threw it out: a revoked permission, or Bluetooth going off. */
    private fun guard(block: () -> Unit): Boolean {
        try {
            block()
            return true
        } catch (e: SecurityException) {
            log.event(e.javaClass.simpleName)
        } catch (e: IllegalStateException) {
            log.event(e.javaClass.simpleName)
        }
        return false
    }

    private fun name(device: BluetoothDevice) = letters.getOrPut(device.address) { if (letters.size < 26) "${'A' + letters.size}" else "A${letters.size}" }

    // --- opening and closing ---

    fun start() = run {
        if (stopping) finish()
        if (callback == null) open()
    }

    private fun open() {
        log.opened()
        if (!radio.canAdvertise) return log.failed(Check.LE, null)
        val c = Callback()
        callback = c
        services = XboxServices()
        servicesAdded = 0
        var opened = false
        guard { opened = radio.open(c) }
        if (!opened) {
            callback = null
            return log.failed(Check.LE, null)
        }
        log.ok(Check.LE)
        addNextService()
    }

    private fun addNextService() {
        val next = services.all.getOrNull(servicesAdded)
        if (next == null) {
            log.instances(services.all.flatMap { s -> s.characteristics.map { XboxServices.short(it.uuid) + "=" + it.instanceId } })
            advertise(withName = true)
        } else {
            val check = SERVICE_CHECKS[servicesAdded]
            var added = false
            guard { added = radio.addService(next) }
            if (!added) log.failed(check, null)
        }
    }

    /** Lets go of everything, gives the laptop a moment to hear it, and closes. */
    fun stop() = run {
        if (callback == null || stopping) return@run
        stopping = true
        if (!ready) return@run finish()
        handler.postDelayed(deadline, CLOSE_MS)
        releaseNow() // closes as soon as the laptop has it
    }

    private val deadline = Runnable { guard(::finish) }

    private fun finishIfReleased() {
        if (stopping && gate.released) finish()
    }

    private fun finish() {
        handler.removeCallbacks(deadline)
        forgetCancelled()
        stopping = false
        if (callback == null) return
        callback = null // before the calls below, whose answers no longer matter
        val left = laptop
        laptop = null
        gate.clear()
        updateReady()
        pnpReaders.clear()
        mtus.clear()
        batterySubscriptions.clear()
        connected.clear()
        kept.clear()
        left?.let { guard { radio.cancel(it) } }
        stopAdvertising()
        guard(radio::close)
        log.closed()
    }

    /** Bluetooth went off: there is nobody left to tell. */
    fun onBluetoothOff() = run { finish() }

    fun close() {
        stop()
        // After the wait of stop() at the latest.
        handler.postDelayed({ guard(::finish); thread.quitSafely() }, CLOSE_MS + 1)
    }

    // --- being found ---

    private fun advertise(withName: Boolean) {
        val a = Advertising(withName)
        advertising = a
        if (!guard { radio.advertise(withName, a) }) {
            advertising = null
            log.failed(Check.ADVERTISING, null)
        }
    }

    private fun stopAdvertising() {
        val a = advertising ?: return
        advertising = null
        guard { radio.stopAdvertising(a) }
    }

    private inner class Advertising(private val withName: Boolean) : AdvertiseCallback() {
        override fun onStartSuccess(settings: AdvertiseSettings?) = run { if (advertising === this) log.ok(Check.ADVERTISING, if (withName) null else Detail.NO_NAME) }

        override fun onStartFailure(errorCode: Int) = run {
            if (advertising !== this) return@run
            advertising = null
            if (errorCode == ADVERTISE_FAILED_DATA_TOO_LARGE && withName) advertise(withName = false) else log.failed(Check.ADVERTISING, errorCode)
        }

        private fun run(block: () -> Unit) = this@XboxServer.run(block)
    }

    // --- the laptop ---

    /** The first device that uses the controller. The phone may have other LE links, such as a watch. */
    private fun adopt(device: BluetoothDevice) {
        laptop = device
        forgetCancelled()
        stopAdvertising()
        log.ok(Check.LAPTOP)
        if (device.address in pnpReaders) log.ok(Check.PNP)
        updateReady()
    }

    private fun lose() {
        laptop = null
        gate.clear()
        updateReady()
        log.gone()
        if (stopping) finish() else advertise(withName = true)
    }

    private fun updateReady() {
        val d = laptop
        val bonded = d != null && d.bondState == BluetoothDevice.BOND_BONDED
        val subscribed = d != null && d.address in subscriptions
        if (bonded) {
            log.ok(Check.PAIRED)
            keep(d!!)
        }
        if (subscribed) log.ok(Check.SUBSCRIBED)
        val value = bonded && subscribed
        if (value == ready) return
        ready = value
        gate.clear()
        if (value) releaseNow() // one neutral report
        onReady(value)
    }

    /** A second try without another build, in case Android drops the link by itself. */
    private fun keep(device: BluetoothDevice) {
        if (!keepLink || stopping || !kept.add(device.address)) return
        log.event("${name(device)} keep link")
        guard { radio.connect(device, autoConnect = true) }
    }

    fun keepLink(on: Boolean) = run {
        if (on == keepLink) return@run
        keepLink = on
        log.event("keep link " + if (on) "on" else "off")
        updateReady()
    }

    /** cancelConnection may leave the link up. Then no connection event would come, and the laptop would be stuck. */
    private val takeBack = Runnable {
        val d = cancelled ?: return@Runnable
        cancelled = null
        log.event("${name(d)} still connected ${TAKE_BACK_MS / 1000} s after cancel")
        guard { adopt(d) }
    }

    private fun forgetCancelled() {
        cancelled = null
        handler.removeCallbacks(takeBack)
    }

    fun onBondChanged(device: BluetoothDevice, state: Int) = run {
        val word = when (state) { BluetoothDevice.BOND_BONDED -> "bonded"; BluetoothDevice.BOND_BONDING -> "bonding"; else -> "not bonded" }
        log.event("${name(device)} $word")
        if (state == BluetoothDevice.BOND_NONE) subscriptions.remove(device.address)
        if (device.address == laptop?.address) updateReady()
    }

    // --- input ---

    override fun pad(state: PadState) = run {
        if (ready && !stopping) {
            gate.submit(state)
            keepTicking()
        }
    }

    override fun releasePad() = run { if (ready) releaseNow() }

    private fun releaseNow() {
        after(gate.release(now()))
    }

    private fun send(report: ByteArray): Boolean {
        val device = laptop ?: return false
        return try {
            radio.notify(device, services.input, report)
        } catch (e: SecurityException) {
            false
        } catch (e: IllegalStateException) {
            false
        }
    }

    private fun after(outcome: SendOutcome) {
        if (outcome == SendOutcome.STALLED) {
            log.event("stalled")
            val d = laptop
            d?.let { guard { radio.cancel(it) } }
            lose()
            if (d != null && callback != null && d.address in connected) {
                cancelled = d
                handler.postDelayed(takeBack, TAKE_BACK_MS)
            }
        } else {
            keepTicking()
        }
        finishIfReleased()
    }

    private fun keepTicking() {
        if (ticking || !ready || !gate.hasWork()) return
        ticking = true
        handler.postAtTime(tick, maxOf(now(), lastTick + TICK_MS))
    }

    private val tick = Runnable {
        ticking = false
        lastTick = now()
        if (ready) guard { after(gate.tick(lastTick)) }
    }

    fun stats(use: (NotifyGate.Stats) -> Unit) = run { use(gate.stats) }

    // --- requests ---

    private inner class Callback : BluetoothGattServerCallback() {
        /** Late calls of a server already closed say nothing about the current one. */
        private fun run(block: () -> Unit) = this@XboxServer.run { if (callback === this) block() }

        override fun onServiceAdded(status: Int, service: BluetoothGattService) = run {
            if (servicesAdded >= SERVICE_CHECKS.size) return@run
            val check = SERVICE_CHECKS[servicesAdded]
            if (status != BluetoothGatt.GATT_SUCCESS) return@run log.failed(check, status)
            log.ok(check)
            servicesAdded++
            addNextService()
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) = run {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                log.event("${name(device)} connected, status $status")
                connected += device.address
                val known = device.bondState == BluetoothDevice.BOND_BONDED && device.address in subscriptions
                if (laptop == null && known && !stopping) adopt(device)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                log.event("${name(device)} disconnected, status $status")
                connected -= device.address
                kept -= device.address
                if (device.address == cancelled?.address) forgetCancelled()
                pnpReaders -= device.address
                mtus -= device.address
                batterySubscriptions -= device.address
                if (device.address == laptop?.address) lose()
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) = run {
            log.event("${name(device)} MTU $mtu")
            mtus[device.address] = mtu
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) = run {
            if (device.address == laptop?.address) after(gate.onSent(status == BluetoothGatt.GATT_SUCCESS, now()))
        }

        override fun onCharacteristicReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, characteristic: BluetoothGattCharacteristic) =
            request(device, requestId, true, offset, "read ${label(characteristic)}", characteristic) {
                val value = when {
                    characteristic.uuid == XboxServices.BATTERY_LEVEL -> byteArrayOf(batteryLevel().coerceIn(0, 100).toByte())
                    characteristic.isInput -> gate.lastReport()
                    characteristic.uuid == XboxServices.REPORT -> lastOutput
                    else -> XboxServices.FIXED[characteristic.uuid]
                }
                part(value, offset) {
                    if (characteristic.uuid == XboxServices.PNP_ID) {
                        pnpReaders += device.address
                        if (device.address == laptop?.address) log.ok(Check.PNP)
                    }
                    if (characteristic.uuid == XboxServices.REPORT_MAP) log.map(MapRead(XboxHid.REPORT_MAP.size - offset, offset, mtus[device.address]))
                }
            }

        override fun onDescriptorReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, descriptor: BluetoothGattDescriptor) {
            val owner = descriptor.characteristic
            request(device, requestId, true, offset, "read ${label(descriptor)}", owner) {
                val value = when (descriptor.uuid) {
                    XboxServices.REPORT_REFERENCE -> if (owner.isInput) XboxServices.INPUT_REFERENCE else XboxServices.OUTPUT_REFERENCE
                    XboxServices.SUBSCRIPTION -> {
                        val on = if (owner.isInput) device.address in subscriptions else device.address in batterySubscriptions
                        if (on) XboxServices.ON else XboxServices.OFF
                    }
                    else -> null
                }
                part(value, offset) {}
            }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice, requestId: Int, characteristic: BluetoothGattCharacteristic, preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?,
        ) = request(device, requestId, responseNeeded, offset, "write ${label(characteristic)}", characteristic) {
            when {
                preparedWrite -> Answer(BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED)
                offset != 0 -> Answer(BluetoothGatt.GATT_INVALID_OFFSET)
                else -> Answer(BluetoothGatt.GATT_SUCCESS) {
                    if (characteristic.uuid == XboxServices.REPORT) {
                        lastOutput = (value ?: ByteArray(0)).copyOf(XboxHid.OUTPUT_SIZE)
                        log.ok(Check.RUMBLE)
                    }
                }
            }
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice, requestId: Int, descriptor: BluetoothGattDescriptor, preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?,
        ) {
            val on = value.contentEquals(XboxServices.ON)
            val off = value.contentEquals(XboxServices.OFF)
            val what = "write ${label(descriptor)}" + if (on) " on" else if (off) " off" else ""
            request(device, requestId, responseNeeded, offset, what, descriptor.characteristic) {
                when {
                    preparedWrite || !on && !off -> Answer(BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED)
                    offset != 0 -> Answer(BluetoothGatt.GATT_INVALID_OFFSET)
                    else -> Answer(BluetoothGatt.GATT_SUCCESS) { subscribe(device, descriptor.characteristic, on) }
                }
            }
        }

        private fun subscribe(device: BluetoothDevice, characteristic: BluetoothGattCharacteristic, on: Boolean) {
            if (!characteristic.isInput) {
                if (on) batterySubscriptions += device.address else batterySubscriptions -= device.address
                return
            }
            if (on) subscriptions.add(device.address) else subscriptions.remove(device.address)
            if (!on) log.pending(Check.SUBSCRIBED)
            updateReady()
        }

        override fun onExecuteWrite(device: BluetoothDevice, requestId: Int, execute: Boolean) =
            request(device, requestId, true, 0, "execute write", null) { Answer(BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED) }

        /**
         * Gives a request its one answer, also when [handle] throws, and only then does what follows from it.
         * Using the controller's service makes a device the laptop; only the laptop may use it.
         */
        private fun request(
            device: BluetoothDevice, requestId: Int, needed: Boolean, offset: Int, what: String, characteristic: BluetoothGattCharacteristic?, handle: () -> Answer,
        ) = run {
            val hid = characteristic?.service?.uuid == XboxServices.HID
            val first = hid && laptop == null && !stopping
            if (first) laptop = device
            val answer = when {
                hid && device.address != laptop?.address -> Answer(BluetoothGatt.GATT_FAILURE)
                else -> try {
                    handle()
                } catch (e: RuntimeException) {
                    log.event(e.javaClass.simpleName)
                    Answer(BluetoothGatt.GATT_FAILURE)
                }
            }
            val sent = if (!needed) "no answer wanted" else try {
                "sent ${radio.respond(device, requestId, answer.status, offset, answer.value)}"
            } catch (e: RuntimeException) {
                "sending threw ${e.javaClass.simpleName}"
            }
            log.event("${name(device)} $what offset $offset: status ${answer.status}, ${answer.value?.size ?: 0} bytes, $sent")
            if (first) adopt(device)
            answer.then()
        }

        /** The rest of [value] from [offset]. */
        private fun part(value: ByteArray?, offset: Int, then: () -> Unit) = when {
            value == null -> Answer(BluetoothGatt.GATT_READ_NOT_PERMITTED)
            offset > value.size -> Answer(BluetoothGatt.GATT_INVALID_OFFSET)
            else -> Answer(BluetoothGatt.GATT_SUCCESS, value.copyOfRange(offset, value.size), then)
        }

        private fun label(c: BluetoothGattCharacteristic) =
            XboxServices.short(c.uuid) + if (c.uuid != XboxServices.REPORT) "" else if (c.isInput) " in" else " out"

        private fun label(d: BluetoothGattDescriptor) = label(d.characteristic) + " " + XboxServices.short(d.uuid)

        private val BluetoothGattCharacteristic.isInput
            get() = uuid == XboxServices.REPORT && properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0
    }

    /** [then] runs after the answer has gone out. */
    private class Answer(val status: Int, val value: ByteArray? = null, val then: () -> Unit = {})

    /** Laptops that want the input reports. They do not ask again when they reconnect. */
    interface Subscriptions {
        operator fun contains(address: String): Boolean
        fun add(address: String)
        fun remove(address: String)
    }

    private companion object {
        const val TICK_MS = 8L
        const val CLOSE_MS = 100L
        const val TAKE_BACK_MS = 2_000L
        val SERVICE_CHECKS = listOf(Check.HID, Check.INFO, Check.BATTERY)
    }
}
