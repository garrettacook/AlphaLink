package com.lgauge.alphalink

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.IBinder
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FabPosition
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.isGranted
import com.google.accompanist.permissions.rememberPermissionState
import com.lgauge.alphalink.data.model.CameraResult
import com.lgauge.alphalink.ui.CameraUiState
import com.lgauge.alphalink.ui.CamerasViewModel
import com.lgauge.alphalink.ui.ConnectionState
import com.lgauge.alphalink.ui.ReorderableLazyColumn
import com.lgauge.alphalink.ui.SyncState
import com.lgauge.alphalink.ui.theme.AlphaLinkTheme
import com.lgauge.alphalink.ui.theme.Bluetooth
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private const val BATTERY_RED_PERCENT = 15

class MainActivity : ComponentActivity() {

    private val bulbTimerService = MutableStateFlow<BulbTimerService?>(null)

    private val bulbTimerConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            bulbTimerService.value = (service as BulbTimerService.LocalBinder).service
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            bulbTimerService.value = null
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        //enableEdgeToEdge()
        setContent {
            AlphaLinkTheme {
                val activeBulbTimer by bulbTimerService.flatMapLatest {
                    it?.activeTimer ?: MutableStateFlow(null)
                }.collectAsStateWithLifecycle(null)

                Devices(activeBulbTimer = activeBulbTimer, cancelBulbTimer = {
                    bulbTimerService.value?.interrupt()
                })
            }
        }
    }

    override fun onStart() {
        super.onStart()

        val intent = Intent(this, BulbTimerService::class.java)
        bindService(intent, bulbTimerConnection, BIND_ABOVE_CLIENT)
    }

    override fun onStop() {
        super.onStop()

        unbindService(bulbTimerConnection)
    }

    companion object {
        fun pendingIntentForNotification(context: Context): PendingIntent {
            return PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                },
                PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalPermissionsApi::class)
