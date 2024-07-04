package com.lgauge.alphalink

import android.Manifest
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.annotation.RequiresPermission
import androidx.core.app.ActivityCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale

private const val GATT_SONY_REMOTE_CONTROL_DISABLED = 144

class CameraService : Service() {

    companion object {
        const val TAG = "Camera Service"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val bluetoothAdapter: BluetoothAdapter by lazy {
        (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter
    }

    private val mapMutex = Mutex()
    private val searchingFlows: MutableMap<String, MutableStateFlow<Boolean>> = mutableMapOf()
    private val cameras: MutableMap<String, Camera> = mutableMapOf()
    private val cameraFlows: MutableMap<String, MutableStateFlow<Camera?>> = mutableMapOf()

    private val _newCameraFlow = MutableSharedFlow<Camera>()
    val newCameraFlow = _newCameraFlow.asSharedFlow()

    private val gattCallback by lazy {
        object : BluetoothGattCallback() {

            @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                val address = gatt.device.address
                when (status) {
                    BluetoothGatt.GATT_SUCCESS -> when (newState) {

                        BluetoothProfile.STATE_CONNECTED -> {
                            Log.d(TAG, "Connected to ${gatt.device.alias}")
                            if (!gatt.discoverServices()) {
                                Log.d(TAG, "Failed to start service discovery")
                                gatt.disconnect()
                            }
                        }

                        BluetoothProfile.STATE_DISCONNECTED -> {
                            Log.d(TAG, "Disconnected from ${gatt.device.alias}")
                            gatt.connect()
                        }

                    }

                    else -> {
                        Log.d(TAG, "GATT connection error for $address: $status")
                        scope.launch {
                            mapMutex.withLock {
                                cameraFlows[address]?.emit(null)
                                cameras.remove(address)
                                gatt.close()
                                connectGatt(address)
                            }
                        }
                    }
                }
            }

            @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                Log.d(TAG, "onServicesDiscovered(${gatt.device.alias}, $status)")
                val address = gatt.device.address
                when (status) {
                    BluetoothGatt.GATT_SUCCESS -> {
                        scope.launch {
                            val camera = cameras[address]
                            camera?.onServicesDiscovered()
                            Log.d(TAG, "Emitting camera object")
                            camera?.let { _newCameraFlow.emit(it) }
                            cameraFlows[address]?.emit(camera)
                        }
                    }
                    else -> gatt.discoverServices()
                }
            }

            override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
                scope.launch {
                    cameras[gatt.device.address]?.onCharacteristicChanged(characteristic, value)
                }
            }

            @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
            override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
                cameras[gatt.device.address]?.onCharacteristicWrite(characteristic, status)
                when (status) {
                    GATT_SONY_REMOTE_CONTROL_DISABLED -> {
                        Handler(Looper.getMainLooper()).post {
                            Toast.makeText(this@CameraService, "Check remote control setting", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }

            @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
            override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
                cameras[gatt.device.address]?.onDescriptorWrite(descriptor, status)
            }

        }
    }

    // ONLY CALL IF HOLDING mapMutex LOCK
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private fun connectGatt(upperAddress: String) {
        cameras[upperAddress] = Camera(this, bluetoothAdapter.getRemoteDevice(upperAddress)
            .connectGatt(this, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        )
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun connect(address: String): StateFlow<Camera?> {
        val upperAddress = address.uppercase(Locale.ROOT)

        val cameraFlow = getCameraFlow(upperAddress)

        scope.launch {
            val searchingFlow = getMutableSearchingFlow(upperAddress)
            mapMutex.withLock {
                if (!searchingFlow.value) {
                    searchingFlow.emit(true)
                    connectGatt(upperAddress)
                }
            }
        }

        return cameraFlow
    }

    private suspend fun getMutableSearchingFlow(address: String): MutableStateFlow<Boolean> {
        val upperAddress = address.uppercase(Locale.ROOT)
        mapMutex.withLock {
            return searchingFlows[upperAddress] ?: run {
                val flow = MutableStateFlow(false)
                searchingFlows[upperAddress] = flow
                flow
            }
        }
    }

    suspend fun getSearchingFlow(address: String): StateFlow<Boolean> {
        return getMutableSearchingFlow(address)
    }

    suspend fun getCameraFlow(address: String): StateFlow<Camera?> {
        val upperAddress = address.uppercase(Locale.ROOT)
        mapMutex.withLock {
            return cameraFlows[upperAddress] ?: run {
                val flow = MutableStateFlow<Camera?>(null)
                cameraFlows[upperAddress] = flow
                flow
            }
        }
    }

    fun getCameras(): Collection<Camera> {
        return cameraFlows.values.mapNotNull { it.value }
    }

    fun forEachCamera(action: (Camera) -> Unit) {
        cameraFlows.values.forEach { it.value?.let(action) }
    }

    suspend fun suspendForEachCamera(action: suspend (Camera) -> Unit) {
        for (flow in cameraFlows.values) {
            val camera = flow.value
            if (camera != null) {
                action(camera)
            }
        }
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun close(address: String) {
        val upperAddress = address.uppercase(Locale.ROOT)

        cameraFlows[upperAddress]?.emit(null)
        cameras.remove(upperAddress)?.close()
        searchingFlows[upperAddress]?.emit(false)
    }

    override fun onDestroy() {
        runBlocking {
            cameraFlows.values.forEach { it.emit(null) }
            if (ActivityCompat.checkSelfPermission(this@CameraService,
                    Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
                cameras.values.forEach { it.close() }
            }
            searchingFlows.values.forEach { it.emit(false) }
        }
        scope.cancel()
    }

    private val binder = LocalBinder()

    override fun onBind(intent: Intent): IBinder {
        return binder
    }

    inner class LocalBinder : Binder() {
        fun getService(): CameraService {
            return this@CameraService
        }
    }

}