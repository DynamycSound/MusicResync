package pl.lambada.songsync.nowplaying

import android.os.Build
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import pl.lambada.songsync.util.toCrlf
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

private val audioTypes = setOf(
    "mp3", "m4a", "m4b", "flac", "aac", "ogg", "oga", "opus", "wav", "wma",
    "alac", "ape", "aiff", "aif", "wv", "mpc", "dsf", "dff", "tta", "tak", "mp2", "ac3",
)

internal fun File.isAudio() = extension.lowercase() in audioTypes && nameWithoutExtension.isNotBlank() && isFile

internal fun File.sidecar() = File(parentFile, "$nameWithoutExtension.lrc")

/** Keep every copy, including files excluded from MediaStore by a .nomedia ancestor. */
internal suspend fun audioFiles(roots: List<File>): List<File> {
    val context = currentCoroutineContext()
    return roots.flatMap { root ->
        root.walkTopDown().onEnter {
            context.ensureActive()
            it != File(root, "Android/data") && it != File(root, "Android/obb") &&
                runCatching { it.canonicalFile == it.absoluteFile }.getOrDefault(false)
        }.filter {
            context.ensureActive()
            it.isAudio()
        }.toList()
    }.distinct()
}

/** Reserve new names exclusively. Stage replacements so a failed write leaves the original intact. */
internal fun saveSidecar(audio: File, lrc: String, overwrite: Boolean): Boolean {
    if (!audio.isAudio() || audio.canonicalFile != audio.absoluteFile) throw IOException(audio.path)
    val target = audio.sidecar()
    if (!overwrite && target.exists()) return false
    val temp = File.createTempFile(".lyrics-", ".tmp", audio.parentFile)
    try {
        temp.writeText(lrc.toCrlf())
        val reserved = !overwrite || !target.exists()
        if (reserved && !target.createNewFile()) return false
        try {
            // The host JVM reports SDK 0. Legacy Android uses POSIX rename.
            if (Build.VERSION.SDK_INT >= 26 || Build.VERSION.SDK_INT == 0) {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING)
            } else if (!temp.renameTo(target)) {
                throw IOException(target.path)
            }
        } catch (e: IOException) {
            if (reserved) target.delete()
            throw e
        }
        return true
    } finally {
        temp.delete()
    }
}
