package pl.lambada.songsync.data.remote.lyrics_providers.others

import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import pl.lambada.songsync.domain.model.lyrics_providers.others.LyricsPlusLine
import pl.lambada.songsync.domain.model.lyrics_providers.others.LyricsPlusResponse
import pl.lambada.songsync.domain.model.lyrics_providers.others.LyricsPlusWord
import pl.lambada.songsync.util.ext.toLrcTimestamp
import pl.lambada.songsync.util.networking.Ktor.client
import pl.lambada.songsync.util.networking.Ktor.json
import java.io.IOException

/**
 * LyricsPlus (github.com/ibratabian17/YouLyPlus backend): word-by-word and line-synced lyrics for a
 * title/artist/length, with no search step. The service picks the song itself and can pick a different one, so
 * [find] reports what it picked and the caller has to check it.
 */
class LyricsPlusAPI {

    /**
     * What the service answered: [lrc] when the lyrics are timed, [plain] when they are only text, and the song
     * they belong to (null fields when the service doesn't say).
     */
    data class Result(
        val lrc: String?,
        val plain: String?,
        val title: String?,
        val artist: String?,
        val album: String?,
        val durationSec: Double?,
    )

    /** The lyrics the service has for [title] by [artist], or null when it has none. */
    suspend fun find(
        title: String,
        artist: String,
        durationSec: Int? = null,
        album: String? = null,
        multiPersonWordByWord: Boolean = false,
    ): Result? {
        if (title.isBlank() || artist.isBlank()) return null

        val http = client.get("$BASE_URL/v2/lyrics/get") {
            parameter("title", title)
            parameter("artist", artist)
            if (durationSec != null && durationSec > 0) parameter("duration", durationSec)
            if (!album.isNullOrBlank()) parameter("album", album)
        }
        if (http.status.value >= 500 || http.status.value == 429)
            throw IOException("LyricsPlus failed: HTTP ${http.status.value}")
        val body = http.bodyAsText(Charsets.UTF_8)
        if (http.status.value !in 200..299 || body.isBlank()) return null

        return toResult(json.decodeFromString<LyricsPlusResponse>(body), multiPersonWordByWord)
    }

    internal fun toResult(response: LyricsPlusResponse, multiPersonWordByWord: Boolean): Result? {
        val lines = response.lyrics?.takeIf { it.isNotEmpty() } ?: return null
        // "None" lyrics have no times: every line says 0, which would show the whole song at once.
        val timed = !response.type.equals("None", ignoreCase = true) && lines.any { it.time > 0 }
        val song = response.processingTime?.selectedSongMetadata
        return Result(
            lrc = if (timed) convertToLrc(response, multiPersonWordByWord) else null,
            plain = if (timed) null else lines.joinToString("\n") { it.text.trim() }.trim().ifBlank { null },
            title = song?.title ?: response.metadata?.title,
            artist = song?.artist ?: response.metadata?.artist,
            album = song?.album ?: response.metadata?.album,
            // For QQ Music songs the service repeats the length it was asked for, whatever the song's own length is.
            durationSec = song?.duration?.takeUnless { song.source.equals("QQ Music", ignoreCase = true) },
        )
    }

    /**
     * Converts a LyricsPlus response into the app's LRC dialect: `[mm:ss.SSS]` line stamps, and for "Word"
     * bodies the same `<begin>word <end>` inline syllable timing that the Apple/QQ providers emit (see
     * [pl.lambada.songsync.data.remote.PaxMusicHelper]), so the player renders it word-by-word out of the box.
     */
    private fun convertToLrc(response: LyricsPlusResponse, multiPersonWordByWord: Boolean): String? {
        val lyrics = response.lyrics?.takeIf { it.isNotEmpty() } ?: return null
        val wordSync = response.type.equals("Word", ignoreCase = true)

        // Only tag voices when the song actually alternates between more than one singer.
        val singers = lyrics.mapNotNull { it.element?.singer?.lowercase() }.distinct()
        val tagVoices = multiPersonWordByWord && singers.size > 1
        val primarySinger = singers.firstOrNull()

        val sb = StringBuilder(lyrics.size * 64)
        for (line in lyrics) {
            val mainWords = line.syllabus?.filter { !it.isBackground }.orEmpty()
            val bgWords = line.syllabus?.filter { it.isBackground }.orEmpty()

            val hasMain = if (wordSync && line.syllabus != null) mainWords.isNotEmpty() else line.text.isNotBlank()
            if (hasMain) {
                sb.append("[${line.time.toInt().toLrcTimestamp()}]")
                if (tagVoices) {
                    sb.append(if (line.element?.singer?.lowercase() == primarySinger) "v1:" else "v2:")
                }
                if (wordSync && mainWords.isNotEmpty()) appendWordByWord(sb, mainWords)
                else sb.append(line.text.trim())
                sb.append('\n')
            }

            // Background vocals only make sense in the multi-person word-by-word format (mirrors PaxMusicHelper).
            if (bgWords.isNotEmpty() && multiPersonWordByWord && wordSync) {
                // Rewrite the trailing newline so the [bg:...] block attaches to its main line.
                if (sb.endsWith("\n")) sb.setLength(sb.length - 1)
                sb.append("\n[bg:")
                appendWordByWord(sb, bgWords)
                sb.append("]\n")
            }
        }
        return sb.toString().trimEnd().ifBlank { null }
    }

    /** Appends `<begin>word <end>` blocks, deduplicating an end stamp that equals the next word's begin. */
    private fun appendWordByWord(sb: StringBuilder, words: List<LyricsPlusWord>) {
        for (word in words) {
            if (word.text.isBlank()) continue
            val begin = "<${word.time.toInt().toLrcTimestamp()}>"
            val end = "<${(word.time + word.duration).toInt().toLrcTimestamp()}>"
            if (!sb.endsWith(begin)) sb.append(begin)
            // A syllable carries its own trailing space; one without it belongs to the same word as the next.
            sb.append(word.text.trimStart())
            sb.append(end)
        }
    }

    private companion object {
        // The only mirror still answering (checked 2026-12-21); the others are gone and cost a timeout each.
        const val BASE_URL = "https://lyricsplus.binimum.org"
    }
}
