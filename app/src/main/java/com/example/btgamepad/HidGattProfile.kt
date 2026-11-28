package com.example.btgamepad

import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import java.util.UUID

// GATT services that make the phone look like an Xbox Wireless Controller (BLE HID over GATT)
// Authentic Microsoft Xbox Wireless Controller Series X|S (Model 1914) Identity
// Source = USB (0x02), VID = 0x045E (Microsoft Corporation), PID = 0x0B13 (Xbox Series X), Rev = 0x0505 (v5.5 BLE)
val PNP_ID_BYTES = byteArrayOf(0x02, 0x5E, 0x04, 0x13, 0x0B, 0x05, 0x05)
const val MANUFACTURER_NAME = "Microsoft Corporation"
const val MODEL_NUMBER = "Model 1914"
const val SERIAL_NUMBER = "000000000001"
const val FIRMWARE_REVISION = "5.15.3168.0"

// Standard Bluetooth SIG UUIDs
val UUID_SERVICE_GAP: UUID      = UUID.fromString("00001800-0000-1000-8000-00805F9B34FB")
val UUID_CHAR_DEVICE_NAME: UUID = UUID.fromString("00002A00-0000-1000-8000-00805F9B34FB")
val UUID_CHAR_APPEARANCE: UUID  = UUID.fromString("00002A01-0000-1000-8000-00805F9B34FB")
val UUID_CHAR_PPCP: UUID        = UUID.fromString("00002A04-0000-1000-8000-00805F9B34FB")

val UUID_SERVICE_DEV_INFO: UUID = UUID.fromString("0000180A-0000-1000-8000-00805F9B34FB")
val UUID_CHAR_PNP_ID: UUID     = UUID.fromString("00002A50-0000-1000-8000-00805F9B34FB")
val UUID_CHAR_MFR_NAME: UUID   = UUID.fromString("00002A29-0000-1000-8000-00805F9B34FB")
val UUID_CHAR_MODEL_NUM: UUID  = UUID.fromString("00002A24-0000-1000-8000-00805F9B34FB")
val UUID_CHAR_SERIAL_NUM: UUID = UUID.fromString("00002A25-0000-1000-8000-00805F9B34FB")
val UUID_CHAR_FW_REV: UUID     = UUID.fromString("00002A26-0000-1000-8000-00805F9B34FB")

val UUID_SERVICE_BATTERY: UUID  = UUID.fromString("0000180F-0000-1000-8000-00805F9B34FB")
val UUID_CHAR_BATTERY: UUID     = UUID.fromString("00002A19-0000-1000-8000-00805F9B34FB")

val UUID_SERVICE_HOGP: UUID     = UUID.fromString("00001812-0000-1000-8000-00805F9B34FB")
val UUID_CHAR_HID_INFO: UUID    = UUID.fromString("00002A4A-0000-1000-8000-00805F9B34FB")
val UUID_CHAR_REPORT_MAP: UUID  = UUID.fromString("00002A4B-0000-1000-8000-00805F9B34FB")
val UUID_CHAR_HID_CTRL: UUID    = UUID.fromString("00002A4C-0000-1000-8000-00805F9B34FB")
val UUID_CHAR_REPORT: UUID      = UUID.fromString("00002A4D-0000-1000-8000-00805F9B34FB")
val UUID_CHAR_PROTO_MODE: UUID  = UUID.fromString("00002A4E-0000-1000-8000-00805F9B34FB")

val UUID_DESC_CCCD: UUID        = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB") // 0x2902
val UUID_DESC_REPORT_REF: UUID  = UUID.fromString("00002908-0000-1000-8000-00805F9B34FB") // 0x2908

