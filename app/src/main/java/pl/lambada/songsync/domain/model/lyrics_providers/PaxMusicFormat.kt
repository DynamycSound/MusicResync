package pl.lambada.songsync.domain.model.lyrics_providers

import kotlinx.serialization.Serializable

@Serializable
data class PaxResponse(
    val type: String? = null,
    val content: List<PaxLyrics>? = null
)

@Serializable
data class PaxLyrics(
    val text: List<PaxLyricsLineDetails> = emptyList(),
    val timestamp: Int? = null,
    val oppositeTurn: Boolean = false,
    val background: Boolean = false,
    val backgroundText: List<PaxLyricsLineDetails> = emptyList(),
    val endtime: Int? = null
)

@Serializable
data class PaxLyricsLineDetails(
    val text: String = "",
    /** The word goes on in the next syllable, so no space follows. */
    val part: Boolean = false,
    val timestamp: Int? = null,
    val endtime: Int? = null
)
