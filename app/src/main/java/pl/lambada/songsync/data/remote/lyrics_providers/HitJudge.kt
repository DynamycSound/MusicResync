package pl.lambada.songsync.data.remote.lyrics_providers

import pl.lambada.songsync.util.matching.ConfidenceBreakdown
import pl.lambada.songsync.util.matching.ConfidenceScorer
import pl.lambada.songsync.util.matching.LocalTrack
import pl.lambada.songsync.util.matching.MatchTier
import pl.lambada.songsync.util.matching.ProviderResult
import pl.lambada.songsync.util.matching.SongVersion
import pl.lambada.songsync.util.matching.TextMatch

/** Highest score of a hit that still needs the user's eye. */
internal const val REVIEW_CAP = 0.80

/** Title similarity below which two names are different songs. */
internal const val MIN_TITLE_EVIDENCE = 0.55

/** Title similarity from which two names are the same song. */
private const val SAME_TITLE = 0.80

/** Lowers a confidence to "worth a look" when something about the hit can't be confirmed. */
internal fun ConfidenceBreakdown.cappedAtReview(): ConfidenceBreakdown =
    if (tier == MatchTier.AUTO_ACCEPT) copy(score = REVIEW_CAP, tier = MatchTier.REVIEW) else this

/**
 * Second look at a scored hit, with every reading of the local file ([views]: raw tags plus parsed candidates) in
 * hand. The weighted score alone lets a coincidence through: two songs of the same length whose titles share only
 * the artist's name, a remix of the right song, a common title sung by somebody else.
 *
 *  - a singer none of the readings knows: rejected, or kept for review when the length matches exactly
 *    (a side project under another name is real, but so is chance);
 *  - titles that differ once the artist names are taken out of them: rejected;
 *  - no artist to compare and no exact length: review;
 *  - another version of the song (remix, live, sped up…): its timing doesn't fit, so review.
 */
internal fun judgeHit(views: List<LocalTrack>, result: ProviderResult, conf: ConfidenceBreakdown): ConfidenceBreakdown {
    if (conf.tier == MatchTier.REJECT) return conf
    val artistGuesses = views.mapNotNull { it.artist }.filter { it.isNotBlank() }.distinct()
    if (wrongSingerVetoed(artistGuesses, result.artist, conf)) return conf.copy(tier = MatchTier.REJECT)

    val evidence = titleEvidence(views, result)
    if (evidence != null && evidence < MIN_TITLE_EVIDENCE) return conf.copy(tier = MatchTier.REJECT)

    val strangerWithSameLength = artistDisagreesWithAllGuesses(artistGuesses, result.artist)
    val unconfirmed = (artistGuesses.isEmpty() || result.artist.isNullOrBlank()) && !conf.durationMatched
    val localVersion = views.flatMap { SongVersion.of(it.title) }.toSet()
    val resultVersion = SongVersion.of(result.title)
    val otherVersion = localVersion != resultVersion &&
        // Our file says "remix" and the hit does not: the same length then only means somebody uploaded the
        // original's lines for a remix, so it still needs a look.
        (!conf.durationMatched || !resultVersion.containsAll(localVersion) || "instrumental" in resultVersion)

    return if (strangerWithSameLength || unconfirmed || otherVersion) conf.cappedAtReview() else conf
}

/** Whether [result] is the song we look for by an artist one of the [views] names. */
internal fun confirmsSinger(views: List<LocalTrack>, result: ProviderResult, conf: ConfidenceBreakdown): Boolean {
    if (conf.tier == MatchTier.REJECT || result.artist.isNullOrBlank()) return false
    val guesses = views.mapNotNull { it.artist }.filter { TextMatch.normalizeForCompare(it).isNotEmpty() }
    if (guesses.isEmpty() || artistDisagreesWithAllGuesses(guesses, result.artist)) return false
    return (titleEvidence(views, result) ?: 0.0) >= SAME_TITLE
}

/**
 * How well [result]'s title agrees with the song name, artist names left out: "Buba Corelli - Divljam" and
 * "Jala Brat & Buba Corelli - Bebi" share a lot of letters but not the song. Null when there is nothing to compare
 * (a title in another script).
 */
internal fun titleEvidence(views: List<LocalTrack>, result: ProviderResult): Double? {
    if (TextMatch.normalizeForCompare(result.title).isEmpty()) return null
    val titled = views.filter { TextMatch.normalizeForCompare(it.title).isNotEmpty() }
    if (titled.isEmpty()) return null

    val agreeing = titled.filter { !it.artist.isNullOrBlank() && TextMatch.similarity(it.artist, result.artist) >= 0.50 }
    // Without artist support, a reading whose title is an earlier reading's artist is just the name read backwards
    // (the parser lists "Artist - Title" before "Title - Artist").
    val used = agreeing.ifEmpty {
        titled.filterIndexed { i, view -> titled.take(i).none { TextMatch.similarity(view.title, it.artist) >= 0.90 } }
    }
    val names = (used.mapNotNull { it.artist } + listOfNotNull(result.artist)).flatMap(::artistNames).distinct()
        .sortedByDescending { it.length }
    // Which version it is gets judged on its own, so "(Remix)" must not make the song look like another one.
    val theirs = listOf(result.title, SongVersion.base(result.title)).map { withoutNames(it, names) }.distinct()
    return used.maxOf { view ->
        val ours = listOf(view.title, SongVersion.base(view.title)).map { withoutNames(it, names) }.distinct()
        if (ours.any { it.isEmpty() } || theirs.any { it.isEmpty() }) TextMatch.similarity(view.title, result.title)
        else ours.maxOf { a -> theirs.maxOf { b -> TextMatch.similarity(a, b) } }
    }
}

private val artistSeparators = Regex("""\s*[,&/;+]\s*|\s+(?:x|and|i|feat\.?|ft\.?|featuring|vs\.?)\s+""", RegexOption.IGNORE_CASE)

/** The whole credit plus each name in it, normalized. */
private fun artistNames(credit: String): List<String> =
    (listOf(credit) + credit.split(artistSeparators)).map { TextMatch.normalizeForCompare(it) }.filter { it.isNotEmpty() }

private fun withoutNames(title: String?, names: List<String>): String {
    var padded = " ${TextMatch.normalizeForCompare(title)} "
    for (name in names) padded = padded.replace(" $name ", " ")
    return padded.trim().split(' ').dropWhile { it in joiners }.dropLastWhile { it in joiners }.joinToString(" ")
}

private val joiners = setOf("x", "i", "and", "feat", "ft", "vs", "")
