package pl.lambada.songsync.nowplaying

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pl.lambada.songsync.R
import pl.lambada.songsync.domain.model.Song
import java.io.File

@Composable
internal fun SaveLyricsButton(track: NowPlayingTrack, loadedPath: String?, lrc: String, library: List<Song>) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var replace by remember { mutableStateOf<File?>(null) }
    var choices by remember { mutableStateOf<List<File>?>(null) }

    fun save(selected: File? = null, overwrite: Boolean = false) {
        if (busy) return
        busy = true
        choices = null
        replace = null
        scope.launch {
            try {
                // A second copy can have identical session metadata. Recheck before automatic saves.
                val audio = selected ?: withContext(Dispatchers.IO) {
                    track.localAudio(context)?.takeIf { loadedPath == null || it.path == loadedPath }
                }
                if (audio == null) {
                    // A filename or tag match is only a suggestion, even if just one copy is visible.
                    choices = withContext(Dispatchers.IO) {
                        val local = NowPlayingLogic.findLocalMatch(track.title, track.artist, track.durationMs, library)
                        audioFiles(context.audioRoots()).sortedWith(
                            compareByDescending<File> { it.path == local?.filePath }
                                .thenByDescending { it.nameWithoutExtension.contains(track.title, ignoreCase = true) }
                                .thenBy { it.name.lowercase() }
                        )
                    }
                } else if (withContext(Dispatchers.IO) { saveSidecar(audio, lrc, overwrite) }) {
                    Toast.makeText(context, context.getString(R.string.live_saved_lrc, audio.sidecar().name),
                        Toast.LENGTH_LONG).show()
                } else {
                    replace = audio
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val reason = context.getString(R.string.live_storage_error)
                Toast.makeText(context, context.getString(R.string.save_failed, "$reason ${e.message.orEmpty()}"),
                    Toast.LENGTH_LONG).show()
            } finally {
                busy = false
            }
        }
    }

    FilledTonalButton(
        onClick = { save() },
        enabled = !busy,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
    ) { Text(stringResource(if (busy) R.string.live_searching_files else R.string.live_save_lrc)) }

    replace?.let { audio ->
        AlertDialog(
            onDismissRequest = { replace = null },
            title = { Text(stringResource(R.string.live_replace_lrc)) },
            text = { Text(audio.sidecar().path) },
            confirmButton = {
                TextButton(onClick = { save(audio, overwrite = true) }) { Text(stringResource(R.string.save)) }
            },
            dismissButton = {
                TextButton(onClick = { replace = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    choices?.let { files ->
        var query by remember { mutableStateOf("") }
        val matches = remember(query, files) { files.filter { it.path.contains(query, ignoreCase = true) } }
        AlertDialog(
            onDismissRequest = { choices = null },
            title = { Text(stringResource(R.string.live_choose_audio)) },
            text = {
                Column {
                    OutlinedTextField(query, { query = it }, singleLine = true,
                        label = { Text(stringResource(R.string.live_find_audio)) })
                    if (matches.isEmpty()) Text(stringResource(R.string.live_no_audio))
                    LazyColumn(Modifier.heightIn(max = 350.dp)) {
                        items(matches) { file ->
                            Text(file.path, Modifier.fillMaxWidth().clickable { save(file) }.padding(vertical = 12.dp))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { choices = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}
