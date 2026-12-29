package dev.freebuff.cardisplay.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import dev.freebuff.cardisplay.audio.AudioMirrorService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class AudioChoice(val packageName: String?, val uid: Int)

private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"

/**
 * Phone-side control screen: permissions, audio forwarding, and app launching.
 */
@Composable
fun RoadTripApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var status by remember { mutableStateOf(readStatus(context)) }
    var apps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var favorites by remember { mutableStateOf(readFavorites(context)) }
    var audioMenuOpen by remember { mutableStateOf(false) }
    var pendingAudio by remember { mutableStateOf<AudioChoice?>(null) }

    fun refresh() {
        status = readStatus(context)
    }

    fun showSnackbar(text: String) {
        scope.launch { snackbarHostState.showSnackbar(text) }
    }

    val projectionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        val choice = pendingAudio
        pendingAudio = null
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            val start = Intent(context, AudioMirrorService::class.java)
                .setAction(AudioMirrorService.ACTION_START)
                .putExtra(AudioMirrorService.EXTRA_RESULT_CODE, result.resultCode)
                .putExtra(AudioMirrorService.EXTRA_RESULT_DATA, data)
                .putExtra(AudioMirrorService.EXTRA_TARGET_UID, choice?.uid ?: -1)
            context.startForegroundService(start)
        }
        refresh()
    }

    fun requestProjectionConsent() {
        val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE)
            as? MediaProjectionManager
        if (manager == null) {
            pendingAudio = null
            showSnackbar("Screen capture unavailable")
            return
        }
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            manager.createScreenCaptureIntent(
                MediaProjectionConfig.createConfigForDefaultDisplay()
            )
        } else {
            manager.createScreenCaptureIntent()
        }
        projectionLauncher.launch(intent)
    }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
            == PackageManager.PERMISSION_GRANTED
        ) {
            if (pendingAudio != null) {
                requestProjectionConsent()
            }
        } else {
            pendingAudio = null
            showSnackbar("Audio permission needed")
        }
        refresh()
    }

    fun requestAudioPermissions() {
        val permissions = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        audioPermissionLauncher.launch(permissions.toTypedArray())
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
            }
        }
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

    fun stopAudioCapture() {
        val stop = Intent(context, AudioMirrorService::class.java)
            .setAction(AudioMirrorService.ACTION_STOP)
        context.startService(stop)
        refresh()
    }

    fun startAudio(choice: AudioChoice) {
        if (choice.packageName != null) {
            if (ShizukuManager.get().service == null) {
                showSnackbar("Connect first")
                return
            }
            launchOnDisplay(choice.packageName)
        }
        pendingAudio = choice
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
            == PackageManager.PERMISSION_GRANTED
        ) {
            requestProjectionConsent()
        } else {
            requestAudioPermissions()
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
        audioMenuOpen = audioMenuOpen,
        snackbarHostState = snackbarHostState,
        onGrantOrConnect = { onGrantOrConnect() },
        onAllowAudio = { requestAudioPermissions() },
        onForwardAudio = { audioMenuOpen = true },
        onStopAudio = { stopAudioCapture() },
        onAudioMenuDismiss = { audioMenuOpen = false },
        onAudioChoice = { app ->
            audioMenuOpen = false
            startAudio(AudioChoice(app?.packageName, app?.uid ?: -1))
        },
        onLaunch = { launchOnDisplay(it) },
        onToggleFavorite = { toggleFavorite(it) },
    )
}
