package pl.lambada.songsync.ui.screens.settings.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import pl.lambada.songsync.R
import pl.lambada.songsync.domain.model.LyricsSaveMode

/** "Save lyrics as": a .lrc file next to the song (the default), inside the song file itself, or both. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LyricsSaveModeSetting(
    selected: LyricsSaveMode,
    onSelect: (LyricsSaveMode) -> Unit,
) {
    Column(modifier = Modifier.padding(horizontal = 22.dp, vertical = 16.dp)) {
        Text(text = stringResource(R.string.save_lyrics_as))
        Text(
            text = stringResource(
                when (selected) {
                    LyricsSaveMode.LRC -> R.string.save_lyrics_as_lrc_summary
                    LyricsSaveMode.EMBED -> R.string.save_lyrics_as_embed_summary
                    LyricsSaveMode.BOTH -> R.string.save_lyrics_as_both_summary
                }
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            modifier = Modifier.padding(top = 2.dp, bottom = 12.dp),
        )
        val modes = LyricsSaveMode.entries
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            modes.forEachIndexed { index, mode ->
                SegmentedButton(
                    selected = mode == selected,
                    onClick = { onSelect(mode) },
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = modes.size),
                ) {
                    Text(
                        text = stringResource(
                            when (mode) {
                                LyricsSaveMode.LRC -> R.string.save_lyrics_as_lrc
                                LyricsSaveMode.EMBED -> R.string.save_lyrics_as_embed
                                LyricsSaveMode.BOTH -> R.string.save_lyrics_as_both
                            }
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
