package pl.lambada.songsync.util.matching

import java.io.File
import java.io.IOException

/**
 * Outcome of resolving a sibling `.lrc` for one audio file during the pre-scan pass.
 */
enum class PrescanResult {
    /** A valid synced `<stem>.lrc` already sits next to the audio. Nothing to do. */
    ALREADY_SYNCED,

    /** A SYNCED `<stem>_private.lrc` (or `<stem>_N_private.lrc`) was found and renamed to `<stem>.lrc`. A renamed
     *  but unsynced private file is reported as [ALREADY_PRESENT_UNSYNCED] instead, so it isn't shown as synced. */
    RENAMED_FROM_PRIVATE,

    /**
     * A `<stem>.lrc` exists but carries no timestamps (plain-text lyrics, e.g. the Kendrick "M.A.A.D City"
     * and Lecrae files in the corpus). The song has lyrics, so it belongs in "Has Lyrics" flagged as
     * unsynced; the batch may optionally upgrade it to a synced version.
     */
    ALREADY_PRESENT_UNSYNCED,

    /** No sidecar `.lrc`, but the audio file itself carries SYNCED lyrics in its tags (USLT/LYRICS). */
    EMBEDDED_SYNCED,

    /** No sidecar `.lrc`, but the audio file carries plain (unsynced) lyrics in its tags. */
    EMBEDDED_UNSYNCED,

    /** No usable sibling lyrics file was found. The song needs online fetching. */
    NONE
}

/**
 * No-network pre-scan: makes already-present `.lrc` files usable before any provider is queried.
 *
 * Two real-world cases this handles (both seen in the SnapTube exports):
 *  1. A correct `<stem>.lrc` already pairs with the audio (e.g. "Drake ft. 21 Savage - Jimmy Cooks
 *     (Official Audio)(MP3_320K).lrc") -> the song belongs in "Has Lyrics", not the fetch queue.
 *  2. The lyrics file carries a `_private` suffix (e.g. "...(MP3_320K)_private.lrc"). Players such as
 *     Samsung Music ignore it because the basename no longer matches the audio. Stripping `_private`
 *     (renaming to `<stem>.lrc`) makes it instantly visible.
 *
 * Pure Kotlin / `java.io.File` only, so it is unit-testable on the JVM without an emulator. On Android the
 * paths come from `MediaStore.Audio.Media.DATA`, and renaming next to the audio uses the same All-Files-Access
 * permission the app already needs to save fetched lyrics.
 */
object LrcPrescan {
    // Suffix variants we strip, in priority order resolution. The plain "_private" is preferred,
    // then numbered duplicates like "_1_private" that SnapTube produces on re-download.
    private val numberedPrivateSuffix = Regex("""_\d+_private\.lrc$""", RegexOption.IGNORE_CASE)

    /**
     * A file holds real synced lyrics only when its lines are timed through the song. Empty files, plain text, and
     * plain text saved with every line at 00:00 (older versions did that) don't count, so such songs can be
     * fetched again.
     */
    fun isSyncedLrc(file: File): Boolean {
        if (!file.isFile || file.length() == 0L || file.length() > MAX_LRC_BYTES) return false
        return try {
            isSyncedContent(file.readText())
        } catch (e: IOException) {
            false // unreadable: as good as missing
        }
    }

    /** Same synced-vs-plain call as [isSyncedLrc], but for an in-memory body (e.g. lyrics embedded in tags). */
    fun isSyncedContent(lyrics: String): Boolean = LrcQuality.isTimed(lyrics)

    /** Far beyond any lyrics file; keeps a mislabelled file from being read into memory. */
    private const val MAX_LRC_BYTES = 2_000_000L

