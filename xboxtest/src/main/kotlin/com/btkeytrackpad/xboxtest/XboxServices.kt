package com.btkeytrackpad.xboxtest

import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import com.btkeytrackpad.core.XboxHid
import java.util.UUID

/** The services of an Xbox Series controller (DESIGN_XBOX_TEST.md 4.1). */
class XboxServices {
    private val R = BluetoothGattCharacteristic.PROPERTY_READ
    private val W = BluetoothGattCharacteristic.PROPERTY_WRITE
    private val WNR = BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE
    private val N = BluetoothGattCharacteristic.PROPERTY_NOTIFY
    private val readEncrypted = BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED
    private val writeEncrypted = BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED

    val input = characteristic(REPORT, R or N, readEncrypted).apply {
        addDescriptor(subscription())
        addDescriptor(BluetoothGattDescriptor(REPORT_REFERENCE, BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED))
    }
    val output = characteristic(REPORT, R or W or WNR, readEncrypted or writeEncrypted).apply {
        addDescriptor(BluetoothGattDescriptor(REPORT_REFERENCE, BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED))
    }
    private val battery = characteristic(BATTERY_LEVEL, R or N, readEncrypted).apply { addDescriptor(subscription()) }

    /** In the order in which they are added. */
    val all: List<BluetoothGattService> = listOf(
        service(
            HID, characteristic(HID_INFORMATION, R, readEncrypted), characteristic(REPORT_MAP, R, readEncrypted),
            characteristic(PROTOCOL_MODE, R or WNR, readEncrypted or writeEncrypted), characteristic(CONTROL_POINT, WNR, writeEncrypted), input, output,
        ),
        service(DEVICE_INFORMATION, characteristic(PNP_ID, R, BluetoothGattCharacteristic.PERMISSION_READ)),
        service(BATTERY, battery),
    )

    private fun service(id: UUID, vararg parts: BluetoothGattCharacteristic) =
        BluetoothGattService(id, BluetoothGattService.SERVICE_TYPE_PRIMARY).apply { parts.forEach { addCharacteristic(it) } }

    private fun characteristic(id: UUID, properties: Int, permissions: Int) = BluetoothGattCharacteristic(id, properties, permissions)

    private fun subscription() = BluetoothGattDescriptor(
        SUBSCRIPTION, BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED or BluetoothGattDescriptor.PERMISSION_WRITE_ENCRYPTED,
    )

    companion object {
        fun id(short: Int): UUID = UUID.fromString("0000%04x-0000-1000-8000-00805f9b34fb".format(short))

        /** The four digits of [id]. */
        fun short(id: UUID) = "%04X".format(id.mostSignificantBits shr 32)

        val HID = id(0x1812)
        val HID_INFORMATION = id(0x2A4A)
        val REPORT_MAP = id(0x2A4B)
        val CONTROL_POINT = id(0x2A4C)
        val REPORT = id(0x2A4D)
        val PROTOCOL_MODE = id(0x2A4E)
        val DEVICE_INFORMATION = id(0x180A)
        val PNP_ID = id(0x2A50)
        val BATTERY = id(0x180F)
        val BATTERY_LEVEL = id(0x2A19)
        val SUBSCRIPTION = id(0x2902)
        val REPORT_REFERENCE = id(0x2908)

        /** Values that never change. */
        val FIXED: Map<UUID, ByteArray> = mapOf(
            HID_INFORMATION to bytes(0x11, 0x01, 0x00, 0x01),
            REPORT_MAP to XboxHid.REPORT_MAP,
            PROTOCOL_MODE to bytes(0x01),
            PNP_ID to bytes(0x02, 0x5E, 0x04, 0x13, 0x0B, 0x09, 0x05), // USB source, Microsoft, Xbox Series controller, version 5.09
        )
        val INPUT_REFERENCE = bytes(1, 1)
        val OUTPUT_REFERENCE = bytes(3, 2)
        val ON = bytes(1, 0)
        val OFF = bytes(0, 0)

        private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    }
}
