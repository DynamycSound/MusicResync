package pl.lambada.songsync.util.matching

/**
 * Which recording of a song a title talks about. A remix, a live take or a sped-up edit shares the words of the
 * original but not its timing, so its lyrics only fit when both sides name the same version.
 */
object SongVersion {

    /** Different spellings of one version map to the same marker. */
    private val markers = mapOf(
        "live" to "live", "uzivo" to "live",
        "remix" to "remix", "remixed" to "remix", "rmx" to "remix", "bootleg" to "remix", "flip" to "remix",
        "mashup" to "remix", "vip" to "remix",
        "acoustic" to "acoustic", "unplugged" to "acoustic",
        "instrumental" to "instrumental", "karaoke" to "instrumental",
        "acapella" to "acapella", "cappella" to "acapella",
        "sped" to "sped", "speed" to "sped", "nightcore" to "sped",
        "slowed" to "slowed", "chopped" to "slowed",
        "extended" to "extended", "demo" to "demo", "cover" to "cover", "orchestral" to "orchestral",
    )

    private val bracketed = Regex("""[(\[]([^)\]]*)[)\]]""")

    /**
     * Version markers of [title]. Only words set apart from the song name count (in brackets, after a dash, or as
     * the last word): "Live Your Life" and "Cover Me" are names, "Alright (Live)" and "Burma remix" are not.
     */
    fun of(title: String?): Set<String> {
        if (title.isNullOrBlank()) return emptySet()
        val outside = bracketed.replace(title, " ")
        val afterDash = outside.split(" - ").drop(1)
        val lastWord = words(outside).takeIf { it.size > 1 }?.last()
        val apart = bracketed.findAll(title).flatMap { words(it.groupValues[1]) } +
            afterDash.asSequence().flatMap { words(it) } + listOfNotNull(lastWord).asSequence()
        return apart.mapNotNull { markers[it] }.toSet()
    }

    /** [title] without the brackets that only name a version; unchanged when there are none. */
    fun base(title: String?): String {
        if (title.isNullOrBlank()) return ""
        val stripped = bracketed.replace(title) { m -> if (words(m.groupValues[1]).any { it in markers }) " " else m.value }
        return stripped.trim().ifEmpty { title }
    }

    private fun words(value: String): List<String> =
        TextMatch.normalizeForCompare(value).split(' ').filter { it.isNotEmpty() }
}