    /**
     * Ensures `<stem>.lrc` exists next to [audioPath] if any usable variant is present.
     * @return what was done (see [PrescanResult]).
     *
     * [dirCache] (optional, used by [scan]) memoises the per-directory `_private` file listing so a bulk scan
     * lists each folder once instead of once per song — with thousands of songs in one folder the repeated
     * `listFiles` calls dominated the scan and stalled every Home resume.
     */
    @JvmOverloads
    fun resolveForAudio(
        audioPath: String,
        dirCache: MutableMap<String, List<File>>? = null,
        /** Optional tag reader (injected on Android, null in JVM tests): lyrics embedded in the audio file. */
        embeddedLyricsReader: ((String) -> String?)? = null,
    ): PrescanResult {
        val audio = File(audioPath)
        val dir = audio.parentFile ?: return PrescanResult.NONE
        val stem = audio.nameWithoutExtension
        val target = File(dir, "$stem.lrc")

        if (isSyncedLrc(target)) return PrescanResult.ALREADY_SYNCED

        /**
         * No usable sidecar found — fall back to lyrics embedded in the audio's own tags (issue #5: songs whose
         * lyrics were embedded into the file used to show as "missing"). A synced embedded body outranks a plain
         * sidecar, since the tabs and batch care about *synced* lyrics.
         */
        fun embeddedFallback(): PrescanResult {
            val embedded = embeddedLyricsReader?.invoke(audioPath)
            return when {
                embedded != null && isSyncedContent(embedded) -> PrescanResult.EMBEDDED_SYNCED
                target.exists() -> PrescanResult.ALREADY_PRESENT_UNSYNCED
                !embedded.isNullOrBlank() -> PrescanResult.EMBEDDED_UNSYNCED
                else -> PrescanResult.NONE
            }
        }

        val candidates = collectPrivateVariants(dir, stem, dirCache)
        // Prefer a candidate that is actually synced; fall back to the first that exists.
        val best = candidates.firstOrNull { isSyncedLrc(it) } ?: candidates.firstOrNull()
            ?: return embeddedFallback()

        // An unsynced private file is no better than the lyrics that are already there.
        if (target.exists() && target.length() > 0L && !isSyncedLrc(best)) return embeddedFallback()

        // Replace a stale/empty target if present, then move the private file into place.
        if (target.exists()) target.delete()
        val moved = best.renameTo(target) || runCatching {
            best.copyTo(target, overwrite = true); best.delete(); true
        }.getOrDefault(false)

        if (!moved) return embeddedFallback()
        // Re-check the renamed target: a `_private` file can be plain (unsynced). Only report it as a synced
        // rescue when it actually carries timestamps; otherwise it's an unsynced lyrics file and must NOT be
        // coloured green as if it had synced lyrics.
        return if (isSyncedLrc(target)) PrescanResult.RENAMED_FROM_PRIVATE
        else PrescanResult.ALREADY_PRESENT_UNSYNCED
    }

    /** Private-suffixed lyrics files that belong to [stem], plain `_private` first then numbered ones. */
    private fun collectPrivateVariants(
        dir: File,
        stem: String,
        dirCache: MutableMap<String, List<File>>? = null,
    ): List<File> {
        val plain = File(dir, "${stem}_private.lrc")
        val numberedCandidates = if (dirCache != null) {
            // One listing per directory for the whole bulk scan: keep only numbered `_private` files (usually
            // none), then match the stem in-memory. `.exists()` below re-checks liveness, so a file renamed by
            // an earlier song in the same scan is naturally dropped.
            dirCache.getOrPut(dir.path) {
                dir.listFiles { f -> numberedPrivateSuffix.containsMatchIn(f.name) }?.toList().orEmpty()
            }.filter { it.name.startsWith(stem) }
        } else {
            dir.listFiles { f ->
                val n = f.name
                n.startsWith(stem) && numberedPrivateSuffix.containsMatchIn(n)
            }?.toList().orEmpty()
        }
        val numbered = numberedCandidates.sortedBy { it.name }
        return (listOf(plain) + numbered).distinctBy { it.path }.filter { it.exists() }
    }

    /**
     * Runs [resolveForAudio] for every path. Returns a map of audioPath -> result so callers can
     * count how many songs gained lyrics without any network request.
     */
    @JvmOverloads
    fun scan(
        audioPaths: List<String>,
        embeddedLyricsReader: ((String) -> String?)? = null,
    ): Map<String, PrescanResult> {
        val dirCache = HashMap<String, List<File>>()
        return audioPaths.associateWith { resolveForAudio(it, dirCache, embeddedLyricsReader) }
    }
}
