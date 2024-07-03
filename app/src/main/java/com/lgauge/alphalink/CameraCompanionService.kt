package com.lgauge.alphalink

import android.companion.AssociationInfo
import android.companion.CompanionDeviceService
import android.util.Log

class CameraCompanionService : CompanionDeviceService() {

    companion object {
        const val TAG = "Camera Companion Service"
    }

    override fun onCreate() {
        Log.d(TAG, "onCreate")
    }

    override fun onDestroy() {
        Log.d(TAG, "onDestroy")
    }

    override fun onDeviceAppeared(associationInfo: AssociationInfo) {
        Log.d(TAG, "Device appeared: ${associationInfo.deviceMacAddress} (${associationInfo.displayName})")
    }

    override fun onDeviceDisappeared(associationInfo: AssociationInfo) {
        Log.d(TAG, "Device disappeared: ${associationInfo.deviceMacAddress} (${associationInfo.displayName})")
    }

}