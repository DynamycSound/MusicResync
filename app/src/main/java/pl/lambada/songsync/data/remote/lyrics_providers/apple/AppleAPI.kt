package pl.lambada.songsync.data.remote.lyrics_providers.apple

import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import pl.lambada.songsync.data.remote.PaxMusicHelper
import pl.lambada.songsync.domain.model.SongInfo
import pl.lambada.songsync.util.EmptyQueryException
import pl.lambada.songsync.util.networking.Ktor.client
import pl.lambada.songsync.util.networking.Ktor.json
import pl.lambada.songsync.util.networking.RateLimitPause
import java.io.IOException

/**
 * Apple Music: songs are found through the public iTunes Search API, lyrics come from Paxsenix by the same track
 * id. (Apple's own catalogue API needs a developer token that its web player no longer ships in its scripts.)
 */
class AppleAPI {

    @Serializable
    private data class SearchResponse(val results: List<Track> = emptyList())

    @Serializable
    private data class Track(
        val trackId: Long? = null,
        val trackName: String? = null,
        val artistName: String? = null,
        val collectionName: String? = null,
        val trackTimeMillis: Long? = null,
        val artworkUrl100: String? = null,
        val trackViewUrl: String? = null,
    )

    /** The [offset]-th song Apple Music finds for [query], or null when there are no more. */
    suspend fun getSongInfo(query: SongInfo, offset: Int = 0): SongInfo? {
        val term = query.searchText()
        if (term.isEmpty()) throw EmptyQueryException()

        val track = search(term).getOrNull(offset) ?: return null
        return SongInfo(
            songName = track.trackName,
            artistName = track.artistName,
            songLink = track.trackViewUrl,
            albumCoverLink = track.artworkUrl100,
            appleID = track.trackId,
            album = track.collectionName,
            durationSec = track.trackTimeMillis?.let { it / 1000.0 },
        )
    }

    /** The song's lyrics as LRC, or null when Apple has no timed lyrics for it. */
    suspend fun getSyncedLyrics(id: Long, multiPersonWordByWord: Boolean): String? {
        val response = client.get("https://lyrics.paxsenix.org/apple-music/lyrics") { parameter("id", id) }
        if (response.status.value == 503) throw IOException("Apple Music lyrics are busy (HTTP 503)")
        val body = response.bodyAsText(Charsets.UTF_8)
        if (response.status.value !in 200..299 || body.isBlank()) return null
        return PaxMusicHelper().formatWordByWordLyrics(body, multiPersonWordByWord)
    }

    /**
     * One call per search term: the hits are kept, so stepping through the offsets of a term costs nothing extra.
     * Apple allows about twenty searches a minute; once it refuses, searches pause instead of piling on.
     */
    private suspend fun search(term: String): List<Track> = searchLock.withLock {
        recentSearches[term]?.let { return it }
        pause.check()

        val response = client.get("https://itunes.apple.com/search") {
            parameter("term", term)
            parameter("media", "music")
            parameter("entity", "song")
            parameter("country", "us")
            parameter("limit", SEARCH_LIMIT)
        }
        if (response.status.value == 403 || response.status.value == 429) pause.begin()
        if (response.status.value !in 200..299) throw IOException("iTunes search failed: HTTP ${response.status.value}")

        json.decodeFromString<SearchResponse>(response.bodyAsText(Charsets.UTF_8)).results
            .filter { it.trackId != null && !it.trackName.isNullOrBlank() }
            .also { recentSearches[term] = it }
    }

    private companion object {
        const val SEARCH_LIMIT = 10

        // Shared: the service and the matcher each make their own instance, but the limit is per device.
        val searchLock = Mutex()
        val pause = RateLimitPause("Apple Music")
        val recentSearches = object : LinkedHashMap<String, List<Track>>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Track>>) = size > 32
        }
    }
}