@Composable
fun Devices(
    modifier: Modifier = Modifier,
    camerasViewModel: CamerasViewModel = viewModel(factory = CamerasViewModel.Factory),
    activeBulbTimer: BulbTimerService.BulbTimer? = null,
    cancelBulbTimer: () -> Unit = { }
) {

    val cameras by camerasViewModel.cameras.collectAsStateWithLifecycle(emptyMap())
    val selectedAddress by camerasViewModel.selectedAddress.collectAsStateWithLifecycle()

    val bluetoothPermissionState = rememberPermissionState(Manifest.permission.BLUETOOTH_CONNECT)

    Scaffold(modifier = modifier,
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Row {
                        Image(
                            painterResource(R.mipmap.alphalink_logo_trimmed), null,
                            modifier = Modifier
                                .size(65.dp)
                                .padding(5.dp)
                        )
                        Text(
                            stringResource(R.string.app_name),
                            modifier = Modifier.align(Alignment.CenterVertically)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            )
        },
        bottomBar = {
            val bulbDuration by camerasViewModel.bulbDuration.collectAsStateWithLifecycle(30.seconds)

            RemoteControlButtons(
                modifier = Modifier
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .padding(8.dp),
                camera = selectedAddress?.let { cameras[it] },
                permissionGranted = bluetoothPermissionState.status.isGranted,
                focus = { camerasViewModel.focus() },
                shutter = { camerasViewModel.shutter() },
                record = { camerasViewModel.toggleRecording() },
                bulbDuration = bulbDuration,
                onBulbDurationChange = { camerasViewModel.setBulbDuration(it) },
                activeBulbTimer = activeBulbTimer,
                startBulbTimer = { camerasViewModel.startBulbTimer() },
                cancelBulbTimer = cancelBulbTimer,
            )
        },
        floatingActionButtonPosition = FabPosition.Center,
        floatingActionButton = {
            val launcher =
                rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {

                }
            FloatingActionButton(onClick = { camerasViewModel.addDevice(launcher) }) {
                Icon(Icons.Filled.Add, "Add device")
            }
        },
        content = { innerPadding ->
            Column(modifier = Modifier.padding(innerPadding)) {
                val sortedCameras by camerasViewModel.sortedCameras.collectAsStateWithLifecycle(
                    emptyList()
                )

                val context = LocalContext.current
                DeviceList(
                    cameras = sortedCameras,
                    onMoveCamera = { fromAddress, toAddress ->
                        camerasViewModel.moveDevice(fromAddress, toAddress)
                    },
                    selectedDevice = selectedAddress,
                    selectDevice = {
                        if (ContextCompat.checkSelfPermission(
                                context,
                                bluetoothPermissionState.permission
                            ) == PERMISSION_GRANTED
                        ) {
                            camerasViewModel.select(it)
                            if (it != null) {
                                Toast.makeText(
                                    context,
                                    "Ensure ${cameras[it]?.name} bluetooth remote control is active",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        } else {
                            //TODO: Select device after permission granted?
                            bluetoothPermissionState.launchPermissionRequest()
                        }
                    },
                    removeDevice = { camerasViewModel.removeDevice(it) },
                    setLocationSyncEnabled = { address, enabled ->
                        camerasViewModel.setLocationSyncEnabled(address, enabled)
                    }
                )
            }
        }
    )
}

@Composable
fun RemoteControlButtons(
    camera: CameraUiState?,
    permissionGranted: Boolean,
    modifier: Modifier = Modifier,
    focus: suspend () -> CameraResult,
    shutter: suspend () -> CameraResult,
    record: suspend () -> CameraResult,
    bulbDuration: Duration,
    onBulbDurationChange: (Duration) -> Unit,
    activeBulbTimer: BulbTimerService.BulbTimer?,
    startBulbTimer: () -> Unit,
    cancelBulbTimer: () -> Unit
) {
    val enabled = permissionGranted && camera?.connectionState == ConnectionState.CONNECTED

    val context = LocalContext.current
    fun onError(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        ToneGenerator(AudioManager.STREAM_MUSIC, 100)
            .startTone(ToneGenerator.TONE_PROP_NACK)
    }

    val scope = rememberCoroutineScope()
    fun tryCall(function: suspend () -> CameraResult) {
        scope.launch {
            val result = function()
            if (result != CameraResult.SUCCESS) {
                onError(
                    when (result) {
                        CameraResult.NO_CAMERA -> "No camera?!"
                        CameraResult.PERMISSION_DENIED -> "Bluetooth permission denied"
                        CameraResult.CHARACTERISTIC_MISSING -> "Not supported by camera"
                        CameraResult.REMOTE_CONTROL_DISABLED -> "Remote control off"
                        CameraResult.FAILED -> "Failed to focus"
                        else -> "Unknown error"
                    }
                )
            }
        }
    }

    Column(modifier = modifier) {
        var bulbModeEnabled by rememberSaveable {
            mutableStateOf(false)
        }

        BulbModeSettings(
            modifier = Modifier.padding(horizontal = 16.dp),
            endTime = activeBulbTimer?.endTime,
            enabled = bulbModeEnabled,
            onEnableChange = { bulbModeEnabled = it },
            durationSeconds = bulbDuration.inWholeSeconds.toInt(),
            onDurationSecondsChangeFinished = { onBulbDurationChange(it.seconds) }
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            RemoteControlButton(
                text = "AF-ON",
                enabled = enabled,
                onClick = { tryCall(focus) }
            )

            val shutterActive = camera?.shutterActive == true
            RemoteControlButton(
                text = if (shutterActive) "Wait\nor End\nBULB" else "Shutter",
                enabled = enabled && (bulbDuration.isPositive() || !bulbModeEnabled || activeBulbTimer != null),
                onClick = {
                    if (activeBulbTimer != null) cancelBulbTimer()
                    else if (bulbModeEnabled) startBulbTimer()
                    else tryCall(shutter)
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (shutterActive) Color.DarkGray else Color.White,
                    contentColor = if (shutterActive) Color.White else Color.Black
                )
            )

            val recording = camera?.recording == true
            RemoteControlButton(
                text = if (recording) "Stop" else "Record",
                enabled = enabled,
                onClick = { tryCall(record) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (recording) Color.DarkGray else Color.Red,
                    contentColor = Color.White
                )
            )
        }
    }
}

@Composable
fun RemoteControlButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    colors: ButtonColors = ButtonDefaults.buttonColors(),
    enabled: Boolean = true
) {
    Button(
        modifier = modifier.size(100.dp),
        border = BorderStroke(2.dp, Color.Black),
        contentPadding = PaddingValues(),
        colors = colors,
        enabled = enabled,
        onClick = onClick
    ) {
        Text(text, textAlign = TextAlign.Center, color = LocalContentColor.current)
    }
}

@Composable
fun DurationText(modifier: Modifier = Modifier, totalSeconds: Int) {
    Text(modifier = modifier, text = "%02d:%02d".format(totalSeconds / 60, totalSeconds % 60))
}

@Composable
fun BulbModeAlertDialog(
    onDismissRequest: () -> Unit,
    onConfirmation: () -> Unit
) {
    AlertDialog(
        icon = {
            Icon(Icons.Default.Info, contentDescription = "Information Icon")
        },
        title = {
            Text(text = "BULB Mode")
        },
        text = {
            Text(text = "Make sure the camera is in BULB mode.")
        },
        onDismissRequest = onDismissRequest,
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirmation()
                }
            ) {
                Text("Confirm")
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    onDismissRequest()
                }
            ) {
                Text("Cancel")
            }
        }
    )
}

