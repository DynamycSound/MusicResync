package pl.lambada.songsync.ui.screens.home.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.MusicOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.rememberAsyncImagePainter
import coil.imageLoader
import coil.request.ImageRequest
import pl.lambada.songsync.R
import pl.lambada.songsync.domain.model.Song
import pl.lambada.songsync.ui.components.AnimatedText
import pl.lambada.songsync.ui.theme.StatusColors
import pl.lambada.songsync.util.matching.LyricState


@OptIn(ExperimentalFoundationApi::class, ExperimentalSharedTransitionApi::class)
@Composable
fun SongItem(
    filePath: String,
    selected: Boolean,
    quickSelect: Boolean,
    onSelectionChanged: (Boolean) -> Unit,
    onNavigateToSongRequest: () -> Unit,
    song: Song,
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope,
    disableMarquee: Boolean = true,
    showPath: Boolean,
    lyricState: LyricState = LyricState.NO_LYRICS,
    confidencePercent: Int? = null,
) {
    val painter = rememberAsyncImagePainter(
        ImageRequest.Builder(LocalContext.current).data(data = song.imgUri).apply {
            placeholder(R.drawable.ic_song)
            error(R.drawable.ic_song)
        }.build(), imageLoader = LocalContext.current.imageLoader
    )
    val songName = song.title ?: stringResource(id = R.string.unknown)
    val artists = song.artist ?: stringResource(id = R.string.unknown)
    // A picked song gets a rounded tinted card (and a tick over its cover) instead of a flat grey stripe.
    val bgColor = if (selected) MaterialTheme.colorScheme.secondaryContainer
    else MaterialTheme.colorScheme.surface
    val titleColor = MaterialTheme.colorScheme.contentColorFor(bgColor)
    val detailColor = if (selected) titleColor.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant
    // Tall enough for both text lines at the phone's text size, so the artist isn't cut off with large text.
    val lineHeight = with(LocalDensity.current) { MaterialTheme.typography.bodyLarge.lineHeight.toDp() }
    val coverHeight = maxOf(56.dp, lineHeight * 2)
    val pathHeight = if (showPath) lineHeight + 4.dp else 0.dp
    val animatedBg by animateColorAsState(bgColor, label = "rowBackground")
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(24.dp + coverHeight + pathHeight)
            .padding(horizontal = 8.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(animatedBg)
            .combinedClickable(
                onClick = {
                    if (quickSelect)
                        onSelectionChanged(!selected)
                    else
                        onNavigateToSongRequest()
                },
                onLongClick = { onSelectionChanged(!selected) }
            )
            .padding(vertical = 10.dp, horizontal = 16.dp)
    ) {
        with(sharedTransitionScope) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.height(coverHeight),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .aspectRatio(1f)
                    ) {
                        Image(
                            painter = painter,
                            contentDescription = stringResource(id = R.string.album_cover),
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .sharedBounds(
                                    sharedContentState = rememberSharedContentState(key = "cover$filePath"),
                                    animatedVisibilityScope = animatedVisibilityScope,
                                    clipInOverlayDuringTransition = sharedTransitionScope.OverlayClip(
                                        RoundedCornerShape(20f)
                                    )
                                )
                                .fillMaxSize()
                                .clip(RoundedCornerShape(20f))
                        )
                        SelectedTick(visible = selected, modifier = Modifier.matchParentSize())
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        verticalArrangement = Arrangement.SpaceAround
                    ) {
                        AnimatedText(
                            animate = !disableMarquee,
                            text = songName,
                            fontSize = 16.sp,
                            color = titleColor,
                            modifier = Modifier.sharedBounds(
                                sharedContentState = rememberSharedContentState(key = "title$filePath"),
                                animatedVisibilityScope = animatedVisibilityScope
                            )
                        )
                        AnimatedText(
                            animate = !disableMarquee,
                            text = artists,
                            fontSize = 14.sp,
                            color = detailColor,
                            modifier = Modifier.sharedBounds(
                                sharedContentState = rememberSharedContentState(key = "artist$filePath"),
                                animatedVisibilityScope = animatedVisibilityScope
                            )
                        )
                    }
                }
                if (showPath) {
                    Spacer(modifier = Modifier.height(4.dp))
                    AnimatedText(
                        animate = !disableMarquee,
                        text = filePath.replace(".nowplaying", ""),
                        fontSize = 12.sp,
                        color = detailColor,
                        modifier = Modifier.sharedBounds(
                            sharedContentState = rememberSharedContentState(key = "path$filePath"),
                            animatedVisibilityScope = animatedVisibilityScope
                        )
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(12.dp))
        LyricStatusBadge(
            state = lyricState,
            confidencePercent = confidencePercent,
            modifier = Modifier.align(Alignment.CenterVertically)
        )
    }
}

/** The tick over a picked song's cover. */
@Composable
private fun SelectedTick(visible: Boolean, modifier: Modifier = Modifier) {
    AnimatedVisibility(
        visible = visible,
        enter = scaleIn(initialScale = 0.6f) + fadeIn(),
        exit = scaleOut(targetScale = 0.6f) + fadeOut(),
        modifier = modifier,
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(20f))
                .background(Color.Black.copy(alpha = 0.45f)),
        ) {
            Icon(
                imageVector = Icons.Filled.CheckCircle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp),
            )
        }
    }
}

/**
 * Trailing lyric-status indicator: a single music note tinted by state — green when the song has synced lyrics,
 * amber while it's worth verifying, red when it has none. No border, dot or symbols; just the note, with a
 * spinner shown while a match is being fetched. Colour animates as a song moves between states during a batch.
 */
@Composable
fun LyricStatusBadge(
    state: LyricState,
    confidencePercent: Int?,
    modifier: Modifier = Modifier,
) {
    if (state == LyricState.FETCHING) {
        CircularProgressIndicator(
            modifier = modifier.size(20.dp),
            strokeWidth = 2.dp,
            color = MaterialTheme.colorScheme.primary
        )
        return
    }

    val tint = when (state) {
        LyricState.SYNCED, LyricState.HAS_LYRICS -> StatusColors.good // green: has synced lyrics
        LyricState.REVIEW -> StatusColors.check                      // amber: verify
        // Plain (unsynced) .lrc is treated as missing: red, so the user knows it still needs real synced lyrics.
        LyricState.UNSYNCED -> StatusColors.missing
        LyricState.NO_LYRICS, LyricState.FAILED -> StatusColors.missing // red: no lyrics
        LyricState.FETCHING -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val animatedTint by animateColorAsState(tint, label = "noteColor")
    val description = when (state) {
        LyricState.UNSYNCED -> stringResource(R.string.lyrics_need_sync)
        LyricState.FAILED -> stringResource(R.string.previous_result_failed)
        LyricState.NO_LYRICS -> stringResource(R.string.tab_no_lyrics)
        else -> stringResource(R.string.tab_has_lyrics)
    }

    Icon(
        // FAILED (a real fetch/save error, remembered across restarts) gets its own crossed-out note so it can
        // be told apart from a plain "no lyrics found" row at a glance.
        imageVector = if (state == LyricState.FAILED) Icons.Filled.MusicOff else Icons.Filled.MusicNote,
        contentDescription = description,
        tint = animatedTint,
        modifier = modifier.size(26.dp)
    )
}