package pl.lambada.songsync.nowplaying

import android.content.Context
import android.content.IntentFilter
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.util.Log
import java.io.File

internal fun Context.audioRoots(): List<File> =
    (listOf(Environment.getExternalStorageDirectory()) + getExternalFilesDirs(null).mapNotNull {
        it?.parentFile?.parentFile?.parentFile?.parentFile
    }).map { it.canonicalFile }.distinct()

// PowerampAPI.ACTION_TRACK_CHANGED is sticky. Never trust a previous track or a cue subtrack.
private fun NowPlayingTrack.powerampPath(context: Context): String? {
    if (packageName != "com.maxmpz.audioplayer") return null
    val intent = context.registerReceiver(null, IntentFilter("$packageName.TRACK_CHANGED")) ?: return null
    val info = intent.getBundleExtra("track") ?: intent.extras ?: return null
    if (info.getBoolean("isCue") || info.getString("title")?.trim() != title) return null
    if (artist != null && info.getString("artist")?.trim() != artist) return null
    if (album != null && info.getString("album")?.trim() != album) return null
    val length = info.getInt("durMs")
    if (length > 0 && durationMs != null && kotlin.math.abs(length - durationMs) > 1000) return null
    return info.getString("path")
}

internal fun NowPlayingTrack.localAudio(context: Context): File? {
    val roots = runCatching { context.audioRoots() }.getOrNull() ?: return null
    val poweramp = runCatching { powerampPath(context) }.getOrNull()
    val audio = listOfNotNull(mediaUri, poweramp).firstNotNullOfOrNull { value ->
        runCatching {
            val uri = Uri.parse(value)
            val file = when {
                value.startsWith("/") -> File(value)
                uri.scheme == "file" -> File(uri.path ?: return@runCatching null)
                uri.authority == "com.android.externalstorage.documents" -> {
                    val id = DocumentsContract.getDocumentId(uri)
                    val volume = id.substringBefore(':')
                    val root = if (volume == "primary") roots.first()
                        else roots.find { it.name.equals(volume, true) } ?: return@runCatching null
                    File(root, id.substringAfter(':'))
                }
                else -> return@runCatching null
            }.canonicalFile
            file.takeIf { it.isAudio() && roots.any { root -> it.startsWith(root) } }
        }.getOrNull()
    }
    Log.d("LiveLyrics", "Session URI=${mediaUri != null}, Poweramp path=${poweramp != null}, resolved=${audio != null}")
    return audio
}
