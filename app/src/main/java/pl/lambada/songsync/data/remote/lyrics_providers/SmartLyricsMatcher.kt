package pl.lambada.songsync.data.remote.lyrics_providers

import android.util.Log
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import pl.lambada.songsync.data.remote.lyrics_providers.others.BetterLyricsAPI
import pl.lambada.songsync.data.remote.lyrics_providers.others.DeezerAPI
import pl.lambada.songsync.data.remote.lyrics_providers.others.LRCLibAPI
import pl.lambada.songsync.data.remote.lyrics_providers.others.LastResortAPI
import pl.lambada.songsync.data.remote.lyrics_providers.others.LyricsPlusAPI
import pl.lambada.songsync.data.remote.lyrics_providers.others.NeteaseAPI
import pl.lambada.songsync.data.remote.lyrics_providers.others.YouTubeMusicAPI
import pl.lambada.songsync.domain.model.SongInfo
import pl.lambada.songsync.util.Providers
import pl.lambada.songsync.util.EmptyQueryException
import pl.lambada.songsync.util.NoTrackFoundException
import pl.lambada.songsync.util.matching.ConfidenceBreakdown
import pl.lambada.songsync.util.matching.ConfidenceScorer
import pl.lambada.songsync.util.matching.LocalTrack
import pl.lambada.songsync.util.matching.LrcQuality
import pl.lambada.songsync.util.matching.MatchStrategy
import pl.lambada.songsync.util.matching.MatchTier
import pl.lambada.songsync.util.matching.ProviderResult
import pl.lambada.songsync.util.matching.QueryCandidate
import pl.lambada.songsync.util.matching.TextMatch
import pl.lambada.songsync.util.networking.runSuspendCatching
import pl.lambada.songsync.util.networking.withRetry

private const val TAG = "MusicResync"

/** Tracks looked at per query on the big catalogues; their ranking puts remixes and covers near the top. */
private const val TRACK_SEARCH_LIMIT = 8

/** Believable tracks whose lyrics are fetched per query (each fetch costs one or two requests). */
private const val MAX_LYRICS_FETCHES = 3

/** A scored provider hit with its lyrics, already checked to be timed for the local file. */
data class ScoredHit(
    val provider: Providers,
    val strategy: MatchStrategy,
    val result: ProviderResult,
    val confidence: ConfidenceBreakdown,
    val lyrics: String,
) {
    val tier get() = confidence.tier
}

/** The extras a provider may add to the lyrics, as chosen in Settings. */
data class LyricsFormat(
    val translation: Boolean = false,
    val romanization: Boolean = false,
    val multiPerson: Boolean = false,
)

/** Tunables surfaced in Settings ("never run into rate limits"). */
data class MatchConfig(
    val providerOrder: List<Providers> = listOf(Providers.LRCLIB, Providers.NETEASE),
    val maxRetries: Int = 3,
    val requestDelayMs: Long = 200,
    val maxCandidatesPerProvider: Int = 4,
    /** Delay before the first retry of a failed request; doubles per attempt (500ms -> 1s -> 2s). */
    val retryBaseDelayMs: Long = 500,
    /** Hard wall-clock budget for ONE provider's whole candidate walk (search + retries). Issue #9: without
     *  this, a single unresponsive provider could burn retries × timeouts × candidates before the next provider
     *  even got a chance. */
    val providerTimeoutMs: Long = 25_000,
    val format: LyricsFormat = LyricsFormat(),
) {
    companion object {
        /**
         * Fast mode: ALL enabled providers race in parallel (they do anyway) with one retry, a short
         * per-provider budget and minimal politeness delay. v1.6.x additionally truncated the provider list
         * to 2, which silently skipped LRCLib for some provider orders and cost real matches ("Ili Ili",
         * "Peta Brzina" were reported "not found" purely because the provider that has them never ran) — speed
         * comes from the caps and the early auto-accept stop, NOT from dropping providers, so reliability for
         * indexed songs now equals the regular config. The full candidate ladder is kept: parsing messy names
         * is what finds these files at all.
         */
        fun fast(providerOrder: List<Providers>) = MatchConfig(
            providerOrder = providerOrder,
            maxRetries = 1,
            requestDelayMs = 50,
            maxCandidatesPerProvider = 4,
            retryBaseDelayMs = 250,
            providerTimeoutMs = 8_000,
        )
    }
}

/**
 * The brain of MusicResync's batch fetch. For one local track it walks the candidate ladder (best-guess query
 * first) across the configured providers, scores every hit with [ConfidenceScorer], and returns the hits sorted
 * by confidence. The top hit is the auto/verify/manual decision; the rest feed the manual-search suggestions
 * (including "same length as your file" duration matches). Every request is wrapped in [withRetry] with
 * exponential backoff and a polite inter-request delay, and all failures are logged and swallowed so a single
 * bad request can never crash the batch.
 *
 * Every hit is judged on what the provider says it found ([judgeHit]) and its lyrics on whether their timing fits
 * the file ([LrcQuality]), so a hit without usable synced lyrics never counts as a match.
 */