@Composable
fun BulbModeSettings(modifier: Modifier = Modifier, endTime: Long?, enabled: Boolean = true, onEnableChange: (Boolean) -> Unit, durationSeconds: Int, onDurationSecondsChangeFinished: (Int) -> Unit) {
    var seconds by remember(durationSeconds) {
        mutableIntStateOf(durationSeconds)
    }

    var dialogOpen by remember {
        mutableStateOf(false)
    }

    if (dialogOpen) {
        BulbModeAlertDialog(
            onDismissRequest = { dialogOpen = false },
            onConfirmation = {
                dialogOpen = false
                onEnableChange(true)
            }
        )
    }

    Column(modifier = modifier.animateContentSize()) {
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text(
                modifier = Modifier.align(Alignment.CenterStart),
                text = "BULB Timer"
            )

            if (enabled || endTime != null) {
                endTime?.let {
                    CountdownTimer(endTime = it) { secondsRemaining ->
                        DurationText(totalSeconds = secondsRemaining)
                    }
                } ?: DurationText(totalSeconds = seconds)
            }

            Switch(modifier = Modifier.align(Alignment.CenterEnd),
                checked = enabled, onCheckedChange = {
                    if (it) dialogOpen = true
                    else onEnableChange(false)
                },
                enabled = endTime == null
            )
        }

        if (enabled) {
            DurationSliders(
                totalSeconds = seconds,
                onTotalSecondsChange = {
                    seconds = it
                },
                onTotalSecondsChangeFinished = {
                    onDurationSecondsChangeFinished(seconds)
                },
                enabled = endTime == null
            )
        } else {
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
fun CountdownTimer(endTime: Long, onEnd: () -> Unit = {}, content: @Composable (Int) -> Unit) {
    var secondsRemaining: Int by remember(endTime) {
        mutableIntStateOf((endTime - System.currentTimeMillis()).toInt() / 1000)
    }

    LaunchedEffect(endTime) {
        while (true) {
            delay(1000)
            if (--secondsRemaining < 0) {
                onEnd()
                cancel()
            }
        }
    }

    content(secondsRemaining.coerceAtLeast(0))
}

@Composable
fun DurationSliders(
    modifier: Modifier = Modifier,
    totalSeconds: Int, onTotalSecondsChange: (Int) -> Unit,
    enabled: Boolean = true,
    onTotalSecondsChangeFinished: () -> Unit = { }
) {
    Column(modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "Minutes", textAlign = TextAlign.End, modifier = Modifier
                    .defaultMinSize(minWidth = 80.dp)
                    .padding(end = 8.dp)
            )
            IntSlider( // Minutes
                value = totalSeconds / 60,
                onValueChange = { onTotalSecondsChange((totalSeconds % 60) + 60 * it) },
                valueRange = 0..59,
                enabled = enabled,
                onValueChangeFinished = onTotalSecondsChangeFinished
            )

        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "Seconds", textAlign = TextAlign.End, modifier = Modifier
                    .defaultMinSize(minWidth = 80.dp)
                    .padding(end = 8.dp)
            )
            IntSlider( // Seconds
                value = totalSeconds % 60,
                onValueChange = { onTotalSecondsChange(it + 60 * (totalSeconds / 60)) },
                valueRange = 0..59,
                enabled = enabled,
                onValueChangeFinished = onTotalSecondsChangeFinished
            )
        }
    }
}

