package pl.lambada.songsync.util.matching

/**
 * Judges whether an LRC body is really timed for the song at hand. Providers answer with lyrics whose stamps are
 * all `[00:00.000]` (untimed lyrics dressed up as LRC), with a couple of stamps on top of a plain text, or with the
 * timing of a longer version of the song. All of those show up in a player as a wall of text or as lyrics that
 * drift away, so no body is trusted before it went through here.
 */
object LrcQuality {

    enum class Verdict {
        /** Timed from start to end. */
        GOOD,

        /** Timed, but stops so early that it probably belongs to another version, or is cut off. */
        SUSPECT,

        /** Not timed at all, or timed for a longer recording. */
        BAD,
    }

    /** Stamps this far past the end of the file mean the timing was made for a longer recording. */
    private const val END_TOLERANCE_SEC = 4.0

    /** Lyrics that stop before this share of the song are suspicious... */
    private const val EARLY_END_SHARE = 0.45

    /** ...unless the song is so short that one verse is all it has. */
    private const val EARLY_END_MIN_SONG_SEC = 90.0

    private val stamp = Regex("""\[(\d{1,3}):([0-5]?\d)(?:[.:,](\d{1,3}))?]""")
    private val leadingStamps = Regex("""^\s*(?:\[\d{1,3}:[0-5]?\d(?:[.:,]\d{1,3})?]\s*)+""")
    private val wordStamp = Regex("""<\d{1,3}:[0-5]?\d(?:[.:,]\d{1,3})?>""")
    private val metadataLine = Regex("""^\s*\[[A-Za-z#][^]]*:[^]]*]\s*$""")

    /** Start times (seconds) of every timed line that carries text. */
    fun textStamps(lrc: String): List<Double> = lrc.lineSequence().flatMap { line ->
        val lead = leadingStamps.find(line) ?: return@flatMap emptySequence()
        if (wordStamp.replace(line.substring(lead.range.last + 1), "").isBlank()) return@flatMap emptySequence()
        stamp.findAll(lead.value).map { m -> toSeconds(m) }
    }.toList()

    private fun toSeconds(m: MatchResult): Double {
        val fraction = m.groupValues[3]
        return m.groupValues[1].toInt() * 60.0 + m.groupValues[2].toInt() +
            (if (fraction.isEmpty()) 0.0 else "0.$fraction".toDouble())
    }

    /** True when [lrc] has real line timing, whatever song it belongs to. */
    fun isTimed(lrc: String): Boolean {
        val stamps = textStamps(lrc)
        val distinct = stamps.distinct().size
        if (distinct < 2) return false
        // Duets and translations share a stamp between two or three lines; more than that is a stamp-less body.
        if (distinct * 4 < stamps.size) return false
        val untimed = lrc.lineSequence().count {
            it.isNotBlank() && leadingStamps.find(it) == null && !metadataLine.matches(it)
        }
        return untimed <= stamps.size
    }

    fun check(lrc: String, durationSec: Double?): Verdict {
        if (!isTimed(lrc)) return Verdict.BAD
        if (durationSec == null || durationSec <= 0) return Verdict.GOOD
        val last = textStamps(lrc).max()
        return when {
            last > durationSec + END_TOLERANCE_SEC -> Verdict.BAD
            durationSec >= EARLY_END_MIN_SONG_SEC && last < durationSec * EARLY_END_SHARE -> Verdict.SUSPECT
            else -> Verdict.GOOD
        }
    }

    /** The words alone: no stamps, no word timing, no `[ar:…]` headers. Null when nothing is left. */
    fun toPlain(lrc: String): String? = lrc.lineSequence()
        .filterNot { metadataLine.matches(it) }
        .joinToString("\n") { wordStamp.replace(leadingStamps.replace(it, ""), "").trim() }
        .trim()
        .ifEmpty { null }
}
