package pl.lambada.songsync.util

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.RecoverableSecurityException
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import com.kyant.taglib.Picture
import com.kyant.taglib.TagLib
import pl.lambada.songsync.R
import pl.lambada.songsync.data.remote.lyrics_providers.LyricsProviderService
import pl.lambada.songsync.data.remote.lyrics_providers.MatchConfig
import pl.lambada.songsync.data.remote.lyrics_providers.ScoredHit
import pl.lambada.songsync.data.remote.lyrics_providers.SmartLyricsMatcher
import pl.lambada.songsync.data.remote.lyrics_providers.artistDisagreesWithAllGuesses
import pl.lambada.songsync.data.remote.lyrics_providers.artistGuessesFor
import pl.lambada.songsync.data.UserSettingsController
import pl.lambada.songsync.domain.model.Song
import pl.lambada.songsync.domain.model.SongInfo
import pl.lambada.songsync.util.ext.sanitize
import pl.lambada.songsync.util.ext.toLrcFile
import pl.lambada.songsync.util.matching.FilenameParser
import pl.lambada.songsync.util.matching.LocalTrack
import pl.lambada.songsync.util.matching.LrcPrescan
import pl.lambada.songsync.util.matching.LrcQuality
import pl.lambada.songsync.util.matching.LyricState
import pl.lambada.songsync.util.matching.MatchStrategy
import pl.lambada.songsync.util.matching.MatchTier
import pl.lambada.songsync.util.matching.QueryCandidate
import pl.lambada.songsync.util.matching.SongMatchInfo
import pl.lambada.songsync.util.matching.TextMatch
import pl.lambada.songsync.util.networking.runSuspendCatching
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FileNotFoundException
import java.util.Locale
import kotlin.coroutines.coroutineContext

/**
 * Normalizes every line ending to CRLF. Many external LRC players (and several stock Android music apps)
 * require `\r\n` and render an `\n`-only file as a single unsynced line — which is exactly the "O PANA!" bug
 * (it looked fine in our player, which reads with lineSequence(), but broke everywhere else). Idempotent.
 */
fun String.toCrlf(): String = replace("\r\n", "\n").replace("\r", "\n").replace("\n", "\r\n")

/** The title and artist lines some providers put in the body; [generateLrcContent] writes its own. */
private val ownHeader = Regex("""(?m)^\[(?:ti|ar):[^\]\n]*]\s*?\n""")

fun generateLrcContent(
    song: SongInfo,
    lyrics: String,
    generatedUsingString: String,
    offset: Int = 0,
    directOffset: Boolean
): String {
    val offsetSign = if (offset >= 0) "+" else ""
    val offsetStr = if (!directOffset) "[offset:${offsetSign}${offset}]\n" else ""
    // Players show an unsynced file as text, header lines included, so plain lyrics are saved without them.
    if (!LrcQuality.isTimed(lyrics)) return lyrics.toCrlf()
    val timed = if (directOffset && offset != 0) applyOffsetToLyrics(lyrics, offset) else lyrics

    return buildString {
        song.songName?.takeIf { it.isNotBlank() }?.let { append("[ti:$it]\n") }
        song.artistName?.takeIf { it.isNotBlank() }?.let { append("[ar:$it]\n") }
        append(offsetStr)
        append("[by:$generatedUsingString]\n")
        append(timed.replace(ownHeader, ""))
    }.toCrlf()
}

fun newLyricsFilePath(filePath: String?, song: SongInfo): File {
    return if (filePath == null || filePath.isEmpty()) {
        File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "MusicResync/${song.songName} - ${song.artistName}.lrc"
        ).sanitize()
    } else {
        filePath.toLrcFile()!!
    }
}

fun writeLyricsToFile(
    file: File?,
    lrcContent: String,
    context: Context,
    song: Song,
    sdCardPath: String?
) {
    try {
        file?.writeText(lrcContent.toCrlf())
    } catch (e: FileNotFoundException) {
        handleFileNotFoundException(context, song, file, lrcContent, sdCardPath)
    }
}

