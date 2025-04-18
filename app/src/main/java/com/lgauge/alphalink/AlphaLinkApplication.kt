package com.lgauge.alphalink

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.bluetooth.BluetoothManager
import android.companion.CompanionDeviceManager
import android.content.Context
import androidx.datastore.preferences.preferencesDataStore
import com.lgauge.alphalink.data.CameraRepository
import com.lgauge.alphalink.data.CompanionDevicesRepository
import com.lgauge.alphalink.data.UserPreferenceRepository
import com.lgauge.alphalink.data.bluetooth.FileLogger
import com.lgauge.alphalink.data.bluetooth.SonyCameraBluetoothDataSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import java.io.File

const val BATTERY_WARNING_CHANNEL_ID = "BATTERY_WARNING"
const val CRITICAL_BATTERY_WARNING_CHANNEL_ID = "BATTERY_WARNING_CRITICAL"
const val LOCATION_SYNC_CHANNEL_ID = "LOCATION_SERVICE"

const val BATTERY_WARNING_NOTIFICATION_ID = 99
const val LOCATION_SYNC_NOTIFICATION_ID = 100

private val Context.settingsDataStore by preferencesDataStore(name = "settings")

class AlphaLinkApplication : Application() {

    val scope = CoroutineScope(SupervisorJob())

    lateinit var userPreferenceRepository: UserPreferenceRepository
        private set

    lateinit var companionDevicesRepository: CompanionDevicesRepository
        private set

    lateinit var cameraRepository: CameraRepository
        private set

    lateinit var bluetoothFileLogger: FileLogger
        private set

    override fun onCreate() {
        super.onCreate()

        val notificationManager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.createNotificationChannel(
            NotificationChannel(
                BATTERY_WARNING_CHANNEL_ID,
                "Low Battery Warnings",
                NotificationManager.IMPORTANCE_HIGH
            )
        )
        notificationManager.createNotificationChannel(
            NotificationChannel(
                CRITICAL_BATTERY_WARNING_CHANNEL_ID,
                "Critical Battery Warnings",
                NotificationManager.IMPORTANCE_HIGH
            )
        )

        bluetoothFileLogger = FileLogger(File(getExternalFilesDir(null), "bluetooth_log.txt"))
        bluetoothFileLogger.write("Application created")

        userPreferenceRepository = UserPreferenceRepository(settingsDataStore)

        val companionDeviceManager =
            getSystemService(COMPANION_DEVICE_SERVICE) as CompanionDeviceManager
        companionDevicesRepository = CompanionDevicesRepository(companionDeviceManager)

        val bluetoothManager = getSystemService(BLUETOOTH_SERVICE) as BluetoothManager
        cameraRepository = CameraRepository(scope) { address ->
            SonyCameraBluetoothDataSource(bluetoothManager.adapter.getRemoteDevice(address), this, bluetoothFileLogger)
        }
    }

}