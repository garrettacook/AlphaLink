package com.lgauge.alphalink

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.IBinder
import android.util.Log
import androidx.annotation.RequiresPermission
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.lgauge.alphalink.data.CameraRepository
import com.lgauge.alphalink.data.model.CameraResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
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

    private var delayJob: Job? = null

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

        doBulb(address, duration)

        cameraRepository.removeTicket(address, TICKET_HOLDER)

        timerMutex.withLock {
            _activeTimer.value = null
        }
    }

    fun interrupt() {
        Log.d(TAG, "INTERRUPT! $delayJob")
        delayJob?.cancel()
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private suspend fun doBulb(address: String, duration: Long) {

        // wait for camera to be connected
        val camera = cameraRepository.cameras.map { it[address] }.filterNotNull()
            .first { it.connected }

        tryShutter(address)?.let { return }

        val job = scope.launch {
            delay(duration)
            delay(500)
        }
        delayJob = job

        var endTime: Long
        timerMutex.withLock {
            endTime = System.currentTimeMillis() + duration
            _activeTimer.value = BulbTimer(address, endTime)
        }
        updateNotification(endTime, camera.name)

        job.join()
        delayJob = null

        tryShutter(address)?.let { return }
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

    private fun buildNotificaton(builderBlock: NotificationCompat.Builder.() -> Unit): Notification {
        return NotificationCompat.Builder(this, BULB_TIMER_CHANNEL_ID)
                .setSmallIcon(R.mipmap.alphalink_logo_trimmed)
                .setContentTitle("Bulb Timer")
                .setOngoing(true)
            .apply(builderBlock)
            .build()
    }

    private fun updateNotification(endTime: Long, cameraName: String) {
        notificationManager.notify(BULB_TIMER_NOTIFICATION_ID, buildNotificaton {
            setContentText(cameraName)
            setWhen(endTime)
            setUsesChronometer(true)
            setChronometerCountDown(true)
            setSilent(true)
        })
    }

    private fun cancelNotification() {
        notificationManager.cancel(BULB_TIMER_NOTIFICATION_ID)
    }

    override fun onCreate() {
        notificationManager.createNotificationChannel(
            NotificationChannel(
                BULB_TIMER_CHANNEL_ID,
                "Bulb Timer",
                NotificationManager.IMPORTANCE_DEFAULT
            )
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.let {
            startForeground(BULB_TIMER_NOTIFICATION_ID, buildNotificaton {
                setContentText("Connecting to camera...")
            }, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)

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
        cancelNotification()
        job.cancel()
        scope.launch(NonCancellable) {
            cameraRepository.removeAllTickets(TICKET_HOLDER)
        }
    }

    inner class LocalBinder : Binder() {
        val service = this@BulbTimerService
    }

    override fun onBind(intent: Intent): IBinder {
        return LocalBinder()
    }

    companion object {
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