/**
 * Persists [lrcContent] for [song] per the user's choices and returns whether at least one target actually
 * succeeded. [writeLyricsToFile] throws on a hard write failure (caught by the caller), while [embedLyricsInFile]
 * returns false WITHOUT throwing when the tag write fails or is denied — so "no exception" is not the same as
 * "saved". Callers must use this boolean instead of runCatching{...}.isSuccess, which masked failed embeds as
 * successes (showing a green/synced row for a song where nothing was written).
 */
fun persistLyrics(
    context: Context,
    song: Song,
    lrcFile: File?,
    lrcContent: String,
    saveLrc: Boolean,
    embedLyrics: Boolean,
    sdCardPath: String?,
): Boolean {
    var wroteLrc = false
    if (saveLrc || !embedLyrics) {
        writeLyricsToFile(lrcFile, lrcContent, context, song, sdCardPath)
        wroteLrc = true
    }
    var embedded = false
    if (embedLyrics) {
        embedded = embedLyricsInFile(context, song.filePath ?: error("File path is null"), lrcContent)
    }
    return wroteLrc || embedded
}

/** Before Android 11 an SD card can't be written by path, only through the folder the user picked for it. */
private fun handleFileNotFoundException(
    context: Context,
    song: Song,
    file: File?,
    lrc: String,
    sdCardPath: String?
) {
    val songPath = song.filePath
    if (file == null || songPath == null || Build.VERSION.SDK_INT >= Build.VERSION_CODES.R || songPath.contains("/storage/emulated/0"))
        error("Could not write ${file?.name}")
    saveToExternalPath(context, songPath, lrc, file.name, sdCardPath)
}

@SuppressLint("Range")
fun getFileDescriptorFromPath(
    context: Context, filePath: String, mode: String = "r"
): ParcelFileDescriptor? {
    val resolver = context.contentResolver
    val uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI

    val projection = arrayOf(MediaStore.Files.FileColumns._ID)
    val selection = "${MediaStore.Files.FileColumns.DATA}=?"
    val selectionArgs = arrayOf(filePath)

    return resolver.query(uri, projection, selection, selectionArgs, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            val fileId = cursor.getInt(cursor.getColumnIndex(MediaStore.Files.FileColumns._ID))
            if (fileId != -1) {
                val fileUri = Uri.withAppendedPath(uri, fileId.toString())
                try {
                    resolver.openFileDescriptor(fileUri, mode)
                } catch (e: FileNotFoundException) {
                    Log.e("LyricsFetchViewModel", "File not found: ${e.message}")
                    null
                }
            } else null
        } else null
    }
}

/**
 * Opens an audio file for a tag change. "rw" and not "w": "w" may empty the file on opening (it does on older
 * Android versions), and TagLib has to read the file before writing to it.
 */
private fun openAudioForTagging(context: Context, filePath: String): ParcelFileDescriptor =
    getFileDescriptorFromPath(context, filePath, mode = "rw") ?: error("Could not open $filePath")

fun embedLyricsInFile(
    context: Context,
    filePath: String,
    lyrics: String,
    securityExceptionHandler: (PendingIntent) -> Unit = {}
): Boolean {
    return try {
        val saved = openAudioForTagging(context, filePath).use { fd ->
            val metadata = TagLib.getMetadata(fd.dup().detachFd(), false) ?: error("Metadata is null")
            TagLib.savePropertyMap(
                fd.dup().detachFd(),
                propertyMap = metadata.propertyMap.apply { put("LYRICS", arrayOf(lyrics.toCrlf())) }
            )
        }
        // The embedded-lyrics scan memoises per file; the tags just changed, so force a fresh read next time.
        EmbeddedLyrics.invalidate(filePath)
        if (!saved) Log.e("LyricsFetchViewModel", "TagLib could not write lyrics into $filePath")
        saved
    } catch (securityException: SecurityException) {
        handleSecurityException(securityException, securityExceptionHandler)
        false
    } catch (e: Exception) {
        Log.e("LyricsFetchViewModel", "Error embedding lyrics: ${e.message}")
        false
    }
}

/**
 * Removes any lyrics stored inside the audio file's tags (what [embedLyricsInFile] writes). Returns true when the
 * file had none to begin with or they were removed, false when the tag write failed. Blocking — call on IO.
 */