class SmartLyricsMatcher(
    private val lrcLib: LRCLibAPI = LRCLibAPI(),
    private val netease: NeteaseAPI = NeteaseAPI(),
    /** Optional: enables Apple and QQ as scored fallbacks. */
    private val providerService: LyricsProviderService? = null,
    /** Internal "last resort" canonicalizer (iTunes/Deezer) — not a user-facing provider. */
    private val lastResortApi: LastResortAPI = LastResortAPI(),
    /** Direct-fetch providers (no search endpoint): word-by-word/TTML sources added for issue #4. */
    private val lyricsPlus: LyricsPlusAPI = LyricsPlusAPI(),
    private val betterLyrics: BetterLyricsAPI = BetterLyricsAPI(),
    private val deezer: DeezerAPI = DeezerAPI(),
    private val youTubeMusic: YouTubeMusicAPI = YouTubeMusicAPI(),
) {

    /**
     * @return all scored hits, highest confidence first (may be empty). The first element, if any, is the best
     * match; inspect [ScoredHit.tier] to decide auto-accept / verify / manual.
     *
     * All providers are queried CONCURRENTLY (issue #9): the old strictly sequential ladder could stack
     * 7 providers × retries × 20s network timeouts into a multi-minute wait before ever reaching the provider
     * that actually had the lyrics. Requests to any single provider remain sequential with a polite delay, so
     * per-provider rate limiting is unchanged — only the waiting overlaps. Each provider is additionally
     * hard-bounded by [MatchConfig.providerTimeoutMs], so one hung host can never stall the whole search.
     *
     * [onSkipped] fires for providers whose in-flight search was cancelled by the early auto-accept stop —
     * they were never really tried, so callers should not paint them as "no lyrics".
     */
    suspend fun search(
        local: LocalTrack,
        candidates: List<QueryCandidate>,
        config: MatchConfig = MatchConfig(),
        log: (String) -> Unit = { Log.i(TAG, it) },
        onAttempt: (provider: Providers) -> Unit = {},
        onSkipped: (provider: Providers) -> Unit = {},
    ): List<ScoredHit> = coroutineScope {
        val displayName = listOfNotNull(local.artist, local.title).joinToString(" - ").ifBlank { "<unknown>" }
        log("[match] \"$displayName\"  dur=${local.durationSec?.let { "${it.toInt()}s" } ?: "?"}  candidates=${candidates.size}  providers=${config.providerOrder.size} (parallel)")

        val walks = config.providerOrder.map { ProviderWalk(it, local, candidates, config, log) }
        val jobs = walks.map { walk ->
            val provider = walk.provider
            onAttempt(provider)
            async {
                withTimeoutOrNull(config.providerTimeoutMs) { walkCandidates(walk) }
                    ?: log("  [${provider.displayName}] out of time after ${config.providerTimeoutMs / 1000}s with ${walk.hits.size} hits")
                walk.hits.values.toList()
            }
        }

        // Collect in the user's configured priority order so the early-stop semantics match the old ladder:
        // once the chain so far holds an auto-accept match, lower-priority providers still in flight are
        // cancelled. Ones that already finished are merged anyway — free extra manual-search suggestions.
        val hits = LinkedHashMap<String, ScoredHit>() // dedupe by provider+normalized result
        var best = 0.0
        var stopped = false
        for ((index, deferred) in jobs.withIndex()) {
            val provider = config.providerOrder[index]
            if (stopped && !deferred.isCompleted) {
                deferred.cancel()
                onSkipped(provider)
                continue
            }
            for (hit in deferred.await()) {
                val key = "${hit.provider}|${hit.result.title}|${hit.result.artist}|${hit.result.durationSec}"
                val existing = hits[key]
                if (existing == null || hit.confidence.score > existing.confidence.score) hits[key] = hit
                // REJECT-tier hits (e.g. wrong-singer vetoes) keep their raw score for the manual UI but must
                // never drive the early stop — a vetoed 90% "match" isn't a reason to cancel other providers.
                if (hit.tier != MatchTier.REJECT && hit.confidence.score > best) {
                    best = hit.confidence.score
                    log("  [${provider.displayName}] ${hit.strategy.label} -> ${hit.result.title} - ${hit.result.artist} (${hit.confidence.percent()}%${if (hit.confidence.durationMatched) ", duration✓" else ""})")
                }
            }
            if (!stopped && best >= ConfidenceScorer.AUTO_ACCEPT_THRESHOLD) {
                log("  [auto-accept] reached ${(best * 100).toInt()}% — cancelling providers still in flight")
                stopped = true
            }
        }

        // Every service failed: that's a dead connection or a rate limit, not a song without lyrics.
        if (hits.isEmpty() && walks.none { it.answered }) walks.firstNotNullOfOrNull { it.lastError }?.let { throw it }

        val singerKnown = walks.any { it.singerConfirmed }
        val ranked = hits.values.map { hit ->
            if (!singerKnown || hit.tier == MatchTier.REJECT || !walks.first().isStranger(hit.result)) hit
            else {
                log("  [match] not ${hit.result.title} - ${hit.result.artist}: the song exists by the artist we look for")
                hit.copy(confidence = hit.confidence.copy(tier = MatchTier.REJECT))
            }
        }.sortedByDescending { it.confidence.score }
        if (ranked.isEmpty()) log("  [no match] nothing found across ${config.providerOrder.joinToString { it.displayName }}")
        ranked
    }

    /** One provider's search for one local track: what we look for, and the hits found so far. */
    private class ProviderWalk(
        val provider: Providers,
        val local: LocalTrack,
        val candidates: List<QueryCandidate>,
        val config: MatchConfig,
        val log: (String) -> Unit,
    ) {
        val views = localViews(local, candidates)
        val hits = LinkedHashMap<String, ScoredHit>()

        /** Whether the service answered at least one request; if none did, "no lyrics" can't be concluded. */
        var answered = false
        var lastError: Throwable? = null

        /** Lyrics by track id: the candidates of one file mostly find the same tracks again. */
        val fetched = HashMap<String, String?>()

        fun judge(result: ProviderResult, cand: QueryCandidate): ConfidenceBreakdown =
            judgeHit(views, result, scoreHitAgainstViews(local, result, cand))

        /** Files a hit, unless its lyrics aren't timed for this file. Returns whether it was kept. */
        fun add(cand: QueryCandidate, result: ProviderResult, conf: ConfidenceBreakdown, lyrics: String?): Boolean {
            if (lyrics.isNullOrBlank()) return false
            val checked = when (LrcQuality.check(lyrics, local.durationSec)) {
                LrcQuality.Verdict.GOOD -> conf
                LrcQuality.Verdict.SUSPECT -> conf.cappedAtReview()
                LrcQuality.Verdict.BAD -> {
                    log("  [${provider.displayName}] ${result.artist} - ${result.title}: timing doesn't fit this file")
                    return false
                }
            }
            val key = "${result.title}|${result.artist}|${result.durationSec}"
            val existing = hits[key]
            if (existing == null || checked.score > existing.confidence.score)
                hits[key] = ScoredHit(provider, cand.strategy, result, checked, lyrics)
            return true
        }

        /**
         * Whether this service lists the song by the artist we look for, with or without lyrics. Another singer's
         * song of the same name is then certainly a different one, even if the length happens to match.
         */
        @Volatile var singerConfirmed = false

        fun noteSinger(result: ProviderResult, conf: ConfidenceBreakdown) {
            if (confirmsSinger(views, result, conf)) singerConfirmed = true
        }

        fun isStranger(result: ProviderResult): Boolean =
            artistDisagreesWithAllGuesses(views.mapNotNull { it.artist }, result.artist)

        val foundAutoAccept get() = hits.values.any { it.tier == MatchTier.AUTO_ACCEPT }

        /** One request with the configured retries; null when the service keeps failing. */
        suspend fun <T> request(what: String, block: suspend () -> T): T? = runSuspendCatching {
            withRetry(config.maxRetries, config.retryBaseDelayMs, onRetry = { a, d, e ->
                log("  [${provider.displayName}] $what: retry $a in ${d}ms (${e.message})")
            }) { block() }
        }.onSuccess { answered = true }.onFailure {
            if (it is NoTrackFoundException || it is EmptyQueryException) answered = true else lastError = it
            log("  [${provider.displayName}] $what failed: ${it.message}")
        }.getOrNull()
    }

    /**
     * One provider's full candidate walk. Within a provider the requests stay sequential and politely delayed
     * (rate-limit friendly); stops as soon as this provider produced an auto-accept-grade hit — weaker
     * candidates can't beat it.
     */
    private suspend fun walkCandidates(walk: ProviderWalk) {
        for (cand in walk.candidates) {
            if (cand.asSearchString().isBlank()) continue
            when (walk.provider) {
                Providers.LRCLIB -> searchLrcLib(walk, cand)
                Providers.NETEASE -> searchNetease(walk, cand)
                Providers.DEEZER -> searchDeezer(walk, cand)
                Providers.YOUTUBE_MUSIC -> searchYouTubeMusic(walk, cand)
                Providers.LYRICSPLUS -> searchLyricsPlus(walk, cand)
                Providers.BETTERLYRICS -> searchBetterLyrics(walk, cand)
                Providers.APPLE, Providers.QQMUSIC -> searchByOffset(walk, cand)
            }
            if (walk.foundAutoAccept) break
            delay(walk.config.requestDelayMs)
        }
    }

    /** A best-effort PLAIN (unsynced) lyrics hit, used only when no provider has synced lyrics. */
    data class PlainHit(val provider: Providers, val result: ProviderResult, val plainLyrics: String)

    /**
     * Best-effort PLAIN (unsynced) lyrics, used as a fallback when no provider returned synced lyrics and the user
     * opted in. Hits are judged the same way as in the synced search, so a wrong song is still rejected. The sources
     * are asked at the same time and within one provider's time budget (issue #9); LRCLib's answer is preferred.
     */
    suspend fun fetchPlainLyrics(
        local: LocalTrack,
        candidates: List<QueryCandidate>,
        config: MatchConfig = MatchConfig(),
        log: (String) -> Unit = { Log.i(TAG, it) },
    ): PlainHit? = coroutineScope {
        suspend fun ask(
            provider: Providers,
            find: suspend (ProviderWalk, QueryCandidate) -> Pair<ProviderResult, String>?,
        ): PlainHit? = withTimeoutOrNull(config.providerTimeoutMs) {
            val walk = ProviderWalk(provider, local, candidates, config, log)
            candidates.filter { it.asSearchString().isNotBlank() }.firstNotNullOfOrNull { cand ->
                find(walk, cand)?.let { (result, plain) -> PlainHit(provider, result, plain) }
                    .also { if (it == null) delay(config.requestDelayMs) }
            }
        }

        val sources = listOf(
            async { ask(Providers.LRCLIB, ::plainFromLrcLib) },
            async { ask(Providers.YOUTUBE_MUSIC, ::plainFromYouTubeMusic) },
            async { ask(Providers.LYRICSPLUS, ::plainFromLyricsPlus) },
        )
        val hit = sources.firstNotNullOfOrNull { it.await() }
        sources.forEach { it.cancel() }
        if (hit != null) log("  [plain fallback] ${hit.provider.displayName}: ${hit.result.title} - ${hit.result.artist}")
        hit
    }

    private suspend fun plainFromLrcLib(walk: ProviderWalk, cand: QueryCandidate): Pair<ProviderResult, String>? =
        walk.request("plain search") { lrcLib.searchCandidates(cand.asSearchString()) }.orEmpty()
            .mapNotNull { r ->
                val plain = r.plainLyrics?.takeIf { it.isNotBlank() } ?: r.syncedLyrics?.let(LrcQuality::toPlain)
                val result = ProviderResult(r.trackName, r.artistName, r.duration, r.albumName, false)
                plain?.let { Triple(result, walk.judge(result, cand), it) }
            }
            .filter { it.second.tier != MatchTier.REJECT }
            .maxWithOrNull(compareBy({ !walk.isStranger(it.first) }, { it.second.score }))
            ?.let { it.first to it.third }

    private suspend fun plainFromYouTubeMusic(walk: ProviderWalk, cand: QueryCandidate): Pair<ProviderResult, String>? {
        val tracks = walk.request("plain search") { youTubeMusic.searchCandidates(cand.asSearchString(), TRACK_SEARCH_LIMIT) }
        return believable(walk, cand, tracks.orEmpty().map { it.toResult() to it.videoId }).firstNotNullOfOrNull { (result, _, id) ->
            walk.request("plain lyrics") { youTubeMusic.getLyrics(id) }?.plain?.takeIf { it.isNotBlank() }?.let { result to it }
        }
    }

    private suspend fun plainFromLyricsPlus(walk: ProviderWalk, cand: QueryCandidate): Pair<ProviderResult, String>? {
        val found = askLyricsPlus(walk, cand) ?: return null
        val plain = found.plain?.takeIf { it.isNotBlank() } ?: return null
        if (found.title.isNullOrBlank()) return null // the service doesn't say which song this is
        val result = ProviderResult(found.title, found.artist, found.durationSec, found.album, false)
        return (result to plain).takeIf { walk.judge(result, cand).tier != MatchTier.REJECT }
    }

    /** A rescued result from the last-resort path: lyrics (synced or plain) under a canonical title/artist. */
    data class LastResortHit(
        val title: String,
        val artist: String,
        val lyrics: String,
        val synced: Boolean,
        val coverUrl: String? = null,
    )

    /**
     * The genuine last resort, tried only after every real provider failed. The usual reason for that failure is
     * a garbled filename whose query never matched anything; here we canonicalize it through iTunes/Deezer
     * ("🔥 Ed Sheeran - 🍕Shape of You🍕 [FREE]" -> "Ed Sheeran / Shape of You") and re-query LRCLib under the
     * clean name, which routinely finds the track that was invisible before. Prefers synced lyrics, falls back to
     * plain. Because the local tags are (by definition) unreliable here, we don't reject on them — we lean on
     * duration when we have it and otherwise trust the canonical top hit. Returns null if nothing turns up.
     */
    suspend fun lastResort(
        local: LocalTrack,
        candidates: List<QueryCandidate>,
        config: MatchConfig = MatchConfig(),
        log: (String) -> Unit = { Log.i(TAG, it) },
        /**
         * Optional album-art comparer: given a candidate's cover URL, returns a bonus in
         * [0, RescueCandidate.MAX_COVER_BONUS] when it visually matches the local file's embedded art
         * (0 when it differs or can't be compared). Additive-only — see [RescueCandidate.coverBonus].
         */
        coverBonus: (suspend (coverUrl: String) -> Double)? = null,
    ): LastResortHit? {
        // Try several reasonable candidate queries, not just the first — a single garbled query often
        // canonicalizes badly, while the loosened/filename variants land the right canonical name.
        val queries = candidates.map { it.asSearchString() }.filter { it.isNotBlank() }.distinct().take(3)
        if (queries.isEmpty()) return null

        // Collect every rescued LRCLib hit (across all queries/canonical names) WITHOUT accepting any yet, then
        // hand them to the scorer-based validator. The old code accepted the closest-duration hit (or just the
        // first when duration was unknown) with no similarity check, so a wrong song by the same artist could be
        // rescued. selectBestRescue rescps each hit against the original local track via ConfidenceScorer.
        // Each cleaned query is rescued CONCURRENTLY (the same issue-#9 treatment as the main search) and each
        // gets the regular per-provider time budget; on timeout its partial haul is still scored. The rescue
        // only runs after everything already failed, so it must never stretch the total wait by minutes again.
        val rescue = coroutineScope {
            queries.map { query ->
                async {
                    val collected = ArrayList<RescueCandidate>()
                    withTimeoutOrNull(config.providerTimeoutMs) {
                        val metas = runSuspendCatching { lastResortApi.canonicalize(query) }
                            .onFailure { log("  [last-resort] canonicalize failed: ${it.message}") }
                            .getOrDefault(emptyList())
                        for (meta in metas) {
                            val results = runSuspendCatching { lrcLib.searchCandidates("${meta.artist} ${meta.title}") }
                                .getOrDefault(emptyList())
                            results.forEach { r ->
                                collected.add(
                                    RescueCandidate(
                                        result = ProviderResult(
                                            title = r.trackName,
                                            artist = r.artistName,
                                            durationSec = r.duration,
                                            album = r.albumName,
                                            hasSyncedLyrics = r.syncedLyrics?.let(LrcQuality::isTimed) == true,
                                        ),
                                        syncedLyrics = r.syncedLyrics,
                                        plainLyrics = r.plainLyrics,
                                        coverUrl = meta.coverUrl,
                                    )
                                )
                            }
                            delay(config.requestDelayMs)
                        }
                    } ?: log("  [last-resort] \"$query\" ran out of time — scoring its ${collected.size} partial candidates")
                    collected
                }
            }.flatMap { it.await() }
        }

        // Optional thumbnail check: compare each distinct rescued cover against the local file's embedded art
        // once, then stamp the (additive-only) bonus onto the candidates that carry that cover.
        val withBonus = if (coverBonus == null) rescue else {
            val bonusByUrl = rescue.mapNotNull { it.coverUrl }.distinct().associateWith { url ->
                runSuspendCatching { coverBonus(url) }.getOrDefault(0.0)
            }
            rescue.map { c ->
                val b = c.coverUrl?.let { bonusByUrl[it] } ?: 0.0
                if (b > 0.0) c.copy(coverBonus = b) else c
            }
        }

        val hit = selectBestRescue(localViews(local, candidates), withBonus)
        if (hit == null) log("  [last-resort] no believable rescue cleared the confidence bar (${rescue.size} candidates)")
        else log("  [last-resort] ${if (hit.synced) "synced" else "plain"} rescue -> ${hit.artist} - ${hit.title}")
        return hit
    }

    /**
     * Ranks [tracks] found by a catalogue search and keeps the few worth asking lyrics for. A catalogue answers an
     * artist-heavy query with that artist's whole discography, so title evidence is required on top of the score.
     */
    private fun <T> believable(
        walk: ProviderWalk, cand: QueryCandidate, tracks: List<Pair<ProviderResult, T>>
    ): List<Triple<ProviderResult, ConfidenceBreakdown, T>> = tracks
        .map { (result, track) -> Triple(result, walk.judge(result, cand), track) }
        .onEach { (result, conf, _) -> walk.noteSinger(result, conf) }
        .filter { (_, conf, _) -> conf.tier != MatchTier.REJECT && conf.title >= MIN_TITLE_EVIDENCE }
        .sortedByDescending { (_, conf, _) -> conf.score }
        .take(MAX_LYRICS_FETCHES)

    /**
     * Whether a track has timed lyrics is only known by asking, and a believable hit without them must not count as
     * a match: it would end the search early and leave the user with nothing. So the lyrics of the best few tracks
     * are fetched here, and only those that have them become hits.
     */
    private suspend fun <T> addWithLyrics(
        walk: ProviderWalk, cand: QueryCandidate, tracks: List<Pair<ProviderResult, T>>,
        id: (T) -> String, lyricsOf: suspend (T) -> String?,
    ) {
        for ((result, conf, track) in believable(walk, cand, tracks)) {
            val key = id(track)
            val lyrics = if (key in walk.fetched) walk.fetched[key]
                else walk.request("lyrics") { lyricsOf(track) }.also { walk.fetched[key] = it }
            if (lyrics == null) walk.log("  [${walk.provider.displayName}] ${result.artist} - ${result.title}: no synced lyrics")
            if (walk.add(cand, result, conf, lyrics) && conf.tier == MatchTier.AUTO_ACCEPT && walk.foundAutoAccept) return
        }
    }

    private suspend fun searchLrcLib(walk: ProviderWalk, cand: QueryCandidate) {
        val results = walk.request("search") { lrcLib.searchCandidates(cand.asSearchString()) }.orEmpty()
        // Score ALL synced hits, then keep the best few. A title-only query can return 20 results where the
        // right track (matched by duration) is well down the relevance list -- scoring before the cap lets it
        // survive instead of being truncated away by LRCLib's ordering.
        val ranked = results
            .map { r ->
                val result = ProviderResult(r.trackName, r.artistName, r.duration, r.albumName, !r.syncedLyrics.isNullOrBlank())
                Triple(result, walk.judge(result, cand), r.syncedLyrics)
            }
            .onEach { (result, conf, _) -> walk.noteSinger(result, conf) }
            .filter { it.first.hasSyncedLyrics }
            .sortedWith(compareBy<Triple<ProviderResult, ConfidenceBreakdown, String?>> { it.second.tier }.thenByDescending { it.second.score })
        var kept = 0
        for ((result, conf, lyrics) in ranked) {
            if (walk.add(cand, result, conf, lyrics) && ++kept == walk.config.maxCandidatesPerProvider) break
        }
    }

    private suspend fun searchDeezer(walk: ProviderWalk, cand: QueryCandidate) {
        val tracks = walk.request("search") { deezer.searchCandidates(cand.asSearchString(), TRACK_SEARCH_LIMIT) }.orEmpty()
        addWithLyrics(walk, cand, tracks.map { ProviderResult(it.title, it.artist, it.durationSec, it.album) to it },
            id = { it.id.toString() }) { deezer.getSyncedLyrics(it.id) }
    }

    private suspend fun searchYouTubeMusic(walk: ProviderWalk, cand: QueryCandidate) {
        val tracks = walk.request("search") { youTubeMusic.searchCandidates(cand.asSearchString(), TRACK_SEARCH_LIMIT) }.orEmpty()
        addWithLyrics(walk, cand, tracks.map { it.toResult() to it }, id = { it.videoId }) {
            youTubeMusic.getLyrics(it.videoId)?.synced
        }
    }

    private fun YouTubeMusicAPI.Track.toResult() = ProviderResult(title, artist, durationSec, album)

    private suspend fun searchNetease(walk: ProviderWalk, cand: QueryCandidate) {
        val songs = walk.request("search") { netease.searchCandidates(cand.asSearchString(), TRACK_SEARCH_LIMIT) }.orEmpty()
        val tracks = songs.map { s ->
            ProviderResult(s.name, s.artists.joinToString(", ") { it.name }, s.duration?.let { it / 1000.0 }, s.album?.name) to s
        }
        addWithLyrics(walk, cand, tracks, id = { it.id.toString() }) {
            netease.getSyncedLyrics(it.id, walk.config.format.translation, walk.config.format.romanization)
        }
    }

    private suspend fun askLyricsPlus(walk: ProviderWalk, cand: QueryCandidate): LyricsPlusAPI.Result? {
        val artist = cand.artist?.takeIf { it.isNotBlank() } ?: walk.local.artist ?: return null
        val durationSec = walk.local.durationSec?.toInt()?.takeIf { it > 0 }
        return walk.request("lyrics") {
            lyricsPlus.find(cand.title, artist, durationSec, walk.local.album, walk.config.format.multiPerson)
        }
    }

    /**
     * LyricsPlus does its own matching and returns one song, which can be a different one from what we asked for. It
     * says which, so the hit is judged on that; without a name or a length it can't be confirmed and stays at review.
     */
    private suspend fun searchLyricsPlus(walk: ProviderWalk, cand: QueryCandidate) {
        val found = askLyricsPlus(walk, cand) ?: return
        val named = !found.title.isNullOrBlank()
        val result = if (named) ProviderResult(found.title, found.artist, found.durationSec, found.album)
            else ProviderResult(cand.title, cand.artist ?: walk.local.artist, null, walk.local.album)
        val conf = walk.judge(result, cand)
        walk.add(cand, result, if (named && found.durationSec != null) conf else conf.cappedAtReview(), found.lrc)
    }

    /**
     * BetterLyrics also matches on its side but doesn't say what it matched. The hit echoes what we asked for, so it
     * may only be auto-accepted when the length was sent along for the service to check.
     */
    private suspend fun searchBetterLyrics(walk: ProviderWalk, cand: QueryCandidate) {
        val local = walk.local
        val artist = cand.artist?.takeIf { it.isNotBlank() } ?: local.artist ?: return
        val durationSec = local.durationSec?.toInt()?.takeIf { it > 0 }
        val lyrics = walk.request("lyrics") {
            betterLyrics.getSyncedLyrics(cand.title, artist, durationSec, local.album, walk.config.format.multiPerson)
        }
        // Our own length is no evidence about their song, so it isn't filled in: a remix must not pass as confirmed.
        val result = ProviderResult(cand.title, artist, null, local.album)
        val conf = walk.judge(result, cand)
        walk.add(cand, result, if (durationSec == null) conf.cappedAtReview() else conf, lyrics)
    }

    /** Apple and QQ hand out one search result at a time, so their tracks are collected first and then ranked. */
    private suspend fun searchByOffset(walk: ProviderWalk, cand: QueryCandidate) {
        val service = providerService ?: return
        val tracks = ArrayList<Pair<ProviderResult, SongInfo>>()
        for (offset in 0 until walk.config.maxCandidatesPerProvider) {
            val info = walk.request("search") { service.getSongInfo(SongInfo(cand.title, cand.artist), offset, walk.provider) } ?: break
            tracks += ProviderResult(info.songName, info.artistName, info.durationSec, info.album) to info
        }
        addWithLyrics(walk, cand, tracks, id = { "${it.songName}|${it.artistName}|${it.album}|${it.durationSec}" }) {
            service.getSyncedLyrics(it, walk.provider, multiPersonWordByWord = walk.config.format.multiPerson)
        }
    }
}

