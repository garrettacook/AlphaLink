package com.lgauge.alphalink.data

import android.Manifest
import android.annotation.SuppressLint
import android.location.Location
import android.util.Log
import androidx.annotation.RequiresPermission
import com.lgauge.alphalink.data.bluetooth.SonyCameraBluetoothDataSource
import com.lgauge.alphalink.data.bluetooth.requireBluetoothAddress
import com.lgauge.alphalink.data.bluetooth.toAnonymizedAddress
import com.lgauge.alphalink.data.model.CameraResult
import com.lgauge.alphalink.data.model.CameraState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val TAG = "CameraRepository"

class CameraRepository(
    private val scope: CoroutineScope,
    private val dataSourceFactory: (String) -> SonyCameraBluetoothDataSource
) {

    private val ticketMutex = Mutex()
    private val tickets = mutableMapOf<String, MutableSet<String>>()
    private val dataSources = MutableStateFlow(mapOf<String, SonyCameraBluetoothDataSource>())

    @OptIn(ExperimentalCoroutinesApi::class)
    val servicesDiscovered = dataSources.map { sources ->
        sources.map { (key, value) ->
            value.servicesDiscovered.filter { it }.map { key }
        }
    }.flatMapLatest { it.merge() }

    @OptIn(ExperimentalCoroutinesApi::class)
    val cameras: StateFlow<Map<String, CameraState>> = dataSources.map { sources ->
        sources.map { (key, value) ->
            combine(
                value.connected,
                value.batteryPercentages,
                value.shutterActive,
                value.recording,
                value.locationSynced,
            ) { connected, batteryPercentages, shutterActive, recording, locationSynced ->
                CameraState(
                    key,
                    value.getName(),
                    connected,
                    batteryPercentages,
                    shutterActive,
                    recording,
                    locationSynced
                )
            }
        }
    }.flatMapLatest { stateFlows ->
        if (stateFlows.isEmpty()) flowOf(emptyMap())
        else combine(stateFlows) { it.associateBy(CameraState::address) }
    }.stateIn(scope, SharingStarted.Eagerly, emptyMap())

    private fun logTickets() {
        val anonymizedTickets = tickets.mapKeys { (address, _) ->
            toAnonymizedAddress(address)
        }
        Log.d(TAG, "Tickets: $anonymizedTickets")
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun addTicket(address: String, holder: String) {
        Log.d(TAG, "Add ticket: ${toAnonymizedAddress(address)} for $holder")
        requireBluetoothAddress(address)
        scope.launch(Dispatchers.Default) {
            ticketMutex.withLock {
                tickets.computeIfAbsent(address) { mutableSetOf() }
                tickets[address]!!.add(holder)

                dataSources.updateAndGet {
                    if (address !in it) {
                        it + (address to dataSourceFactory(address))
                    } else it
                }[address]?.connect(true)

                logTickets()
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun removeTicket(address: String, holder: String) {
        Log.d(TAG, "Remove ticket: ${toAnonymizedAddress(address)} for $holder")
        requireBluetoothAddress(address)
        scope.launch(Dispatchers.Default) {
            ticketMutex.withLock {
                if (tickets[address]?.remove(holder) != true) return@launch

                if (tickets[address]?.isEmpty() == true) {
                    tickets.remove(address)

                    dataSources.getAndUpdate { it - address }[address]?.close()
                }

                logTickets()
            }
        }
    }

    suspend fun removeAllTickets(holder: String) {
        Log.d(TAG, "Remove all tickets: for $holder")
        lateinit var tickets: Map<String, Set<String>>
        ticketMutex.withLock {
            tickets = this.tickets
        }

        for (address in tickets.keys) {
            removeTicket(address, holder)
        }
    }

    private inline fun <T> dataSourceCall(
        address: String,
        default: T,
        function: SonyCameraBluetoothDataSource.() -> T
    ): T {
        return dataSources.value[address]?.let(function) ?: default
    }

    private inline fun dataSourceCall(
        address: String,
        function: SonyCameraBluetoothDataSource.() -> CameraResult
    ): CameraResult {
        return dataSourceCall(address, CameraResult.NO_CAMERA, function)
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun subscribeToRemoteControlNotifications(address: String): Boolean {
        return dataSourceCall(address, false) {
            subscribeToRemoteControlNotifications()
        }
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun enableLocationUpdates(address: String, enable: Boolean = true): Boolean {
        return dataSourceCall(address, false) {
            enableLocationUpdates(enable)
        }
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun updateLocation(address: String, location: Location): Boolean {
        return dataSourceCall(address, false) {
            updateLocation(location)
        }
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun focus(address: String): CameraResult {
        return dataSourceCall(address) {
            focus()
        }
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun shutter(address: String): CameraResult {
        return dataSourceCall(address) {
            shutter()
        }
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    suspend fun toggleRecording(address: String): CameraResult {
        return dataSourceCall(address) {
            toggleRecording()
        }
    }

}