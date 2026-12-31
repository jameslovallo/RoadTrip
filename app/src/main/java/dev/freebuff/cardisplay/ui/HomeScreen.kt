package dev.freebuff.cardisplay.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.freebuff.cardisplay.ApkInstaller
import dev.freebuff.cardisplay.BuildConfig
import dev.freebuff.cardisplay.GitHubUpdater
import dev.freebuff.cardisplay.ShizukuManager
import dev.freebuff.cardisplay.TrackpadCursorState
import dev.freebuff.cardisplay.VehicleState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
private const val TAG = "HomeScreen"
private const val ONBOARDING_PREFS = "roadtrip_onboarding"
private const val ONBOARDING_DONE = "done"

private sealed interface TrackpadEvent {
    data class Move(val dx: Float, val dy: Float) : TrackpadEvent
    object Click : TrackpadEvent
    data class Scroll(val dx: Float, val dy: Float) : TrackpadEvent
    object Down : TrackpadEvent
    object Up : TrackpadEvent
    object Back : TrackpadEvent
    object Show : TrackpadEvent
    object Hide : TrackpadEvent
}

/**
 * Phone-side control screen: permissions and app launching.
 */
@Composable
fun RoadTripApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var status by remember { mutableStateOf(readStatus()) }
    var apps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var favorites by remember { mutableStateOf(readFavorites(context)) }
    var activeAppPackage by remember { mutableStateOf<String?>(null) }
    var updateBusy by remember { mutableStateOf(false) }
    var installedAsPlayStore by remember {
        mutableStateOf(ApkInstaller.isInstalledAsPlayStore(context))
    }
    var latestVersion by remember { mutableStateOf<String?>(null) }
    var resumeTick by remember { mutableStateOf(0) }
    var vehicles by remember { mutableStateOf(VehicleState.snapshot(context)) }
    var onboardingDone by remember {
        mutableStateOf(
            readOnboardingDone(context) || (installedAsPlayStore && status.helperBound),
        )
    }
    val inputEvents = remember { Channel<TrackpadEvent>(Channel.UNLIMITED) }

    fun refresh() {
        status = readStatus()
    }

    fun showSnackbar(text: String) {
        scope.launch { snackbarHostState.showSnackbar(text) }
    }

    fun launchOnDisplay(packageName: String) {
        val service = ShizukuManager.get().service
        if (service == null) {
            showSnackbar("Connect first")
            return
        }
        scope.launch {
            val output = withContext(Dispatchers.IO) {
                try {
                    service.launchApp(packageName)
                } catch (t: Throwable) {
                    "ERROR: $t"
                }
            }
            if (output.startsWith("ERROR")) {
                showSnackbar("Launch failed")
            } else {
                activeAppPackage = packageName
            }
        }
    }

    LaunchedEffect(Unit) {
        for (event in inputEvents) {
            if (event is TrackpadEvent.Hide) {
                val service = ShizukuManager.get().service
                if (service != null) {
                    withContext(Dispatchers.IO) {
                        try {
                            service.trackpadUp()
                        } catch (_: Throwable) {
                        }
                    }
                }
                TrackpadCursorState.hide()
                continue
            }
            val service = ShizukuManager.get().service ?: continue
            withContext(Dispatchers.IO) {
                try {
                    when (event) {
                        is TrackpadEvent.Move -> {
                            val position = service.trackpadMove(event.dx, event.dy)
                            if (position != null && position.size >= 2) {
                                TrackpadCursorState.show(position[0], position[1])
                            }
                        }
                        TrackpadEvent.Click -> {
                            service.trackpadClick()
                            TrackpadCursorState.wake()
                        }
                        TrackpadEvent.Down -> {
                            service.trackpadDown()
                            TrackpadCursorState.wake()
                        }
                        TrackpadEvent.Up -> service.trackpadUp()
                        TrackpadEvent.Back -> service.pressBack()
                        is TrackpadEvent.Scroll -> service.trackpadScroll(event.dx, event.dy)
                        TrackpadEvent.Show -> {
                            val position = service.getCursorPosition()
                            if (position != null && position.size >= 2) {
                                TrackpadCursorState.show(position[0], position[1])
                            } else {
                                TrackpadCursorState.show(0.5f, 0.5f)
                            }
                        }
                        TrackpadEvent.Hide -> Unit
                    }
                } catch (_: Throwable) {
                    if (event is TrackpadEvent.Show) {
                        TrackpadCursorState.show(0.5f, 0.5f)
                    }
                }
            }
        }
    }

    LaunchedEffect(activeAppPackage) {
        if (activeAppPackage != null) {
            inputEvents.trySend(TrackpadEvent.Show)
        } else {
            inputEvents.trySend(TrackpadEvent.Hide)
        }
    }

    LaunchedEffect(installedAsPlayStore, resumeTick) {
        if (!installedAsPlayStore) {
            latestVersion = null
            return@LaunchedEffect
        }
        val release = withContext(Dispatchers.IO) {
            try {
                GitHubUpdater.fetchLatest()
            } catch (t: Throwable) {
                Log.w(TAG, "Update check failed", t)
                null
            }
        }
        latestVersion = release?.version
    }

    DisposableEffect(Unit) {
        onDispose { TrackpadCursorState.hide() }
    }

    fun onGrantOrConnect() {
        val shizuku = ShizukuManager.get()
        if (!shizuku.isBinderAlive()) {
            val launch = context.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launch)
            } else {
                showSnackbar("Shizuku is not installed")
            }
            return
        }
        if (!shizuku.hasPermission()) {
            val activity = context as? Activity
            if (activity != null) {
                shizuku.ensurePermission(activity)
            }
            refresh()
            return
        }
        shizuku.bind(context)
        refresh()
    }

    fun installTrusted() {
        if (updateBusy) {
            return
        }
        if (!ShizukuManager.get().hasPermission()) {
            onGrantOrConnect()
            showSnackbar("Connect Shizuku first")
            return
        }
        updateBusy = true
        scope.launch {
            var message = "Install failed"
            withContext(Dispatchers.IO) {
                try {
                    ApkInstaller.ensureShizukuReady()
                    val apk = ApkInstaller.copyCurrentApk(context)
                    ApkInstaller.installAsPlayStore(context, apk)
                    message = "Confirm install"
                } catch (t: Throwable) {
                    Log.w(TAG, "Trusted install failed", t)
                }
            }
            updateBusy = false
            showSnackbar(message)
        }
    }

    fun updateFromGitHub() {
        if (updateBusy) {
            return
        }
        if (!ShizukuManager.get().hasPermission()) {
            onGrantOrConnect()
            showSnackbar("Connect Shizuku first")
            return
        }
        updateBusy = true
        scope.launch {
            var message = "Update check failed"
            var checkedVersion: String? = null
            withContext(Dispatchers.IO) {
                var stage = "Update check failed"
                try {
                    ApkInstaller.ensureShizukuReady()
                    val release = GitHubUpdater.fetchLatest()
                    checkedVersion = release.version
                    if (!GitHubUpdater.isNewer(release.version, BuildConfig.VERSION_NAME)) {
                        message = "Up to date"
                        return@withContext
                    }
                    stage = "Download failed"
                    val apk = GitHubUpdater.downloadApk(context, release)
                    stage = "Update verification failed"
                    ApkInstaller.verifyUpdateApk(context, apk)
                    stage = "Install failed"
                    ApkInstaller.installAsPlayStore(context, apk)
                    message = "Confirm update v${release.version}"
                } catch (t: Throwable) {
                    Log.w(TAG, "Update failed", t)
                    message = stage
                }
            }
            if (checkedVersion != null) {
                latestVersion = checkedVersion
            }
            updateBusy = false
            showSnackbar(message)
        }
    }

    fun toggleFavorite(packageName: String) {
        val next = if (packageName in favorites) {
            favorites - packageName
        } else {
            favorites + packageName
        }
        favorites = next
        writeFavorites(context, next)
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refresh()
                installedAsPlayStore = ApkInstaller.isInstalledAsPlayStore(context)
                vehicles = VehicleState.snapshot(context)
                resumeTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val helperListener = remember {
        ShizukuManager.Listener { refresh() }
    }
    DisposableEffect(Unit) {
        ShizukuManager.get().addListener(helperListener)
        onDispose { ShizukuManager.get().removeListener(helperListener) }
    }

    DisposableEffect(Unit) {
        val listener = VehicleState.Listener {
            vehicles = VehicleState.snapshot(context)
        }
        VehicleState.addListener(listener)
        vehicles = VehicleState.snapshot(context)
        onDispose { VehicleState.removeListener(listener) }
    }

    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) { loadLaunchableApps(context) }
    }

    LaunchedEffect(Unit) {
        while (true) {
            refresh()
            delay(1000L)
        }
    }

    LaunchedEffect(status.shizukuPermission, status.helperBound) {
        if (status.shizukuPermission && !status.helperBound) {
            ShizukuManager.get().bind(context)
        }
    }

    LaunchedEffect(installedAsPlayStore, status.helperBound) {
        if (!onboardingDone && installedAsPlayStore && status.helperBound) {
            onboardingDone = true
            writeOnboardingDone(context)
        }
    }

    val knownLatest = latestVersion
    val updateAvailable = installedAsPlayStore && knownLatest != null &&
        GitHubUpdater.isNewer(knownLatest, BuildConfig.VERSION_NAME)
    val updateLabel = when {
        !installedAsPlayStore -> "Finish Installation"
        updateAvailable -> "Update RoadTrip"
        else -> null
    }

    RoadTripScreen(
        status = status,
        apps = apps,
        favorites = favorites,
        vehicles = vehicles,
        activeAppPackage = activeAppPackage,
        snackbarHostState = snackbarHostState,
        installedAsPlayStore = installedAsPlayStore,
        showOnboarding = !onboardingDone,
        onGrantOrConnect = { onGrantOrConnect() },
        onReinstall = { installTrusted() },
        updateBusy = updateBusy,
        updateLabel = updateLabel,
        onUpdate = {
            if (installedAsPlayStore) updateFromGitHub() else installTrusted()
        },
        onLaunch = { launchOnDisplay(it) },
        onToggleFavorite = { toggleFavorite(it) },
        onSetVehicleDelay = { key, delayMs ->
            VehicleState.setDelay(context, key, delayMs)
        },
        onSetDefaultApp = { key, packageName ->
            VehicleState.setDefaultApp(context, key, packageName)
        },
        onSetVehicleName = { key, name ->
            if (key.startsWith("pending:")) {
                VehicleState.saveManualVehicle(context, key, name)
            } else {
                VehicleState.setCustomName(context, key, name)
            }
        },
        onUseSavedVehicle = { key, savedKey ->
            VehicleState.useSavedVehicle(context, key, savedKey)
        },
        onDeleteVehicle = { key ->
            VehicleState.removeVehicle(context, key)
        },
        onExitTrackpad = {
            inputEvents.trySend(TrackpadEvent.Up)
            activeAppPackage = null
        },
        onAndroidBack = { inputEvents.trySend(TrackpadEvent.Back) },
        onTrackpadMove = { dx, dy -> inputEvents.trySend(TrackpadEvent.Move(dx, dy)) },
        onTrackpadClick = { inputEvents.trySend(TrackpadEvent.Click) },
        onTrackpadDown = { inputEvents.trySend(TrackpadEvent.Down) },
        onTrackpadUp = { inputEvents.trySend(TrackpadEvent.Up) },
        onTrackpadScroll = { dx, dy -> inputEvents.trySend(TrackpadEvent.Scroll(dx, dy)) },
    )
}

private fun readOnboardingDone(context: Context): Boolean {
    return context.getSharedPreferences(ONBOARDING_PREFS, Context.MODE_PRIVATE)
        .getBoolean(ONBOARDING_DONE, false)
}

private fun writeOnboardingDone(context: Context) {
    context.getSharedPreferences(ONBOARDING_PREFS, Context.MODE_PRIVATE)
        .edit()
        .putBoolean(ONBOARDING_DONE, true)
        .apply()
}
