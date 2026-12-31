package dev.freebuff.cardisplay.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.freebuff.cardisplay.R

private class StepContent(
    val title: String,
    val body: String,
    val action: String,
    val onAction: () -> Unit,
    val enabled: Boolean = true,
    val showSpinner: Boolean = false,
)

/**
 * Guided setup shown until the app is reinstalled with Play Store metadata and the
 * Shizuku helper is connected. It starts with the reinstall step.
 */
@Composable
internal fun OnboardingScreen(
    status: RoadTripStatus,
    installedAsPlayStore: Boolean,
    installBusy: Boolean,
    snackbarHostState: SnackbarHostState,
    onOpenShizukuOrGrant: () -> Unit,
    onReinstall: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val step = if (installedAsPlayStore) 1 else 0
    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .windowInsetsPadding(systemGestureInsets()),
        containerColor = MaterialTheme.colorScheme.surface,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .windowInsetsPadding(WindowInsets.statusBars.only(WindowInsetsSides.Top))
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            StepProgress(activeStep = step)
            Spacer(Modifier.weight(1f))
            AnimatedContent(
                targetState = step,
                transitionSpec = {
                    (fadeIn(tween(300)) + slideInVertically(tween(300)) { it / 8 }) togetherWith
                        (fadeOut(tween(150)) + slideOutVertically(tween(150)) { -it / 8 })
                },
                label = "onboardingStep",
                modifier = Modifier.fillMaxWidth(),
            ) { current ->
                if (current == 0) {
                    ReinstallStep(
                        status = status,
                        busy = installBusy,
                        onOpenShizukuOrGrant = onOpenShizukuOrGrant,
                        onReinstall = onReinstall,
                    )
                } else {
                    ConnectStep(
                        status = status,
                        onOpenShizukuOrGrant = onOpenShizukuOrGrant,
                    )
                }
            }
            Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun StepProgress(activeStep: Int) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        repeat(2) { index ->
            val color by animateColorAsState(
                targetValue = if (index <= activeStep) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                },
                animationSpec = tween(300),
                label = "stepProgress",
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(6.dp)
                    .clip(RoundedCornerShape(50))
                    .background(color),
            )
        }
    }
}

@Composable
private fun ReinstallStep(
    status: RoadTripStatus,
    busy: Boolean,
    onOpenShizukuOrGrant: () -> Unit,
    onReinstall: () -> Unit,
) {
    val content = when {
        !status.shizukuAlive -> StepContent(
            title = "Start Shizuku",
            body = "Start Shizuku, then return here to reinstall RoadTrip.",
            action = "Open Shizuku",
            onAction = onOpenShizukuOrGrant,
        )
        !status.shizukuPermission -> StepContent(
            title = "Allow Shizuku",
            body = "Allow RoadTrip to use Shizuku for the reinstall.",
            action = "Allow",
            onAction = onOpenShizukuOrGrant,
        )
        else -> StepContent(
            title = "Reinstall RoadTrip",
            body = "Install RoadTrip again so Android Auto shows it as a Play Store app.",
            action = if (busy) "Reinstalling…" else "Reinstall",
            onAction = onReinstall,
            enabled = !busy,
        )
    }
    StepLayout(
        icon = {
            Icon(
                painter = painterResource(R.drawable.ic_vehicle),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
            )
        },
        content = content,
    )
}

@Composable
private fun ConnectStep(
    status: RoadTripStatus,
    onOpenShizukuOrGrant: () -> Unit,
) {
    val content = when {
        !status.shizukuAlive -> StepContent(
            title = "Start Shizuku",
            body = "RoadTrip needs Shizuku to start the mirror.",
            action = "Open Shizuku",
            onAction = onOpenShizukuOrGrant,
        )
        !status.shizukuPermission -> StepContent(
            title = "Allow Shizuku",
            body = "Allow RoadTrip to use Shizuku to start the mirror.",
            action = "Allow",
            onAction = onOpenShizukuOrGrant,
        )
        else -> StepContent(
            title = "Connecting",
            body = "RoadTrip is connecting to Shizuku.",
            action = "Connecting…",
            onAction = {},
            enabled = false,
            showSpinner = true,
        )
    }
    StepLayout(
        icon = {
            Icon(
                imageVector = Icons.Rounded.Lock,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
            )
        },
        content = content,
    )
}

@Composable
private fun StepLayout(
    icon: @Composable () -> Unit,
    content: StepContent,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(140.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            CompositionLocalProvider(
                LocalContentColor provides MaterialTheme.colorScheme.onPrimaryContainer,
            ) {
                Box(
                    modifier = Modifier.size(64.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    icon()
                }
            }
        }
        Spacer(Modifier.height(32.dp))
        Text(
            text = content.title,
            style = MaterialTheme.typography.headlineMedium,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = content.body,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(40.dp))
        Button(
            onClick = content.onAction,
            enabled = content.enabled,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
            shape = MaterialTheme.shapes.largeIncreased,
        ) {
            if (content.showSpinner) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(Modifier.width(12.dp))
            }
            Text(
                text = content.action,
                style = MaterialTheme.typography.titleMedium,
            )
        }
    }
}
