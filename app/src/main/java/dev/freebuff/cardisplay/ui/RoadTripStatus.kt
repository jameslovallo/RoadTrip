package dev.freebuff.cardisplay.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import dev.freebuff.cardisplay.ShizukuManager
import dev.freebuff.cardisplay.audio.AudioMirrorService

internal const val DEFAULT_PACKAGE = "com.android.settings"

internal data class RoadTripStatus(
    val shizukuAlive: Boolean = false,
    val shizukuPermission: Boolean = false,
    val helperBound: Boolean = false,
    val recordAudioGranted: Boolean = false,
    val audioCapturing: Boolean = false,
)

internal fun readStatus(context: Context): RoadTripStatus {
    val shizuku = ShizukuManager.get()
    return RoadTripStatus(
        shizukuAlive = shizuku.isBinderAlive(),
        shizukuPermission = shizuku.hasPermission(),
        helperBound = shizuku.isBound(),
        recordAudioGranted = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
            == PackageManager.PERMISSION_GRANTED,
        audioCapturing = AudioMirrorService.isCapturing(),
    )
}
