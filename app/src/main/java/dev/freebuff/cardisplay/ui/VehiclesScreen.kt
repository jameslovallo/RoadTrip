package dev.freebuff.cardisplay.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.freebuff.cardisplay.R
import dev.freebuff.cardisplay.VehicleState
import kotlin.math.roundToInt

@Composable
internal fun VehiclesScreen(
    vehicles: List<VehicleState.ActiveVehicle>,
    apps: List<AppEntry>,
    onBack: () -> Unit,
    onSetDelay: (String, Long) -> Unit,
    onSetDefaultApp: (String, String) -> Unit,
    onSetName: (String, String) -> Unit,
    onUseSavedVehicle: (String, String) -> Unit,
    onDeleteVehicle: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Final)
                    }
                }
            },
    ) {
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .windowInsetsPadding(systemGestureInsets()),
            containerColor = MaterialTheme.colorScheme.surface,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                TopAppBar(
                    title = { Text("Vehicles") },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.Rounded.ArrowBack,
                                contentDescription = "Back",
                            )
                        }
                    },
                    windowInsets = WindowInsets.statusBars.only(WindowInsetsSides.Top),
                    colors = roadTripTopAppBarColors(),
                )
            },
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (vehicles.isEmpty()) {
                    Text(
                        text = "No vehicles",
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 24.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                } else {
                    vehicles.forEach { vehicle ->
                        VehicleCard(
                            vehicle = vehicle,
                            apps = apps,
                            onSetDelay = onSetDelay,
                            onSetDefaultApp = onSetDefaultApp,
                            onSetName = onSetName,
                            onUseSavedVehicle = onUseSavedVehicle,
                            onDeleteVehicle = onDeleteVehicle,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VehicleCard(
    vehicle: VehicleState.ActiveVehicle,
    apps: List<AppEntry>,
    onSetDelay: (String, Long) -> Unit,
    onSetDefaultApp: (String, String) -> Unit,
    onSetName: (String, String) -> Unit,
    onUseSavedVehicle: (String, String) -> Unit,
    onDeleteVehicle: (String) -> Unit,
) {
    val stepMs = VehicleState.DELAY_STEP_MS
    var naming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var pickingApp by remember { mutableStateOf(false) }
    val defaultAppLabel = if (vehicle.defaultApp.isEmpty()) {
        "Home"
    } else {
        apps.firstOrNull { it.packageName == vehicle.defaultApp }?.label ?: vehicle.defaultApp
    }
    var sliderValue by remember(vehicle.vehicleKey) {
        mutableStateOf(vehicle.delayMs.toFloat())
    }
    LaunchedEffect(vehicle.delayMs) {
        sliderValue = vehicle.delayMs.toFloat()
    }
    val currentMs = sliderValue.toLong()
    SectionCard(
        title = vehicle.label,
        titleAction = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { naming = true }) {
                    Text(if (vehicle.pending) "Name" else "Rename")
                }
                if (!vehicle.pending) {
                    IconButton(onClick = { deleting = true }) {
                        Icon(
                            painter = painterResource(R.drawable.ic_delete),
                            contentDescription = "Delete",
                        )
                    }
                }
            }
        },
    ) {
        if (!vehicle.connected) {
            Text(
                text = "Not connected",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (!vehicle.pending) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.large)
                    .clickable { pickingApp = true }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Default app",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    text = defaultAppLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Video delay",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = if (currentMs == 0L) "Off" else "$currentMs ms",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Slider(
            value = sliderValue,
            onValueChange = { raw ->
                val snapped = (raw / stepMs.toFloat()).roundToInt() * stepMs
                val safe = snapped.coerceIn(0L, VehicleState.MAX_VIDEO_DELAY_MS)
                sliderValue = safe.toFloat()
                onSetDelay(vehicle.vehicleKey, safe)
            },
            valueRange = 0f..VehicleState.MAX_VIDEO_DELAY_MS.toFloat(),
            steps = (VehicleState.MAX_VIDEO_DELAY_MS / stepMs).toInt() - 1,
        )
    }
    if (naming) {
        VehicleNameDialog(
            vehicle = vehicle,
            onDismiss = { naming = false },
            onSetName = { name ->
                onSetName(vehicle.vehicleKey, name)
                naming = false
            },
            onUseSaved = { savedKey ->
                onUseSavedVehicle(vehicle.vehicleKey, savedKey)
                naming = false
            },
        )
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("Delete vehicle?") },
            text = { Text(vehicle.label) },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleting = false
                        onDeleteVehicle(vehicle.vehicleKey)
                    },
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { deleting = false }) {
                    Text("Cancel")
                }
            },
        )
    }
    if (pickingApp) {
        DefaultAppDialog(
            current = vehicle.defaultApp,
            apps = apps,
            onDismiss = { pickingApp = false },
            onSelect = { packageName ->
                onSetDefaultApp(vehicle.vehicleKey, packageName)
                pickingApp = false
            },
        )
    }
}

@Composable
private fun DefaultAppDialog(
    current: String,
    apps: List<AppEntry>,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Default app") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                AppChoice(
                    label = "Home",
                    icon = null,
                    selected = current.isEmpty(),
                    onClick = { onSelect("") },
                )
                apps.forEach { app ->
                    AppChoice(
                        label = app.label,
                        icon = app.icon,
                        selected = current == app.packageName,
                        onClick = { onSelect(app.packageName) },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        },
    )
}

@Composable
private fun AppChoice(
    label: String,
    icon: ImageBitmap?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null) {
            Image(
                bitmap = icon,
                contentDescription = null,
                modifier = Modifier.size(28.dp),
            )
        }
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
            color = if (selected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        )
    }
}

@Composable
private fun VehicleNameDialog(
    vehicle: VehicleState.ActiveVehicle,
    onDismiss: () -> Unit,
    onSetName: (String) -> Unit,
    onUseSaved: (String) -> Unit,
) {
    val context = LocalContext.current
    val saved = remember(vehicle.vehicleKey) {
        if (vehicle.pending) {
            VehicleState.listManualVehicles(context)
        } else {
            emptyList<VehicleState.SavedVehicle>()
        }
    }
    var name by remember(vehicle.vehicleKey) {
        mutableStateOf(if (vehicle.pending) "" else vehicle.label)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (vehicle.pending) "Name vehicle" else "Rename vehicle") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("Name") },
                )
                if (vehicle.pending && saved.isNotEmpty()) {
                    Text(
                        text = "Saved vehicles",
                        style = MaterialTheme.typography.labelLarge,
                    )
                    saved.forEach { item ->
                        TextButton(onClick = { onUseSaved(item.vehicleKey) }) {
                            Text(item.name)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSetName(name.trim()) },
                enabled = name.trim().isNotEmpty(),
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}
