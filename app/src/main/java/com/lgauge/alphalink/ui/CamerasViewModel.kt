package com.lgauge.alphalink.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.util.Log
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.annotation.RequiresPermission
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.lgauge.alphalink.AlphaLinkApplication
import com.lgauge.alphalink.BulbTimerService
import com.lgauge.alphalink.LocationSyncService
import com.lgauge.alphalink.data.CameraRepository
import com.lgauge.alphalink.data.CompanionDevicesRepository
import com.lgauge.alphalink.data.UserPreferenceRepository
import com.lgauge.alphalink.data.bluetooth.toAnonymizedAddress
import com.lgauge.alphalink.data.model.CameraResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.time.Duration

private const val TAG = "CamerasViewModel"

private const val TICKET_HOLDER = "UI"

class CamerasViewModel(
    private val application: AlphaLinkApplication,
    private val companionDevicesRepository: CompanionDevicesRepository,
    private val cameraRepository: CameraRepository,
    private val userPreferenceRepository: UserPreferenceRepository
) : AndroidViewModel(application) {

    @OptIn(ExperimentalCoroutinesApi::class)
    val cameras: Flow<Map<String, CameraUiState>> =
        companionDevicesRepository.devices.flatMapLatest { infos ->
            val associatedInfos = infos.associateBy { it.address }
            combine(
                userPreferenceRepository.isLocationSyncEnabled(associatedInfos.keys),
                cameraRepository.cameras
            ) { locationSyncEnabled, activeCameras ->
                associatedInfos.mapValues { (address, info) ->
                    val activeCamera = activeCameras[address]
                    CameraUiState(
                        address = address,
                        name = info.toString(),
                        connectionState = when (activeCamera?.connected) {
                            null -> ConnectionState.DISCONNECTED
                            false -> ConnectionState.SEARCHING
                            true -> ConnectionState.CONNECTED
                        },
                        batteryPercentages = activeCamera?.batteryPercentages ?: emptyList(),
                        locationSyncEnabled = locationSyncEnabled[address] ?: false,
                        locationSyncState = when (activeCamera?.locationSynced) {
                            null -> SyncState.NOT_SYNCED
                            false -> SyncState.TRYING_SYNC
                            true -> SyncState.SYNCED
                        },
                        shutterActive = activeCamera?.shutterActive == true,
                        recording = activeCamera?.recording == true,
                    )
                }
            }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    val sortedCameras: Flow<List<CameraUiState>> = cameras.flatMapLatest {
        userPreferenceRepository.sortedDevices(it)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    val anyLocationSyncEnabled = companionDevicesRepository.devices.flatMapLatest { infos ->
        userPreferenceRepository.isLocationSyncEnabled(infos.map { it.address })
    }.map { enabled -> enabled.values.any { it } }

    val bulbDuration: Flow<Duration> = userPreferenceRepository.bulbDuration

    init {
        viewModelScope.launch {
            val intent = Intent(application, LocationSyncService::class.java)
            // distinctUntilChanged prevents the service's onStartCommand from being called every time user preferences are modified
            anyLocationSyncEnabled.distinctUntilChanged().collect { enabled ->
                if (enabled) {
                    if (ContextCompat.checkSelfPermission(application, Manifest.permission.ACCESS_FINE_LOCATION) == PERMISSION_GRANTED
                        && ContextCompat.checkSelfPermission(application, Manifest.permission.BLUETOOTH_CONNECT) == PERMISSION_GRANTED
                    ) {
                        application.startForegroundService(intent)
                    } else {
                        Log.w(TAG, "Cannot start location sync service due to missing permissions")
                        setLocationSyncEnabledForAll(false)
                    }
                } else {
                    application.stopService(intent)
                }
            }
        }
    }

    fun addDevice(launcher: ActivityResultLauncher<IntentSenderRequest>) {
        viewModelScope.launch {
            companionDevicesRepository.associate(launcher)?.let { info ->
                userPreferenceRepository.editDeviceOrder { add(info.address) }
            }
        }
    }

    fun removeDevice(address: String) {
        viewModelScope.launch {
            companionDevicesRepository.disassociate(address)
            userPreferenceRepository.editDeviceOrder { remove(address) }
        }
    }

    fun moveDevice(address: String, toAddress: String) {
        viewModelScope.launch {
            userPreferenceRepository.editDeviceOrder {
                val toIndex = indexOf(toAddress)
                if (toIndex >= 0) {
                    remove(address)
                    add(toIndex, address)
                } else {
                    Log.w(TAG, "Unable to reorder devices: ${toAnonymizedAddress(toAddress)} not found in order list")
                }
            }
        }
    }

    fun setLocationSyncEnabled(address: String, enabled: Boolean) {
        viewModelScope.launch {
            userPreferenceRepository.setLocationSyncEnabled(address, enabled)
        }
    }

    fun setLocationSyncEnabledForAll(enabled: Boolean) {
        companionDevicesRepository.devices.value.forEach {
            setLocationSyncEnabled(it.address, enabled)
        }
    }

    fun setBulbDuration(duration: Duration) {
        viewModelScope.launch {
            userPreferenceRepository.setBulbDuration(duration)
        }
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun addTicket(address: String) {
        viewModelScope.launch {
            cameraRepository.addTicket(address, TICKET_HOLDER)
        }
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun removeTicket(address: String) {
        viewModelScope.launch {
            cameraRepository.removeTicket(address, TICKET_HOLDER)
        }
    }

    override fun onCleared() {
        viewModelScope.launch(NonCancellable) {
            if (ContextCompat.checkSelfPermission(application, Manifest.permission.BLUETOOTH_CONNECT) == PERMISSION_GRANTED) {
                cameraRepository.removeAllTickets(TICKET_HOLDER)
            }
        }
    }

    private val _selectedAddress = MutableStateFlow<String?>(null)
    val selectedAddress = _selectedAddress.asStateFlow()

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun select(address: String?) {
        _selectedAddress.getAndUpdate { address }?.let { removeTicket(it) }
        address?.let {
            addTicket(it)

            viewModelScope.launch {
                cameraRepository.subscribeToRemoteControlNotifications(it)
            }
        }
    }

    init {
        viewModelScope.launch {
            cameraRepository.servicesDiscovered.collect { address ->
                if (address == selectedAddress.value) {
                    //noinspection MissingPermission
                    cameraRepository.subscribeToRemoteControlNotifications(address)
                }
            }
        }
    }

    private inline fun runWithSelectedCamera(function: CameraRepository.(String) -> CameraResult): CameraResult {
        return _selectedAddress.value?.let {
            if (ContextCompat.checkSelfPermission(application, Manifest.permission.BLUETOOTH_CONNECT) == PERMISSION_GRANTED) {
                cameraRepository.function(it)
            } else CameraResult.PERMISSION_DENIED
        } ?: CameraResult.NO_CAMERA
    }

    @SuppressLint("MissingPermission")
    suspend fun focus(): CameraResult = runWithSelectedCamera { focus(it) }

    @SuppressLint("MissingPermission")
    suspend fun shutter(): CameraResult = runWithSelectedCamera { shutter(it) }

    @SuppressLint("MissingPermission")
    suspend fun toggleRecording(): CameraResult = runWithSelectedCamera { toggleRecording(it) }

    fun startBulbTimer() {
        _selectedAddress.value?.let {
            viewModelScope.launch {
                val intent = BulbTimerService.createIntent(application, it, bulbDuration.first())
                application.startForegroundService(intent)
            }
        }
    }

    // Define ViewModel factory in a companion object
    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                //val savedStateHandle = createSavedStateHandle()
                val application = this[APPLICATION_KEY] as AlphaLinkApplication
                CamerasViewModel(
                    application,
                    application.companionDevicesRepository,
                    application.cameraRepository,
                    application.userPreferenceRepository
                )
            }
        }
    }
}