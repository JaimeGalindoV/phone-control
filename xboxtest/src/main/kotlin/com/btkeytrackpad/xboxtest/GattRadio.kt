package com.btkeytrackpad.xboxtest

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.content.Context
import android.os.Build
import android.os.ParcelUuid

/** The calls that go to Android's Bluetooth LE. Tests put a fake here. */
interface GattRadio {
    /** The phone can be found and connected over LE. */
    val canAdvertise: Boolean
    fun open(callback: BluetoothGattServerCallback): Boolean
    fun addService(service: BluetoothGattService): Boolean

    /** What Android said: whether it took the answer. */
    fun respond(device: BluetoothDevice, requestId: Int, status: Int, offset: Int, value: ByteArray?): Boolean

    /** False = Android did not take it, and no answer will come. */
    fun notify(device: BluetoothDevice, characteristic: BluetoothGattCharacteristic, value: ByteArray): Boolean
    fun connect(device: BluetoothDevice, autoConnect: Boolean)
    fun cancel(device: BluetoothDevice)
    fun close()
    fun advertise(withName: Boolean, callback: AdvertiseCallback)
    fun stopAdvertising(callback: AdvertiseCallback)
}

@SuppressLint("MissingPermission") // XboxServer catches a revoked permission
class AndroidRadio(private val context: Context) : GattRadio {
    private val manager = context.getSystemService(BluetoothManager::class.java)
    private val adapter: BluetoothAdapter? = manager?.adapter
    private var server: BluetoothGattServer? = null

    override val canAdvertise get() = adapter?.isMultipleAdvertisementSupported == true && adapter.bluetoothLeAdvertiser != null

    override fun open(callback: BluetoothGattServerCallback): Boolean {
        server = manager?.openGattServer(context, callback)
        return server != null
    }

    override fun addService(service: BluetoothGattService) = server?.addService(service) == true

    override fun respond(device: BluetoothDevice, requestId: Int, status: Int, offset: Int, value: ByteArray?) =
        server?.sendResponse(device, requestId, status, offset, value) == true

    override fun notify(device: BluetoothDevice, characteristic: BluetoothGattCharacteristic, value: ByteArray): Boolean {
        val s = server ?: return false
        if (Build.VERSION.SDK_INT >= 33) return s.notifyCharacteristicChanged(device, characteristic, false, value) == BluetoothStatusCodes.SUCCESS
        @Suppress("DEPRECATION")
        characteristic.value = value
        @Suppress("DEPRECATION")
        return s.notifyCharacteristicChanged(device, characteristic, false)
    }

    override fun connect(device: BluetoothDevice, autoConnect: Boolean) {
        server?.connect(device, autoConnect)
    }

    override fun cancel(device: BluetoothDevice) {
        server?.cancelConnection(device)
    }

    override fun close() {
        server?.close()
        server = null
    }

    override fun advertise(withName: Boolean, callback: AdvertiseCallback) {
        val advertiser = adapter?.bluetoothLeAdvertiser ?: return callback.onStartFailure(AdvertiseCallback.ADVERTISE_FAILED_INTERNAL_ERROR)
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(true)
            .setTimeout(0)
            .build()
        val data = AdvertiseData.Builder().addServiceUuid(ParcelUuid(XboxServices.HID)).build()
        if (withName) {
            advertiser.startAdvertising(settings, data, AdvertiseData.Builder().setIncludeDeviceName(true).build(), callback)
        } else {
            advertiser.startAdvertising(settings, data, callback)
        }
    }

    override fun stopAdvertising(callback: AdvertiseCallback) {
        adapter?.bluetoothLeAdvertiser?.stopAdvertising(callback)
    }
}
