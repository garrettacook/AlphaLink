package com.lgauge.alphalink

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.bluetooth.le.ScanFilter
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.MacAddress
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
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
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.core.app.ActivityCompat
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.lifecycleScope
import com.lgauge.alphalink.ui.theme.AlphaLinkTheme
import com.lgauge.alphalink.ui.theme.Bluetooth
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

const val SONY_MANUFACTURER_ID = 0x012d
private val CAMERA_HEADER = byteArrayOf(0x03, 0x00)

val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

class MainActivity : ComponentActivity() {

    companion object {
        const val LOCATION_SERVICE_CHANNEL_ID = "LOCATION_SERVICE"
    }

    private val notificationManager by lazy {
        getSystemService(NOTIFICATION_SERVICE) as NotificationManager
    }

    private fun createNotificationChannels() {
        notificationManager.createNotificationChannel(
            NotificationChannel(
                LOCATION_SERVICE_CHANNEL_ID,
                "Location Sync Service",
                NotificationManager.IMPORTANCE_DEFAULT
            )
        )
    }

    private val deviceManager: CompanionDeviceManager by lazy {
        getSystemService(COMPANION_DEVICE_SERVICE) as CompanionDeviceManager
    }

    private var cameraService: CameraService? by mutableStateOf(null)

    private val serviceConnection: ServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            cameraService = (service as CameraService.LocalBinder).getService()
        }

        override fun onServiceDisconnected(name: ComponentName) {
            cameraService = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        createNotificationChannels()

        val cameraServiceIntent = Intent(this, CameraService::class.java)
        bindService(cameraServiceIntent, serviceConnection, BIND_AUTO_CREATE)

        lifecycleScope.launch {
            dataStore.data.collect { updateLocationService(it) }
        }

//        lifecycleScope.launch {
//            dataStore.edit {
//                deviceManager.myAssociations.forEach { association ->
//                    it.remove(orderKey(association))
//                }
//            }
//        }

        //enableEdgeToEdge()
        setContent {
            AlphaLinkTheme {
                Devices(deviceManager, cameraService, onDevicesUpdated = {
                    lifecycleScope.launch {
                        updateLocationService(dataStore.data.first())
                    }
                })
            }
        }
    }

    private fun updateLocationService(preferences: Preferences) {
        Log.d("updateLocationService", "Updating...")
        val intent = Intent(this, LocationSyncService::class.java)

        for (association in deviceManager.myAssociations) {
            val key = booleanPreferencesKey(association.deviceMacAddress.toString().uppercase())
            if (preferences[key] == true) {
                if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                    && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
                ) {
                    Log.d("updateLocationService", "Starting service")
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
                    startForegroundService(intent)
                } else {
                    Log.w("updateLocationService", "Missing permission")
                }
                return
            }
        }

        Log.d("updateLocationService", "Stopping service")
        stopService(intent)
    }

}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Devices(
    deviceManager: CompanionDeviceManager,
    cameraService: CameraService?,
    onDevicesUpdated: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val intentSenderLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {

        }

    var bluetoothConnectGranted: Boolean by remember {
        mutableStateOf(
            context.checkSelfPermission(
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        )
    }

    val bluetoothConnectRequestLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission())
        { bluetoothConnectGranted = it }

    var associations by remember {
        mutableStateOf(deviceManager.myAssociations.toList())
    }

    var selectedAddress: MacAddress? by rememberSaveable {
        mutableStateOf(null)
    }

    var camera: Camera? by remember {
        mutableStateOf(null)
    }

    LaunchedEffect(cameraService, selectedAddress, bluetoothConnectGranted) {
        selectedAddress?.let { address ->
            cameraService?.let {
                if (context.checkSelfPermission(
                        Manifest.permission.BLUETOOTH_CONNECT
                    ) == PackageManager.PERMISSION_GRANTED
                ) {
                    val flow = it.connect(address.toString())
                    camera = flow.value
                    launch {
                        flow.collect { camera = it }
                    }
                } else {
                    bluetoothConnectRequestLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                }
            }
        } ?: run {
            camera = null
        }
    }

    if (cameraService != null && selectedAddress != null) {
        LaunchedEffect(bluetoothConnectGranted) {
            if (context.checkSelfPermission(
                    Manifest.permission.BLUETOOTH_CONNECT
                ) == PackageManager.PERMISSION_GRANTED
            ) {
                cameraService.connect(selectedAddress.toString())
            } else {
                bluetoothConnectRequestLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
            }
        }
    }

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
//                actions = {
//                    Text("Enabled")
//                    LocationServiceSwitch(modifier = Modifier.padding(start = 8.dp, end = 20.dp))
//                }
            )
        },
        bottomBar = {
            key(bluetoothConnectGranted) {
                RemoteControlButtons(
                    modifier = Modifier
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .padding(8.dp),
                    camera = camera
                )
            }
        },
        floatingActionButtonPosition = FabPosition.Center,
        floatingActionButton = {
            FloatingActionButton(onClick = {
                val pairingRequest = AssociationRequest.Builder()
                    .addDeviceFilter(
                        BluetoothLeDeviceFilter.Builder()
                            .setScanFilter(
                                ScanFilter.Builder()
                                    .setManufacturerData(SONY_MANUFACTURER_ID, CAMERA_HEADER)
                                    .build()
                            )
                            .build()
                    )
                    .build()

                deviceManager.associate(
                    pairingRequest,
                    object : CompanionDeviceManager.Callback() {
                        override fun onAssociationPending(intentSender: IntentSender) {
                            intentSenderLauncher.launch(
                                IntentSenderRequest.Builder(intentSender).build()
                            )
                        }

                        override fun onAssociationCreated(newAssociation: AssociationInfo) {
//                            for (association in deviceManager.myAssociations) {
//                                if (association.deviceMacAddress == newAssociation.deviceMacAddress) {
//                                    deviceManager.disassociate(newAssociation.id)
//                                    Toast.makeText(context, "Device already associated", Toast.LENGTH_SHORT).show()
//                                    return
//                                }
//                            }
                            associations += newAssociation
                            onDevicesUpdated()
                            Log.d(
                                "AlphaLink Debug",
                                "Start observing ${newAssociation.deviceMacAddress.toString()} (${newAssociation.displayName})"
                            )
                            deviceManager.startObservingDevicePresence(newAssociation.deviceMacAddress.toString())
                        }

                        override fun onFailure(error: CharSequence?) {
                            scope.launch {
                                Toast.makeText(
                                    context,
                                    "Failed to create association",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    },
                    null
                )
            }) {
                Icon(Icons.Filled.Add, "Add device")
            }
        },
        content = { innerPadding ->
            Column(modifier = Modifier.padding(innerPadding)) {

                DeviceList(associations, cameraService,
                    selectedAddress, selectDevice = { selectedAddress = it },
                    disconnectDevice = { address ->
                        address?.let { scope.launch {
                            cameraService?.close(it.toString())
                        } }
                    },
                    removeDevice = {
                        Log.d(
                            "AlphaLink Debug",
                            "Stop observing ${it.deviceMacAddress.toString()} (${it.displayName})"
                        )
                        deviceManager.stopObservingDevicePresence(it.deviceMacAddress.toString())
                        deviceManager.disassociate(it.id)
                        associations -= it
                        onDevicesUpdated()
                    }
                )

            }
        }
    )
}

@Composable
fun LocationServiceSwitch(modifier: Modifier = Modifier) {
    val context = LocalContext.current

    val intent = Intent(context, LocationSyncService::class.java)

    val key = booleanPreferencesKey("LOCATION_SERVICE_ENABLED")
    val enabledFlow = context.dataStore.data.map { preferences ->
        preferences[key] == true
    }

    val enabled by enabledFlow.collectAsState(initial = false)

    fun isLocationPermissionGranted(): Boolean = context.checkSelfPermission(
        Manifest.permission.ACCESS_FINE_LOCATION
    ) == PackageManager.PERMISSION_GRANTED

    LaunchedEffect(context) {
        if (enabledFlow.first() && isLocationPermissionGranted()) {
            context.startForegroundService(intent)
        } else {
            context.stopService(intent)
        }
    }

    val scope = rememberCoroutineScope()
    fun editEnabled(value: Boolean) {
        scope.launch {
            context.dataStore.edit { preferences ->
                preferences[key] = value
            }
        }
    }

    val locationPermissionRequestLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission())
        { editEnabled(true) }

    Switch(modifier = modifier,
        checked = enabled, onCheckedChange = {
            if (enabled) {
                editEnabled(false)
                context.stopService(intent)
            } else {
                if (isLocationPermissionGranted()) {
                    editEnabled(true)
                    context.startForegroundService(intent)
                } else {
                    locationPermissionRequestLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
                }
            }
        }
    )
}

