package pl.lambada.songsync.domain.model.lyrics_providers.others

import kotlinx.serialization.Serializable

@Serializable
data class NeteaseResponse(
    val result: NeteaseResult? = null,
    val code: Int = 200
)

@Serializable
data class NeteaseResult(
    val songs: List<NeteaseSong> = emptyList(),
    val songCount: Int = 0
)

@Serializable
data class NeteaseSong(
    val name: String,
    val id: Long,
    val artists: List<NeteaseArtist>,
    val duration: Long? = null, // playback length in milliseconds (used for confidence scoring)
    val album: NeteaseAlbum? = null,
)

@Serializable
data class NeteaseAlbum(
    val name: String? = null
)

@Serializable
data class NeteaseArtist(
    val name: String
)

@Serializable
data class NeteaseLyricsResponse(
    val lrc: NeteaseLyrics? = null,
    val tlyric: NeteaseLyrics? = null,
    val romalrc: NeteaseLyrics? = null,
    val code: Int = 200
)

@Serializable
data class NeteaseLyrics(
    val lyric: String? = null
)
