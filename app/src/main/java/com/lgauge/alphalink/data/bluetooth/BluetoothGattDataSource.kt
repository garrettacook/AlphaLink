package com.lgauge.alphalink.data.bluetooth

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothDevice.TRANSPORT_LE
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGatt.GATT_SUCCESS
import android.bluetooth.BluetoothGatt.STATE_DISCONNECTED
import android.bluetooth.BluetoothGatt.STATE_DISCONNECTING
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothProfile.STATE_CONNECTED
import android.bluetooth.BluetoothProfile.STATE_CONNECTING
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.util.Log
import androidx.annotation.RequiresPermission
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

private const val TAG = "BluetoothGattDataSource"

typealias Service = BluetoothGattService
typealias Characteristic = BluetoothGattCharacteristic
typealias Descriptor = BluetoothGattDescriptor

open class BluetoothGattDataSource(val device: BluetoothDevice, private val context: Context, val fileLogger: FileLogger) {
    private lateinit var gatt: BluetoothGatt

    protected val scope = CoroutineScope(SupervisorJob())

    private val _connected = MutableStateFlow(false)
    private val _servicesDiscovered = MutableStateFlow(false)
    private val _characteristicChanged = MutableSharedFlow<Pair<Characteristic, ByteArray>>()
    private val _characteristicRead = MutableSharedFlow<Pair<Characteristic, ByteArray>>()
    private val _characteristicWrite = MutableSharedFlow<Pair<Characteristic, Int>>()
    private val _descriptorWrite = MutableSharedFlow<Pair<Descriptor, Int>>()

    val connected = _connected.asStateFlow()
    val servicesDiscovered = _servicesDiscovered.asStateFlow()
    val characteristicChanged = _characteristicChanged.asSharedFlow()

    fun getName(): String {
        return (if (ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PERMISSION_GRANTED
        ) {
            device.alias
        } else null) ?: device.address
    }

    private val callback = object : BluetoothGattCallback() {

        @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            Log.d(
                TAG, "Connection state change (status $status): ${gatt.device} ${
                    when (newState) {
                        STATE_CONNECTING -> "CONNECTING"
                        STATE_CONNECTED -> "CONNECTED"
                        STATE_DISCONNECTING -> "DISCONNECTING"
                        STATE_DISCONNECTED -> "DISCONNECTED"
                        else -> "state $newState"
                    }
                }"
            )
            fileLogger.write("onConnectionStateChange; Address: ${gatt.device.address}, Status: $status, New State: $newState")

            if (status == GATT_SUCCESS && newState == STATE_CONNECTED) {
                _connected.value = true
                while (!gatt.discoverServices()) {
                    Log.w(TAG, "Failed to start service discovery on ${gatt.device}! Retrying...")
                }
            } else {
                _servicesDiscovered.value = false
                _connected.value = false
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            Log.d(TAG, "Services discovered (status $status): ${gatt.device}")
            fileLogger.write("onServicesDiscovered; Address: ${gatt.device.address}, Status: $status")
            _servicesDiscovered.value = status == GATT_SUCCESS
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: Characteristic,
            value: ByteArray
        ) {
            Log.d(TAG, "Characteristic changed: ${gatt.device} ${characteristic.uuid}")
            fileLogger.write("onCharacteristicChanged; Address: ${gatt.device.address}, Characteristic: ${characteristic.uuid}, Value: ${value.contentToString()}")
            scope.launch {
                _characteristicChanged.emit(Pair(characteristic, value))
            }
        }

