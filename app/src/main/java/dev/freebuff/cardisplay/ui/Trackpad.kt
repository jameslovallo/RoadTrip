@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
)

package dev.freebuff.cardisplay.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets as ComposeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/** Phone trackpad for the active app on the virtual display. */
@Composable
internal fun TrackpadScreen(
    appLabel: String,
    onBack: () -> Unit,
    onMove: (Float, Float) -> Unit,
    onClick: () -> Unit,
    onScroll: (Float, Float) -> Unit,
    onAndroidBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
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
                .imePadding(),
            containerColor = MaterialTheme.colorScheme.surface,
            contentWindowInsets = ComposeWindowInsets(0, 0, 0, 0),
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            text = appLabel,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.Rounded.ArrowBack,
                                contentDescription = "Back",
                            )
                        }
                    },
                    windowInsets = ComposeWindowInsets(0, 0, 0, 0),
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
                )
            },
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TrackpadSurface(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    onMove = onMove,
                    onClick = onClick,
                    onScroll = onScroll,
                )
                TrackpadSideColumn(
                    modifier = Modifier
                        .width(56.dp)
                        .fillMaxHeight(),
                    onScroll = onScroll,
                    onAndroidBack = onAndroidBack,
                )
            }
        }
    }
}

@Composable
private fun TrackpadSideColumn(
    onScroll: (Float, Float) -> Unit,
    onAndroidBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnScroll by rememberUpdatedState(onScroll)
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .pointerInput(Unit) {
                    val height = size.height.toFloat().coerceAtLeast(1f)
                    detectVerticalDragGestures { change, dragAmount ->
                        change.consume()
                        if (dragAmount != 0f) {
                            // Dragging the bar down scrolls the content forward.
                            currentOnScroll(0f, -dragAmount / height)
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .padding(vertical = 4.dp)
                    .width(12.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            )
        }
        Spacer(modifier = Modifier.height(12.dp))
        IconButton(onClick = onAndroidBack) {
            Icon(
                imageVector = Icons.Rounded.ArrowBack,
                contentDescription = "Android back",
            )
        }
    }
}

@Composable
private fun TrackpadSurface(
    onMove: (Float, Float) -> Unit,
    onClick: () -> Unit,
    onScroll: (Float, Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnMove by rememberUpdatedState(onMove)
    val currentOnClick by rememberUpdatedState(onClick)
    val currentOnScroll by rememberUpdatedState(onScroll)
    val shape = MaterialTheme.shapes.extraLarge
    Box(
        modifier = modifier
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .pointerInput(Unit) {
                val slop = viewConfiguration.touchSlop
                val width = size.width.toFloat().coerceAtLeast(1f)
                val height = size.height.toFloat().coerceAtLeast(1f)
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var totalMove = 0f
                    var moved = false
                    var lastCount = 1
                    var lastCx = 0f
                    var lastCy = 0f
                    var hasCentroid = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) {
                            break
                        }
                        val count = pressed.size
                        if (count >= 2) {
                            moved = true
                            var sumX = 0f
                            var sumY = 0f
                            for (change in pressed) {
                                sumX += change.position.x
                                sumY += change.position.y
                            }
                            val cx = sumX / count
                            val cy = sumY / count
                            if (hasCentroid && count == lastCount) {
                                val dx = (cx - lastCx) / width
                                val dy = (cy - lastCy) / height
                                if (dx != 0f || dy != 0f) {
                                    currentOnScroll(dx, dy)
                                }
                            }
                            lastCx = cx
                            lastCy = cy
                            lastCount = count
                            hasCentroid = true
                            event.changes.forEach { it.consume() }
                        } else {
                            val change = pressed[0]
                            val dx = change.position.x - change.previousPosition.x
                            val dy = change.position.y - change.previousPosition.y
                            lastCount = count
                            hasCentroid = false
                            if (dx != 0f || dy != 0f) {
                                totalMove += abs(dx) + abs(dy)
                                if (!moved && totalMove > slop) {
                                    moved = true
                                }
                                if (moved) {
                                    currentOnMove(dx / width, dy / height)
                                    change.consume()
                                }
                            }
                        }
                    }
                    if (!moved) {
                        currentOnClick()
                    }
                }
            },
    )
}