fun removeEmbeddedLyrics(context: Context, filePath: String): Boolean {
    return try {
        openAudioForTagging(context, filePath).use { fd ->
            val metadata = TagLib.getMetadata(fd.dup().detachFd(), false) ?: error("Metadata is null")
            val map = metadata.propertyMap
            val lyricKeys = map.keys.filter { EmbeddedLyrics.isLyricsKey(it) }
            if (lyricKeys.isEmpty()) return true
            // TagLib's property-map save replaces the file's tags with the map, so keys left out are deleted.
            lyricKeys.forEach { map.remove(it) }
            val ok = TagLib.savePropertyMap(fd.dup().detachFd(), propertyMap = map)
            EmbeddedLyrics.invalidate(filePath)
            ok
        }
    } catch (e: Exception) {
        Log.e("MusicResync", "Error removing embedded lyrics: ${e.message}")
        false
    }
}

/**
 * Downloads [imageUrl] and writes it into the audio file as the front-cover picture (replacing any existing
 * art) via TagLib. Used by the thumbnail picker. Network + tag write — call off the main thread. Best-effort:
 * returns false on any failure instead of throwing.
 */
fun embedCoverInFile(context: Context, filePath: String, imageUrl: String): Boolean {
    return try {
        val bytes = java.net.URL(imageUrl).openStream().use { it.readBytes() }
        if (bytes.isEmpty()) return false
        val mime = if (imageUrl.substringBefore('?').endsWith(".png", ignoreCase = true)) "image/png" else "image/jpeg"

        val picture = Picture(bytes, "Cover", "Front Cover", mime)
        openAudioForTagging(context, filePath).use { TagLib.savePictures(it.dup().detachFd(), arrayOf(picture)) }
    } catch (e: Exception) {
        Log.e("MusicResync", "Error embedding cover: ${e.message}")
        false
    }
}

/**
 * MusicResync: writes the matched title/artist back into the audio file's tags via TagLib. Only invoked for
 * confident matches when the user enabled "Correct the metadata". Best-effort and failure-tolerant.
 */
fun writeCorrectedTags(context: Context, filePath: String, title: String?, artist: String?): Boolean {
    if (title.isNullOrBlank() && artist.isNullOrBlank()) return false
    return try {
        openAudioForTagging(context, filePath).use { fd ->
            val metadata = TagLib.getMetadata(fd.dup().detachFd(), false) ?: error("Metadata is null")
            val updated = metadata.propertyMap.apply {
                if (!title.isNullOrBlank()) put("TITLE", arrayOf(title))
                if (!artist.isNullOrBlank()) put("ARTIST", arrayOf(artist))
            }
            TagLib.savePropertyMap(fd.dup().detachFd(), propertyMap = updated)
        }
    } catch (e: Exception) {
        Log.e("MusicResync", "Error correcting tags: ${e.message}")
        false
    }
}

fun handleSecurityException(
    securityException: SecurityException,
    intentPassthrough: (PendingIntent) -> Unit
) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val recoverableSecurityException =
            securityException as? RecoverableSecurityException
                ?: throw RuntimeException(securityException.message, securityException)

        intentPassthrough(recoverableSecurityException.userAction.actionIntent)
    } else {
        throw RuntimeException(securityException.message, securityException)
    }
}

/**
 * Defines possible provider choices
 */
enum class Providers(val displayName: String, val hasWordByWord: Boolean) {
    DEEZER("Deezer", false),
    APPLE("Apple Music", true),
    LRCLIB("LRCLib", false),
    YOUTUBE_MUSIC("YouTube Music", false),
    LYRICSPLUS("LyricsPlus", true),
    BETTERLYRICS("BetterLyrics", true),
    QQMUSIC("QQ Music", true),
    NETEASE("Netease", false),
}

/**
 * Default provider fallback chain (issue #6): the order providers are tried in until one has a match, unless
 * the user rearranges it in Settings. Deezer first (licensed synced lyrics, widest catalogue, no auth), LRCLib
 * second (fast, community-made), YouTube Music third (timed lyrics for a lot of regional music the first two
 * lack), then the word-by-word direct providers, then the remaining catalogues.
 */
val defaultProviderFallbackOrder: List<Providers> = listOf(
    Providers.DEEZER,
    Providers.LRCLIB,
    Providers.YOUTUBE_MUSIC,
    Providers.LYRICSPLUS,
    Providers.BETTERLYRICS,
    Providers.APPLE,
    Providers.NETEASE,
    Providers.QQMUSIC,
)

