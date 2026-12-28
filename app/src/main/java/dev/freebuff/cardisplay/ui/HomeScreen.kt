package dev.freebuff.cardisplay.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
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

/**
 * Phone-side control screen. Holds the permission and consent flows and renders
 * the Material 3 Expressive UI with [RoadTripScreen].
 */
@Composable
fun RoadTripApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf(readStatus(context)) }
    var message by remember { mutableStateOf<String?>(null) }
    var packageName by rememberSaveable { mutableStateOf(DEFAULT_PACKAGE) }

    fun refresh() {
        status = readStatus(context)
    }

    val projectionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            val start = Intent(context, AudioMirrorService::class.java)
                .setAction(AudioMirrorService.ACTION_START)
                .putExtra(AudioMirrorService.EXTRA_RESULT_CODE, result.resultCode)
                .putExtra(AudioMirrorService.EXTRA_RESULT_DATA, data)
            context.startForegroundService(start)
            message = "Audio capture service starting..."
        } else {
            message = "Screen capture consent was denied."
        }
        refresh()
    }

    fun requestProjectionConsent() {
        val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE)
            as? MediaProjectionManager
        if (manager == null) {
            message = "MediaProjectionManager is unavailable."
            return
        }
        message = "Allow screen capture. It is used only to capture system audio."
        projectionLauncher.launch(manager.createScreenCaptureIntent())
    }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
            == PackageManager.PERMISSION_GRANTED
        ) {
            requestProjectionConsent()
        } else {
            message = "RECORD_AUDIO permission is needed for AudioPlaybackCapture."
        }
        refresh()
    }

    fun onGrantClicked() {
        val shizuku = ShizukuManager.get()
        if (!shizuku.isBinderAlive()) {
            message = "Shizuku is not running. Install Shizuku and start it first."
            refresh()
            return
        }
        val activity = context as? Activity
        if (activity == null) {
            return
        }
        val alreadyGranted = shizuku.ensurePermission(activity)
        message = if (alreadyGranted) {
            "Shizuku permission is granted. Helper binding started."
        } else {
            "Approve the Shizuku permission dialog."
        }
        refresh()
    }

    fun onBindClicked() {
        val shizuku = ShizukuManager.get()
        if (!shizuku.hasPermission()) {
            message = "Grant Shizuku permission first."
            refresh()
            return
        }
        shizuku.bind(context)
        message = "Binding shell helper..."
        refresh()
    }

    fun stopAudioCapture() {
        val stop = Intent(context, AudioMirrorService::class.java)
            .setAction(AudioMirrorService.ACTION_STOP)
        context.startService(stop)
        message = "Stopping audio capture..."
        refresh()
    }

    fun onAudioToggle(checked: Boolean) {
        if (!checked) {
            stopAudioCapture()
            return
        }
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            val permissions = mutableListOf(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                permissions.add(Manifest.permission.POST_NOTIFICATIONS)
            }
            audioPermissionLauncher.launch(permissions.toTypedArray())
            return
        }
        requestProjectionConsent()
    }

    fun onLaunchClicked() {
        val service = ShizukuManager.get().service
        if (service == null) {
            message = "Shell helper is not connected. Open Android Auto first or bind it now."
            refresh()
            return
        }
        val target = packageName.trim()
        if (target.isEmpty()) {
            message = "Enter a package name."
            return
        }
        message = "Launching $target..."
        scope.launch {
            val output = withContext(Dispatchers.IO) {
                try {
                    service.launchApp(target)
                } catch (t: Throwable) {
                    "ERROR: $t"
                }
            }
            message = "Launch result:\n$output"
            refresh()
        }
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
        while (true) {
            refresh()
            delay(1000L)
        }
    }

    RoadTripScreen(
        status = status,
        message = message,
        packageName = packageName,
        onPackageNameChange = { packageName = it },
        onGrant = { onGrantClicked() },
        onBind = { onBindClicked() },
        onAudioToggle = { onAudioToggle(it) },
        onLaunch = { onLaunchClicked() },
    )
}
