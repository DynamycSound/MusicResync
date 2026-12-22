package pl.lambada.songsync.data.remote.lyrics_providers.others

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import pl.lambada.songsync.domain.model.SongInfo
import pl.lambada.songsync.domain.model.lyrics_providers.others.NeteaseLyricsResponse
import pl.lambada.songsync.domain.model.lyrics_providers.others.NeteaseResponse
import pl.lambada.songsync.domain.model.lyrics_providers.others.NeteaseSong
import pl.lambada.songsync.util.EmptyQueryException
import pl.lambada.songsync.util.networking.Ktor.client
import pl.lambada.songsync.util.networking.Ktor.json
import pl.lambada.songsync.util.networking.RateLimitPause
import java.io.IOException

class NeteaseAPI {
    private val baseURL = "http://music.163.com/api/"

    // stolen from github https://github.com/0x7d4/syncedlyrics/blob/ab744c9ebb96d310861364142ef95706c36a6b1a/syncedlyrics/providers/netease.py#L19C19-L19C19
    private val reqHeaders = mapOf(
        "Accept" to "application/json",
        "Accept-Language" to "en-US,en;q=0.9,fa;q=0.8",
        "Cache-Control" to "max-age=0",
        "Sec-ch-ua" to "\".Not/A)Brand\";v=\"99\", \"Google Chrome\";v=\"103\", \"Chromium\";v=\"103\"",
        "Sec-ch-ua-mobile" to "?0",
        "Sec-ch-ua-platform" to "\"Windows\"",
        "Sec-Fetch-Dest" to "document",
        "Sec-Fetch-Mode" to "navigate",
        "Sec-Fetch-Site" to "none",
        "Sec-Fetch-User" to "?1",
        "Upgrade-Insecure-Requests" to "1",
        "Cookie" to "NMTID=00OAVK3xqDG726ITU6jopU6jF2yMk0AAAGCO8l1BA; JSESSIONID-WYYY=8KQo11YK2GZP45RMlz8Kn80vHZ9%2FGvwzRKQXXy0iQoFKycWdBlQjbfT0MJrFa6hwRfmpfBYKeHliUPH287JC3hNW99WQjrh9b9RmKT%2Fg1Exc2VwHZcsqi7ITxQgfEiee50po28x5xTTZXKoP%2FRMctN2jpDeg57kdZrXz%2FD%2FWghb%5C4DuZ%3A1659124633932; _iuqxldmzr_=32; _ntes_nnid=0db6667097883aa9596ecfe7f188c3ec,1659122833973; _ntes_nuid=0db6667097883aa9596ecfe7f188c3ec; WNMCID=xygast.1659122837568.01.0; WEVNSM=1.0.0; WM_NI=CwbjWAFbcIzPX3dsLP%2F52VB%2Bxr572gmqAYwvN9KU5X5f1nRzBYl0SNf%2BV9FTmmYZy%2FoJLADaZS0Q8TrKfNSBNOt0HLB8rRJh9DsvMOT7%2BCGCQLbvlWAcJBJeXb1P8yZ3RHA%3D; WM_NIKE=9ca17ae2e6ffcda170e2e6ee90c65b85ae87b9aa5483ef8ab3d14a939e9a83c459959caeadce47e991fbaee82af0fea7c3b92a81a9ae8bd64b86beadaaf95c9cedac94cf5cedebfeb7c121bcaefbd8b16dafaf8fbaf67e8ee785b6b854f7baff8fd1728287a4d1d246a6f59adac560afb397bbfc25ad9684a2c76b9a8d00b2bb60b295aaafd24a8e91bcd1cb4882e8beb3c964fb9cbd97d04598e9e5a4c6499394ae97ef5d83bd86a3c96f9cbeffb1bb739aed9ea9c437e2a3; WM_TID=AAkRFnl03RdABEBEQFOBWHCPOeMra4IL; playerid=94262567",
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/109.0.0.0 Safari/537.36",
    )