/**
 * A plain (unsynced) lyrics hit that was found during the batch but NOT saved because the unsynced fallback
 * toggle was off. Kept in memory so the user can add them all with one tap from the batch screen.
 */
data class PendingPlainLyrics(
    val song: Song,
    val lrcContent: String,
    val provider: Providers,
    val matchedTitle: String?,
    val matchedArtist: String?,
)

// only for invoking the task and handling and reporting progress
suspend fun downloadLyrics(
    songs: List<Song>,
    settings: UserSettingsController,
    context: Context,
    correctMetadata: Boolean = false,
    skipExisting: Boolean = true,
    autoTryProviders: Boolean = true,
    saveLrc: Boolean = true,
    embedLyrics: Boolean = false,
    // Read per song (not once) so "Add all unsynced" can flip it ON while the batch is running.
    addUnsyncedFallback: () -> Boolean = { false },
    onPlainAvailable: ((PendingPlainLyrics) -> Unit)? = null,
    // Issue #22: asked right before each song starts, so a folder the user skips mid-run drops its remaining
    // songs. A skipped song is never looked up or written: it is only reported through onSongSkipped.
    shouldSkipSong: (Song) -> Boolean = { false },
    onSongSkipped: (Song) -> Unit = {},
    onSongStarted: (Song) -> Unit = {},
    onProgressUpdate: (successCount: Int, noLyricsCount: Int, failedCount: Int, skippedCount: Int) -> Unit = { _, _, _, _ -> },
    onSongResult: (song: Song, info: SongMatchInfo) -> Unit = { _, _ -> },
    onDownloadComplete: () -> Unit,
    onRateLimitReached: () -> Unit,
    onMetadataCorrected: (filePath: String, title: String?, artist: String?) -> Unit = { _, _, _ -> },
) {
    var successCount = 0   // songs we actually fetched & saved lyrics for this run
    var noLyricsCount = 0
    var failedCount = 0
    var skippedCount = 0   // already had synced lyrics and skipExisting was on — NOT a download
    var consecutiveFailures = 0

    // Auto-try ON: walk the user's provider chain (Settings > Provider order) one by one until a match is found
    // (issue #6), so a song that only has synced lyrics on, say, Apple or LyricsPlus is still found in batch.
    // OFF: only the first provider of the chain (fastest).
    val matcher = SmartLyricsMatcher(providerService = LyricsProviderService())
    val configuredProviders = settings.enabledProviderOrder

    songs.forEach { song ->
        // Stop promptly when the user presses Stop: the batch coroutine is cancelled and this throws
        // CancellationException between songs, so no further lyrics are saved.
        coroutineContext.ensureActive()

        if (shouldSkipSong(song)) {
            onSongSkipped(song)
            return@forEach
        }

        onSongStarted(song)

        // skipExisting only skips songs that already have *synced* lyrics — from a sidecar .lrc OR embedded in
        // the file's tags (issue #5). A plain (unsynced) body is treated as missing -- we fetch a synced version
        // and overwrite it -- so "Has Lyrics" never lies.
        val existingLrc = song.filePath.toLrcFile()
        val hasSynced = (existingLrc?.exists() == true && LrcPrescan.isSyncedLrc(existingLrc)) ||
            (song.filePath != null && EmbeddedLyrics.read(song.filePath)
                ?.let { LrcPrescan.isSyncedContent(it) } == true)
        if (skipExisting && hasSynced) {
            onSongResult(song, SongMatchInfo(LyricState.HAS_LYRICS))
            // Already-synced songs are skipped, not downloaded — count them separately so the summary doesn't
            // inflate "Downloaded" with songs we never fetched.
            skippedCount++
            onProgressUpdate(successCount, noLyricsCount, failedCount, skippedCount)
            return@forEach
        }

        // The chain is tried strictly in the user's configured order (issue #6) — no adaptive reshuffling, so
        // the behaviour always matches what Settings shows.
        val providerOrder = if (!autoTryProviders) listOf(configuredProviders.first()) else configuredProviders
        // Fast mode (recommended): same providers, same candidate ladder, same guards — just tighter retry/
        // timeout budgets, so a hung host costs seconds instead of half a minute.
        val songConfig = (if (settings.batchFastMode) MatchConfig.fast(providerOrder)
        else MatchConfig(providerOrder = providerOrder)).copy(format = settings.lyricsFormat)

        // Always overwrite once we've decided to process: replaces a stale/plain .lrc with the synced result.
        val info = matchAndSaveSong(song, settings, context, matcher, songConfig, correctMetadata, overwriteExisting = true, saveLrc = saveLrc, embedLyrics = embedLyrics, addUnsyncedFallback = addUnsyncedFallback(), onMetadataCorrected = onMetadataCorrected, onPlainAvailable = onPlainAvailable)

        var rateLimited = false
        when (info.state) {
            LyricState.SYNCED, LyricState.REVIEW, LyricState.HAS_LYRICS, LyricState.UNSYNCED -> {
                successCount++; consecutiveFailures = 0
            }
            LyricState.NO_LYRICS -> { noLyricsCount++; consecutiveFailures = 0 }
            LyricState.FAILED -> {
                failedCount++; consecutiveFailures++
                if (consecutiveFailures >= 5) rateLimited = true
            }
            LyricState.FETCHING -> { /* not a terminal state */ }
        }

        onSongResult(song, info)
        onProgressUpdate(successCount, noLyricsCount, failedCount, skippedCount)

        // Too many consecutive failures => almost certainly rate-limited. Actually STOP the run (don't just flip a
        // dialog while the loop keeps hammering providers in the background). The UI shows the rate-limit dialog;
        // we return without calling onDownloadComplete since this isn't a normal completion.
        if (rateLimited) {
            onRateLimitReached()
            return
        }
    }

    onDownloadComplete()
}