/** Every reading of the local file: the raw tags, then each parsed candidate. */
internal fun localViews(local: LocalTrack, candidates: List<QueryCandidate>): List<LocalTrack> =
    (listOf(local) + candidates.map { LocalTrack(it.title, it.artist, local.durationSec, local.album) }).distinct()

/**
 * Scores [pr] against BOTH the raw local tags and [cand]'s own parse of the messy tags/filename, keeping the
 * better view. The raw tags are often garbage exactly when the filename parse is right (title "Ariana Grande -
 * Focus" with artist "Unknown"). A view without an artist can't veto a wrong singer, so it only counts when the
 * runtime matches exactly. The loosened candidate searches the base song of a remix, whose timing differs, so it
 * never auto-accepts. Pure and Android-free — unit-testable.
 */
internal fun scoreHitAgainstViews(local: LocalTrack, pr: ProviderResult, cand: QueryCandidate): ConfidenceBreakdown {
    var best = ConfidenceScorer.score(local, pr)
    val view = LocalTrack(cand.title, cand.artist, local.durationSec, local.album)
    if (view.title != local.title || view.artist != local.artist) {
        val viewConf = ConfidenceScorer.score(view, pr)
        val viewTrustable = !cand.artist.isNullOrBlank() || viewConf.durationMatched
        if (viewTrustable && viewConf.score > best.score) best = viewConf
    }
    return if (cand.strategy == MatchStrategy.FILENAME_LOOSE) best.cappedAtReview() else best
}

