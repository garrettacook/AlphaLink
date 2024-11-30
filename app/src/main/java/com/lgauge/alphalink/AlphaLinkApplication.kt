package com.lgauge.alphalink

import android.app.Application
import android.bluetooth.BluetoothManager
import android.companion.CompanionDeviceManager
import androidx.datastore.preferences.preferencesDataStore
import com.lgauge.alphalink.data.CameraRepository
import com.lgauge.alphalink.data.CompanionDevicesRepository
import com.lgauge.alphalink.data.UserPreferenceRepository
import com.lgauge.alphalink.data.bluetooth.SonyCameraBluetoothDataSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob

class AlphaLinkApplication : Application() {

    val scope = CoroutineScope(SupervisorJob())

    private val settingsDataStore by preferencesDataStore(name = "settings")
    val userPreferenceRepository = UserPreferenceRepository(settingsDataStore)

    private val companionDeviceManager =
        getSystemService(COMPANION_DEVICE_SERVICE) as CompanionDeviceManager
    val companionDevicesRepository = CompanionDevicesRepository(companionDeviceManager)

    private val bluetoothManager = getSystemService(BLUETOOTH_SERVICE) as BluetoothManager
    val cameraRepository = CameraRepository(scope) { address ->
        SonyCameraBluetoothDataSource(bluetoothManager.adapter.getRemoteDevice(address), this)
    }

}