/**
 * MusicResync core: matches one song with the [SmartLyricsMatcher] (filename-aware candidate ladder +
 * confidence scoring + duration tiebreak) and saves a Samsung-compatible .lrc next to the audio. Never throws —
 * returns a [SongMatchInfo] describing the outcome so the UI can colour the row and route low-confidence songs
 * to the manual queue.
 */
suspend fun matchAndSaveSong(
    song: Song,
    settings: UserSettingsController,
    context: Context,
    matcher: SmartLyricsMatcher,
    config: MatchConfig,
    correctMetadata: Boolean = false,
    overwriteExisting: Boolean = false,
    saveLrc: Boolean = true,
    embedLyrics: Boolean = false,
    addUnsyncedFallback: Boolean = false,
    onMetadataCorrected: (filePath: String, title: String?, artist: String?) -> Unit = { _, _, _ -> },
    onPlainAvailable: ((PendingPlainLyrics) -> Unit)? = null,
): SongMatchInfo {
    val lrcFile = song.filePath.toLrcFile()

    // Already has synced lyrics (pre-scan or a previous run) -> nothing to do, unless we're re-fetching.
    if (!overwriteExisting && lrcFile?.exists() == true) {
        return if (LrcPrescan.isSyncedLrc(lrcFile)) SongMatchInfo(LyricState.HAS_LYRICS)
        else SongMatchInfo(LyricState.UNSYNCED)
    }

    val local = LocalTrack(
        title = song.title,
        // Placeholder artists ("Unknown", …) are noise, not evidence — with one in place the scorer sees a
        // "disagreeing" artist on every correct hit and rejects it.
        artist = song.artist?.takeIf { !TextMatch.isJunkArtist(it) },
        durationSec = song.durationMs?.let { it / 1000.0 },
        album = song.album,
    )
    val parsed = FilenameParser.candidates(song.title, song.artist, song.filePath)

    // Cover-driven identification: a file with NO usable artist anywhere ("Bounce", artist "Unknown") cannot
    // be told apart from every other same-titled song by text — but its embedded cover can. Discover the real
    // identity up front and lead with it, both as a query ("Voyage Bounce") and as an artist guess the
    // wrong-singer veto can finally use.
    var discovered: CoverIdentity.Discovered? = null
    var discoveryRan = false
    var candidates = parsed
    if (artistGuessesFor(local, parsed).isEmpty()) {
        discoveryRan = true
        discovered = runSuspendCatching {
            CoverIdentity.discover(context, song.filePath, parsed.map { it.asSearchString() }, local.durationSec)
        }.getOrNull()
        discovered?.let {
            candidates = listOf(QueryCandidate(it.title, it.artist, MatchStrategy.COVER_IDENTITY)) + parsed
        }
    }
    val artistGuesses = artistGuessesFor(local, candidates)

    // Which providers were actually queried for this song, in order. Persisted on the outcome so the
    // song's provider list can later show "found / no match / not tried" per provider.
    val attempted = LinkedHashSet<Providers>()

    val hits = runSuspendCatching {
        matcher.search(local, candidates, config, onAttempt = { attempted.add(it) }, onSkipped = { attempted.remove(it) })
    }
        .getOrElse {
            Log.e("MusicResync", "match failed for ${song.filePath}: ${it.message}")
            return SongMatchInfo(LyricState.FAILED, failedProviders = attempted.toList())
        }

    val topForReport = hits.firstOrNull()
    val nonRejected = hits.filter { it.tier != MatchTier.REJECT }

    // Providers that produced at least one believable synced hit — even a non-winning one is not a "failure".
    val providersWithLyrics = nonRejected.filter { it.result.hasSyncedLyrics }.map { it.provider }.toSet()

    // Fall through every acceptable hit (highest confidence first) until one actually yields synced lyrics. A
    // provider can match the metadata yet have no synced body ("found a match but no synced lyrics"); rather
    // than give up we try the next hit/provider.
    var chosen: ScoredHit? = null
    var lyrics: String? = null
    // A hit whose artist agrees with none of our guesses survived only on the exact-runtime escape ("200" by
    // Tveth landing on Ourmoney's "200", "Check" by The Boy on WAV3POP's "CHECK" — the lengths coincided).
    // Batch saves unattended, so a runtime coincidence alone is NOT enough anymore: the file's cover art must
    // positively confirm the hit's artist, otherwise the hit is treated as an impostor and skipped. The
    // single-song screen keeps the escape (the user sees the result and judges it).
    suspend fun confirmedByCover(resultArtist: String?): Boolean {
        if (!artistDisagreesWithAllGuesses(artistGuesses, resultArtist)) return true
        if (!discoveryRan) {
            discoveryRan = true
            discovered = runSuspendCatching {
                CoverIdentity.discover(context, song.filePath, candidates.map { it.asSearchString() }, local.durationSec)
            }.getOrNull()
        }
        val idArtist = discovered?.artist ?: return false
        return TextMatch.similarity(idArtist, resultArtist) >= 0.50
    }

    for (hit in nonRejected) {
        coroutineContext.ensureActive()
        if (!confirmedByCover(hit.result.artist)) continue
        chosen = hit; lyrics = hit.lyrics; break
    }

    // No synced lyrics from the normal providers: run the same last-resort rescue the single-song screen uses
    // (canonicalize the messy name via iTunes/Deezer, re-query LRCLib under the clean identity). This is what
    // made "it finds it when I open the song, but not in batch" true — the batch never had this path. The
    // rescue is validated by the scorer-based gates in selectBestRescue (plus the additive-only album-art
    // bonus), and a rescued match is always saved as REVIEW, never silently auto-accepted.
    var rescued: SmartLyricsMatcher.LastResortHit? = null
    if (chosen == null || lyrics == null) {
        coroutineContext.ensureActive()
        rescued = runSuspendCatching {
            matcher.lastResort(local, candidates, config, coverBonus = CoverArtCompare.bonusFor(context, song.filePath))
        }.getOrNull()?.takeIf { it.synced }
        // The same impostor guard applies to rescues: a canonicalized identity whose artist agrees with none
        // of the file's readings must be confirmed by the cover before batch saves it unattended.
        if (rescued != null && !confirmedByCover(rescued.artist)) rescued = null
    }
    if (rescued != null) {
        val songInfo = SongInfo(songName = rescued.title, artistName = rescued.artist)
        val lrcContent = formatLyrics(songInfo, rescued.lyrics, context, settings.directlyModifyTimestamps)
        val saved = runCatching {
            persistLyrics(context, song, lrcFile, lrcContent, saveLrc, embedLyrics, settings.sdCardPath)
        }.getOrDefault(false)
        if (saved) return SongMatchInfo(
            LyricState.REVIEW,
            confidencePercent = topForReport?.confidence?.percent(),
            provider = Providers.LRCLIB,
            matchedTitle = rescued.title,
            matchedArtist = rescued.artist,
            failedProviders = (attempted - Providers.LRCLIB - providersWithLyrics).toList(),
        )
    }

    // Still nothing. We only offer a plain LRCLib fallback when explicitly enabled by the user — for lyrics
    // it's better to fail honestly than silently save the wrong words.
    if (chosen == null || lyrics == null) {
        // Probe for plain (unsynced) lyrics even when the fallback toggle is off, so the batch can report
        // "N unsynced available" and let the user add them all with one tap later.
        if (addUnsyncedFallback || onPlainAvailable != null) {
            val plain = runSuspendCatching { matcher.fetchPlainLyrics(local, candidates, config) }.getOrNull()
            val plainBody = plain?.plainLyrics?.takeIf { confirmedByCover(plain.result.artist) }
            if (plainBody != null) {
                val pTitle = plain.result.title
                val pArtist = plain.result.artist
                val songInfo = SongInfo(songName = pTitle, artistName = pArtist)
                val lrcContent = formatLyrics(songInfo, plainBody, context, settings.directlyModifyTimestamps)
                if (addUnsyncedFallback) {
                    val saved = runCatching {
                        persistLyrics(context, song, lrcFile, lrcContent, saveLrc, embedLyrics, settings.sdCardPath)
                    }.getOrDefault(false)
                    if (saved) return SongMatchInfo(
                        LyricState.UNSYNCED, topForReport?.confidence?.percent(), plain.provider, pTitle, pArtist,
                        failedProviders = (attempted - plain.provider).toList(),
                    )
                } else {
                    // Found but not saved (toggle off): hand it to the caller so it can be added on demand.
                    onPlainAvailable?.invoke(PendingPlainLyrics(song, lrcContent, plain.provider, pTitle, pArtist))
                }
            }
        }
        return SongMatchInfo(
            LyricState.NO_LYRICS,
            confidencePercent = topForReport?.confidence?.percent(),
            provider = topForReport?.provider,
            matchedTitle = topForReport?.result?.title,
            matchedArtist = topForReport?.result?.artist,
            durationMatched = topForReport?.confidence?.durationMatched ?: false,
            failedProviders = attempted.toList(),
        )
    }

    val best = chosen
    val songInfo = SongInfo(songName = best.result.title, artistName = best.result.artist)
    val lrcContent = formatLyrics(songInfo, lyrics, context, settings.directlyModifyTimestamps)

    // Providers that were tried for this song and produced nothing usable — NOT the winner, and not the ones
    // that also had a believable synced hit (they'd have worked too; painting them as failed misleads).
    val failedForSong = (attempted - best.provider - providersWithLyrics).toList()

    // Independent choices: write a sidecar .lrc and/or embed into the file. Default saves the .lrc. Honour the
    // embed boolean: a failed embed (no exception) must still count as a failure when it was the only target.
    val saved = runCatching {
        persistLyrics(context, song, lrcFile, lrcContent, saveLrc, embedLyrics, settings.sdCardPath)
    }.getOrElse {
        Log.e("MusicResync", "saving .lrc failed for ${song.filePath}: ${it.message}")
        false
    }
    if (!saved) {
        return SongMatchInfo(LyricState.FAILED, best.confidence.percent(), best.provider, best.result.title, best.result.artist, failedProviders = failedForSong)
    }

    // Optional: when the user ticked "Correct the metadata", write the matched title/artist back to the audio
    // tags -- but only for confident (auto-accept) matches, so we never overwrite tags from a shaky guess.
    if (correctMetadata && best.tier == MatchTier.AUTO_ACCEPT && song.filePath != null) {
        runCatching {
            // Writes BOTH the corrected TITLE and ARTIST (not just the artist) into the audio tags.
            val ok = writeCorrectedTags(context, song.filePath, best.result.title, best.result.artist)
            if (ok) {
                // Refresh the row instantly so it doesn't keep showing the stale value (e.g. "Unknown")...
                onMetadataCorrected(song.filePath, best.result.title, best.result.artist)
                // ...and tell MediaStore to re-read the file so the new tags survive the next cold start too.
                android.media.MediaScannerConnection.scanFile(context, arrayOf(song.filePath), null, null)
            }
        }.onFailure { Log.e("MusicResync", "tag correction failed for ${song.filePath}: ${it.message}") }
    }

    val state = if (best.tier == MatchTier.AUTO_ACCEPT) LyricState.SYNCED else LyricState.REVIEW
    return SongMatchInfo(state, best.confidence.percent(), best.provider, best.result.title, best.result.artist, best.confidence.durationMatched, failedProviders = failedForSong)
}

