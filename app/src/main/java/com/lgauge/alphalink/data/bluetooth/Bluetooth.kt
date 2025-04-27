package com.lgauge.alphalink.data.bluetooth

import android.bluetooth.BluetoothAdapter.checkBluetoothAddress
import android.bluetooth.BluetoothGattCharacteristic
import java.util.UUID

fun requireBluetoothAddress(address: String): String {
    require(checkBluetoothAddress(address)) {
        "Invalid Bluetooth address"
    }
    return address
}

fun toAnonymizedAddress(address: String): String? {
    if (address.length != 17) return null
    return "XX:XX:XX:XX" + address.substring(11)
}

fun BluetoothGattCharacteristic.containsProperty(property: Int) = properties and property != 0

fun bluetoothUUID(id: String): UUID = UUID.fromString("0000$id-0000-1000-8000-00805f9b34fb")
val CCCD_UUID = bluetoothUUID("2902")