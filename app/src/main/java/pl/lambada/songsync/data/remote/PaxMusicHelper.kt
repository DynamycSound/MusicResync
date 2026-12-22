package pl.lambada.songsync.data.remote

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.decodeFromJsonElement
import pl.lambada.songsync.domain.model.lyrics_providers.PaxLyrics
import pl.lambada.songsync.domain.model.lyrics_providers.PaxLyricsLineDetails
import pl.lambada.songsync.domain.model.lyrics_providers.PaxResponse
import pl.lambada.songsync.util.ext.toLrcTimestamp
import pl.lambada.songsync.util.networking.Ktor.json

/** Turns Paxsenix's lyrics JSON (used for Apple Music and QQ Music) into LRC. */
class PaxMusicHelper {

    /**
     * The lyrics in [apiResponse] as LRC: word by word for "Syllable" lyrics, line by line for "Line" lyrics, and
     * null when they carry no times. With [multiPersonWordByWord], voices and background vocals are marked.
     */
    fun formatWordByWordLyrics(apiResponse: String, multiPersonWordByWord: Boolean): String? {
        val root = json.parseToJsonElement(apiResponse)
        // QQ lyrics can come as the bare list, which is always word by word.
        val response =
            if (root is JsonArray) PaxResponse("Syllable", json.decodeFromJsonElement<List<PaxLyrics>>(root))
            else json.decodeFromJsonElement<PaxResponse>(root)

        val lines = response.content.orEmpty().filter { it.timestamp != null }
        return when (response.type) {
            "Syllable" -> lines.joinToString("\n") { syllableLine(it, multiPersonWordByWord) }
            "Line" -> lines.joinToString("\n") { "[${it.timestamp!!.toLrcTimestamp()}]${plainText(it.text)}" }
            else -> null
        }?.ifBlank { null }
    }

    private fun syllableLine(line: PaxLyrics, multiPersonWordByWord: Boolean): String = buildString {
        append("[${line.timestamp!!.toLrcTimestamp()}]")
        if (multiPersonWordByWord) append(if (line.oppositeTurn) "v2:" else "v1:")
        appendSyllables(line.text)
        if (line.background && multiPersonWordByWord) {
            append("\n[bg:")
            appendSyllables(line.backgroundText)
            append("]")
        }
    }

    private fun StringBuilder.appendSyllables(syllables: List<PaxLyricsLineDetails>) {
        for (syllable in syllables) {
            val begin = syllable.timestamp?.let { "<${it.toLrcTimestamp()}>" }.orEmpty()
            if (!endsWith(begin)) append(begin)
            append(syllable.text)
            if (!syllable.part) append(" ")
            syllable.endtime?.let { append("<${it.toLrcTimestamp()}>") }
        }
    }

    private fun plainText(syllables: List<PaxLyricsLineDetails>): String =
        syllables.joinToString("") { if (it.part) it.text else it.text + " " }.trim()
}
