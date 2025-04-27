package com.lgauge.alphalink.data.bluetooth

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothDevice.TRANSPORT_LE
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGatt.GATT_SUCCESS
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothProfile.STATE_CONNECTED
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

open class BluetoothGattDataSource(val device: BluetoothDevice, private val context: Context) {
    private lateinit var gatt: BluetoothGatt

    protected val scope = CoroutineScope(SupervisorJob())

    private val _connected = MutableStateFlow(false)
    private val _servicesDiscovered = MutableStateFlow(false)
    private val _characteristicChanged = MutableSharedFlow<Pair<Characteristic, ByteArray>>()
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
            Log.d(TAG, "onConnectionStateChange(${gatt.device.address}, $status, $newState)")

            if (status == GATT_SUCCESS && newState == STATE_CONNECTED) {
                _connected.value = true
                while (!gatt.discoverServices()) {
                    Log.w(TAG, "Failed to start service discovery! Retrying...")
                }
            } else {
                _connected.value = false
                _servicesDiscovered.value = false
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            Log.d(TAG, "onServicesDiscovered(${gatt.device.address}, $status)")
            _servicesDiscovered.value = status == GATT_SUCCESS
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: Characteristic,
            value: ByteArray
        ) {
            Log.d(
                TAG,
                "onCharacteristicChanged(${gatt.device.address}, ${characteristic.uuid}, ${value.contentToString()})"
            )
            scope.launch {
                _characteristicChanged.emit(Pair(characteristic, value))
            }
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: Characteristic,
            status: Int
        ) {
            Log.d(
                TAG,
                "onCharacteristicWrite(${gatt.device.address}, ${characteristic.uuid}, $status)"
            )
            scope.launch {
                _characteristicWrite.emit(Pair(characteristic, status))
            }
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: Descriptor,
            status: Int
        ) {
            Log.d(TAG, "onDescriptorWrite(${gatt.device.address}, ${descriptor.uuid}, $status)")
            scope.launch {
                _descriptorWrite.emit(Pair(descriptor, status))
            }
        }

    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun connect(autoConnect: Boolean = false) {
        Log.d(TAG, "connect()")
        if (this::gatt.isInitialized) gatt.connect()
        else gatt = device.connectGatt(null, autoConnect, callback, TRANSPORT_LE)
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun disconnect() {
        Log.d(TAG, "disconnect()")
        gatt.disconnect()
    }

    fun getServices(): List<Service> = gatt.services
    fun getService(uuid: UUID): Service? = gatt.getService(uuid)

    private val writeMutex = Mutex()

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun writeCharacteristic(characteristic: Characteristic, value: ByteArray): Int {
        Log.d(TAG, "writeCharacteristic(${characteristic.uuid}, ${value.contentToString()})")
        return scope.async(Dispatchers.IO) {
            writeMutex.withLock {
                val result = gatt.writeCharacteristic(characteristic, value, WRITE_TYPE_DEFAULT)
                Log.d(
                    TAG,
                    "gatt.writeCharacteristic(${characteristic.uuid}, ${value.contentToString()}, $WRITE_TYPE_DEFAULT) -> $result"
                )
                if (result == BluetoothStatusCodes.SUCCESS) {
                    _characteristicWrite.first { it.first == characteristic }.second
                } else result
            }
        }.await()
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun writeDescriptor(descriptor: Descriptor, value: ByteArray): Int {
        Log.d(TAG, "writeDescriptor(${descriptor.uuid}, ${value.contentToString()})")
        return scope.async(Dispatchers.IO) {
            writeMutex.withLock {
                val result = gatt.writeDescriptor(descriptor, value)
                Log.d(
                    TAG,
                    "gatt.writeDescriptor(${descriptor.uuid}, ${value.contentToString()}) -> $result"
                )
                if (result == BluetoothStatusCodes.SUCCESS) {
                    _descriptorWrite.first { it.first == descriptor }.second
                } else result
            }
        }.await()
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun subscribe(characteristic: Characteristic): Boolean {
        Log.d(TAG, "subscribe(${characteristic.uuid})")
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
        Log.d(TAG, "close()")
        gatt.close()
        scope.cancel()
    }

}