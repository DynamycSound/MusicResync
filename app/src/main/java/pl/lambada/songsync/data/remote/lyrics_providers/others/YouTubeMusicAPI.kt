package pl.lambada.songsync.data.remote.lyrics_providers.others

import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import pl.lambada.songsync.util.ext.toLrcTimestamp
import pl.lambada.songsync.util.networking.Ktor.client
import pl.lambada.songsync.util.networking.Ktor.json
import java.io.IOException

/**
 * YouTube Music: the lyrics tab of its app (LyricFind and Musixmatch), no account or key needed. It is strong
 * exactly where the other sources are thin: regional releases that only ever reached YouTube.
 *
 * A song takes three calls: [searchCandidates] (title, artist, album and length, so hits can be scored before
 * anything is fetched), then the track's lyrics tab, then the tab's body. Only the mobile client is served
 * line timing; without it the body is plain text.
 */
class YouTubeMusicAPI {

    data class Track(
        val videoId: String,
        val title: String,
        val artist: String,
        val album: String?,
        val durationSec: Double?,
        val coverUrl: String?,
    )

    /** Exactly one of the two is set: [synced] is an LRC body, [plain] is text without timing. */
    data class Lyrics(val synced: String?, val plain: String?)

    /** Songs (not videos) for [query], in YouTube Music's own order. */
    suspend fun searchCandidates(query: String, limit: Int): List<Track> {
        if (query.isBlank()) return emptyList()
        val response = call("search", WEB_CLIENT) {
            put("query", query)
            put("params", SONGS_ONLY)
        }
        return response.findAll("musicResponsiveListItemRenderer").mapNotNull(::parseTrack).take(limit).toList()
    }

    /** The lyrics of [videoId], or null when the track has none. */
    suspend fun getLyrics(videoId: String): Lyrics? {
        val tabId = call("next", WEB_CLIENT) { put("videoId", videoId) }
            .findAll("browseEndpoint")
            .mapNotNull { (it as? JsonObject)?.text("browseId") }
            .firstOrNull { it.startsWith(LYRICS_TAB_PREFIX) }
            ?: return null

        val lines = call("browse", MOBILE_CLIENT) { put("browseId", tabId) }
            .findAll("timedLyricsData").firstOrNull() as? JsonArray ?: return null
        return toLyrics(lines)
    }

    internal fun toLyrics(lines: JsonArray): Lyrics? {
        val parsed = lines.mapNotNull { element ->
            val line = element as? JsonObject ?: return@mapNotNull null
            // A lone note marks an instrumental part; an empty timed line is how LRC says the same.
            val text = line.text("lyricLine").orEmpty().replace("🎵", "").trim(' ', '♪', '♫')
            val start = (line["cueRange"] as? JsonObject)?.text("startTimeMilliseconds")?.toLongOrNull()
            text to start
        }
        if (parsed.none { it.first.isNotEmpty() }) return null
        val timed = parsed.all { it.second != null }
        return if (timed) Lyrics(
            synced = parsed.joinToString("\n") { (text, start) -> "[${start!!.toInt().toLrcTimestamp()}]$text" },
            plain = null,
        )
        else Lyrics(synced = null, plain = parsed.joinToString("\n") { it.first }.trim())
    }

    internal fun parseTrack(renderer: JsonElement): Track? {
        val item = renderer as? JsonObject ?: return null
        val videoId = item.findAll("videoId").firstNotNullOfOrNull { (it as? JsonPrimitive)?.contentOrNull } ?: return null
        val columns = (item["flexColumns"] as? JsonArray)?.map { column ->
            (column.findAll("runs").firstOrNull() as? JsonArray).orEmpty()
                .mapNotNull { (it as? JsonObject)?.text("text") }
                .joinToString("")
        }.orEmpty()
        val title = columns.getOrNull(0)?.takeIf { it.isNotBlank() } ?: return null
        // "Artist & Artist • Album • 3:12"; singles sometimes leave the album out.
        val details = columns.getOrNull(1).orEmpty().split(DETAIL_SEPARATOR).map { it.trim() }.filter { it.isNotEmpty() }
        val length = details.lastOrNull()?.let(::parseLength)
        val names = if (length != null) details.dropLast(1) else details
        return Track(
            videoId = videoId,
            title = title,
            artist = names.firstOrNull() ?: return null,
            album = names.getOrNull(1),
            durationSec = length,
            coverUrl = (item.findAll("thumbnails").firstOrNull() as? JsonArray)
                ?.lastOrNull()?.let { (it as? JsonObject)?.text("url") },
        )
    }

    private fun parseLength(value: String): Double? {
        if (!LENGTH.matches(value)) return null
        return value.split(':').fold(0) { total, part -> total * 60 + part.toInt() }.toDouble()
    }

    private suspend fun call(
        endpoint: String,
        caller: Client,
        body: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit,
    ): JsonElement {
        val payload = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", caller.name)
                    put("clientVersion", caller.version)
                    put("hl", "en")
                    put("gl", "US")
                }
            }
            body()
        }
        val response = client.post("$BASE_URL/$endpoint") {
            parameter("prettyPrint", "false")
            header("User-Agent", USER_AGENT)
            contentType(ContentType.Application.Json)
            setBody(payload.toString())
        }
        if (response.status.value !in 200..299)
            throw IOException("YouTube Music answered ${response.status.value} to $endpoint")
        return json.parseToJsonElement(response.bodyAsText(Charsets.UTF_8))
    }

    private class Client(val name: String, val version: String)

    private companion object {
        const val BASE_URL = "https://music.youtube.com/youtubei/v1"
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36"

        /** Search filter that leaves only songs: no videos, albums, artists or playlists. */
        const val SONGS_ONLY = "EgWKAQIIAWoKEAkQBRAKEAMQBA=="
        const val LYRICS_TAB_PREFIX = "MPLYt"
        const val DETAIL_SEPARATOR = "•"
        val LENGTH = Regex("""\d{1,2}(?::\d{2}){1,2}""")
        val WEB_CLIENT = Client("WEB_REMIX", "1.20261201.01.00")
        val MOBILE_CLIENT = Client("ANDROID_MUSIC", "7.21.50")
    }
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

/** Every value stored under [key], at any depth, in document order. */
private fun JsonElement.findAll(key: String): Sequence<JsonElement> = sequence {
    when (val element = this@findAll) {
        is JsonObject -> for ((name, value) in element) {
            if (name == key) yield(value)
            yieldAll(value.findAll(key))
        }
        is JsonArray -> for (value in element) yieldAll(value.findAll(key))
        else -> Unit
    }
}
