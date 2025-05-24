package com.lgauge.alphalink.data.bluetooth

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt.GATT_SUCCESS
import android.content.Context
import android.location.Location
import android.util.Log
import androidx.annotation.RequiresPermission
import com.lgauge.alphalink.data.model.CameraResult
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
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

private const val TAG = "SonyCameraBluetoothDataSource"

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
                while (!enableLocationUpdates()) {
                    Log.w(TAG, "Failed to enable location updates on $device! Retrying...")
                }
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
    }.onEach {
        Log.d(TAG, "$device focus $it")
    }.filterNotNull()

    val recording = remoteControlStatusChanged.filter { it[1] == RECORDING }.map {
        it[2] == RECORDING_STARTED
    }.onEach {
        Log.d(TAG, "$device recording $it")
    }.stateIn(scope, SharingStarted.Eagerly, false)

    val shutterActive = remoteControlStatusChanged.filter { it[1] == SHUTTER }.map {
        it[2] == SHUTTER_ACTIVE
    }.onEach {
        Log.d(TAG, "$device shutter $it")
    }.stateIn(scope, SharingStarted.Eagerly, false)

    private val _locationSynced = MutableStateFlow(false)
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
    private suspend fun writeRemoteControlCodes(coroutine: suspend (suspend (ByteArray) -> CameraResult) -> CameraResult): CameraResult {
        val characteristic =
            getCharacteristic(REMOTE_CONTROL_SERVICE, REMOTE_CONTROL_OUTGOING_CHARACTERISTIC)
                ?: return CameraResult.CHARACTERISTIC_MISSING

        return scope.async(Dispatchers.IO) {
            remoteControlMutex.withLock {
                coroutine {
                    when (writeCharacteristic(characteristic, it)) {
                        GATT_SUCCESS -> CameraResult.SUCCESS
                        GATT_SONY_REMOTE_CONTROL_DISABLED -> CameraResult.REMOTE_CONTROL_DISABLED
                        else -> CameraResult.UNKNOWN_WRITE_ERROR
                    }
                }
            }
        }.await()
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun focus(): CameraResult {
        return writeRemoteControlCodes {
            val result = it(AF_DOWN)
            if (result != CameraResult.SUCCESS) return@writeRemoteControlCodes result

            val focused = withTimeoutOrNull(1500) {
                waitForFocus()
            } ?: false

            it(AF_UP)
            if (focused) CameraResult.SUCCESS else CameraResult.FAILED
        }
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun shutter(): CameraResult {
        return writeRemoteControlCodes {
            val result = it(SHUTTER_HALF_DOWN)
            if (result != CameraResult.SUCCESS) return@writeRemoteControlCodes result

            it(SHUTTER_FULL_DOWN)
            withTimeoutOrNull(1500) {
                waitForShutter()
            }

            it(SHUTTER_HALF_UP)
            it(SHUTTER_FULL_UP)
            CameraResult.SUCCESS
        }
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun toggleRecording(): CameraResult {
        return writeRemoteControlCodes {
            val result = it(RECORD_DOWN)
            if (result != CameraResult.SUCCESS) return@writeRemoteControlCodes result

            it(RECORD_UP)
            CameraResult.SUCCESS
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
                    service.getCharacteristic(uuid)?.let { characteristic ->
                        if (writeCharacteristic(characteristic, value) != GATT_SUCCESS) {
                            return@withLock false
                        }
                    }
                }
                true
            }
        }.await()
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun updateLocation(location: Location): Boolean {
        return locationUpdatesMutex.withLock {
            getCharacteristic(LOCATION_SERVICE, LOCATION_CHARACTERISTIC)?.let { characteristic ->
                (writeCharacteristic(characteristic, generateLocationBytes(location)) == GATT_SUCCESS).also {
                    _locationSynced.value = it
                }
            } ?: false
        }
    }

}