    /**
     * MusicResync: returns up to [limit] search hits with their Netease id, title, artists, album and duration
     * (ms), so the confidence scorer can rank them and pick by title/artist/duration. Lyrics are fetched
     * separately via [getSyncedLyrics] for the chosen id. Throws when the service fails, so the caller can retry.
     */
    suspend fun searchCandidates(query: String, limit: Int = 8): List<NeteaseSong> {
        if (query.isBlank()) return emptyList()
        pause.check()
        val response = client.get(baseURL + "search/pc") {
            reqHeaders.forEach { header(it.key, it.value) }
            parameter("limit", limit)
            parameter("type", 1)
            parameter("offset", 0)
            parameter("s", query)
        }
        if (response.status.value !in 200..299) throw IOException("Netease answered ${response.status.value}")
        val body = response.bodyAsText(Charsets.UTF_8)
        if (body == "[]") return emptyList()
        return parseSearch(body)
    }

    /**
     * Searches for synced lyrics using the song name and artist name.
     * @param query The SongInfo object with songName and artistName fields filled.
     * @return Search result as a SongInfo object.
     */
    suspend fun getSongInfo(query: SongInfo, offset: Int? = 0): SongInfo? {
        val search = query.searchText()

        if (search.isBlank())
            throw EmptyQueryException()
        pause.check()

        val response = client.get(
            baseURL + "search/pc"
        ) {
            reqHeaders.forEach {
                header(it.key, it.value)
            }
            parameter("limit", 1)
            parameter("type", 1)
            parameter("offset", offset)
            parameter("s", search)
        }
        val responseBody = response.bodyAsText(Charsets.UTF_8)

        if (responseBody == "[]" || response.status.value !in 200..299)
            return null

        val song = parseSearch(responseBody).firstOrNull() ?: return null
        return SongInfo(
            songName = song.name,
            artistName = song.artists.joinToString(", ") { it.name },
            neteaseID = song.id,
            album = song.album?.name,
            durationSec = song.duration?.let { it / 1000.0 },
        )
    }

    /**
     * Searches for synced lyrics using the song name and artist name.
     * @param id The ID of the song from search results.
     * @return The synced lyrics as a string.
     */
    suspend fun getSyncedLyrics(
        id: Long,
        includeTranslation: Boolean = false,
        includeRomanization: Boolean = false
    ): String? {
        val response = client.get(
            baseURL + "song/lyric"
        ) {
            reqHeaders.forEach {
                header(it.key, it.value)
            }
            parameter("id", id)
            parameter("lv", 1)
            parameter("tv", 1)
            parameter("rv", 1)
        }
        val responseBody = response.bodyAsText(Charsets.UTF_8)

        if (response.status.value !in 200..299 || responseBody == "[]")
            return null

        val answer = json.decodeFromString<NeteaseLyricsResponse>(responseBody)
        if (answer.code == CODE_TOO_MANY_REQUESTS) pause.begin()

        var lyric = answer.lrc?.lyric?.ifEmpty { null } ?: return null
        val translation = answer.tlyric?.lyric
        val romanization = answer.romalrc?.lyric

        if (includeTranslation && !translation.isNullOrEmpty())
            lyric = mergeByTime(lyric, translation)

        if (includeRomanization && !romanization.isNullOrEmpty())
            lyric = mergeByTime(lyric, romanization)

        return lyric
    }

    /** The songs in a search answer. Netease reports "too many requests" as HTTP 200 with its own code. */
    private fun parseSearch(body: String): List<NeteaseSong> {
        val answer = json.decodeFromString<NeteaseResponse>(body)
        if (answer.code == CODE_TOO_MANY_REQUESTS) pause.begin()
        return answer.result?.songs.orEmpty()
    }

    private companion object {
        const val CODE_TOO_MANY_REQUESTS = 405
        val pause = RateLimitPause("Netease")
    }

    /**
     * Puts each line of [extra] (a translation or romanization) right after the original line with the same time.
     * Appended at the end instead, the times would jump back to the start halfway through the file.
     */
    private fun mergeByTime(original: String, extra: String): String {
        val stamp = Regex("""^\[(\d{1,3}):(\d{2}(?:[.:]\d{1,3})?)]""")
        fun timed(lrc: String) = lrc.lines().mapNotNull { line ->
            stamp.find(line)?.let { m ->
                val seconds = m.groupValues[2].replace(':', '.').toDouble()
                (m.groupValues[1].toInt() * 60 + seconds) to line
            }
        }
        val headers = original.lines().filter { it.isNotBlank() && stamp.find(it) == null }
        return (headers + (timed(original) + timed(extra)).sortedBy { it.first }.map { it.second }).joinToString("\n")
    }
}