/**
 * Every usable artist guess for the local file: the raw tag (when not junk-filtered away) plus each parsed
 * candidate's artist. This is what the wrong-singer veto compares a provider's artist against.
 */
internal fun artistGuessesFor(local: LocalTrack, candidates: List<QueryCandidate>): List<String> =
    (listOfNotNull(local.artist) + candidates.mapNotNull { it.artist })
        .filter { it.isNotBlank() }
        .distinct()

/**
 * The wrong-singer veto (v1.6.3 hotfix). Scoring hits against artist-less views of the local track (added in
 * v1.6.2 for junk-tag files) opened a hole: a short generic title ("Rari", "BMW", "A Ti", "Automatic") matches
 * some unrelated song exactly, and with no artist on the winning view nothing was left to veto the wrong singer
 * — so batch runs saved lyrics of a completely different track. This closes the hole from the outside: when the
 * file gives us artist guesses ([artistGuessesFor]) and the provider names an artist that agrees with NONE of
 * them, the hit is vetoed. Two escapes keep the v1.6.2 recall wins intact:
 *  - an exact runtime match still overrides a disagreeing artist (the same trust the scorer itself applies);
 *  - a provider with no artist at all is not vetoed (nothing to disagree with).
 * A provider artist in a different script (normalizes to nothing comparable) counts as disagreeing — it cannot
 * be the same name our Latin guess spells, and the duration escape still saves genuine cross-script matches.
 */