private fun formatLyrics(
    songInfo: SongInfo,
    lyrics: String,
    context: Context,
    directOffset: Boolean
): String {
    val lrcContent = generateLrcContent(
        songInfo,
        lyrics,
        context.getString(R.string.generated_using),
        directOffset = directOffset
    )

    return lrcContent
}

fun saveToExternalPath(
    context: Context,
    sourceFilePath: String?,
    lrc: String,
    fileName: String,
    newLyricsFilePath: String?
) {
    val sd = context.externalCacheDirs.getOrNull(1)?.absolutePath?.substringBefore("/Android/data")
        ?: error("no sd card found")
    if (newLyricsFilePath.isNullOrBlank()) error("no sd card folder chosen in the settings")
    val path = sourceFilePath
        ?.toLrcFile()
        ?.absolutePath
        ?.substringAfter(sd)
        ?.split("/")
        ?.dropLast(1)
        ?.filter { it.isNotEmpty() } // the path starts with a slash
        ?: error("path was null when trying to save to sd card")
    var sdCardFiles = DocumentFile.fromTreeUri(context, Uri.parse(newLyricsFilePath))
    path.forEach { element ->
        sdCardFiles = sdCardFiles?.listFiles()?.firstOrNull { it.name == element }
    }
    val folder = sdCardFiles ?: error("the song's folder was not found on the sd card")
    folder.listFiles().firstOrNull { it.name == fileName }?.delete()
    val created = folder.createFile("text/lrc", fileName) ?: error("could not create $fileName on the sd card")
    context.contentResolver.openOutputStream(created.uri)?.use { it.write(lrc.toCrlf().toByteArray()) }
        ?: error("could not write $fileName on the sd card")
}

