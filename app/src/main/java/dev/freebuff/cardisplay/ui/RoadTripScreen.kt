package dev.freebuff.cardisplay.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import dev.freebuff.cardisplay.R
import dev.freebuff.cardisplay.VehicleState

@Composable
internal fun RoadTripScreen(
    status: RoadTripStatus,
    apps: List<AppEntry>,
    favorites: Set<String>,
    vehicles: List<VehicleState.ActiveVehicle>,
    activeAppPackage: String?,
    snackbarHostState: SnackbarHostState,
    installedAsPlayStore: Boolean,
    showOnboarding: Boolean,
    onGrantOrConnect: () -> Unit,
    onReinstall: () -> Unit,
    updateBusy: Boolean,
    updateLabel: String?,
    onUpdate: () -> Unit,
    onLaunch: (String) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onSetVehicleDelay: (String, Long) -> Unit,
    onSetDefaultApp: (String, String) -> Unit,
    onSetVehicleName: (String, String) -> Unit,
    onUseSavedVehicle: (String, String) -> Unit,
    onDeleteVehicle: (String) -> Unit,
    onExitTrackpad: () -> Unit,
    onAndroidBack: () -> Unit,
    onTrackpadMove: (Float, Float) -> Unit,
    onTrackpadClick: () -> Unit,
    onTrackpadDown: () -> Unit,
    onTrackpadUp: () -> Unit,
    onTrackpadScroll: (Float, Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (activeAppPackage != null) {
        val activeApp = apps.firstOrNull { it.packageName == activeAppPackage }
        TrackpadScreen(
            appLabel = activeApp?.label ?: activeAppPackage,
            onBack = onExitTrackpad,
            onMove = onTrackpadMove,
            onClick = onTrackpadClick,
            onDown = onTrackpadDown,
            onUp = onTrackpadUp,
            onScroll = onTrackpadScroll,
            onAndroidBack = onAndroidBack,
            modifier = modifier,
        )
        return
    }
    if (showOnboarding) {
        OnboardingScreen(
            status = status,
            installedAsPlayStore = installedAsPlayStore,
            installBusy = updateBusy,
            snackbarHostState = snackbarHostState,
            onOpenShizukuOrGrant = onGrantOrConnect,
            onReinstall = onReinstall,
            modifier = modifier,
        )
        return
    }
    var showVehicles by remember { mutableStateOf(false) }
    BackHandler(enabled = showVehicles) { showVehicles = false }
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface),
    ) {
        MainScreen(
            status = status,
            apps = apps,
            favorites = favorites,
            snackbarHostState = snackbarHostState,
            onGrantOrConnect = onGrantOrConnect,
            updateBusy = updateBusy,
            updateLabel = updateLabel,
            onUpdate = onUpdate,
            onLaunch = onLaunch,
            onToggleFavorite = onToggleFavorite,
            onOpenVehicles = { showVehicles = true },
        )
        AnimatedVisibility(
            visible = showVehicles,
            enter = slideInHorizontally(
                animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
            ) { it },
            exit = slideOutHorizontally(
                animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
            ) { it },
        ) {
            VehiclesScreen(
                vehicles = vehicles,
                apps = apps,
                onBack = { showVehicles = false },
                onSetDelay = onSetVehicleDelay,
                onSetDefaultApp = onSetDefaultApp,
                onSetName = onSetVehicleName,
                onUseSavedVehicle = onUseSavedVehicle,
                onDeleteVehicle = onDeleteVehicle,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun MainScreen(
    status: RoadTripStatus,
    apps: List<AppEntry>,
    favorites: Set<String>,
    snackbarHostState: SnackbarHostState,
    onGrantOrConnect: () -> Unit,
    updateBusy: Boolean,
    updateLabel: String?,
    onUpdate: () -> Unit,
    onLaunch: (String) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onOpenVehicles: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface),
    ) {
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
            containerColor = MaterialTheme.colorScheme.surface,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = {
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier.windowInsetsPadding(systemGestureInsets()),
                )
            },
            topBar = {
                TopAppBar(
                    title = { Text("RoadTrip") },
                    actions = {
                        IconButton(onClick = onOpenVehicles) {
                            Icon(
                                painter = painterResource(R.drawable.ic_vehicle),
                                contentDescription = "Vehicles",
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
                if (!status.helperBound) {
                    PermissionsCard(
                        status = status,
                        onGrantOrConnect = onGrantOrConnect,
                    )
                }
                if (updateLabel != null) {
                    UpdateCard(
                        label = updateLabel,
                        busy = updateBusy,
                        onUpdate = onUpdate,
                    )
                }
                val favoriteApps = apps.filter { it.packageName in favorites }
                if (favoriteApps.isNotEmpty()) {
                    SectionHeader("Favorites")
                    AppRows(
                        apps = favoriteApps,
                        favorites = favorites,
                        onLaunch = onLaunch,
                        onToggleFavorite = onToggleFavorite,
                    )
                }
                SectionHeader("Apps")
                AppRows(
                    apps = apps.filter { it.packageName !in favorites },
                    favorites = favorites,
                    onLaunch = onLaunch,
                    onToggleFavorite = onToggleFavorite,
                )
                Spacer(Modifier.windowInsetsBottomHeight(systemGestureInsets()))
            }
        }
        // The list draws behind the bottom system bar. Swallow touches there so a
        // swipe up to switch apps does not scroll the list.
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .windowInsetsBottomHeight(systemGestureInsets())
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            awaitPointerEvent(PointerEventPass.Final)
                        }
                    }
                },
        )
    }
}

/** Insets at the bottom that belong to system navigation gestures. */
@Composable
internal fun systemGestureInsets(): WindowInsets {
    return WindowInsets.navigationBars
        .only(WindowInsetsSides.Bottom)
        .union(WindowInsets.systemGestures.only(WindowInsetsSides.Bottom))
}

@Composable
internal fun roadTripTopAppBarColors() = TopAppBarDefaults.topAppBarColors(
    containerColor = MaterialTheme.colorScheme.surface,
    scrolledContainerColor = MaterialTheme.colorScheme.surface,
)

@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        style = MaterialTheme.typography.titleMediumEmphasized,
    )
}
