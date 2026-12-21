package pl.lambada.songsync.ui.screens.lyricsFetch.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import pl.lambada.songsync.R

/**
 * Shows several album-cover candidates fetched on the fly. Tapping one selects it (tap again to unselect), and
 * "Use this cover" embeds it, so a mis-tap on a small tile no longer overwrites the song's art straight away.
 * Covers fade in over a placeholder, and links that fail to load are dropped from the grid instead of staying as
 * empty tiles. Duplicate URLs are already removed upstream; provider names are intentionally not shown.
 */
@Composable
fun ThumbnailPickerDialog(
    onRequestCovers: suspend () -> List<String>,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var loading by remember { mutableStateOf(true) }
    var covers by remember { mutableStateOf<List<String>>(emptyList()) }
    val failed = remember { mutableStateListOf<String>() }
    var selected by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        covers = runCatching { onRequestCovers() }.getOrDefault(emptyList())
        loading = false
    }

    val shown = covers.filterNot { it in failed }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            Button(
                onClick = { selected?.let { onPick(it) }; onDismiss() },
                enabled = selected != null,
            ) { Text(stringResource(R.string.use_this_cover)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
        title = { Text(stringResource(R.string.pick_thumbnail)) },
        text = {
            when {
                loading -> Box(
                    Modifier.fillMaxWidth().height(160.dp),
                    contentAlignment = Alignment.Center
                ) { CircularProgressIndicator() }

                shown.isEmpty() -> Text(stringResource(R.string.no_thumbnails_found))

                else -> LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                ) {
                    items(shown, key = { it }) { url ->
                        CoverTile(
                            url = url,
                            selected = url == selected,
                            onClick = { selected = if (selected == url) null else url },
                            onFailed = {
                                failed += url
                                if (selected == url) selected = null
                            },
                            modifier = Modifier.animateItem(),
                        )
                    }
                }
            }
        }
    )
}

@Composable
private fun CoverTile(
    url: String,
    selected: Boolean,
    onClick: () -> Unit,
    onFailed: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val shape = RoundedCornerShape(10.dp)
    val ring by animateDpAsState(if (selected) 3.dp else 0.dp, label = "coverRing")
    val scale by animateFloatAsState(if (selected) 0.94f else 1f, label = "coverScale")
    Box(
        modifier = modifier
            .padding(4.dp)
            .aspectRatio(1f)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .border(ring, MaterialTheme.colorScheme.primary, shape)
            .clickable(onClick = onClick),
    ) {
        AsyncImage(
            model = remember(url) { ImageRequest.Builder(context).data(url).crossfade(true).build() },
            contentDescription = null,
            contentScale = ContentScale.Crop,
            onError = { onFailed() },
            modifier = Modifier.fillMaxSize(),
        )
        AnimatedVisibility(
            visible = selected,
            enter = fadeIn() + scaleIn(),
            exit = fadeOut() + scaleOut(),
            modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
        ) {
            Box(
                Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}
