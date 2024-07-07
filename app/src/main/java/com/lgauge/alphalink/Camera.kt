package com.lgauge.alphalink

import android.Manifest
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.util.Log
import androidx.annotation.RequiresPermission
import androidx.datastore.preferences.core.booleanPreferencesKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID
import kotlin.coroutines.Continuation
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

fun BluetoothGattCharacteristic.containsProperty(property: Int) = properties and property != 0

fun bluetoothUUID(id: String): UUID = UUID.fromString("0000$id-0000-1000-8000-00805f9b34fb")
private val CCCD_UUID = bluetoothUUID("2902")

private val LOCATION_SERVICE = UUID.fromString("8000dd00-dd00-ffff-ffff-ffffffffffff")
private val LOCATION_ENABLE_CHARACTERISTICS = listOf(bluetoothUUID("dd30"), bluetoothUUID("dd31"))
private val LOCATION_CHARACTERISTIC = bluetoothUUID("dd11")

private val ENABLE = byteArrayOf(0x01)
private val DISABLE = byteArrayOf(0x00)

private val REMOTE_CONTROL_SERVICE = UUID.fromString("8000ff00-ff00-ffff-ffff-ffffffffffff")

private val REMOTE_CONTROL_OUTGOING_CHARACTERISTIC = bluetoothUUID("ff01")

private val SHUTTER_HALF_DOWN = byteArrayOf(1, 0x07)
private val SHUTTER_FULL_DOWN = byteArrayOf(1, 0x09)
private val SHUTTER_HALF_UP = byteArrayOf(1, 0x06)
private val SHUTTER_FULL_UP = byteArrayOf(1, 0x08)
private val RECORD_DOWN = byteArrayOf(1, 0x0f)
private val RECORD_UP = byteArrayOf(1, 0x0e)
private val AF_DOWN = byteArrayOf(1, 0x15)
private val AF_UP = byteArrayOf(1, 0x14)

private val REMOTE_CONTROL_INCOMING_CHARACTERISTIC = bluetoothUUID("ff02")

private const val FOCUS: Byte = 0x3F
private const val LOST: Byte = 0x00
private const val ACQUIRED: Byte = 0x20
private const val FAILED: Byte = 0x40

private const val SHUTTER: Byte = 0xA0.toByte()
private const val READY: Byte = 0x00
private const val ACTIVE: Byte = 0x20

private const val RECORDING: Byte = 0xD5.toByte()
private const val STOPPED: Byte = 0x00
private const val STARTED: Byte = 0x20

class Camera(private val context: Context, private val gatt: BluetoothGatt) {

