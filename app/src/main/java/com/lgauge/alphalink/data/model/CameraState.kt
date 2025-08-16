package com.lgauge.alphalink.data.model

data class CameraState(
    val address: String,
    val name: String,
    val connected: Boolean,
    val batteryPercentage: Int,
    val shutterActive: Boolean,
    val recording: Boolean,
    val locationSynced: Boolean,
)