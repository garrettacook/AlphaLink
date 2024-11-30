package com.lgauge.alphalink.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import com.lgauge.alphalink.data.bluetooth.requireBluetoothAddress
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class UserPreferenceRepository(private val dataStore: DataStore<Preferences>) {

    private fun locationSyncKey(address: String) =
        booleanPreferencesKey(requireBluetoothAddress(address))

    private fun orderKey(address: String) =
        intPreferencesKey("order_${requireBluetoothAddress(address)}")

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

    fun <D> sortedDevices(iterable: Iterable<D>, addressSelector: (D) -> String): Flow<List<D>> {
        return dataStore.data.map { data ->
            iterable.sortedByDescending {
                data[orderKey(addressSelector(it))]
            }
        }
    }

}

private fun <K, V : Any> Map<K, V?>.filterNotNullValues(): Map<K, V> {
    return filterValues { it != null }.mapValues { (_, v) -> v!! }
}