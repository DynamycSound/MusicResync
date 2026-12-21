package pl.lambada.songsync.ui.screens.settings.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NewReleases
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import pl.lambada.songsync.R
import pl.lambada.songsync.data.remote.ChangelogLine
import pl.lambada.songsync.data.remote.parseChangelog

/**
 * Tells the user a newer version is out and what changed, with a button to the release page on GitHub. Nothing is
 * downloaded or installed by the app itself.
 */
@Composable
fun UpdateAvailableDialog(
    onDismiss: () -> Unit,
    currentVersion: String,
    latestVersion: String,
    changelog: String,
    onDownloadRequest: () -> Unit,
) {
    val lines = remember(changelog) { parseChangelog(changelog) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Filled.NewReleases, contentDescription = null) },
        title = {
            Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                Text(stringResource(R.string.update_new_version))
                Text(
                    text = "v${currentVersion.removePrefix("v")}  →  v${latestVersion.removePrefix("v")}",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        },
        text = {
            Column {
                if (lines.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            stringResource(R.string.update_whats_new),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        lines.forEach { ChangelogRow(it) }
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
                }
                Text(
                    stringResource(R.string.update_install_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Button(onClick = onDownloadRequest) { Text(stringResource(R.string.update_get_on_github)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.update_later)) }
        }
    )
}

@Composable
private fun ChangelogRow(line: ChangelogLine) {
    when (line.kind) {
        ChangelogLine.Kind.HEADING -> Text(
            line.text,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 6.dp),
        )
        ChangelogLine.Kind.BULLET -> Row {
            Text("•", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(end = 8.dp))
            Text(line.text, style = MaterialTheme.typography.bodyMedium)
        }
        ChangelogLine.Kind.TEXT -> Text(line.text, style = MaterialTheme.typography.bodyMedium)
    }
}
