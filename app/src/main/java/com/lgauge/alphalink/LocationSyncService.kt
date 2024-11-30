package com.lgauge.alphalink

import android.Manifest
import android.app.NotificationManager
import android.app.Service
import android.companion.CompanionDeviceManager
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.annotation.RequiresPermission
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.datastore.preferences.core.booleanPreferencesKey
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.Granularity
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

const val UPDATE_INTERVAL_MILLIS: Long = 10_000
const val PRIORITY = Priority.PRIORITY_HIGH_ACCURACY

private val locationRequest by lazy {
    LocationRequest.Builder(PRIORITY, UPDATE_INTERVAL_MILLIS)
        .setGranularity(Granularity.GRANULARITY_FINE)
        .setWaitForAccurateLocation(true)
        .build()
}

class LocationSyncService : Service() {

    companion object {
        const val TAG = "Location Sync Service"
        const val NOTIFICATION_ID = 100
    }

    private val deviceManager: CompanionDeviceManager by lazy {
        getSystemService(COMPANION_DEVICE_SERVICE) as CompanionDeviceManager
    }

    private val notificationManager: NotificationManager by lazy {
        getSystemService(NOTIFICATION_SERVICE) as NotificationManager
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var cameraService: CameraService? = null

    private val serviceConnection: ServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            val camService = (service as CameraService.LocalBinder).getService()
            cameraService = camService
            scope.launch {
                camService.suspendForEachCamera { subscribeToCamera(it) }
                scope.launch {
                    camService.newCameraFlow.collect { subscribeToCamera(it) }
                }

                applicationContext.dataStore.data.collect { preferences ->
                    Log.d(TAG, "Initial preferences check")
                    if (checkSelfPermission(
                            Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
                    ) {
                        deviceManager.myAssociations.forEach {
                            val address = it.deviceMacAddress.toString().uppercase()
                            val key = booleanPreferencesKey(address)
                            Log.d(TAG, "preferences[$address] = ${preferences[key]}")
                            if (preferences[key] == true) {
                                Log.d(TAG, "Connecting to $address")
                                camService.connect(address)
                            }
                        }
                    }
                }
            }
        }

        private suspend fun subscribeToCamera(camera: Camera) {
            scope.launch {
                camera.locationSyncEnabledFlow().collect { enabled ->
                    Log.d(TAG, "Location sync enabled collected for $camera: $enabled")

                    val updatesEnabled = enabled && receivingLocationUpdates
                            && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

                    scope.launch {
                        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
                            camera.enableLocationUpdates(updatesEnabled)
                        }
                    }

                    if (updatesEnabled) {
                        pushLastLocation()
                    }
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            cameraService = null
        }
    }

    override fun onCreate() {
        Log.d(TAG, "onCreate()")
    }

    private fun notificationBuilder(): NotificationCompat.Builder {
        return NotificationCompat.Builder(this, MainActivity.LOCATION_SERVICE_CHANNEL_ID)
            .setSmallIcon(R.mipmap.alphalink_logo_trimmed)
            .setContentTitle("Location Sync Service")
            .setOngoing(true)
    }

    private var previousSentTo: Set<String> = setOf()

    private fun updateNotification(sentTo: Set<String>) {
        val connectedCameras = cameraService?.getCameras()?.sortedBy { it.toString() }

        val text = if (connectedCameras?.isEmpty() != false) "No cameras connected" else {
            connectedCameras.joinToString("\n") {
                "${it}: ${if (it.address in sentTo) "Synced" else "Not synced!"}"
            }
        }

        if ((sentTo - previousSentTo).isNotEmpty()) {
            // Sent to new camera
            Handler(Looper.getMainLooper()).post {
                Toast.makeText(this, "Location info may not work when 'Bluetooth Rmt Ctrl' is on.", Toast.LENGTH_LONG).show()
            }
        }

        notificationManager.notify(NOTIFICATION_ID, notificationBuilder()
            .setOnlyAlertOnce(sentTo == previousSentTo)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .build()
        )
        previousSentTo = sentTo
    }

    private fun cancelNotification() {
        notificationManager.cancel(NOTIFICATION_ID)
    }

    @RequiresPermission(Manifest.permission.ACCESS_FINE_LOCATION)
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "onStartCommand()")

        val cameraServiceIntent = Intent(this, CameraService::class.java)
        bindService(cameraServiceIntent, serviceConnection, BIND_AUTO_CREATE)

        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, notificationBuilder()
                .setContentText("Service started")
                .build(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                    or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        )

        startLocationUpdates()
        return START_STICKY
    }

    override fun onDestroy() {
        Log.d(TAG, "onDestroy()")
        cancelNotification()
        runBlocking {
            stopLocationUpdates()
        }
        scope.cancel()
    }

    private val fusedLocationClient: FusedLocationProviderClient by lazy {
        LocationServices.getFusedLocationProviderClient(this)
    }

    private var receivingLocationUpdates = false

    @RequiresPermission(Manifest.permission.ACCESS_FINE_LOCATION)
    private fun pushLastLocation() {
        Log.d(TAG, "Pushing last location")
        fusedLocationClient.lastLocation.addOnSuccessListener { it?.let(this::updateLocation) }
    }

    @RequiresPermission(Manifest.permission.ACCESS_FINE_LOCATION)
    private fun startLocationUpdates() {
        if (receivingLocationUpdates) return
        receivingLocationUpdates = true

        Log.d(TAG, "Starting location updates")

        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
            cameraService?.forEachCamera {
                scope.launch(Dispatchers.IO) {
                    if (it.locationSyncEnabledFlow().first()) {
                        it.enableLocationUpdates(true)
                    }
                }
            }
        }

        pushLastLocation()
        fusedLocationClient.requestLocationUpdates(locationRequest, this::updateLocation, null)
    }

    private suspend fun stopLocationUpdates() {
        if (!receivingLocationUpdates) return
        receivingLocationUpdates = false;

        Log.d(TAG, "Stopping location updates")

        fusedLocationClient.removeLocationUpdates(this::updateLocation)

        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
            cameraService?.suspendForEachCamera {
                it.enableLocationUpdates(false)
            }
        }
    }

    @RequiresPermission(value = "android.permission.BLUETOOTH_CONNECT")
    private fun updateLocation(location: Location) {
        scope.launch(Dispatchers.IO) {
            val sentTo: MutableSet<String> = mutableSetOf()

            cameraService?.suspendForEachCamera {
                if (it.locationSyncEnabledFlow().first()) {
                    if (it.updateLocation(location)) {
                        sentTo.add(it.address)
                    }
                }
            }

            updateNotification(sentTo)
        }
    }

    override fun onBind(intent: Intent?): IBinder? {
        return null
    }

}