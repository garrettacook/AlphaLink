package com.lgauge.alphalink

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.os.Binder
import android.os.IBinder
import android.util.Log
import androidx.annotation.RequiresPermission
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.lgauge.alphalink.data.CameraRepository
import com.lgauge.alphalink.data.model.CameraResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration

private const val TAG = "BulbTimerService"

private const val TICKET_HOLDER = "BulbTimerService"

class BulbTimerService : Service() {

    private val job = SupervisorJob()
    private val scope = CoroutineScope(job)

    private val notificationManager: NotificationManager by lazy {
        getSystemService(NOTIFICATION_SERVICE) as NotificationManager
    }

    private val cameraRepository: CameraRepository by lazy {
        (application as AlphaLinkApplication).cameraRepository
    }

    data class BulbTimer(val address: String, val endTime: Long?)

    private val timerMutex = Mutex()
    private val _activeTimer = MutableStateFlow<BulbTimer?>(null)
    val activeTimer = _activeTimer.asStateFlow()

    private suspend fun runTimer(address: String, duration: Long) {
        if (ContextCompat.checkSelfPermission(
                applicationContext,
                Manifest.permission.BLUETOOTH_CONNECT
            ) != PERMISSION_GRANTED
        ) {
            Log.e(TAG, "Missing Bluetooth permission!")
            return
        }

        timerMutex.withLock {
            if (_activeTimer.value != null) {
                Log.w(TAG, "Another timer is already active!")
            }
            _activeTimer.value = BulbTimer(address, null)
        }

        cameraRepository.addTicket(address, TICKET_HOLDER)
        // wait for camera to be connected
        val camera = cameraRepository.cameras.map { it[address] }.filterNotNull()
            .first { it.connected }

        var endTime: Long
        timerMutex.withLock {
            endTime = System.currentTimeMillis() + duration
            _activeTimer.value = BulbTimer(address, endTime)
        }
        sendNotification(endTime, camera.name)

        doBulb(address, duration)

        cancelNotification()
        timerMutex.withLock {
            _activeTimer.value = null
        }
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private suspend fun doBulb(address: String, duration: Long): CameraResult {
        tryShutter(address)?.let { return it }
        delay(duration)
        tryShutter(address)?.let { return it }
        return CameraResult.SUCCESS
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private suspend fun tryShutter(address: String): CameraResult? {
        val result = cameraRepository.shutter(address)
        if (result != CameraResult.SUCCESS) {
            Log.w(TAG, "Shutter failed for address $address: $result")
            return result
        }
        return null
    }

    private fun sendNotification(endTime: Long, cameraName: String) {
        notificationManager.notify(
            NOTIFICATION_ID, NotificationCompat.Builder(applicationContext, NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(R.mipmap.alphalink_logo_trimmed)
                .setContentTitle("Bulb Timer")
                .setContentText(cameraName)
                .setOngoing(true)
                .setWhen(endTime)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
                .build()
        )
    }

    private fun cancelNotification() {
        notificationManager.cancel(NOTIFICATION_ID)
    }

    override fun onCreate() {
        notificationManager.createNotificationChannel(
            NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                "Bulb Timer",
                NotificationManager.IMPORTANCE_HIGH
            )
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.let {
            val address = it.getStringExtra(EXTRA_ADDRESS)
            val duration = it.getLongExtra(EXTRA_DURATION, 0)
            if (address != null && duration > 0) {
                scope.launch {
                    runTimer(address, duration)
                    stopSelf()
                }
            } else stopSelf()
        }
        return START_REDELIVER_INTENT
    }

    override fun onDestroy() {
        scope.launch(NonCancellable) {
            cameraRepository.removeAllTickets(TICKET_HOLDER)
        }
        job.cancel()
    }

    inner class LocalBinder : Binder() {
        val service = this@BulbTimerService
    }

    override fun onBind(intent: Intent): IBinder {
        return LocalBinder()
    }

    companion object {
        const val NOTIFICATION_CHANNEL_ID = "BULB_TIMER"
        const val NOTIFICATION_ID = 0xB

        const val EXTRA_ADDRESS = "address"
        const val EXTRA_DURATION = "duration"

        fun createIntent(context: Context, address: String, duration: Duration): Intent {
            val intent = Intent(context, BulbTimerService::class.java)
            intent.putExtra(EXTRA_ADDRESS, address)
            intent.putExtra(EXTRA_DURATION, duration.inWholeMilliseconds)
            return intent
        }
    }
}