@Composable
fun RemoteControlButtons(camera: Camera?, modifier: Modifier = Modifier) {
    val enabled = camera != null && ActivityCompat.checkSelfPermission(
        LocalContext.current,
        Manifest.permission.BLUETOOTH_CONNECT
    ) == PackageManager.PERMISSION_GRANTED

    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    fun callCamera(method: suspend (Camera) -> Boolean) {
        camera?.let {
            scope.launch {
                if (!method(it)) {
                    Toast.makeText(context, "Focus failed", Toast.LENGTH_SHORT).show()
                    ToneGenerator(AudioManager.STREAM_MUSIC, 100)
                        .startTone(ToneGenerator.TONE_PROP_NACK)
                }
            }
        }
    }

    val recording by camera?.recording?.collectAsState() ?: remember {
        mutableStateOf(false)
    }

    val shutterActive by camera?.shutterActive?.collectAsState() ?: remember {
        mutableStateOf(false)
    }

    Column(modifier = modifier) {
        BulbModeSettings(modifier = Modifier.padding(horizontal = 16.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            RemoteControlButton(
                text = "AF-ON",
                enabled = enabled,
                onClick = { callCamera { it.focus() } }
            )
            RemoteControlButton(
                text = if (shutterActive) "Wait\nor End\nBULB" else "Shutter",
                enabled = enabled,
                onClick = { callCamera { it.shutter() } },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (shutterActive) Color.DarkGray else Color.White,
                    contentColor = if (shutterActive) Color.White else Color.Black
                )
            )
            RemoteControlButton(
                text = if (recording) "Stop" else "Record",
                enabled = enabled,
                onClick = { callCamera { it.toggleRecording() } },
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

fun Long.secondsUntilElapsedRealtime(): Long = (this - SystemClock.elapsedRealtime()) / 1000

@Composable
fun CountdownTimer(endTime: Long, onEnd: () -> Unit, content: @Composable (Int) -> Unit) {
    var secondsRemaining: Int by remember(endTime) {
        mutableIntStateOf(endTime.secondsUntilElapsedRealtime().toInt().coerceAtLeast(0))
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
fun DurationText(modifier: Modifier = Modifier, totalSeconds: Int) {
    Text(text = "%02d:%02d".format(totalSeconds / 60, totalSeconds % 60))
}

@Composable
fun BulbModeSettings(modifier: Modifier = Modifier) {

    var enabled by rememberSaveable {
        mutableStateOf(false)
    }

    var duration by rememberSaveable {
        mutableIntStateOf(0)
    }

    var endTime: Long? by rememberSaveable {
        mutableStateOf(null)
    }

    Column(modifier = modifier.animateContentSize()) {
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .clickable {
                        endTime = SystemClock.elapsedRealtime() + 1000 * duration
                    },
                text = "BULB Timer"
            )

            endTime?.let {
                CountdownTimer(endTime = it, onEnd = { endTime = null }) { secondsRemaining ->
                    DurationText(totalSeconds = secondsRemaining)
                }
            } ?: DurationText(totalSeconds = duration)

            Switch(modifier = Modifier.align(Alignment.CenterEnd),
                enabled = endTime == null,
                checked = enabled, onCheckedChange = {
                    enabled = !enabled
                }
            )
        }

        if (enabled) {
            DurationSliders(
                totalSeconds = duration, onTotalSecondsChange = { duration = it },
                enabled = endTime == null
            )
        } else {
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
fun DurationSliders(
    modifier: Modifier = Modifier,
    totalSeconds: Int, onTotalSecondsChange: (Int) -> Unit,
    enabled: Boolean = true,
    onTotalSecondsChangeFinished: () -> Unit = { }
) {
    Column {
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

private fun orderKey(association: AssociationInfo): Preferences.Key<Int> {
    return intPreferencesKey("order_${association.deviceMacAddress}")
}

@Composable
fun DeviceList(
    associations: List<AssociationInfo>, cameraService: CameraService?,
    selectedDevice: MacAddress?, selectDevice: (MacAddress?) -> Unit,
    disconnectDevice: (MacAddress?) -> Unit,
    removeDevice: (AssociationInfo) -> Unit,
    modifier: Modifier = Modifier
) {
    if (associations.isEmpty()) {
        Box(
            modifier = modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Text("No devices")
        }
    } else {

        val dataStore = LocalContext.current.dataStore
        val preferences by dataStore.data.collectAsState(null)

        val scope = rememberCoroutineScope()
        fun reorder(association: AssociationInfo, delta: Int) {
            scope.launch {
                dataStore.edit {
                    val key = orderKey(association)
                    it[key] = (it[key] ?: 0) + delta
                }
            }
        }

        LazyColumn(modifier = modifier.padding(vertical = 4.dp)) {
            items(associations.sortedByDescending { preferences?.get(orderKey(it)) }) { association ->
                val address = association.deviceMacAddress.toString()

                var searching: Boolean by remember {
                    mutableStateOf(false)
                }

                var camera: Camera? by remember {
                    mutableStateOf(null)
                }

                LaunchedEffect(cameraService) {
                    cameraService?.getSearchingFlow(address)?.let { flow ->
                        searching = flow.value
                        launch {
                            flow.collect { searching = it }
                        }
                    }
                    cameraService?.getCameraFlow(address)?.let { flow ->
                        camera = flow.value
                        launch {
                            flow.collect { camera = it }
                        }
                    }
                }

                val selected = association.deviceMacAddress == selectedDevice
                Device(association, camera, searching,
                    selected = selected,
                    select = { selectDevice(association.deviceMacAddress) },
                    deselect = { selectDevice(null) },
                    remove = { removeDevice(association) },
                    disconnect = { disconnectDevice(association.deviceMacAddress) },
                    reorder = { delta -> reorder(association, delta) }
                )
            }
        }
    }
}

@Composable
fun Device(
    association: AssociationInfo, camera: Camera?, searching: Boolean,
    selected: Boolean, select: () -> Unit, deselect: () -> Unit,
    remove: () -> Unit, disconnect: () -> Unit,
    reorder: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    val key = booleanPreferencesKey(association.deviceMacAddress.toString().uppercase())
    val locationSyncEnabled by context.dataStore.data.map { preferences ->
        preferences[key] ?: false
    }.collectAsState(initial = false)

    Card(
        modifier = modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        onClick = {
            if (!selected) {
                select()
            } else {
                deselect()
                if (!locationSyncEnabled) {
                    disconnect()
                }
            }
        },
        border = if (selected) BorderStroke(4.dp, MaterialTheme.colorScheme.primary) else null
    ) {
        Row(
            modifier = Modifier.padding(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val displayName =
                association.displayName?.ifBlank { null } ?: association.deviceMacAddress

            val locationUpdatesEnabled by camera?.locationUpdatesEnabled?.collectAsState(false)
                ?: remember {
                    mutableStateOf(false)
                }

            val locationWriteSuccessful by camera?.locationWrite?.collectAsState(false)
                ?: remember {
                    mutableStateOf(false)
                }

            val scope = rememberCoroutineScope()

            IconButton(onClick = { remove() }) {
                Icon(Icons.Filled.Delete, "Forget device", tint = Color.Red)
            }

            Row(modifier = Modifier.weight(1f)) {
                Text(displayName.toString(), Modifier.padding(end = 4.dp))
                if (camera != null) {
                    Icon(
                        painterResource(R.drawable.baseline_bluetooth_connected_24),
                        "Connected", tint = Bluetooth
                    )
                } else if (searching) {
                    Icon(
                        painterResource(R.drawable.baseline_bluetooth_searching_24),
                        "Searching", tint = Color.Gray
                    )
                }
            }

//            Button(onClick = { reorder(1) }) {
//                Text("UP")
//            }

            if (!locationSyncEnabled) {
                Icon(
                    painterResource(R.drawable.baseline_location_off_24),
                    "Location syncing disabled"
                )
            } else if (!locationUpdatesEnabled || !locationWriteSuccessful) {
                Icon(
                    painterResource(R.drawable.baseline_not_listed_location_24),
                    "Location not synced"
                )
            } else {
                Icon(painterResource(R.drawable.baseline_location_on_24), "Location synced")
            }

            fun editLocationSyncEnabled(enabled: Boolean) {
                scope.launch {
                    context.dataStore.edit { preferences ->
                        preferences[key] = enabled
                    }
                }
            }

            fun isLocationPermissionGranted(): Boolean = context.checkSelfPermission(
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED

            val locationPermissionRequestLauncher =
                rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission())
                { editLocationSyncEnabled(true) }

            if (!isLocationPermissionGranted()) {
                editLocationSyncEnabled(false)
            }

            Switch(modifier = Modifier.padding(horizontal = 8.dp),
                checked = locationSyncEnabled, onCheckedChange = {
                    if (locationSyncEnabled) {
                        editLocationSyncEnabled(false)
                        if (!selected) {
                            disconnect()
                        }
                    } else {
                        if (isLocationPermissionGranted()) {
                            editLocationSyncEnabled(true)
                        } else {
                            locationPermissionRequestLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
                        }
                    }
                }
            )
        }
    }
}