        override fun onCharacteristicRead(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            Log.d(TAG, "Characteristic read completed (status $status): ${gatt.device} ${characteristic.uuid}")
            if (status != GATT_SUCCESS) Log.w(TAG, "Characteristic read failed!")
            scope.launch {
                _characteristicRead.emit(Pair(characteristic, value))
            }
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: Characteristic,
            status: Int
        ) {
            Log.d(TAG, "Characteristic write completed (status $status): ${gatt.device} ${characteristic.uuid}")
            fileLogger.write("onCharacteristicWrite; Address: ${gatt.device.address}, Characteristic: ${characteristic.uuid}, Status: $status")
            scope.launch {
                _characteristicWrite.emit(Pair(characteristic, status))
            }
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: Descriptor,
            status: Int
        ) {
            Log.d(TAG, "Descriptor write completed (status $status): ${gatt.device} ${descriptor.uuid}")
            fileLogger.write("onDescriptorWrite; Address: ${gatt.device.address}, Descriptor: ${descriptor.uuid}, Status: $status")
            scope.launch {
                _descriptorWrite.emit(Pair(descriptor, status))
            }
        }

    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun connect(autoConnect: Boolean = false) {
        Log.d(TAG, "Connect: $device")
        fileLogger.write("connect; Address: ${device.address}")
        if (this::gatt.isInitialized) gatt.connect()
        else gatt = device.connectGatt(null, autoConnect, callback, TRANSPORT_LE)
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun disconnect() {
        Log.d(TAG, "Disconnect: $device")
        gatt.disconnect()
    }

    fun getServices(): List<Service> = gatt.services
    fun getService(uuid: UUID): Service? = gatt.getService(uuid)

    protected fun getCharacteristic(serviceUuid: UUID, characteristicUuid: UUID): Characteristic? {
        return getService(serviceUuid)?.getCharacteristic(characteristicUuid)
    }

    protected fun Characteristic.isCharacteristic(
        serviceUuid: UUID,
        characteristicUuid: UUID
    ): Boolean {
        return service.uuid == serviceUuid && uuid == characteristicUuid
    }

    private val operationMutex = Mutex()

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun readCharacteristic(characteristic: Characteristic): ByteArray? {
        Log.d(TAG, "Read characteristic: ${gatt.device} ${characteristic.uuid}")
        return scope.async(Dispatchers.IO) {
            operationMutex.withLock {
                if (gatt.readCharacteristic(characteristic)) {
                    _characteristicRead.first { it.first == characteristic }.second
                } else {
                    Log.w(TAG, "Failed to read characteristic: ${gatt.device} ${characteristic.uuid}")
                    null
                }
            }
        }.await()
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun writeCharacteristic(characteristic: Characteristic, value: ByteArray): Int {
        Log.d(TAG, "Write characteristic: ${gatt.device} ${characteristic.uuid}")
        return scope.async(Dispatchers.IO) {
            operationMutex.withLock {
                val result = gatt.writeCharacteristic(characteristic, value, WRITE_TYPE_DEFAULT)
                fileLogger.write("writeCharacteristic; Address: ${gatt.device.address}, Characteristic: ${characteristic.uuid}, Value: ${value.contentToString()}, Return: $result")
                if (result == BluetoothStatusCodes.SUCCESS) {
                    _characteristicWrite.first { it.first == characteristic }.second
                } else {
                    Log.w(TAG, "Failed to write characteristic (status $result): ${gatt.device} ${characteristic.uuid}")
                    result
                }
            }
        }.await()
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun writeDescriptor(descriptor: Descriptor, value: ByteArray): Int {
        Log.d(TAG, "Write descriptor: ${gatt.device} ${descriptor.uuid}")
        return scope.async(Dispatchers.IO) {
            operationMutex.withLock {
                val result = gatt.writeDescriptor(descriptor, value)
                fileLogger.write("writeDescriptor; Address: ${gatt.device.address}, Descriptor: ${descriptor.uuid}, Value: ${value.contentToString()}, Return: $result")
                if (result == BluetoothStatusCodes.SUCCESS) {
                    _descriptorWrite.first { it.first == descriptor }.second
                } else {
                    Log.w(TAG, "Failed to write descriptor (status $result): ${gatt.device} ${descriptor.uuid}")
                    result
                }
            }
        }.await()
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun subscribe(characteristic: Characteristic): Boolean {
        Log.d(TAG, "Subscribe: ${gatt.device} ${characteristic.uuid}")
        if (!gatt.setCharacteristicNotification(characteristic, true)) {
            return false
        }

        val payload = when {
            characteristic.containsProperty(Characteristic.PROPERTY_INDICATE) -> Descriptor.ENABLE_INDICATION_VALUE
            characteristic.containsProperty(Characteristic.PROPERTY_NOTIFY) -> Descriptor.ENABLE_NOTIFICATION_VALUE
            else -> return false
        }

        return writeDescriptor(characteristic.getDescriptor(CCCD_UUID), payload) == GATT_SUCCESS
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun close() {
        Log.d(TAG, "Close: ${gatt.device}")
        gatt.close()
        scope.cancel()
    }

}