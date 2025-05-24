package com.lgauge.alphalink.data

import android.Manifest
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanFilter
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.Context.COMPANION_DEVICE_SERVICE
import android.content.IntentSender
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.os.Build
import android.util.Log
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.lgauge.alphalink.data.model.AssociationInfoCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

private const val TAG = "CompanionDevicesRepository"

private const val SONY_MANUFACTURER_ID = 0x012d
private val CAMERA_HEADER = byteArrayOf(0x03, 0x00)
private val PAIRING_REQUEST = AssociationRequest.Builder()
    .addDeviceFilter(
        BluetoothLeDeviceFilter.Builder()
            .setScanFilter(
                ScanFilter.Builder()
                    .setManufacturerData(SONY_MANUFACTURER_ID, CAMERA_HEADER)
                    .build()
            )
            .build()
    )
    .build()

class CompanionDevicesRepository(private val deviceManager: CompanionDeviceManager, private val bluetoothManager: BluetoothManager, private val context: Context) {

    private val _devices = MutableStateFlow(getMyAssociationsCompat())
    val devices = _devices.asStateFlow()

    private fun getMyAssociationsCompat(): List<AssociationInfoCompat> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            deviceManager.myAssociations.map(::AssociationInfoCompat)
        } else {
            deviceManager.associations.map {
                val name = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                    ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PERMISSION_GRANTED
                ) {
                    bluetoothManager.adapter.getRemoteDevice(it).name
                } else null
                AssociationInfoCompat(it, name)
            }
        }
    }

    private fun updateDevices() {
        _devices.value = getMyAssociationsCompat()
    }

    suspend fun associate(
        activityContext: Context,
        launcher: ActivityResultLauncher<IntentSenderRequest>,
        allowDuplicate: Boolean = false
    ): AssociationInfoCompat? {
        return suspendCancellableCoroutine { continuation ->
            val deviceManagerWithActivity = activityContext.getSystemService(COMPANION_DEVICE_SERVICE) as CompanionDeviceManager
            deviceManagerWithActivity.associate(PAIRING_REQUEST, object : CompanionDeviceManager.Callback() {

                override fun onAssociationPending(intentSender: IntentSender) {
                    launcher.launch(IntentSenderRequest.Builder(intentSender).build())
                }

                // for API level <= 32
                @Suppress("OVERRIDE_DEPRECATION")
                override fun onDeviceFound(intentSender: IntentSender) {
                    launcher.launch(IntentSenderRequest.Builder(intentSender).build())
                }

                //TODO: Handle association created call back on older versions

                @RequiresApi(Build.VERSION_CODES.TIRAMISU)
                override fun onAssociationCreated(newAssociation: AssociationInfo) {
                    if (!allowDuplicate) {
                        for (association in deviceManager.myAssociations) {
                            if (association.id != newAssociation.id && association.deviceMacAddress == newAssociation.deviceMacAddress) {
                                Log.i(TAG, "Removing duplicate device association")
                                deviceManager.disassociate(newAssociation.id)
                                return
                            }
                        }
                    }
                    updateDevices()
                    continuation.resume(AssociationInfoCompat(newAssociation))
                }

                override fun onFailure(error: CharSequence?) {
                    continuation.resume(null)
                }

            }, null)
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun disassociate(associationInfo: AssociationInfo) {
        deviceManager.disassociate(associationInfo.id)
        updateDevices()
    }

    fun disassociate(address: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            for (association in deviceManager.myAssociations) {
                if (association.address == address) {
                    deviceManager.disassociate(association.id)
                }
            }
        } else {
            deviceManager.disassociate(address)
        }
        updateDevices()
    }

    companion object {
        val AssociationInfo.address: String
            @RequiresApi(Build.VERSION_CODES.TIRAMISU)
            get() = deviceMacAddress!!.toString().uppercase()
    }
}