// Authentic 283-byte Xbox Wireless Controller (Model 1914) BLE HID Report Map
// Defines Report ID 1 (16 bytes input payload) and Report ID 3 (8 bytes haptic feedback output)
val XBOX_REPORT_MAP = byteArrayOf(
    0x05.toByte(), 0x01.toByte(), 0x09.toByte(), 0x05.toByte(), 0xa1.toByte(), 0x01.toByte(), 0x85.toByte(), 0x01.toByte(),
    0x09.toByte(), 0x01.toByte(), 0xa1.toByte(), 0x00.toByte(), 0x09.toByte(), 0x30.toByte(), 0x09.toByte(), 0x31.toByte(),
    0x15.toByte(), 0x00.toByte(), 0x27.toByte(), 0xff.toByte(), 0xff.toByte(), 0x00.toByte(), 0x00.toByte(), 0x95.toByte(),
    0x02.toByte(), 0x75.toByte(), 0x10.toByte(), 0x81.toByte(), 0x02.toByte(), 0xc0.toByte(), 0x09.toByte(), 0x01.toByte(),
    0xa1.toByte(), 0x00.toByte(), 0x09.toByte(), 0x32.toByte(), 0x09.toByte(), 0x35.toByte(), 0x15.toByte(), 0x00.toByte(),
    0x27.toByte(), 0xff.toByte(), 0xff.toByte(), 0x00.toByte(), 0x00.toByte(), 0x95.toByte(), 0x02.toByte(), 0x75.toByte(),
    0x10.toByte(), 0x81.toByte(), 0x02.toByte(), 0xc0.toByte(), 0x05.toByte(), 0x02.toByte(), 0x09.toByte(), 0xc5.toByte(),
    0x15.toByte(), 0x00.toByte(), 0x26.toByte(), 0xff.toByte(), 0x03.toByte(), 0x95.toByte(), 0x01.toByte(), 0x75.toByte(),
    0x0a.toByte(), 0x81.toByte(), 0x02.toByte(), 0x15.toByte(), 0x00.toByte(), 0x25.toByte(), 0x00.toByte(), 0x75.toByte(),
    0x06.toByte(), 0x95.toByte(), 0x01.toByte(), 0x81.toByte(), 0x03.toByte(), 0x05.toByte(), 0x02.toByte(), 0x09.toByte(),
    0xc4.toByte(), 0x15.toByte(), 0x00.toByte(), 0x26.toByte(), 0xff.toByte(), 0x03.toByte(), 0x95.toByte(), 0x01.toByte(),
    0x75.toByte(), 0x0a.toByte(), 0x81.toByte(), 0x02.toByte(), 0x15.toByte(), 0x00.toByte(), 0x25.toByte(), 0x00.toByte(),
    0x75.toByte(), 0x06.toByte(), 0x95.toByte(), 0x01.toByte(), 0x81.toByte(), 0x03.toByte(), 0x05.toByte(), 0x01.toByte(),
    0x09.toByte(), 0x39.toByte(), 0x15.toByte(), 0x01.toByte(), 0x25.toByte(), 0x08.toByte(), 0x35.toByte(), 0x00.toByte(),
    0x46.toByte(), 0x3b.toByte(), 0x01.toByte(), 0x66.toByte(), 0x14.toByte(), 0x00.toByte(), 0x75.toByte(), 0x04.toByte(),
    0x95.toByte(), 0x01.toByte(), 0x81.toByte(), 0x42.toByte(), 0x75.toByte(), 0x04.toByte(), 0x95.toByte(), 0x01.toByte(),
    0x15.toByte(), 0x00.toByte(), 0x25.toByte(), 0x00.toByte(), 0x35.toByte(), 0x00.toByte(), 0x45.toByte(), 0x00.toByte(),
    0x65.toByte(), 0x00.toByte(), 0x81.toByte(), 0x03.toByte(), 0x05.toByte(), 0x09.toByte(), 0x19.toByte(), 0x01.toByte(),
    0x29.toByte(), 0x0f.toByte(), 0x15.toByte(), 0x00.toByte(), 0x25.toByte(), 0x01.toByte(), 0x75.toByte(), 0x01.toByte(),
    0x95.toByte(), 0x0f.toByte(), 0x81.toByte(), 0x02.toByte(), 0x15.toByte(), 0x00.toByte(), 0x25.toByte(), 0x00.toByte(),
    0x75.toByte(), 0x01.toByte(), 0x95.toByte(), 0x01.toByte(), 0x81.toByte(), 0x03.toByte(), 0x05.toByte(), 0x0c.toByte(),
    0x0a.toByte(), 0xb2.toByte(), 0x00.toByte(), 0x15.toByte(), 0x00.toByte(), 0x25.toByte(), 0x01.toByte(), 0x95.toByte(),
    0x01.toByte(), 0x75.toByte(), 0x01.toByte(), 0x81.toByte(), 0x02.toByte(), 0x15.toByte(), 0x00.toByte(), 0x25.toByte(),
    0x00.toByte(), 0x75.toByte(), 0x07.toByte(), 0x95.toByte(), 0x01.toByte(), 0x81.toByte(), 0x03.toByte(), 0x05.toByte(),
    0x0f.toByte(), 0x09.toByte(), 0x21.toByte(), 0x85.toByte(), 0x03.toByte(), 0xa1.toByte(), 0x02.toByte(), 0x09.toByte(),
    0x97.toByte(), 0x15.toByte(), 0x00.toByte(), 0x25.toByte(), 0x01.toByte(), 0x75.toByte(), 0x04.toByte(), 0x95.toByte(),
    0x01.toByte(), 0x91.toByte(), 0x02.toByte(), 0x15.toByte(), 0x00.toByte(), 0x25.toByte(), 0x00.toByte(), 0x75.toByte(),
    0x04.toByte(), 0x95.toByte(), 0x01.toByte(), 0x91.toByte(), 0x03.toByte(), 0x09.toByte(), 0x70.toByte(), 0x15.toByte(),
    0x00.toByte(), 0x25.toByte(), 0x64.toByte(), 0x75.toByte(), 0x08.toByte(), 0x95.toByte(), 0x04.toByte(), 0x91.toByte(),
    0x02.toByte(), 0x09.toByte(), 0x50.toByte(), 0x66.toByte(), 0x01.toByte(), 0x10.toByte(), 0x55.toByte(), 0x0e.toByte(),
    0x15.toByte(), 0x00.toByte(), 0x26.toByte(), 0xff.toByte(), 0x00.toByte(), 0x75.toByte(), 0x08.toByte(), 0x95.toByte(),
    0x01.toByte(), 0x91.toByte(), 0x02.toByte(), 0x09.toByte(), 0xa7.toByte(), 0x15.toByte(), 0x00.toByte(), 0x26.toByte(),
    0xff.toByte(), 0x00.toByte(), 0x75.toByte(), 0x08.toByte(), 0x95.toByte(), 0x01.toByte(), 0x91.toByte(), 0x02.toByte(),
    0x65.toByte(), 0x00.toByte(), 0x55.toByte(), 0x00.toByte(), 0x09.toByte(), 0x7c.toByte(), 0x15.toByte(), 0x00.toByte(),
    0x26.toByte(), 0xff.toByte(), 0x00.toByte(), 0x75.toByte(), 0x08.toByte(), 0x95.toByte(), 0x01.toByte(), 0x91.toByte(),
    0x02.toByte(), 0xc0.toByte(), 0xc0.toByte()
)

