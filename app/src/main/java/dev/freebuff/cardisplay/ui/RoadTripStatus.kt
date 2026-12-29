package dev.freebuff.cardisplay.ui

import dev.freebuff.cardisplay.ShizukuManager

internal data class RoadTripStatus(
    val shizukuAlive: Boolean = false,
    val shizukuPermission: Boolean = false,
    val helperBound: Boolean = false,
)

internal fun readStatus(): RoadTripStatus {
    val shizuku = ShizukuManager.get()
    return RoadTripStatus(
        shizukuAlive = shizuku.isBinderAlive(),
        shizukuPermission = shizuku.hasPermission(),
        helperBound = shizuku.isBound(),
    )
}
