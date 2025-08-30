package com.lgauge.alphalink.data.model

data class CameraState(
    val address: String,
    val name: String,
    val connected: Boolean,
    val batteryPercentages: List<Int>?,
    val shutterActive: Boolean,
    val recording: Boolean,
    val locationSynced: Boolean,
)