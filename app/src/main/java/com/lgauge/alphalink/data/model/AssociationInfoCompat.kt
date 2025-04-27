package com.lgauge.alphalink.data.model

import android.companion.AssociationInfo
import android.os.Build
import androidx.annotation.RequiresApi
import com.lgauge.alphalink.data.CompanionDevicesRepository.Companion.address

data class AssociationInfoCompat(val address: String, val name: String? = null) {

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    constructor(info: AssociationInfo) : this(info.address, info.displayName?.toString())

    override fun toString(): String {
        return name ?: address
    }

}