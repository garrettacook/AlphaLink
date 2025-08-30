package com.lgauge.alphalink.data.bluetooth

import android.location.Location
import java.nio.ByteBuffer
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID

// Don't know what else this service/characteristic does
val INFO_SERVICE: UUID = UUID.fromString("8000cc00-cc00-ffff-ffff-ffffffffffff")
val INFO_CHARACTERISTIC = bluetoothUUID("cc10")
const val INFO_LENGTH = 19
const val DC_COUPLER = 3
const val BATTERY_STATE_INDEX = 6
const val BATTERY_PERCENTAGE_INDEX = 13
const val SECOND_BATTERY_PERCENTAGE_INDEX = 17

fun parseBatteryInfo(data: ByteArray): List<Int> {
    val state1 = data[BATTERY_STATE_INDEX]
    val state2 = data[BATTERY_STATE_INDEX + 1]
    val coupler = data[DC_COUPLER]

    if (coupler == 1.toByte()) {
        return emptyList()
    }

    val percentage = if (state1 != 0.toByte()) data[BATTERY_PERCENTAGE_INDEX].toInt() else -1

    if (state1 == 2.toByte() || state2 != 0.toByte()) {
        // battery grip exists?
        val secondPercentage = if (state2 != 0.toByte()) data[SECOND_BATTERY_PERCENTAGE_INDEX].toInt() else -1

        return listOf(percentage, secondPercentage)
    } else {
        return listOf(percentage)
    }
}

val LOCATION_SERVICE: UUID = UUID.fromString("8000dd00-dd00-ffff-ffff-ffffffffffff")
val LOCATION_ENABLE_CHARACTERISTICS = listOf(bluetoothUUID("dd30"), bluetoothUUID("dd31"))
val LOCATION_CHARACTERISTIC = bluetoothUUID("dd11")

val ENABLE = byteArrayOf(0x01)
val DISABLE = byteArrayOf(0x00)

val REMOTE_CONTROL_SERVICE: UUID = UUID.fromString("8000ff00-ff00-ffff-ffff-ffffffffffff")
val REMOTE_CONTROL_OUTGOING_CHARACTERISTIC = bluetoothUUID("ff01")

val SHUTTER_HALF_DOWN = byteArrayOf(1, 0x07)
val SHUTTER_FULL_DOWN = byteArrayOf(1, 0x09)
val SHUTTER_HALF_UP = byteArrayOf(1, 0x06)
val SHUTTER_FULL_UP = byteArrayOf(1, 0x08)
val RECORD_DOWN = byteArrayOf(1, 0x0f)
val RECORD_UP = byteArrayOf(1, 0x0e)
val AF_DOWN = byteArrayOf(1, 0x15)
val AF_UP = byteArrayOf(1, 0x14)

val REMOTE_CONTROL_INCOMING_CHARACTERISTIC = bluetoothUUID("ff02")

const val FOCUS: Byte = 0x3F
const val FOCUS_LOST: Byte = 0x00
const val FOCUS_ACQUIRED: Byte = 0x20
const val FOCUS_FAILED: Byte = 0x40

const val SHUTTER: Byte = 0xA0.toByte()
const val SHUTTER_READY: Byte = 0x00
const val SHUTTER_ACTIVE: Byte = 0x20

const val RECORDING: Byte = 0xD5.toByte()
const val RECORDING_STOPPED: Byte = 0x00
const val RECORDING_STARTED: Byte = 0x20

const val GATT_SONY_REMOTE_CONTROL_DISABLED: Int = 144

fun generateLocationBytes(location: Location): ByteArray {
    val timeZoneId = ZoneId.systemDefault()

    val paddingBytes = ByteArray(65)
    val fixedBytes = byteArrayOf(
        0x00, 0x5D, 0x08, 0x02, 0xFC.toByte(), 0x03, 0x00, 0x00, 0x10, 0x10, 0x10
    )

    val locationBytes = getConvertedCoordinates(location)
    val dateBytes = getConvertedDate()
    val timeZoneOffsetBytes = getConvertedTimeZoneOffset(timeZoneId)
    val dstOffsetBytes = getConvertedDstOffset(timeZoneId)

    val combinedBytes = ByteArray(95)
    var currentBytePosition = 0

    System.arraycopy(fixedBytes, 0, combinedBytes, currentBytePosition, fixedBytes.size)
    currentBytePosition += fixedBytes.size
    System.arraycopy(locationBytes, 0, combinedBytes, currentBytePosition, locationBytes.size)
    currentBytePosition += locationBytes.size
    System.arraycopy(dateBytes, 0, combinedBytes, currentBytePosition, dateBytes.size)
    currentBytePosition += dateBytes.size
    System.arraycopy(paddingBytes, 0, combinedBytes, currentBytePosition, paddingBytes.size)
    currentBytePosition += paddingBytes.size
    System.arraycopy(
        timeZoneOffsetBytes,
        0,
        combinedBytes,
        currentBytePosition,
        timeZoneOffsetBytes.size
    )
    currentBytePosition += timeZoneOffsetBytes.size
    System.arraycopy(dstOffsetBytes, 0, combinedBytes, currentBytePosition, dstOffsetBytes.size)

    return combinedBytes
}

private fun getConvertedDstOffset(timezoneId: ZoneId): ByteArray {
    val offsetDstMin = timezoneId.rules.getDaylightSavings(Instant.now()).toMinutes().toInt()
    return offsetDstMin.toShort().toByteArray()
}

private fun getConvertedTimeZoneOffset(timezoneId: ZoneId): ByteArray {
    val offsetMin = timezoneId.rules.getStandardOffset(Instant.now()).totalSeconds / 60
    return offsetMin.toShort().toByteArray()
}

private fun getConvertedCoordinates(location: Location): ByteArray {
    val latitude = (location.latitude * 10000000).toInt()
    val latitudeBytes = ByteBuffer.allocate(Int.SIZE_BYTES).putInt(latitude).array()

    val longitude = (location.longitude * 10000000).toInt()
    val longitudeBytes = ByteBuffer.allocate(Int.SIZE_BYTES).putInt(longitude).array()

    return latitudeBytes + longitudeBytes
}

private fun getConvertedDate(): ByteArray {
    val currentDateTime = ZonedDateTime.ofInstant(Instant.now(), ZoneId.of("UTC"))
    val yearBytes = currentDateTime.year.toShort().toByteArray()

    return byteArrayOf(
        yearBytes[0],
        yearBytes[1],
        currentDateTime.monthValue.toByte(),
        currentDateTime.dayOfMonth.toByte(),
        currentDateTime.hour.toByte(),
        currentDateTime.minute.toByte(),
        currentDateTime.second.toByte()
    )
}

private fun Short.toByteArray(): ByteArray {
    return byteArrayOf((this.toInt() shr 8).toByte(), this.toByte())
}