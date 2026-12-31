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
import java.util.UUID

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
    private var ticking = false
    private var lastTick = 0L
    private var lastOutput = ByteArray(XboxHid.OUTPUT_SIZE)

    /** Who has read the PnP ID, maybe before being known as the laptop, and the packet size of each. */
    private val pnpReaders = HashSet<String>()
    private val mtus = HashMap<String, Int>()

    /** Subscriptions to the battery level are only remembered: it is read, never sent. */
    private val batterySubscriptions = HashSet<String>()
    private val gate = NotifyGate(PadScheduler(XboxReport::of), ::send)

    private fun now() = SystemClock.uptimeMillis()

    private fun run(block: () -> Unit) {
        handler.post { guard(block) }
    }

    private fun guard(block: () -> Unit) = try {
        block()
    } catch (e: SecurityException) {
        log.event("permission refused")
    }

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
        if (!radio.open(c)) {
            callback = null
            return log.failed(Check.LE, null)
        }
        log.ok(Check.LE)
        addNextService()
    }

    private fun addNextService() {
        val next = services.all.getOrNull(servicesAdded)
        if (next == null) {
            log.instances(services.all.flatMap { s -> s.characteristics.map { "%04X".format(it.uuid.mostSignificantBits shr 32) + "=" + it.instanceId } })
            advertise(withName = true)
        } else if (!radio.addService(next)) {
            log.failed(SERVICE_CHECKS[servicesAdded], null)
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
        try {
            left?.let(radio::cancel)
            stopAdvertising()
        } finally {
            radio.close()
        }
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
        radio.advertise(withName, a)
    }

    private fun stopAdvertising() {
        val a = advertising ?: return
        advertising = null
        radio.stopAdvertising(a)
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
        stopAdvertising()
        radio.connect(device) // or Android would drop the link when the laptop's side lets go of it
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
        if (bonded) log.ok(Check.PAIRED)
        if (subscribed) log.ok(Check.SUBSCRIBED)
        val value = bonded && subscribed
        if (value == ready) return
        ready = value
        gate.clear()
        if (value) releaseNow() // one neutral report
        onReady(value)
    }

    fun onBondChanged(device: BluetoothDevice, state: Int) = run {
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
        }
    }

    private fun after(outcome: SendOutcome) {
        if (outcome == SendOutcome.STALLED) {
            log.event("stalled")
            laptop?.let(radio::cancel)
            lose()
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
                val known = device.bondState == BluetoothDevice.BOND_BONDED && device.address in subscriptions
                if (laptop == null && known && !stopping) adopt(device)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                pnpReaders -= device.address
                mtus -= device.address
                batterySubscriptions -= device.address
                if (device.address == laptop?.address) lose()
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) = run { mtus[device.address] = mtu }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) = run {
            if (device.address == laptop?.address) after(gate.onSent(status == BluetoothGatt.GATT_SUCCESS, now()))
        }

        override fun onCharacteristicReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, characteristic: BluetoothGattCharacteristic) = run {
            if (!admit(device, characteristic)) return@run radio.respond(device, requestId, BluetoothGatt.GATT_FAILURE, offset, null)
            val value = when {
                characteristic.uuid == XboxServices.BATTERY_LEVEL -> byteArrayOf(batteryLevel().coerceIn(0, 100).toByte())
                characteristic.isInput -> gate.lastReport()
                characteristic.uuid == XboxServices.REPORT -> lastOutput
                else -> XboxServices.FIXED[characteristic.uuid]
            }
            val sent = reply(device, requestId, offset, value)
            if (!sent) return@run
            if (characteristic.uuid == XboxServices.PNP_ID) {
                pnpReaders += device.address
                if (device.address == laptop?.address) log.ok(Check.PNP)
            }
            if (characteristic.uuid == XboxServices.REPORT_MAP && offset + (mtus[device.address] ?: DEFAULT_MTU) - 1 >= XboxHid.REPORT_MAP.size) log.ok(Check.MAP)
        }

        override fun onDescriptorReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, descriptor: BluetoothGattDescriptor) = run {
            val owner = descriptor.characteristic
            if (!admit(device, owner)) return@run radio.respond(device, requestId, BluetoothGatt.GATT_FAILURE, offset, null)
            val value = when {
                descriptor.uuid == XboxServices.REPORT_REFERENCE -> if (owner.isInput) XboxServices.INPUT_REFERENCE else XboxServices.OUTPUT_REFERENCE
                descriptor.uuid == XboxServices.SUBSCRIPTION -> {
                    val on = if (owner.isInput) device.address in subscriptions else device.address in batterySubscriptions
                    if (on) XboxServices.ON else XboxServices.OFF
                }
                else -> null
            }
            reply(device, requestId, offset, value)
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice, requestId: Int, characteristic: BluetoothGattCharacteristic, preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?,
        ) = run {
            val status = when {
                !admit(device, characteristic) -> BluetoothGatt.GATT_FAILURE
                preparedWrite -> BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED
                offset != 0 -> BluetoothGatt.GATT_INVALID_OFFSET
                else -> BluetoothGatt.GATT_SUCCESS
            }
            if (responseNeeded) radio.respond(device, requestId, status, offset, null)
            if (status == BluetoothGatt.GATT_SUCCESS && characteristic.uuid == XboxServices.REPORT) {
                lastOutput = (value ?: ByteArray(0)).copyOf(XboxHid.OUTPUT_SIZE)
                log.ok(Check.RUMBLE)
            }
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice, requestId: Int, descriptor: BluetoothGattDescriptor, preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?,
        ) = run {
            val on = value.contentEquals(XboxServices.ON)
            val status = when {
                !admit(device, descriptor.characteristic) -> BluetoothGatt.GATT_FAILURE
                preparedWrite || !on && !value.contentEquals(XboxServices.OFF) -> BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED
                offset != 0 -> BluetoothGatt.GATT_INVALID_OFFSET
                else -> BluetoothGatt.GATT_SUCCESS
            }
            if (responseNeeded) radio.respond(device, requestId, status, offset, null)
            if (status != BluetoothGatt.GATT_SUCCESS) return@run
            if (!descriptor.characteristic.isInput) {
                if (on) batterySubscriptions += device.address else batterySubscriptions -= device.address
                return@run
            }
            if (on) subscriptions.add(device.address) else subscriptions.remove(device.address)
            if (!on) log.pending(Check.SUBSCRIBED)
            updateReady()
        }

        override fun onExecuteWrite(device: BluetoothDevice, requestId: Int, execute: Boolean) =
            run { radio.respond(device, requestId, BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, 0, null) }

        /** Whether this device may use the service. Using the controller's makes it the laptop. */
        private fun admit(device: BluetoothDevice, characteristic: BluetoothGattCharacteristic): Boolean {
            if (characteristic.service.uuid != XboxServices.HID) return true
            if (laptop == null && !stopping) adopt(device)
            return device.address == laptop?.address
        }

        private fun reply(device: BluetoothDevice, requestId: Int, offset: Int, value: ByteArray?): Boolean {
            val status = when {
                value == null -> BluetoothGatt.GATT_READ_NOT_PERMITTED
                offset > value.size -> BluetoothGatt.GATT_INVALID_OFFSET
                else -> BluetoothGatt.GATT_SUCCESS
            }
            val ok = status == BluetoothGatt.GATT_SUCCESS
            radio.respond(device, requestId, status, offset, if (ok) value!!.copyOfRange(offset, value.size) else null)
            return ok
        }

        private val BluetoothGattCharacteristic.isInput
            get() = uuid == XboxServices.REPORT && properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0
    }

    /** Laptops that want the input reports. They do not ask again when they reconnect. */
    interface Subscriptions {
        operator fun contains(address: String): Boolean
        fun add(address: String)
        fun remove(address: String)
    }

    private companion object {
        const val TICK_MS = 8L
        const val CLOSE_MS = 100L
        const val DEFAULT_MTU = 23
        val SERVICE_CHECKS = listOf(Check.HID, Check.INFO, Check.BATTERY)
    }
}
