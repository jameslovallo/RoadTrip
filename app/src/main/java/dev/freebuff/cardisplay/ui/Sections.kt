package dev.freebuff.cardisplay.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun PermissionsCard(
    status: RoadTripStatus,
    onGrantOrConnect: () -> Unit,
    onAllowAudio: () -> Unit,
) {
    SectionCard(title = "Permissions") {
        if (!status.helperBound) {
            val label = when {
                !status.shizukuAlive -> "Open Shizuku"
                !status.shizukuPermission -> "Grant Shizuku"
                else -> "Connect"
            }
            Button(
                onClick = onGrantOrConnect,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(label)
            }
        }
        if (!status.recordAudioGranted) {
            Button(
                onClick = onAllowAudio,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Allow audio")
            }
        }
    }
}

@Composable
internal fun AudioCard(
    capturing: Boolean,
    onForward: () -> Unit,
    onStop: () -> Unit,
) {
    SectionCard(title = "Audio") {
        if (capturing) {
            OutlinedButton(
                onClick = onStop,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Stop audio")
            }
        } else {
            Button(
                onClick = onForward,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Forward audio")
            }
        }
    }
}

@Composable
internal fun AppRows(
    apps: List<AppEntry>,
    favorites: Set<String>,
    onLaunch: (String) -> Unit,
    onToggleFavorite: (String) -> Unit,
) {
    if (apps.isEmpty()) {
        return
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.largeIncreased,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Column(
            modifier = Modifier.padding(vertical = 8.dp),
        ) {
            apps.forEach { app ->
                AppRow(
                    app = app,
                    favorite = app.packageName in favorites,
                    onLaunch = { onLaunch(app.packageName) },
                    onToggleFavorite = { onToggleFavorite(app.packageName) },
                )
            }
        }
    }
}

@Composable
private fun AppRow(
    app: AppEntry,
    favorite: Boolean,
    onLaunch: () -> Unit,
    onToggleFavorite: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(MaterialTheme.shapes.large)
            .clickable(onClick = onLaunch)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Image(
            bitmap = app.icon,
            contentDescription = null,
            modifier = Modifier.size(40.dp),
        )
        Text(
            text = app.label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        IconButton(onClick = onToggleFavorite) {
            Icon(
                imageVector = Icons.Rounded.Star,
                contentDescription = if (favorite) "Remove favorite" else "Add favorite",
                tint = if (favorite) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.outline
                },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AudioSourceSheet(
    apps: List<AppEntry>,
    favorites: Set<String>,
    onDismiss: () -> Unit,
    onSelect: (AppEntry?) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val sorted = apps.sortedWith(
        compareByDescending<AppEntry> { it.packageName in favorites }
            .thenBy { it.label.lowercase() }
    )
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 24.dp),
        ) {
            Text(
                text = "Forward audio from",
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                style = MaterialTheme.typography.titleLargeEmphasized,
            )
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp),
            ) {
                item {
                    Text(
                        text = "All apps",
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(null) }
                            .padding(horizontal = 24.dp, vertical = 14.dp),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
                items(sorted, key = { it.packageName }) { app ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(app) }
                            .padding(horizontal = 24.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Image(
                            bitmap = app.icon,
                            contentDescription = null,
                            modifier = Modifier.size(36.dp),
                        )
                        Text(
                            text = app.label,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.largeIncreased,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLargeEmphasized,
            )
            content()
        }
    }
}