/**
 * "Legacy" way to apply an offset to lyrics, modifies the lyrics string directly
 * as most players do not support the offset tag in LRC files
 * @param lyrics the lyrics to apply the offset to
 * @param offset the offset to apply to the lyrics
 * @return the lyrics with the offset applied
 */
fun applyOffsetToLyrics(lyrics: String, offset: Int): String {
    val timestampRegex = Regex("""[\[<](\d+):(\d+)(?:[.:](\d+))?[]>]""")

    fun applyOffset(minute: Int, second: Int, millisecond: Int): String {
        val totalMilliseconds = (minute * 60 * 1000) + (second * 1000) + millisecond + offset
        if (totalMilliseconds < 0) return "00:00.000" // Prevent negative times

        val newMinutes = totalMilliseconds / 60000
        val newSeconds = (totalMilliseconds / 1000) % 60
        val newMilliseconds = (totalMilliseconds % 1000)

        return "${newMinutes.toString().padStart(2, '0')}:" +
                "${newSeconds.toString().padStart(2, '0')}." +
                newMilliseconds.toString().padStart(3, '0')
    }

    return lyrics.replace(timestampRegex) { matchResult ->
        val (minuteStr, secondStr, millisecondStr) = matchResult.destructured
        val minute = minuteStr.toInt()
        val second = secondStr.toInt()
        // Normalise the fractional part to milliseconds the same way the player's parser does (".50" -> 500,
        // ".500" -> 500). This keeps a single application correct for standard centisecond LRC while making the
        // function safe to re-apply to the 3-digit-millisecond output it emits (no more ×10 on the second pass).
        val millisecond = millisecondStr.padEnd(3, '0').take(3).toInt()

        val startChar = matchResult.value[0]
        val endChar = if (startChar == '[') ']' else '>'

        "${startChar}${applyOffset(minute, second, millisecond)}$endChar"
    }
}

fun parseLyrics(lyrics: String): List<Pair<String, String>> = parseSyncedLrc(lyrics).map { line ->
    val ms = line.timeMs
    "%02d:%02d.%03d".format(Locale.ROOT, ms / 60_000, ms / 1_000 % 60, ms % 1_000) to line.text
}

