package com.lgauge.alphalink.data

import android.bluetooth.le.ScanFilter
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.IntentSender
import android.util.Log
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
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

class CompanionDevicesRepository(private val deviceManager: CompanionDeviceManager) {

    private val _devices = MutableStateFlow(getMyAssociationsCompat())
    val devices = _devices.asStateFlow()

    private fun getMyAssociationsCompat(): List<AssociationInfoCompat> {
        return deviceManager.myAssociations.map(::AssociationInfoCompat)
    }

    private fun updateDevices() {
        _devices.value = getMyAssociationsCompat()
    }

    suspend fun associate(
        launcher: ActivityResultLauncher<IntentSenderRequest>,
        allowDuplicate: Boolean = false
    ): AssociationInfoCompat? {
        return suspendCancellableCoroutine { continuation ->
            deviceManager.associate(PAIRING_REQUEST, object : CompanionDeviceManager.Callback() {

                override fun onAssociationPending(intentSender: IntentSender) {
                    launcher.launch(IntentSenderRequest.Builder(intentSender).build())
                }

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

    fun disassociate(associationInfo: AssociationInfo) {
        deviceManager.disassociate(associationInfo.id)
        updateDevices()
    }

    fun disassociate(address: String) {
        for (association in deviceManager.myAssociations) {
            if (association.address == address) {
                deviceManager.disassociate(association.id)
            }
        }
        updateDevices()
    }

    companion object {
        val AssociationInfo.address: String
            get() = deviceMacAddress!!.toString().uppercase()
    }
}