internal fun wrongSingerVetoed(
    artistGuesses: List<String>,
    resultArtist: String?,
    conf: ConfidenceBreakdown,
): Boolean {
    if (conf.durationMatched) return false
    return artistDisagreesWithAllGuesses(artistGuesses, resultArtist)
}

/**
 * True when [resultArtist] is present and agrees with NONE of [artistGuesses]. This is the veto's core test,
 * exposed separately so callers can also spot a hit that survived only on the exact-duration escape and ask
 * for extra evidence (e.g. cover-art identification) before trusting it.
 */
internal fun artistDisagreesWithAllGuesses(artistGuesses: List<String>, resultArtist: String?): Boolean {
    if (resultArtist.isNullOrBlank()) return false
    val guesses = artistGuesses.filter { TextMatch.normalizeForCompare(it).isNotEmpty() }
    if (guesses.isEmpty()) return false
    if (TextMatch.normalizeForCompare(resultArtist).isEmpty()) return true
    return guesses.maxOf { TextMatch.similarity(it, resultArtist) } < 0.50
}

/** A raw rescued lyrics candidate (a canonicalized provider result + its lyrics) awaiting confidence validation. */
data class RescueCandidate(
    val result: ProviderResult,
    val syncedLyrics: String?,
    val plainLyrics: String?,
    val coverUrl: String?,
    /**
     * Extra confidence in [0, MAX_COVER_BONUS] earned by the candidate's album art visually matching the local
     * file's embedded art. Strictly additive: art that differs (or can't be compared) contributes 0 and never
     * subtracts — covers legitimately vary between releases of the same song.
     */
    val coverBonus: Double = 0.0,
) {
    companion object {
        const val MAX_COVER_BONUS = 0.05
    }
}

