package com.btkeytrackpad

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import com.btkeytrackpad.core.ConnEvent
import com.btkeytrackpad.core.HidDescriptor
import com.btkeytrackpad.core.Host
import com.btkeytrackpad.core.HostLeds
import com.btkeytrackpad.core.InputSink
import com.btkeytrackpad.core.KeyFrame
import com.btkeytrackpad.core.OutReport
import com.btkeytrackpad.core.PadScheduler
import com.btkeytrackpad.core.PadSink
import com.btkeytrackpad.core.PadState
import com.btkeytrackpad.core.ReportScheduler
import com.btkeytrackpad.core.SendOutcome
import java.util.concurrent.Executor

/**
 * The only class that talks to [BluetoothHidDevice]. Everything runs in order on one thread of its own, which also
 * owns the [ReportScheduler] and the [PadScheduler], so a release always reaches the laptop before the disconnection that follows it.
 * Events come out on the main thread.
 */
@SuppressLint("MissingPermission") // every call goes through guard()
class HidController(context: Context, private val adapter: BluetoothAdapter?, private val listener: Listener) :
    InputSink, PadSink {
    interface Listener {
        fun onConnEvent(event: ConnEvent)
        fun onLeds(leds: HostLeds)

        /** Some input did not reach the laptop: forget what the phone believes it has sent or is holding. */
        fun onInputLost()
    }

    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("hid").apply { start() }
    private val hid = Handler(thread.looper)
    private val executor = Executor { hid.post(it) }

    // Only touched on the hid thread.
    private var proxy: BluetoothHidDevice? = null
    private var proxyListener: ProxyListener? = null
    private var callback: Callback? = null
    private var registered = false
    private var active: BluetoothDevice? = null
    private var bootMode = false
    private var leds: Byte = 0
    private val scheduler = ReportScheduler()
    private val pad = PadScheduler()

    /** The controller has been used on this link. Until then a laptop that only knows the keyboard gets no report 3. */
    private var padUsed = false
    private var ticking = false
    private var lastTick = 0L

    private fun emit(event: ConnEvent) {
        main.post { listener.onConnEvent(event) }
    }

    /** Runs on the hid thread; a revoked permission becomes an event. */
    private fun run(block: () -> Unit) {
        hid.post { guard(Unit, block) }
    }

    private fun <T> guard(fallback: T, block: () -> T): T = try {
        block()
    } catch (e: SecurityException) {
        emit(ConnEvent.PermissionResult(granted = false, blocked = false))
        fallback
    }

    // --- registration and connection ---

    fun register() = run {
        val ready = proxy
        when {
            registered -> emit(ConnEvent.Registered(true))
            ready != null -> registerApp(ready)
            proxyListener != null -> Unit // already on its way
            else -> {
                val l = ProxyListener()
                proxyListener = l
                if (adapter?.getProfileProxy(appContext, l, BluetoothProfile.HID_DEVICE) != true) {
                    proxyListener = null
                    emit(ConnEvent.ProfileUnavailable)
                }
            }
        }
    }

    private fun registerApp(hidDevice: BluetoothHidDevice) {
        emit(ConnEvent.ProxyReady)
        if (callback != null) hidDevice.unregisterApp() // an attempt that never answered would block this one
        val sdp = BluetoothHidDeviceAppSdpSettings(
            "BT Keyboard Trackpad", "Phone keyboard and trackpad", "btkeytrackpad",
            BluetoothHidDevice.SUBCLASS1_COMBO, HidDescriptor.BYTES,
        )
        val c = Callback()
        callback = c
        if (!hidDevice.registerApp(sdp, null, null, executor, c)) emit(ConnEvent.Registered(false))
    }

    fun unregister() = run {
        try {
            sendReleases()
            if (callback != null) proxy?.unregisterApp()
        } finally {
            closeProxy()
        }
    }

    /** Bluetooth went off: the profile has to be asked for again when it is back. */
    fun onBluetoothOff() = run { closeProxy() }

    private fun closeProxy() {
        callback = null
        registered = false
        deactivate()
        proxyListener = null
        val old = proxy
        proxy = null
        if (old != null) adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, old)
    }

    fun connect(host: Host) = run {
        val device = adapter?.getRemoteDevice(host.address)
        if (device == null || proxy?.connect(device) != true) emit(ConnEvent.HostDisconnected(host.address))
    }

    fun disconnect(host: Host) = run {
        if (active?.address == host.address) sendReleases()
        adapter?.getRemoteDevice(host.address)?.let { proxy?.disconnect(it) }
    }

    /** The laptop that gets the input; null when there is none. */
    fun setActive(host: Host?) = run {
        if (active?.address != host?.address) {
            deactivate()
            active = host?.let { adapter?.getRemoteDevice(it.address) }
        }
    }

    private fun deactivate() {
        active = null
        padUsed = false
        clearInput()
    }

    private fun clearInput() {
        scheduler.clear()
        pad.clear()
    }

    fun close() {
        unregister()
        thread.quitSafely()
    }

    // --- input ---

    override fun keys(frames: List<KeyFrame>) = queue { scheduler.keys(frames) }
    override fun heldModifiers(mods: Int) = queue { scheduler.setHeldModifiers(mods) }
    override fun move(dx: Int, dy: Int) = queue { scheduler.move(dx, dy) }
    override fun scroll(wheel: Int, pan: Int) = queue { scheduler.scroll(wheel, pan) }
    override fun button(button: Int, down: Boolean) = queue { scheduler.button(button, down) }
    override fun releaseAll() = run {
        if (active != null) sendAll(scheduler.releaseAll())
        keepTicking()
    }
    override fun releaseMouse() = run {
        if (active != null) sendAll(scheduler.releaseMouse())
        keepTicking()
    }

    override fun pad(state: PadState) = queue { pad.submit(state) }
    override fun releasePad() = run {
        if (active != null) {
            padUsed = true
            sendPad(pad.releaseAll())
        }
        keepTicking()
    }

    private fun queue(add: () -> Unit) = run {
        if (active != null) {
            add()
            keepTicking()
        }
    }

    /** Schedules the next tick if there is work: never less than 8 ms after the last one, also after a pause. */
    private fun keepTicking() {
        if (ticking || active == null || !(scheduler.hasWork() || pad.hasWork())) return
        ticking = true
        hid.postAtTime(tick, maxOf(SystemClock.uptimeMillis(), lastTick + TICK_MS))
    }

    private val tick = object : Runnable {
        override fun run() {
            lastTick = SystemClock.uptimeMillis()
            sendAll(scheduler.tick(lastTick))
            pad.tick(lastTick)?.let(::sendPad)
            ticking = false
            keepTicking()
        }
    }

    private fun sendReleases() {
        if (active == null) return clearInput()
        sendAll(scheduler.releaseAll())
        if (padUsed) sendPad(pad.releaseAll())
    }

    private fun sendPad(report: OutReport) {
        if (pad.onSendResult(guard(false) { send(report) }) == SendOutcome.STALLED) stalled()
    }

    private fun stalled() {
        clearInput()
        emit(ConnEvent.SendStalled)
    }

    private fun sendAll(reports: List<OutReport>) {
        for (report in reports) {
            val ok = guard(false) { send(report) }
            when (scheduler.onSendResult(report.id, ok)) {
                SendOutcome.NONE -> Unit
                SendOutcome.GIVE_UP -> {
                    scheduler.clear()
                    main.post { listener.onInputLost() } // ends in releaseAll()
                    return
                }
                SendOutcome.RECOVERED -> main.post { listener.onInputLost() }
                SendOutcome.STALLED -> {
                    stalled()
                    return
                }
            }
        }
    }

    private fun send(report: OutReport): Boolean {
        val device = active ?: return false
        if (bootMode && report.id == HidDescriptor.ID_PAD) return true // does not exist there, so it is not a failure
        val data = if (bootMode && report.id == HidDescriptor.ID_MOUSE) report.data.copyOf(BOOT_MOUSE_SIZE) else report.data
        return proxy?.sendReport(device, report.id, data) == true
    }

    // --- callbacks ---

    private inner class ProxyListener : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, service: BluetoothProfile) = this@HidController.run {
            if (proxyListener !== this) { // the app was stopped meanwhile
                adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, service)
            } else {
                proxy = service as BluetoothHidDevice
                registerApp(service)
            }
        }

        override fun onServiceDisconnected(profile: Int) = this@HidController.run {
            if (proxyListener === this) {
                closeProxy()
                emit(ConnEvent.Registered(false))
            }
        }
    }

    private inner class Callback : BluetoothHidDevice.Callback() {
        /** Late calls of an earlier registration say nothing about the current one. */
        private val current get() = callback === this

        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            if (!current) return
            this@HidController.registered = registered
            if (!registered) deactivate()
            emit(ConnEvent.Registered(registered))
        }

        override fun onConnectionStateChanged(device: BluetoothDevice, state: Int) {
            if (!current) return
            when (state) {
                BluetoothProfile.STATE_CONNECTED -> guard(Unit) { emit(ConnEvent.HostConnected(device.toHost())) }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    if (active?.address == device.address) deactivate()
                    bootMode = false
                    emit(ConnEvent.HostDisconnected(device.address))
                }
            }
        }

        override fun onGetReport(device: BluetoothDevice, type: Byte, id: Byte, bufferSize: Int) = guard(Unit) {
            val data = when {
                type == BluetoothHidDevice.REPORT_TYPE_INPUT && (id.toInt() == 1 || id.toInt() == 2) -> scheduler.lastReport(id.toInt())
                type == BluetoothHidDevice.REPORT_TYPE_INPUT && id.toInt() == HidDescriptor.ID_PAD -> pad.lastReport()
                type == BluetoothHidDevice.REPORT_TYPE_OUTPUT && id.toInt() == 1 -> byteArrayOf(leds)
                else -> null
            }
            if (data != null) {
                proxy?.replyReport(device, type, id, data)
            } else {
                val feature = type == BluetoothHidDevice.REPORT_TYPE_FEATURE
                proxy?.reportError(device, if (feature) BluetoothHidDevice.ERROR_RSP_UNSUPPORTED_REQ else BluetoothHidDevice.ERROR_RSP_INVALID_RPT_ID)
            }
            Unit
        }

        override fun onSetReport(device: BluetoothDevice, type: Byte, id: Byte, data: ByteArray) = guard(Unit) {
            if (type == BluetoothHidDevice.REPORT_TYPE_OUTPUT && id.toInt() == HidDescriptor.ID_KEYBOARD) onLedData(data)
            proxy?.reportError(device, BluetoothHidDevice.ERROR_RSP_SUCCESS)
            Unit
        }

        override fun onSetProtocol(device: BluetoothDevice, protocol: Byte) {
            bootMode = protocol == BluetoothHidDevice.PROTOCOL_BOOT_MODE
        }

        override fun onInterruptData(device: BluetoothDevice, reportId: Byte, data: ByteArray) {
            if (reportId.toInt() == HidDescriptor.ID_KEYBOARD) onLedData(data)
        }

        override fun onVirtualCableUnplug(device: BluetoothDevice) {
            if (current) emit(ConnEvent.Unbonded(device.address))
        }

        private fun onLedData(data: ByteArray) {
            val parsed = HostLeds.parse(data) ?: return
            leds = ((if (parsed.num) 1 else 0) or (if (parsed.caps) 2 else 0) or (if (parsed.scroll) 4 else 0)).toByte()
            main.post { listener.onLeds(parsed) }
        }
    }

    private companion object {
        const val TICK_MS = 8L
        const val BOOT_MOUSE_SIZE = 3
    }
}

@SuppressLint("MissingPermission")
fun BluetoothDevice.toHost(): Host = Host(address, name?.takeIf { it.isNotBlank() } ?: address)

@SuppressLint("MissingPermission")
fun BluetoothDevice.isComputer(): Boolean = bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.COMPUTER

/** A device that has just paired may not have told its class yet. Headphones have, and are not the laptop. */
@SuppressLint("MissingPermission")
fun BluetoothDevice.mayBeComputer(): Boolean =
    isComputer() || (bluetoothClass?.majorDeviceClass ?: BluetoothClass.Device.Major.UNCATEGORIZED) == BluetoothClass.Device.Major.UNCATEGORIZED
