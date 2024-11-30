package com.lgauge.alphalink.data.model

data class CameraState(
    val address: String,
    val name: String,
    val connected: Boolean,
    val shutterActive: Boolean,
    val recording: Boolean,
) {
    override fun toString(): String {
        return name
    }
}