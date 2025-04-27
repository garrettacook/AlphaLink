package com.lgauge.alphalink

import android.app.Application
import android.bluetooth.BluetoothManager
import android.companion.CompanionDeviceManager
import android.content.Context
import androidx.datastore.preferences.preferencesDataStore
import com.lgauge.alphalink.data.CameraRepository
import com.lgauge.alphalink.data.CompanionDevicesRepository
import com.lgauge.alphalink.data.UserPreferenceRepository
import com.lgauge.alphalink.data.bluetooth.SonyCameraBluetoothDataSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob

private val Context.settingsDataStore by preferencesDataStore(name = "settings")

class AlphaLinkApplication : Application() {

    val scope = CoroutineScope(SupervisorJob())

    lateinit var userPreferenceRepository: UserPreferenceRepository
        private set

    lateinit var companionDevicesRepository: CompanionDevicesRepository
        private set

    lateinit var cameraRepository: CameraRepository
        private set

    override fun onCreate() {
        super.onCreate()

        userPreferenceRepository = UserPreferenceRepository(settingsDataStore)

        val bluetoothManager = getSystemService(BLUETOOTH_SERVICE) as BluetoothManager
        cameraRepository = CameraRepository(scope) { address ->
            SonyCameraBluetoothDataSource(bluetoothManager.adapter.getRemoteDevice(address), this)
        }

        val companionDeviceManager =
            getSystemService(COMPANION_DEVICE_SERVICE) as CompanionDeviceManager
        companionDevicesRepository = CompanionDevicesRepository(companionDeviceManager, bluetoothManager, this)

    }

}