class HidGattServices(
    val services: List<BluetoothGattService>,
    val inputReport: BluetoothGattCharacteristic,
    val outputReport: BluetoothGattCharacteristic
)

@Suppress("DEPRECATION")
fun buildHidGattServices(initialReport: ByteArray): HidGattServices {
    // Note: Android Bluetooth stack manages GAP (0x1800) internally. User-level GATT services start with DIS (0x180A).
    // 1. Device Information Service (DIS 0x180A): Microsoft Xbox Wireless Controller Model 1914
    val devInfoService = BluetoothGattService(UUID_SERVICE_DEV_INFO, BluetoothGattService.SERVICE_TYPE_PRIMARY)

    val pnpChar = BluetoothGattCharacteristic(
        UUID_CHAR_PNP_ID,
        BluetoothGattCharacteristic.PROPERTY_READ,
        BluetoothGattCharacteristic.PERMISSION_READ
    ).apply {
        value = PNP_ID_BYTES
    }

    val mfrChar = BluetoothGattCharacteristic(
        UUID_CHAR_MFR_NAME,
        BluetoothGattCharacteristic.PROPERTY_READ,
        BluetoothGattCharacteristic.PERMISSION_READ
    ).apply {
        value = MANUFACTURER_NAME.toByteArray(Charsets.UTF_8)
    }

    val modelChar = BluetoothGattCharacteristic(
        UUID_CHAR_MODEL_NUM,
        BluetoothGattCharacteristic.PROPERTY_READ,
        BluetoothGattCharacteristic.PERMISSION_READ
    ).apply {
        value = MODEL_NUMBER.toByteArray(Charsets.UTF_8)
    }

    val serialChar = BluetoothGattCharacteristic(
        UUID_CHAR_SERIAL_NUM,
        BluetoothGattCharacteristic.PROPERTY_READ,
        BluetoothGattCharacteristic.PERMISSION_READ
    ).apply {
        value = SERIAL_NUMBER.toByteArray(Charsets.UTF_8)
    }

    val fwRevChar = BluetoothGattCharacteristic(
        UUID_CHAR_FW_REV,
        BluetoothGattCharacteristic.PROPERTY_READ,
        BluetoothGattCharacteristic.PERMISSION_READ
    ).apply {
        value = FIRMWARE_REVISION.toByteArray(Charsets.UTF_8)
    }

    devInfoService.addCharacteristic(pnpChar)
    devInfoService.addCharacteristic(mfrChar)
    devInfoService.addCharacteristic(modelChar)
    devInfoService.addCharacteristic(serialChar)
    devInfoService.addCharacteristic(fwRevChar)
    
    // 3. Battery Service (0x180F) - 100% capacity
    val batteryService = BluetoothGattService(UUID_SERVICE_BATTERY, BluetoothGattService.SERVICE_TYPE_PRIMARY)
    val batteryLevelChar = BluetoothGattCharacteristic(
        UUID_CHAR_BATTERY,
        BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
        BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED or BluetoothGattCharacteristic.PERMISSION_READ
    ).apply {
        value = byteArrayOf(0x64) // 100%
        val cccd = BluetoothGattDescriptor(
            UUID_DESC_CCCD,
            BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED or
            BluetoothGattDescriptor.PERMISSION_WRITE_ENCRYPTED or
            BluetoothGattDescriptor.PERMISSION_READ or
            BluetoothGattDescriptor.PERMISSION_WRITE
        ).apply {
            value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        }
        addDescriptor(cccd)
    }
    batteryService.addCharacteristic(batteryLevelChar)
    
    // 4. Human Interface Device Service (HOGP 0x1812)
    val hidService = BluetoothGattService(UUID_SERVICE_HOGP, BluetoothGattService.SERVICE_TYPE_PRIMARY)

    val hidInfoChar = BluetoothGattCharacteristic(
        UUID_CHAR_HID_INFO,
        BluetoothGattCharacteristic.PROPERTY_READ,
        BluetoothGattCharacteristic.PERMISSION_READ
    ).apply {
        value = byteArrayOf(0x11, 0x01, 0x00, 0x02)
    }

    val reportMapChar = BluetoothGattCharacteristic(
        UUID_CHAR_REPORT_MAP,
        BluetoothGattCharacteristic.PROPERTY_READ,
        BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED or BluetoothGattCharacteristic.PERMISSION_READ
    ).apply {
        value = XBOX_REPORT_MAP
    }

    val hidCtrlChar = BluetoothGattCharacteristic(
        UUID_CHAR_HID_CTRL,
        BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
        BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED or BluetoothGattCharacteristic.PERMISSION_WRITE
    )

    val protoModeChar = BluetoothGattCharacteristic(
        UUID_CHAR_PROTO_MODE,
        BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
        BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED or
        BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED or
        BluetoothGattCharacteristic.PERMISSION_READ or
        BluetoothGattCharacteristic.PERMISSION_WRITE
    ).apply {
        value = byteArrayOf(0x01)
    }

    // Input Report Characteristic (Report ID 1 - 16 bytes payload)
    val inReportChar = BluetoothGattCharacteristic(
        UUID_CHAR_REPORT,
        BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
        BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED or BluetoothGattCharacteristic.PERMISSION_READ
    ).apply {
        value = initialReport

        val reportRefDesc = BluetoothGattDescriptor(
            UUID_DESC_REPORT_REF,
            BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED or BluetoothGattDescriptor.PERMISSION_READ
        ).apply {
            value = byteArrayOf(0x01, 0x01) // Report ID 1, Input
        }
        addDescriptor(reportRefDesc)

        val cccd = BluetoothGattDescriptor(
            UUID_DESC_CCCD,
            BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED or
            BluetoothGattDescriptor.PERMISSION_WRITE_ENCRYPTED or
            BluetoothGattDescriptor.PERMISSION_READ or
            BluetoothGattDescriptor.PERMISSION_WRITE
        ).apply {
            value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        }
        addDescriptor(cccd)
    }

    // Output Report Characteristic (Report ID 3 - 8 bytes haptic feedback)
    val outReportChar = BluetoothGattCharacteristic(
        UUID_CHAR_REPORT,
        BluetoothGattCharacteristic.PROPERTY_READ or
        BluetoothGattCharacteristic.PROPERTY_WRITE or
        BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
        BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED or
        BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED or
        BluetoothGattCharacteristic.PERMISSION_READ or
        BluetoothGattCharacteristic.PERMISSION_WRITE
    ).apply {
        value = ByteArray(8) { 0 }

        val reportRefDesc = BluetoothGattDescriptor(
            UUID_DESC_REPORT_REF,
            BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED or BluetoothGattDescriptor.PERMISSION_READ
        ).apply {
            value = byteArrayOf(0x03, 0x02) // Report ID 3, Output
        }
        addDescriptor(reportRefDesc)
    }

    hidService.addCharacteristic(hidInfoChar)
    hidService.addCharacteristic(reportMapChar)
    hidService.addCharacteristic(hidCtrlChar)
    hidService.addCharacteristic(protoModeChar)
    hidService.addCharacteristic(inReportChar)
    hidService.addCharacteristic(outReportChar)

    return HidGattServices(listOf(devInfoService, batteryService, hidService), inReportChar, outReportChar)
}
