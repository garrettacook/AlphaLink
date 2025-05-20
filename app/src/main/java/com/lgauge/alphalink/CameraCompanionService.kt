package com.lgauge.alphalink

import android.companion.AssociationInfo
import android.companion.CompanionDeviceService
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import com.lgauge.alphalink.data.bluetooth.toAnonymizedAddress
import com.lgauge.alphalink.data.model.AssociationInfoCompat

private const val TAG = "Camera Companion Service"

@RequiresApi(Build.VERSION_CODES.S)
class CameraCompanionService : CompanionDeviceService() {

    override fun onCreate() {
        Log.d(TAG, "onCreate()")
    }

    override fun onDestroy() {
        Log.d(TAG, "onDestroy()")
    }

    private fun logAssociation(prefix: String, info: AssociationInfoCompat) {
        Log.i(TAG, prefix + toAnonymizedAddress(info.address) + info.name?.let { " ($it)" }.orEmpty())
    }

    private fun logDeviceAppeared(info: AssociationInfoCompat) {
        logAssociation("Device appeared: ", info)
    }

    private fun logDeviceDisappeared(info: AssociationInfoCompat) {
        logAssociation("Device disappeared: ", info)
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun onDeviceAppeared(associationInfo: AssociationInfo) {
        logDeviceAppeared(AssociationInfoCompat(associationInfo))
    }

    // for API level <= 32
    @Suppress("OVERRIDE_DEPRECATION")
    override fun onDeviceAppeared(address: String) {
        logDeviceAppeared(AssociationInfoCompat(address))
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun onDeviceDisappeared(associationInfo: AssociationInfo) {
        logDeviceDisappeared(AssociationInfoCompat(associationInfo))
    }

    // for API level <= 32
    @Suppress("OVERRIDE_DEPRECATION")
    override fun onDeviceDisappeared(address: String) {
        logDeviceDisappeared(AssociationInfoCompat(address))
    }

}