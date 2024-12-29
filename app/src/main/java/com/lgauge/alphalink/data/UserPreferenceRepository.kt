package com.lgauge.alphalink.data

import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.lgauge.alphalink.data.bluetooth.requireBluetoothAddress
import com.lgauge.alphalink.data.bluetooth.toAnonymizedAddress
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val TAG = "UserPreferenceRepository"

private fun <K, V : Any> Map<K, V?>.filterNotNullValues(): Map<K, V> {
    return filterValues { it != null }.mapValues { (_, v) -> v!! }
}

class UserPreferenceRepository(private val dataStore: DataStore<Preferences>) {

    private val deviceOrderKey = stringPreferencesKey("device_order")

    private val deviceOrder = dataStore.data.map { it.deviceOrder() }

    private fun Preferences.deviceOrder(): List<String> {
        return this[deviceOrderKey]?.split(' ') ?: emptyList()
    }

    suspend fun editDeviceOrder(mutator: MutableList<String>.() -> Unit) {
        dataStore.edit {
            val list = it.deviceOrder().toMutableList()
            mutator(list)
            it[deviceOrderKey] = list.joinToString(" ")
        }
    }

    fun <D> sortedDevices(devices: Map<String, D>): Flow<List<D>> {
        return deviceOrder.map { orderList ->
            val map = devices.toMutableMap()
            val list = ArrayList<D>(devices.size)

            orderList.forEach { address ->
                map.remove(address)?.let { list.add(it) }
            }
            map.forEach { (address, device) ->
                Log.w(TAG, "Device address ${toAnonymizedAddress(address)} not found in ordered list")
                list.add(device)
            }

            list
        }
    }

    private fun locationSyncKey(address: String) =
        booleanPreferencesKey(requireBluetoothAddress(address))

    fun isLocationSyncEnabled(address: String): Flow<Boolean> {
        val key = locationSyncKey(address)
        return dataStore.data.map { data ->
            data[key] ?: false
        }
    }

    fun isLocationSyncEnabled(addresses: Iterable<String>): Flow<Map<String, Boolean>> {
        val keys = addresses.associateWith(::locationSyncKey)
        return dataStore.data.map { data ->
            keys.mapValues { (_, v) -> data[v] }.filterNotNullValues()
        }
    }

    suspend fun setLocationSyncEnabled(address: String, enabled: Boolean = true) {
        val key = locationSyncKey(address)
        dataStore.edit {
            it[key] = enabled
        }
    }

    private val bulbDurationKey = longPreferencesKey("bulb_duration")

    val bulbDuration: Flow<Duration> = dataStore.data.map {
        it[bulbDurationKey]?.milliseconds ?: 30.seconds
    }

    suspend fun setBulbDuration(duration: Duration) {
        dataStore.edit {
            it[bulbDurationKey] = duration.inWholeMilliseconds
        }
    }

}