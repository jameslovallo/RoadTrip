@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
)

package dev.freebuff.cardisplay.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

private const val HOLD_DELAY_MS = 400L
private const val POINTER_SMOOTHING = 0.6f
private const val POINTER_MIN_STEP = 1.5f

private class HoldState {
    @Volatile var moved = false
    @Volatile var held = false
    @Volatile var scrolling = false
    var job: Job? = null
}

/** Phone trackpad for the active app on the virtual display. */
@Composable
internal fun TrackpadScreen(
    appLabel: String,
    onBack: () -> Unit,
    onMove: (Float, Float) -> Unit,
    onClick: () -> Unit,
    onDown: () -> Unit,
    onUp: () -> Unit,
    onScroll: (Float, Float) -> Unit,
    onAndroidBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onBack)
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface),
    ) {
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .windowInsetsPadding(systemGestureInsets())
                .imePadding(),
            containerColor = MaterialTheme.colorScheme.surface,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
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
                    windowInsets = WindowInsets.statusBars.only(WindowInsetsSides.Top),
                    colors = roadTripTopAppBarColors(),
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
                    onDown = onDown,
                    onUp = onUp,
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
    onDown: () -> Unit,
    onUp: () -> Unit,
    onScroll: (Float, Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnMove by rememberUpdatedState(onMove)
    val currentOnClick by rememberUpdatedState(onClick)
    val currentOnDown by rememberUpdatedState(onDown)
    val currentOnUp by rememberUpdatedState(onUp)
    val currentOnScroll by rememberUpdatedState(onScroll)
    val scope = rememberCoroutineScope()
    val hold = remember { HoldState() }
    fun cancelHold() {
        hold.job?.cancel()
    }
    fun startHold() {
        cancelHold()
        hold.job = scope.launch {
            delay(HOLD_DELAY_MS)
            if (!hold.moved && !hold.held && !hold.scrolling) {
                hold.held = true
                currentOnDown()
            }
        }
    }
    val shape = MaterialTheme.shapes.extraLarge
    Box(
        modifier = modifier
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
            .pointerInput(Unit) {
                val slop = viewConfiguration.touchSlop
                val width = size.width.toFloat().coerceAtLeast(1f)
                val height = size.height.toFloat().coerceAtLeast(1f)
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    hold.moved = false
                    hold.held = false
                    hold.scrolling = false
                    startHold()
                    var scrolling = false
                    var lastCount = 1
                    var lastCx = 0f
                    var lastCy = 0f
                    var hasCentroid = false
                    var filteredX = down.position.x
                    var filteredY = down.position.y
                    var prevFilteredX = filteredX
                    var prevFilteredY = filteredY
                    var pendingX = 0f
                    var pendingY = 0f
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) {
                            break
                        }
                        val count = pressed.size
                        if (count >= 2) {
                            if (hold.held) {
                                hold.held = false
                                currentOnUp()
                            }
                            cancelHold()
                            if (!scrolling) {
                                scrolling = true
                                hold.scrolling = true
                                hold.moved = true
                            }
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
                        } else if (scrolling) {
                            // Keep scrolling until every finger lifts.
                            lastCount = count
                            hasCentroid = false
                            event.changes.forEach { it.consume() }
                        } else {
                            val change = pressed[0]
                            if (!hold.moved && !hold.held) {
                                val total = abs(change.position.x - down.position.x) +
                                    abs(change.position.y - down.position.y)
                                if (total <= slop) {
                                    continue
                                }
                                hold.moved = true
                                cancelHold()
                                filteredX = change.previousPosition.x
                                filteredY = change.previousPosition.y
                                prevFilteredX = filteredX
                                prevFilteredY = filteredY
                            }
                            val rawDx = change.position.x - change.previousPosition.x
                            val rawDy = change.position.y - change.previousPosition.y
                            if (rawDx != 0f || rawDy != 0f) {
                                filteredX += (change.position.x - filteredX) * POINTER_SMOOTHING
                                filteredY += (change.position.y - filteredY) * POINTER_SMOOTHING
                                pendingX += filteredX - prevFilteredX
                                pendingY += filteredY - prevFilteredY
                                prevFilteredX = filteredX
                                prevFilteredY = filteredY
                                if (abs(pendingX) + abs(pendingY) >= POINTER_MIN_STEP) {
                                    // Both axes use the trackpad width as the unit.
                                    currentOnMove(pendingX / width, pendingY / width)
                                    pendingX = 0f
                                    pendingY = 0f
                                }
                            }
                            change.consume()
                        }
                    }
                    cancelHold()
                    if (!scrolling && (pendingX != 0f || pendingY != 0f)) {
                        currentOnMove(pendingX / width, pendingY / width)
                    }
                    if (hold.held) {
                        hold.held = false
                        currentOnUp()
                    } else if (!hold.moved) {
                        currentOnClick()
                    }
                }
            },
    )
}
