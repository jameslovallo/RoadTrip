package dev.freebuff.cardisplay.ui

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.os.Build
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

internal data class AppEntry(
    val packageName: String,
    val label: String,
    val uid: Int,
    val icon: ImageBitmap,
)

// Common user-facing system apps. Other system apps are hidden from the list.
private val SYSTEM_APP_ALLOWLIST = setOf(
    "com.android.settings",
    "com.android.chrome",
    "com.android.vending",
    "com.android.dialer",
    "com.android.contacts",
    "com.android.messaging",
    "com.android.calendar",
    "com.android.deskclock",
    "com.android.camera",
    "com.android.camera2",
    "com.android.gallery3d",
    "com.android.soundrecorder",
    "com.android.calculator2",
    "com.android.documentsui",
    "com.google.android.youtube",
    "com.google.android.apps.youtube.music",
    "com.google.android.apps.maps",
    "com.google.android.gm",
    "com.google.android.apps.photos",
    "com.google.android.calendar",
    "com.google.android.dialer",
    "com.google.android.apps.messaging",
    "com.google.android.deskclock",
    "com.google.android.calculator",
    "com.google.android.contacts",
)

private const val PREFS_NAME = "roadtrip_ui"
private const val KEY_FAVORITES = "favorite_apps"

internal fun loadLaunchableApps(context: Context): List<AppEntry> {
    val pm = context.packageManager
    val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        pm.queryIntentActivities(launcherIntent, PackageManager.ResolveInfoFlags.of(0))
    } else {
        @Suppress("DEPRECATION")
        pm.queryIntentActivities(launcherIntent, 0)
    }

    val ownPackage = context.packageName
    val seen = HashSet<String>()
    val apps = ArrayList<AppEntry>(resolved.size)

    for (info in resolved) {
        val activityInfo = info.activityInfo ?: continue
        val appInfo = activityInfo.applicationInfo ?: continue
        val packageName = appInfo.packageName
        if (packageName == ownPackage || !seen.add(packageName)) {
            continue
        }
        if (!appInfo.enabled || !activityInfo.enabled) {
            continue
        }
        val isSystemApp = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
            (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
        if (isSystemApp && packageName !in SYSTEM_APP_ALLOWLIST) {
            continue
        }
        val launchIntent = pm.getLaunchIntentForPackage(packageName) ?: continue
        if (launchIntent.component == null) {
            continue
        }
        val label = info.loadLabel(pm)?.toString()?.trim().orEmpty()
        if (label.isEmpty()) {
            continue
        }
        val icon = toImageBitmap(info.loadIcon(pm))
        apps.add(AppEntry(packageName, label, appInfo.uid, icon))
    }

    apps.sortBy { it.label.lowercase() }
    return apps
}

private fun toImageBitmap(drawable: Drawable): ImageBitmap {
    val size = 96
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    drawable.setBounds(0, 0, size, size)
    drawable.draw(canvas)
    return bitmap.asImageBitmap()
}

internal fun readFavorites(context: Context): Set<String> {
    val stored = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .getStringSet(KEY_FAVORITES, emptySet())
    return stored?.toSet() ?: emptySet()
}

internal fun writeFavorites(context: Context, favorites: Set<String>) {
    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .edit()
        .putStringSet(KEY_FAVORITES, favorites.toMutableSet())
        .apply()
}