/**
 * Validates and ranks last-resort [candidates] against several views of the local track (the raw tags plus the
 * cleaned filename-derived candidates projected into [LocalTrack]s). This lets a rescue be judged against the
 * *best* available local title/artist guess instead of whichever raw tag happened to be on disk, while still
 * rejecting a canonicalization that guessed a different song by the same artist.
 *
 * Acceptance bar:
 *  - confidence tier must be at least REVIEW (>= [ConfidenceScorer.REVIEW_THRESHOLD]);
 *  - when the local duration is known, the candidate must earn some duration credit (different-length tracks are
 *    rejected even if the artist matches);
 *  - and the best title similarity must clear a modest floor unless we have an exact duration match. This blocks
 *    same-artist wrong-song rescues that used to sneak through on artist similarity alone.
 *
 * Synced hits are preferred over plain, then higher confidence wins. Rescued hits remain REVIEW-grade for the
 * caller (we never auto-accept a last-resort guess). Pure and Android-free so it is unit-testable on the JVM.
 */
fun selectBestRescue(localViews: List<LocalTrack>, candidates: List<RescueCandidate>): SmartLyricsMatcher.LastResortHit? {
    val durationView = localViews.firstOrNull { it.durationSec != null && it.durationSec > 0 }
    val localHasDuration = durationView?.durationSec != null

    data class Scored(val c: RescueCandidate, val synced: Boolean, val conf: ConfidenceBreakdown, val ranking: Double)

    val scored = candidates.mapNotNull { c ->
        val synced = c.syncedLyrics?.let { LrcQuality.check(it, durationView?.durationSec) != LrcQuality.Verdict.BAD } == true
        val body = if (synced) c.syncedLyrics else c.plainLyrics
        if (body.isNullOrBlank()) return@mapNotNull null

        val conf = localViews
            .map { ConfidenceScorer.score(it, c.result) }
            .maxByOrNull { it.score } ?: return@mapNotNull null

        if (conf.tier == MatchTier.REJECT) return@mapNotNull null
        // Duration sanity: if we know the local length, a candidate that earns zero duration credit is a
        // different song — don't let it ride in on a similar title/artist alone.
        if (localHasDuration && conf.duration <= 0.0) return@mapNotNull null
        // Last-resort still needs some title evidence. This blocks same-artist false rescues like
        // "$uicideboy$ - Every Day I Pimp" -> "All of My Problems Always Involve Me" while still allowing a
        // rescue through when the best cleaned candidate title really matches or the duration is exact.
        if (!conf.durationMatched && conf.title < 0.55) return@mapNotNull null
        // Wrong-singer veto: the max-over-views confidence above may have come from an artist-less view, which
        // cannot object to a different singer with the same generic title ("Rari" by someone else entirely).
        // When any local view supplies an artist and the rescue's artist agrees with none of them, drop it, and
        // likewise a title that only shares the artist's name.
        if (judgeHit(localViews, c.result, conf).tier == MatchTier.REJECT) return@mapNotNull null

        // Album-art agreement is additive-only: it lifts the ranking of a candidate whose cover matches the
        // local file's embedded art, but a mismatch never pushes a candidate below the acceptance gates above.
        val ranking = (conf.score + c.coverBonus.coerceIn(0.0, RescueCandidate.MAX_COVER_BONUS)).coerceAtMost(1.0)
        Scored(c, synced, conf, ranking)
    }

    // Once the song turns up by the artist we look for, another singer's song of the same name is a different one.
    val singerKnown = scored.any { confirmsSinger(localViews, it.c.result, it.conf) }
    val artistGuesses = localViews.mapNotNull { it.artist }
    val best = scored.filterNot { singerKnown && artistDisagreesWithAllGuesses(artistGuesses, it.c.result.artist) }.sortedWith(
        compareByDescending<Scored> { it.synced }.thenByDescending { it.ranking }
    ).firstOrNull() ?: return null

    val body = if (best.synced) best.c.syncedLyrics!! else best.c.plainLyrics!!
    return SmartLyricsMatcher.LastResortHit(
        title = best.c.result.title.orEmpty(),
        artist = best.c.result.artist.orEmpty(),
        lyrics = body,
        synced = best.synced,
        coverUrl = best.c.coverUrl,
    )
}
