package dev.freebuff.cardisplay.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
internal fun ConnectionSection(onGrant: () -> Unit, onBind: () -> Unit) {
    SectionCard(
        title = "Shizuku helper",
        supporting = "Grant Shizuku access, then bind the shell helper that creates " +
            "the virtual display.",
    ) {
        ButtonGroup(
            modifier = Modifier.fillMaxWidth(),
            overflowIndicator = { menuState ->
                IconButton(onClick = { menuState.show() }) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "More actions",
                    )
                }
            },
        ) {
            clickableItem(
                onClick = onGrant,
                label = "Grant Shizuku",
                weight = 1f,
            )
            clickableItem(
                onClick = onBind,
                label = "Bind helper",
                weight = 1f,
            )
        }
    }
}

@Composable
internal fun AudioSection(capturing: Boolean, onToggle: (Boolean) -> Unit) {
    SectionCard(
        title = "System audio",
        supporting = "Capture playback from other apps and send it to Android Auto. " +
            "Allow screen capture when asked; it is used only to authorize audio capture.",
    ) {
        ToggleButton(
            checked = capturing,
            onCheckedChange = onToggle,
            modifier = Modifier.fillMaxWidth(),
            icon = {
                Icon(
                    imageVector = if (capturing) {
                        Icons.Rounded.Check
                    } else {
                        Icons.Rounded.PlayArrow
                    },
                    contentDescription = null,
                )
            },
        ) {
            Text(if (capturing) "Stop audio capture" else "Allow audio capture")
        }
    }
}

@Composable
internal fun LaunchSection(
    packageName: String,
    onPackageNameChange: (String) -> Unit,
    onLaunch: () -> Unit,
) {
    SectionCard(
        title = "Launch an app",
        supporting = "Open a package on the virtual display while Android Auto is connected.",
    ) {
        OutlinedTextField(
            value = packageName,
            onValueChange = onPackageNameChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Package name") },
            singleLine = true,
            shape = MaterialTheme.shapes.large,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Go,
            ),
            keyboardActions = KeyboardActions(onGo = { onLaunch() }),
        )
        Button(
            onClick = onLaunch,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Launch on virtual display")
        }
    }
}

@Composable
internal fun ResultCard(message: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.largeIncreased,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "Last action",
                style = MaterialTheme.typography.titleSmallEmphasized,
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    supporting: String,
    content: @Composable ColumnScope.() -> Unit,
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
            Text(
                text = supporting,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            content()
        }
    }
}
