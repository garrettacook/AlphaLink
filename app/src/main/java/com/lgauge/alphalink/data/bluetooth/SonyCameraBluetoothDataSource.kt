package com.lgauge.alphalink.data.bluetooth

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt.GATT_SUCCESS
import android.content.Context
import android.location.Location
import androidx.annotation.RequiresPermission
import com.lgauge.alphalink.data.model.Focus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

class SonyCameraBluetoothDataSource(device: BluetoothDevice, context: Context) :
    BluetoothGattDataSource(device, context) {

    private fun getCharacteristic(serviceUuid: UUID, characteristicUuid: UUID): Characteristic? {
        return getService(serviceUuid)?.getCharacteristic(characteristicUuid)
    }

    private fun Characteristic.isCharacteristic(
        serviceUuid: UUID,
        characteristicUuid: UUID
    ): Boolean {
        return service.uuid == serviceUuid && uuid == characteristicUuid
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun subscribeToRemoteControlNotifications(): Boolean {
        return getCharacteristic(
            REMOTE_CONTROL_SERVICE,
            REMOTE_CONTROL_INCOMING_CHARACTERISTIC
        )?.let {
            subscribe(it)
        } ?: false
    }

    init {
        scope.launch {
            servicesDiscovered.filter { it }.collectLatest {
                //noinspection MissingPermission
                subscribeToRemoteControlNotifications()
                enableLocationUpdates()
            }
        }
    }

    private val remoteControlStatusChanged = characteristicChanged.filter {
        it.first.isCharacteristic(REMOTE_CONTROL_SERVICE, REMOTE_CONTROL_INCOMING_CHARACTERISTIC)
    }.map { it.second }

    val focusChanged = remoteControlStatusChanged.filter { it[1] == FOCUS }.map {
        when (it[2]) {
            FOCUS_LOST -> Focus.LOST
            FOCUS_ACQUIRED -> Focus.ACQUIRED
            FOCUS_FAILED -> Focus.FAILED
            else -> null
        }
    }.filterNotNull()

    val recording = remoteControlStatusChanged.filter { it[1] == RECORDING }.map {
        it[2] == RECORDING_STARTED
    }.stateIn(scope, SharingStarted.Eagerly, false)

    val shutterActive = remoteControlStatusChanged.filter { it[1] == SHUTTER }.map {
        it[2] == SHUTTER_ACTIVE
    }.stateIn(scope, SharingStarted.Eagerly, false)

    val _locationSynced = MutableStateFlow(false)
    val locationSynced = _locationSynced.asStateFlow()

    init {
        scope.launch {
            connected.filter { !it }.collect {
                _locationSynced.value = false
            }
        }
    }

    suspend fun waitForFocus(): Boolean {
        return focusChanged.first { it != Focus.LOST } == Focus.ACQUIRED
    }

    suspend fun waitForShutter(): Boolean {
        return shutterActive.value || shutterActive.first()
    }

    private val remoteControlMutex = Mutex()

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private suspend fun writeRemoteControlCodes(coroutine: suspend (suspend (ByteArray) -> Int) -> Boolean): Boolean {
        val characteristic =
            getCharacteristic(REMOTE_CONTROL_SERVICE, REMOTE_CONTROL_OUTGOING_CHARACTERISTIC)
                ?: return false

        return scope.async(Dispatchers.IO) {
            remoteControlMutex.withLock {
                //TODO: Check for status 144 (GATT_SONY_REMOTE_CONTROL_DISABLED)
                coroutine { writeCharacteristic(characteristic, it) }
            }
        }.await()
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun focus(): Boolean {
        return writeRemoteControlCodes {
            if (it(AF_DOWN) == GATT_SUCCESS) {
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
        return writeRemoteControlCodes {
            if (it(SHUTTER_HALF_DOWN) == GATT_SUCCESS) {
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
        return writeRemoteControlCodes {
            if (it(RECORD_DOWN) == GATT_SUCCESS) {
                it(RECORD_UP)
                true
            } else {
                false
            }
        }
    }

    private val locationUpdatesMutex = Mutex()

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun enableLocationUpdates(enable: Boolean = true): Boolean {
        return scope.async(Dispatchers.IO) {
            locationUpdatesMutex.withLock {
                val service = getService(LOCATION_SERVICE) ?: return@withLock false
                val value = if (enable) ENABLE else DISABLE
                for (uuid in LOCATION_ENABLE_CHARACTERISTICS) {
                    service.getCharacteristic(uuid)?.let {
                        writeCharacteristic(it, value)
                    }
                }
                true
            }
        }.await()
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun updateLocation(location: Location): Boolean {
        return locationUpdatesMutex.withLock {
            getCharacteristic(LOCATION_SERVICE, LOCATION_CHARACTERISTIC)?.let {
                val success =
                    writeCharacteristic(it, generateLocationBytes(location)) == GATT_SUCCESS
                _locationSynced.value = success
                success
            } ?: false
        }
    }

}