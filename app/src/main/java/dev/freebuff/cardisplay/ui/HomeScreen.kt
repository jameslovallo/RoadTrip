package dev.freebuff.cardisplay.ui

import android.app.Activity
import android.content.Intent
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
import dev.freebuff.cardisplay.ShizukuManager
import dev.freebuff.cardisplay.TrackpadCursorState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"

private sealed interface TrackpadEvent {
    data class Move(val dx: Float, val dy: Float) : TrackpadEvent
    object Click : TrackpadEvent
    data class Scroll(val dx: Float, val dy: Float) : TrackpadEvent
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
                        TrackpadEvent.Click -> service.trackpadClick()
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

    RoadTripScreen(
        status = status,
        apps = apps,
        favorites = favorites,
        activeAppPackage = activeAppPackage,
        snackbarHostState = snackbarHostState,
        onGrantOrConnect = { onGrantOrConnect() },
        onLaunch = { launchOnDisplay(it) },
        onToggleFavorite = { toggleFavorite(it) },
        onExitTrackpad = { activeAppPackage = null },
        onTrackpadMove = { dx, dy -> inputEvents.trySend(TrackpadEvent.Move(dx, dy)) },
        onTrackpadClick = { inputEvents.trySend(TrackpadEvent.Click) },
        onTrackpadScroll = { dx, dy -> inputEvents.trySend(TrackpadEvent.Scroll(dx, dy)) },
    )
}