    override fun toString(): String {
        if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
            gatt.device.alias?.let { return it }
        }
        return gatt.device.address
    }

    val address: String by gatt.device::address

    private val _recording = MutableStateFlow(false)
    val recording = _recording.asStateFlow()
    private var _shutterActive = MutableStateFlow(false)
    val shutterActive = _shutterActive.asStateFlow()

    private val _locationUpdatesEnabled = MutableStateFlow(false)
    val locationUpdatesEnabled = _locationUpdatesEnabled.asStateFlow()
    private val _locationWrite = MutableSharedFlow<Boolean>()
    val locationWrite = _locationWrite.asSharedFlow()

    fun locationSyncEnabledFlow() = context.dataStore.data.map { preferences ->
        preferences[booleanPreferencesKey(gatt.device.address)] ?: false
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun close() {
        gatt.close()
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun onServicesDiscovered() {
        Log.d(CameraService.TAG, "onServicesDiscovered")
        while (coroutineContext.isActive) {
            Log.d(CameraService.TAG, "Trying subscribe...")
            if (subscribeToRemoteControlNotifications()) {
                Log.d(
                    CameraService.TAG,
                    "Successfully subscribed to remote control notifications from ${gatt.device.alias}"
                )
                break
            } else {
                Log.d(
                    CameraService.TAG,
                    "Failed to subscribe to remote control notifications from ${gatt.device.alias}"
                )
            }
        }

//        for (service in gatt.services) {
//            Log.d(CameraService.TAG, "Service: ${service.uuid}")
//            for (characteristic in service.characteristics) {
//                Log.d(CameraService.TAG, "Characteristic: ${characteristic.uuid}")
//            }
//        }
    }

    private var subscribedToRemoteControlNotifications = false

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun subscribeToRemoteControlNotifications(): Boolean {
        if (subscribedToRemoteControlNotifications) return true

        val characteristic = gatt.getService(REMOTE_CONTROL_SERVICE)
            ?.getCharacteristic(REMOTE_CONTROL_INCOMING_CHARACTERISTIC)
            ?: return false

        if (!gatt.setCharacteristicNotification(characteristic, true)) {
            Log.d(CameraService.TAG, "Failed to enable characteristic notifications")
            return false
        }

        val payload = when {
            characteristic.containsProperty(BluetoothGattCharacteristic.PROPERTY_INDICATE) -> BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            characteristic.containsProperty(BluetoothGattCharacteristic.PROPERTY_NOTIFY) -> BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            else -> return false
        }
        subscribedToRemoteControlNotifications = writeDescriptor(
            characteristic.getDescriptor(CCCD_UUID),
            payload
        ) == BluetoothGatt.GATT_SUCCESS

        return subscribedToRemoteControlNotifications
    }

    private fun ByteArray.toHexString(): String {
        if (isEmpty()) return ""
        return joinToString(prefix = "0x", separator = "") {
            String.format("%02x", it)
        }
    }

    private var focused = false
    private var focusedContinuation: Continuation<Boolean>? = null

    private var shutterContinuation: Continuation<Boolean>? = null

    suspend fun onCharacteristicChanged(
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray
    ) {
        when (characteristic.uuid) {
            REMOTE_CONTROL_INCOMING_CHARACTERISTIC -> {
                Log.v(CameraService.TAG, "Remote control notifications: ${value.toHexString()}")
                when (value[1]) {
                    FOCUS -> {
                        val success = when (value[2]) {
                            ACQUIRED -> true
                            FAILED -> false
                            else -> null
                        }
                        focused = success == true
                        success?.let {
                            val continuation = focusedContinuation
                            focusedContinuation = null
                            continuation?.resume(it)
                        }
                    }

                    RECORDING -> {
                        when (value[2]) {
                            STARTED -> true
                            STOPPED -> false
                            else -> null
                        }?.let { _recording.emit(it) }
                    }

                    SHUTTER -> {
                        when (value[2]) {
                            READY -> false
                            ACTIVE -> true
                            else -> null
                        }?.let {
                            val continuation = shutterContinuation
                            shutterContinuation = null
                            continuation?.resume(it)
                            _shutterActive.emit(it)
                        }
                    }
                }
            }
        }
    }

    private var writeContinuation: Continuation<Int>? = null

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun onCharacteristicWrite(characteristic: BluetoothGattCharacteristic, status: Int) {
        Log.d(CameraService.TAG, "Characteristic write complete for ${gatt.device.alias}: $status")
        if (writeContinuation == null) {
            Log.w(CameraService.TAG, "Unexpected onCharacteristicWrite")
        }
        val continuation = writeContinuation
        writeContinuation = null
        continuation?.resume(status)
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun onDescriptorWrite(descriptor: BluetoothGattDescriptor, status: Int) {
        Log.d(CameraService.TAG, "Descriptor write complete for ${gatt.device.alias}: $status")
        if (writeContinuation == null) {
            Log.w(CameraService.TAG, "Unexpected onDescriptorWrite")
        }
        val continuation = writeContinuation
        writeContinuation = null
        continuation?.resume(status)
    }

    private val writeMutex = Mutex()

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun writeCharacteristic(
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray
    ): Int {
        writeMutex.withLock {
            return suspendCoroutine { continuation ->
                if (writeContinuation != null) {
                    Log.w(CameraService.TAG, "Overriding write continuation")
                }
                writeContinuation = continuation
                gatt.writeCharacteristic(
                    characteristic,
                    value,
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                )
            }
        }
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun writeDescriptor(descriptor: BluetoothGattDescriptor, value: ByteArray): Int {
        writeMutex.withLock {
            return suspendCoroutine { continuation ->
                if (writeContinuation != null) {
                    Log.w(CameraService.TAG, "Overriding write continuation")
                }
                writeContinuation = continuation
                gatt.writeDescriptor(descriptor, value)
            }
        }
    }

    private val remoteControlMutex = Mutex()

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private suspend fun writeRemoteControlCodes(coroutine: suspend (suspend (ByteArray) -> Int) -> Boolean): Boolean {
        val characteristic = gatt.getService(REMOTE_CONTROL_SERVICE)
            ?.getCharacteristic(REMOTE_CONTROL_OUTGOING_CHARACTERISTIC)
            ?: return false

        return withContext(Dispatchers.IO) {
            remoteControlMutex.withLock {
                withContext(NonCancellable) {
                    coroutine { writeCharacteristic(characteristic, it) }
                }
            }
        }
    }

    // only call if current coroutine holds the remoteControlMutex lock
    private suspend fun waitForFocus(): Boolean {
        return if (focused) true else
            suspendCancellableCoroutine { continuation ->
                if (focusedContinuation != null) {
                    Log.w(CameraService.TAG, "Overriding focused continuation")
                }
                focusedContinuation = continuation

                continuation.invokeOnCancellation {
                    focusedContinuation = null
                }
            }
    }

    // only call if current coroutine holds the remoteControlMutex lock
    private suspend fun waitForShutter(): Boolean {
        return suspendCancellableCoroutine { continuation ->
            if (shutterContinuation != null) {
                Log.w(CameraService.TAG, "Overriding shutter continuation")
            }
            shutterContinuation = continuation

            continuation.invokeOnCancellation {
                shutterContinuation = null
            }
        }
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun focus(): Boolean {
        Log.d(CameraService.TAG, "Focus ${gatt.device.alias}")

        return writeRemoteControlCodes {
            if (it(AF_DOWN) == BluetoothGatt.GATT_SUCCESS) {
                val focused = withTimeoutOrNull(1500) {
                    waitForFocus()
                } ?: false
                it(AF_UP)
                focused
            } else {
                false
            }
        }
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun shutter(): Boolean {
        Log.d(CameraService.TAG, "Shutter ${gatt.device.alias}")

        return writeRemoteControlCodes {
            if (it(SHUTTER_HALF_DOWN) == BluetoothGatt.GATT_SUCCESS) {
                it(SHUTTER_FULL_DOWN)
                withTimeoutOrNull(1500) {
                    waitForShutter()
                }
                it(SHUTTER_HALF_UP)
                it(SHUTTER_FULL_UP)
                true
            } else {
                false
            }
        }
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun toggleRecording(): Boolean {
        Log.d(CameraService.TAG, "Record ${gatt.device.alias}")

        return writeRemoteControlCodes {
            if (it(RECORD_DOWN) == BluetoothGatt.GATT_SUCCESS) {
                it(RECORD_UP)
                true
            } else {
                false
            }
        }
    }

    private val locationUpdatesMutex = Mutex()

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun enableLocationUpdates(enable: Boolean) {
        locationUpdatesMutex.withLock {
            Log.d(CameraService.TAG, "Enable location updates ${gatt.device.alias}: $enable")

            if (_locationUpdatesEnabled.value != enable) {
                for (uuid in LOCATION_ENABLE_CHARACTERISTICS) {
                    val value = if (enable) ENABLE else DISABLE
                    gatt.getService(LOCATION_SERVICE)?.getCharacteristic(uuid)?.let {
                        writeCharacteristic(it, value)
                    }
                }
                _locationUpdatesEnabled.emit(enable)
            }
        }
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun updateLocation(location: Location): Boolean {
        locationUpdatesMutex.withLock {
            Log.d(CameraService.TAG, "Update location ${gatt.device.alias}: $location")

            val characteristic = gatt.getService(LOCATION_SERVICE)
                ?.getCharacteristic(LOCATION_CHARACTERISTIC)
                ?: return false

            val result = writeCharacteristic(characteristic, generateBytes(location))
            val success = result == BluetoothGatt.GATT_SUCCESS
            _locationWrite.emit(success)
            return success
        }
    }

}

private fun generateBytes(location: Location): ByteArray {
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

fun getConvertedDstOffset(timezoneId: ZoneId): ByteArray {
    val offsetDstMin = timezoneId.rules.getDaylightSavings(Instant.now()).toMinutes().toInt()
    return offsetDstMin.toShort().toByteArray()
}

fun getConvertedTimeZoneOffset(timezoneId: ZoneId): ByteArray {
    val offsetMin = timezoneId.rules.getStandardOffset(Instant.now()).totalSeconds / 60
    return offsetMin.toShort().toByteArray()
}

fun getConvertedCoordinates(location: Location): ByteArray {
    val latitude = (location.latitude * 10000000).toInt()
    val latitudeBytes = ByteBuffer.allocate(Int.SIZE_BYTES).putInt(latitude).array()

    val longitude = (location.longitude * 10000000).toInt()
    val longitudeBytes = ByteBuffer.allocate(Int.SIZE_BYTES).putInt(longitude).array()

    return latitudeBytes + longitudeBytes
}

fun getConvertedDate(): ByteArray {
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

fun Short.toByteArray(): ByteArray {
    return byteArrayOf((this.toInt() shr 8).toByte(), this.toByte())
}