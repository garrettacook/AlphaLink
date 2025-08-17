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
import java.io.File
import java.time.LocalDateTime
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

    private fun logAndFileLog(msg: String, log: (String, String) -> Int = Log::d) {
        log(TAG, msg)
        fileLogger.write(msg)
    }

    @OptIn(ExperimentalStdlibApi::class)
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private fun scanAllValues() {
        scope.launch {
            val filename = String.format("%tF_%<tH-%<tM-%<tS.csv", LocalDateTime.now())
            val writer = File(context.getExternalFilesDir(null), filename).printWriter()

            logAndFileLog("Scanning characteristic values...")
            writer.println("service,characteristic,value")
            for (service in getServices()) {
                for (characteristic in service.characteristics) {
                    if (characteristic.containsProperty(Characteristic.PROPERTY_READ)) {
                        val value = readCharacteristic(characteristic)
                        writer.println("${service.uuid},${characteristic.uuid},0x${value?.toHexString()}")
                    }
                }
            }
            writer.close()
            logAndFileLog("Characteristic value scan saved to $filename")
        }
    }

    private val callback = object : BluetoothGattCallback() {

        @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            logAndFileLog(
                "Connection state change (status $status): ${gatt.device} ${
                    when (newState) {
                        STATE_CONNECTING -> "CONNECTING"
                        STATE_CONNECTED -> "CONNECTED"
                        STATE_DISCONNECTING -> "DISCONNECTING"
                        STATE_DISCONNECTED -> "DISCONNECTED"
                        else -> "state $newState"
                    }
                }"
            )

            if (status == GATT_SUCCESS && newState == STATE_CONNECTED) {
                _connected.value = true
                while (!gatt.discoverServices()) {
                    logAndFileLog(log = Log::w, msg = "Failed to start service discovery on ${gatt.device}! Retrying...")
                }
            } else {
                _servicesDiscovered.value = false
                _connected.value = false
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            logAndFileLog("Services discovered (status $status): ${gatt.device}")
            _servicesDiscovered.value = status == GATT_SUCCESS
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: Characteristic,
            value: ByteArray
        ) {
            logAndFileLog("Characteristic changed: ${gatt.device} ${characteristic.uuid}")
            scope.launch {
                _characteristicChanged.emit(Pair(characteristic, value))
            }
        }

        override fun onCharacteristicRead(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            logAndFileLog("Characteristic read completed (status $status): ${gatt.device} ${characteristic.uuid}")
            if (status != GATT_SUCCESS) logAndFileLog(log = Log::w, msg = "Characteristic read failed!")
            scope.launch {
                _characteristicRead.emit(Pair(characteristic, value))
            }
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: Characteristic,
            status: Int
        ) {
            logAndFileLog("Characteristic write completed (status $status): ${gatt.device} ${characteristic.uuid}")
            scope.launch {
                _characteristicWrite.emit(Pair(characteristic, status))
            }
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: Descriptor,
            status: Int
        ) {
            logAndFileLog("Descriptor write completed (status $status): ${gatt.device} ${descriptor.uuid}")
            scope.launch {
                _descriptorWrite.emit(Pair(descriptor, status))
            }
        }

    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun connect(autoConnect: Boolean = false) {
        logAndFileLog("Connect: $device")
        if (this::gatt.isInitialized) gatt.connect()
        else gatt = device.connectGatt(null, autoConnect, callback, TRANSPORT_LE)
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun disconnect() {
        logAndFileLog("Disconnect: $device")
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
        logAndFileLog("Read characteristic: ${gatt.device} ${characteristic.uuid}")
        return scope.async(Dispatchers.IO) {
            operationMutex.withLock {
                if (gatt.readCharacteristic(characteristic)) {
                    _characteristicRead.first { it.first == characteristic }.second
                } else {
                    logAndFileLog(log = Log::w, msg = "Failed to read characteristic: ${gatt.device} ${characteristic.uuid}")
                    null
                }
            }
        }.await()
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun writeCharacteristic(characteristic: Characteristic, value: ByteArray): Int {
        logAndFileLog("Write characteristic: ${gatt.device} ${characteristic.uuid}")
        return scope.async(Dispatchers.IO) {
            operationMutex.withLock {
                val result = gatt.writeCharacteristic(characteristic, value, WRITE_TYPE_DEFAULT)
                if (result == BluetoothStatusCodes.SUCCESS) {
                    _characteristicWrite.first { it.first == characteristic }.second
                } else {
                    logAndFileLog(log = Log::w, msg = "Failed to write characteristic (status $result): ${gatt.device} ${characteristic.uuid}")
                    result
                }
            }
        }.await()
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun writeDescriptor(descriptor: Descriptor, value: ByteArray): Int {
        logAndFileLog("Write descriptor: ${gatt.device} ${descriptor.uuid}")
        return scope.async(Dispatchers.IO) {
            operationMutex.withLock {
                val result = gatt.writeDescriptor(descriptor, value)
                if (result == BluetoothStatusCodes.SUCCESS) {
                    _descriptorWrite.first { it.first == descriptor }.second
                } else {
                    logAndFileLog(log = Log::w, msg = "Failed to write descriptor (status $result): ${gatt.device} ${descriptor.uuid}")
                    result
                }
            }
        }.await()
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun subscribe(characteristic: Characteristic): Boolean {
        logAndFileLog("Subscribe: ${gatt.device} ${characteristic.uuid}")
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
        logAndFileLog("Close: ${gatt.device}")
        gatt.close()
        scope.cancel()
    }

}