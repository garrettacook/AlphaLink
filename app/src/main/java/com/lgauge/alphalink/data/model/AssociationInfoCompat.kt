package com.lgauge.alphalink.data.model

import android.companion.AssociationInfo
import com.lgauge.alphalink.data.CompanionDevicesRepository.Companion.address

data class AssociationInfoCompat(val address: String, val name: String? = null) {

    constructor(info: AssociationInfo) : this(info.address, info.displayName?.toString())

    override fun toString(): String {
        return name ?: address
    }

}