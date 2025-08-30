package com.lgauge.alphalink.data.bluetooth

import android.Manifest
import android.app.NotificationManager
import android.app.Service.NOTIFICATION_SERVICE
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt.GATT_SUCCESS
import android.content.Context
import android.graphics.drawable.Icon
import android.location.Location
import android.util.Log
import androidx.annotation.RequiresPermission
import androidx.core.app.NotificationCompat
import com.lgauge.alphalink.BATTERY_WARNING_CHANNEL_ID
import com.lgauge.alphalink.BATTERY_WARNING_NOTIFICATION_ID
import com.lgauge.alphalink.CRITICAL_BATTERY_WARNING_CHANNEL_ID
import com.lgauge.alphalink.MainActivity
import com.lgauge.alphalink.R
import com.lgauge.alphalink.data.model.CameraResult
import com.lgauge.alphalink.data.model.Focus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

private val POLL_INTERVAL = 10.seconds

private const val BATTERY_WARNING_LEVEL = 25
private val BATTERY_RANGES = listOf(16..20, 21..25)
private val BATTERY_CRITICAL_REPEAT_INTERVAL = 15.seconds

private const val TAG = "SonyCameraBluetoothDataSource"

class SonyCameraBluetoothDataSource(device: BluetoothDevice, context: Context) :
    BluetoothGattDataSource(device, context) {

    private val notificationManager: NotificationManager by lazy {
        context.getSystemService(NOTIFICATION_SERVICE) as NotificationManager
    }

    private val _batteryPercentages = MutableStateFlow<List<Int>?>(null)
    val batteryPercentages = _batteryPercentages.asStateFlow()

    private val _locationSynced = MutableStateFlow(false)
    val locationSynced = _locationSynced.asStateFlow()

    private suspend fun poll() {
        Log.d(TAG, "Polling $device...")
        _batteryPercentages.value = if (servicesDiscovered.value) {
            //noinspection MissingPermission
            readBatteryPercentages()
        } else null
    }

    init {
        scope.launch {
            servicesDiscovered.collectLatest { poll() }
        }
        scope.launch {
            while (isActive) {
                if (servicesDiscovered.value) poll()
                delay(POLL_INTERVAL)
            }
        }

        scope.launch {
            servicesDiscovered.filter { it }.collectLatest {
                //noinspection MissingPermission
                while (servicesDiscovered.value && !enableLocationUpdates()) {
                    Log.w(TAG, "Failed to enable location updates on $device! Retrying...")
                }
            }
        }
        scope.launch {
            servicesDiscovered.filter { !it }.collectLatest {
                _locationSynced.value = false
            }
        }

        scope.launch {
            batteryPercentages.distinctUntilChanged { olds, news ->
                olds != null && news != null && olds.size == news.size && olds.zip(news)
                    .all { (old, new) ->
                    BATTERY_RANGES.any { old in it && new in it }
                }
            }.collectLatest { percents ->
                if (percents != null) {
                    if (percents.any { it == 0 }) {
                        while (isActive) {
                            notificationManager.notify(
                                device.address, BATTERY_WARNING_NOTIFICATION_ID,
                                NotificationCompat.Builder(
                                    context,
                                    CRITICAL_BATTERY_WARNING_CHANNEL_ID
                                )
                                    .setContentIntent(MainActivity.pendingIntentForNotification(context))
                                    .setSmallIcon(R.drawable.baseline_battery_alert_24)
                                    .setLargeIcon(
                                        Icon.createWithResource(
                                            context,
                                            R.drawable.baseline_battery_alert_24
                                        )
                                    )
                                    .setContentTitle("${getName()} Battery Critical")
                                    .setContentText(fullBatteryText(percents))
                                    .setOngoing(true)
                                    .build()
                            )
                            delay(BATTERY_CRITICAL_REPEAT_INTERVAL)
                        }
                    } else if (percents.any { it in 1..BATTERY_WARNING_LEVEL }) {
                        notificationManager.notify(
                            device.address, BATTERY_WARNING_NOTIFICATION_ID,
                            NotificationCompat.Builder(context, BATTERY_WARNING_CHANNEL_ID)
                                .setContentIntent(MainActivity.pendingIntentForNotification(context))
                                .setSmallIcon(R.drawable.baseline_battery_alert_24)
                                .setLargeIcon(
                                    Icon.createWithResource(
                                        context,
                                        R.drawable.baseline_battery_alert_24
                                    )
                                )
                                .setContentTitle("${getName()} Battery Low")
                                .setContentText(fullBatteryText(percents))
                                .setOngoing(true)
                                .build()
                        )
                    } else {
                        notificationManager.cancel(device.address, BATTERY_WARNING_NOTIFICATION_ID)
                    }
                }
            }
        }
    }

    private fun fullBatteryText(percents: List<Int>): String {
        return when (percents.size) {
            0 -> "No batteries installed"
            1 -> "The battery " + batteryText(percents.first())
            else -> percents.mapIndexed { index, percent ->
                if (percent !in 1..BATTERY_WARNING_LEVEL) null
                else "Battery ${index + 1} " + batteryText(percent)
            }.filterNotNull().joinToString("\n")
        }
    }

    private fun batteryText(percent: Int): String {
        return if (percent == 0) "is about to run out!" else "has $percent% remaining!"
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

    suspend fun waitForFocus(): Boolean {
        return focusChanged.first { it != Focus.LOST } == Focus.ACQUIRED
    }

    suspend fun waitForShutter(): Boolean {
        return shutterActive.value || shutterActive.first()
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun readBatteryPercentages(): List<Int>? {
        val characteristic = getCharacteristic(INFO_SERVICE, INFO_CHARACTERISTIC)
            ?: return null

        val data = readCharacteristic(characteristic) ?: return null

        if (data.size < INFO_LENGTH) {
            Log.w(TAG, "Camera info data is shorter than expected: ${data.size} < $INFO_LENGTH")
            return null
        }

        return parseBatteryInfo(data)
    }

    private val remoteControlMutex = Mutex()

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private suspend fun writeRemoteControlCodes(coroutine: suspend (suspend (ByteArray) -> CameraResult) -> CameraResult): CameraResult {
        val characteristic = getCharacteristic(REMOTE_CONTROL_SERVICE, REMOTE_CONTROL_OUTGOING_CHARACTERISTIC)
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
            val shutterActive = withTimeoutOrNull(1500) {
                waitForShutter()
            }

            it(SHUTTER_HALF_UP)
            it(SHUTTER_FULL_UP)
            if (shutterActive != null) CameraResult.SUCCESS else CameraResult.FAILED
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