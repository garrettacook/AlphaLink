package com.lgauge.alphalink

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.content.pm.ServiceInfo
import android.location.Location
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.annotation.RequiresPermission
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.Granularity
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val TAG = "LocationSyncService"

private const val UPDATE_INTERVAL_MILLIS: Long = 10_000
private const val PRIORITY = Priority.PRIORITY_HIGH_ACCURACY

private const val TICKET_HOLDER = "LocationSyncService"

private val locationRequest by lazy {
    LocationRequest.Builder(PRIORITY, UPDATE_INTERVAL_MILLIS)
        .setGranularity(Granularity.GRANULARITY_FINE)
        .setWaitForAccurateLocation(true)
        .build()
}

class LocationSyncService : Service() {

    companion object {
        const val NOTIFICATION_CHANNEL_ID = "LOCATION_SERVICE"
        const val NOTIFICATION_ID = 100
    }

    private val notificationManager: NotificationManager by lazy {
        getSystemService(NOTIFICATION_SERVICE) as NotificationManager
    }

    private lateinit var application: AlphaLinkApplication

    private val scope = CoroutineScope(SupervisorJob())

    @RequiresPermission(value = "android.permission.BLUETOOTH_CONNECT")
    override fun onCreate() {
        Log.d(TAG, "onCreate()")
        application = getApplication() as AlphaLinkApplication

        notificationManager.createNotificationChannel(
            NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                "Location Sync Service",
                NotificationManager.IMPORTANCE_DEFAULT
            )
        )
    }

    private fun notificationBuilder(): NotificationCompat.Builder {
        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.notification_alphalink)
            .setContentTitle("Location Sync Service")
            .setOngoing(true)
    }

    private val notificationMutex = Mutex()
    private var previousSentTo: Set<String> = setOf()

    private suspend fun updateNotification(sentTo: Set<String>) {
        val connectedCameras = application.userPreferenceRepository.sortedDevices(
            application.cameraRepository.cameras.value
        ).first()

        val text = if (connectedCameras.isEmpty()) "No cameras connected" else {
            connectedCameras.joinToString("\n") {
                "${it.name}: ${if (it.address in sentTo) "Synced" else "Not synced!"}"
            }
        }

        notificationMutex.withLock {
            if ((sentTo - previousSentTo).isNotEmpty()) {
                // Sent to new camera
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(
                        this,
                        "Location info may not work when 'Bluetooth Rmt Ctrl' is on.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }

            notificationManager.notify(
                NOTIFICATION_ID, notificationBuilder()
                    .setOnlyAlertOnce(sentTo == previousSentTo)
                    .setContentText(text)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                    .build()
            )
            previousSentTo = sentTo
        }
    }

    private fun cancelNotification() {
        notificationManager.cancel(NOTIFICATION_ID)
    }

    @RequiresPermission(allOf = [Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.BLUETOOTH_CONNECT])
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "onStartCommand()")

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PERMISSION_GRANTED
            || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PERMISSION_GRANTED)
        ) {
            Log.w(TAG, "Aborting start due to missing permissions")
            return START_STICKY
        }

        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, notificationBuilder()
                .setContentText("Service started")
                .build(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                    or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        )

        scope.launch {
            application.companionDevicesRepository.devices.collectLatest { infos ->
                application.userPreferenceRepository.isLocationSyncEnabled(infos.map { it.address })
                    .collect {
                        it.forEach { (address, enabled) ->
                            if (enabled) {
                                application.cameraRepository.addTicket(address, TICKET_HOLDER)
                            } else {
                                application.cameraRepository.removeTicket(address, TICKET_HOLDER)
                            }
                        }
                    }
            }
        }

        scope.launch {
            application.cameraRepository.servicesDiscovered.collectLatest {
                pushLastLocation()
            }
        }

        startLocationUpdates()
        return START_STICKY
    }

    override fun onDestroy() {
        Log.d(TAG, "onDestroy()")
        cancelNotification()
        stopLocationUpdates()
        scope.launch(NonCancellable) {
            application.cameraRepository.removeAllTickets(TICKET_HOLDER)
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

        pushLastLocation()
        fusedLocationClient.requestLocationUpdates(locationRequest, this::updateLocation, null)
    }

    private fun stopLocationUpdates() {
        if (!receivingLocationUpdates) return
        receivingLocationUpdates = false

        Log.d(TAG, "Stopping location updates")

        fusedLocationClient.removeLocationUpdates(this::updateLocation)
    }

    @RequiresPermission(value = "android.permission.BLUETOOTH_CONNECT")
    private fun updateLocation(location: Location) {
        scope.launch(Dispatchers.IO) {

            val sentTo = application.cameraRepository.cameras.value.keys.map {
                async {
                    if (application.cameraRepository.updateLocation(it, location)) {
                        it
                    } else null
                }
            }.awaitAll().filterNotNull().toSet()

            updateNotification(sentTo)
        }
    }

    override fun onBind(intent: Intent?): IBinder? {
        return null
    }

}