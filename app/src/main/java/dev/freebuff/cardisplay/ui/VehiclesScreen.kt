package dev.freebuff.cardisplay.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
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
    onBack: () -> Unit,
    onSetDelay: (String, Long) -> Unit,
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
                            onSetDelay = onSetDelay,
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
    onSetDelay: (String, Long) -> Unit,
    onSetName: (String, String) -> Unit,
    onUseSavedVehicle: (String, String) -> Unit,
    onDeleteVehicle: (String) -> Unit,
) {
    val stepMs = VehicleState.DELAY_STEP_MS
    var naming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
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
