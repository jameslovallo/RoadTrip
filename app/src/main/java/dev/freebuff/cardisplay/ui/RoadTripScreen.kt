package dev.freebuff.cardisplay.ui

import android.os.Build
import android.view.WindowInsets as AndroidWindowInsets
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets as ComposeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp

@Composable
internal fun RoadTripScreen(
    status: RoadTripStatus,
    apps: List<AppEntry>,
    favorites: Set<String>,
    activeAppPackage: String?,
    snackbarHostState: SnackbarHostState,
    onGrantOrConnect: () -> Unit,
    updateBusy: Boolean,
    updateLabel: String?,
    onUpdate: () -> Unit,
    onLaunch: (String) -> Unit,
    onToggleFavorite: (String) -> Unit,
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
    val scrollBehavior =
        TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    val safePadding = rememberSafeAreaPadding()
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface),
    ) {
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .padding(safePadding)
                .nestedScroll(scrollBehavior.nestedScrollConnection),
            containerColor = MaterialTheme.colorScheme.surface,
            contentWindowInsets = ComposeWindowInsets(0, 0, 0, 0),
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                LargeFlexibleTopAppBar(
                    title = { Text("RoadTrip") },
                    windowInsets = ComposeWindowInsets(0, 0, 0, 0),
                    scrollBehavior = scrollBehavior,
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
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
            }
        }
    }
}

@Composable
internal fun rememberSafeAreaPadding(): PaddingValues {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val view = LocalView.current
    return remember(configuration) {
        val density = context.resources.displayMetrics.density
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val windowManager = context.getSystemService(WindowManager::class.java)
            val metrics = windowManager?.currentWindowMetrics
            if (metrics == null) {
                PaddingValues(0.dp)
            } else {
                val bounds = metrics.bounds
                val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                    AndroidWindowInsets.Type.systemBars() or
                        AndroidWindowInsets.Type.displayCutout()
                )
                val safeWidth = bounds.width() - insets.left - insets.right
                val safeHeight = bounds.height() - insets.top - insets.bottom
                if (safeWidth <= 0 || safeHeight <= 0) {
                    PaddingValues(0.dp)
                } else {
                    PaddingValues(
                        start = (insets.left / density).dp,
                        top = (insets.top / density).dp,
                        end = (insets.right / density).dp,
                        bottom = (insets.bottom / density).dp,
                    )
                }
            }
        } else {
            val insets = view.rootWindowInsets
            if (insets == null) {
                PaddingValues(0.dp)
            } else {
                @Suppress("DEPRECATION")
                PaddingValues(
                    start = (insets.systemWindowInsetLeft / density).dp,
                    top = (insets.systemWindowInsetTop / density).dp,
                    end = (insets.systemWindowInsetRight / density).dp,
                    bottom = (insets.systemWindowInsetBottom / density).dp,
                )
            }
        }
    }
}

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