@Composable
fun IntSlider(
    modifier: Modifier = Modifier,
    value: Int, onValueChange: (Int) -> Unit,
    valueRange: ClosedRange<Int>,
    enabled: Boolean = true,
    onValueChangeFinished: () -> Unit = { }
) {
    Slider(
        modifier = modifier,
        value = value.toFloat(), onValueChange = { onValueChange(it.toInt()) },
        valueRange = valueRange.start.toFloat()..valueRange.endInclusive.toFloat(),
        steps = valueRange.endInclusive - valueRange.start + 1,
        enabled = enabled,
        onValueChangeFinished = { onValueChangeFinished() }
    )
}

@Composable
fun DeviceList(
    cameras: List<CameraUiState>,
    onMoveCamera: (fromAddress: String, toAddress: String) -> Unit,
    selectedDevice: String?, selectDevice: (String?) -> Unit,
    removeDevice: (String) -> Unit,
    setLocationSyncEnabled: (String, Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    if (cameras.isEmpty()) {
        Box(
            modifier = modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Text("No devices")
        }
    } else {
        ReorderableLazyColumn(
            cameras,
            key = { it.address },
            onMove = onMoveCamera,
            modifier = modifier
                .fillMaxHeight()
                .padding(vertical = 4.dp)
        ) { camera, itemModifier, interactionSource ->
            Device(
                modifier = itemModifier,
                camera = camera,
                interactionSource = interactionSource,
                selected = camera.address == selectedDevice,
                select = { selectDevice(camera.address) },
                deselect = { selectDevice(null) },
                remove = { removeDevice(camera.address) },
                setLocationSyncEnabled = { setLocationSyncEnabled(camera.address, it) }
            )
        }
    }
}

@Composable
fun Device(
    camera: CameraUiState,
    interactionSource: MutableInteractionSource,
    selected: Boolean, select: () -> Unit, deselect: () -> Unit,
    remove: () -> Unit,
    setLocationSyncEnabled: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    fun isPermissionGranted(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(context, permission) == PERMISSION_GRANTED
    }

    val requestBluetoothPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) select()
    }

    Card(
        interactionSource = interactionSource,
        modifier = modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        onClick = {
            if (!selected) {
                if (isPermissionGranted(Manifest.permission.BLUETOOTH_CONNECT)) {
                    select()
                } else {
                    requestBluetoothPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                }
            } else {
                deselect()
            }
        },
        border = if (selected) BorderStroke(4.dp, MaterialTheme.colorScheme.primary) else null
    ) {
        Row(
            modifier = Modifier.padding(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = remove) {
                Icon(Icons.Filled.Delete, "Forget device", tint = Color.Red)
            }

            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(camera.name)

                val padding = Modifier.padding(start = 4.dp)
                when (camera.connectionState) {
                    ConnectionState.CONNECTED -> Icon(
                        painterResource(R.drawable.baseline_bluetooth_connected_24),
                        "Connected", tint = Bluetooth,
                        modifier = padding
                    )

                    ConnectionState.SEARCHING -> Icon(
                        painterResource(R.drawable.baseline_bluetooth_searching_24),
                        "Searching", tint = Color.Gray,
                        modifier = padding
                    )

                    ConnectionState.DISCONNECTED -> {}
                }

                when (camera.batteryPercentages?.size) {
                    null -> {}
                    0 -> Icon(
                        painterResource(R.drawable.baseline_power_24),
                        "DC Power",
                        modifier = padding
                    )

                    1 -> Battery(camera.batteryPercentages.first())
                    else -> Column(modifier = padding) {
                        camera.batteryPercentages.forEachIndexed { i, percentage ->
                            Row {
                                Text("${i + 1}")
                                if (percentage >= 0) {
                                    Battery(percentage)
                                }
                            }
                        }
                    }
                }
            }

            when {
                !camera.locationSyncEnabled || camera.locationSyncState == SyncState.NOT_SYNCED -> Icon(
                    painterResource(R.drawable.baseline_location_off_24),
                    "Location syncing disabled"
                )

                camera.locationSyncState == SyncState.TRYING_SYNC -> Icon(
                    painterResource(R.drawable.baseline_not_listed_location_24),
                    "Location not synced"
                )

                camera.locationSyncState == SyncState.SYNCED -> Icon(
                    painterResource(R.drawable.baseline_location_on_24),
                    "Location synced"
                )
            }

            val requestNotificationsPermissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { }

            val requestServicePermissionsLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestMultiplePermissions()
            ) { granted ->
                if (granted.values.all { it }) {
                    setLocationSyncEnabled(true)
                    requestNotificationsPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }

            Switch(modifier = Modifier.padding(horizontal = 8.dp),
                checked = camera.locationSyncEnabled, onCheckedChange = {
                    if (camera.locationSyncEnabled) {
                        setLocationSyncEnabled(false)
                    } else {
                        if (isPermissionGranted(Manifest.permission.BLUETOOTH_CONNECT) && isPermissionGranted(
                                Manifest.permission.ACCESS_FINE_LOCATION
                            )
                        ) {
                            setLocationSyncEnabled(true)
                            requestNotificationsPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            requestServicePermissionsLauncher.launch(
                                arrayOf(
                                    Manifest.permission.BLUETOOTH_CONNECT,
                                    Manifest.permission.ACCESS_FINE_LOCATION
                                )
                            )
                        }
                    }
                }
            )
        }
    }
}

@Composable
fun Battery(batteryPercentage: Int, modifier: Modifier = Modifier) {
    Row(modifier = modifier) {
        if (batteryPercentage >= 0) {
            Icon(
                painterResource(
                    when ((batteryPercentage / (100.0 / 7)).roundToInt()) {
                        0 -> R.drawable.baseline_battery_0_bar_24
                        1 -> R.drawable.baseline_battery_1_bar_24
                        2 -> R.drawable.baseline_battery_2_bar_24
                        3 -> R.drawable.baseline_battery_3_bar_24
                        4 -> R.drawable.baseline_battery_4_bar_24
                        5 -> R.drawable.baseline_battery_5_bar_24
                        6 -> R.drawable.baseline_battery_6_bar_24
                        7 -> R.drawable.baseline_battery_full_24
                        else -> R.drawable.baseline_battery_unknown_24
                    }
                ),
                "Battery Level",
                tint = if (batteryPercentage > BATTERY_RED_PERCENT) LocalContentColor.current else Color.Red,
            )
            Text((if (batteryPercentage == 0) "~" else "") + "${batteryPercentage}%")
        } else {
            Icon(
                painterResource(R.drawable.baseline_battery_unknown_24),
                "Unable to read battery level",
            )
        }
    }
}