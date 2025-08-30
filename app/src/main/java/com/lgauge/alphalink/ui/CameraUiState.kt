package com.lgauge.alphalink.ui

data class CameraUiState(
    val address: String,
    val name: String,
    val connectionState: ConnectionState,
    val batteryPercentages: List<Int>?,
    val locationSyncEnabled: Boolean,
    val locationSyncState: SyncState,
    val shutterActive: Boolean,
    val recording: Boolean
)