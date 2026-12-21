package pl.lambada.songsync.domain.model

/**
 * Where lyrics go when MusicResync saves them on its own (player Apply, the batch defaults, plain-lyrics fallback),
 * chosen in Settings (issue #23). LRC is the default and what every version before this one did.
 */
enum class LyricsSaveMode(val writesLrc: Boolean, val embeds: Boolean) {
    /** A sidecar `.lrc` file next to the song. */
    LRC(writesLrc = true, embeds = false),

    /** Only inside the song's own tags: no `.lrc` file is created. */
    EMBED(writesLrc = false, embeds = true),

    /** Both a `.lrc` file and the song's tags. */
    BOTH(writesLrc = true, embeds = true);

    companion object {
        /** Unknown or missing values fall back to [LRC], so older installs keep their behaviour. */
        fun fromKey(key: String?): LyricsSaveMode = entries.find { it.name == key } ?: LRC
    }
}
