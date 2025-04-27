package com.lgauge.alphalink

import android.companion.AssociationInfo
import android.companion.CompanionDeviceService
import android.util.Log
import com.lgauge.alphalink.data.bluetooth.toAnonymizedAddress
import com.lgauge.alphalink.data.model.AssociationInfoCompat

private const val TAG = "Camera Companion Service"

class CameraCompanionService : CompanionDeviceService() {

    override fun onCreate() {
        Log.d(TAG, "onCreate()")
    }

    override fun onDestroy() {
        Log.d(TAG, "onDestroy()")
    }

    private fun logAssociation(prefix: String, associationInfo: AssociationInfo) {
        val info = AssociationInfoCompat(associationInfo)
        Log.i(TAG, prefix + toAnonymizedAddress(info.address) + info.name?.let { " ($it)" }.orEmpty())
    }

    override fun onDeviceAppeared(associationInfo: AssociationInfo) {
        logAssociation("Device appeared: ", associationInfo)
    }

    override fun onDeviceDisappeared(associationInfo: AssociationInfo) {
        logAssociation("Device disappeared: ", associationInfo)
    }

}