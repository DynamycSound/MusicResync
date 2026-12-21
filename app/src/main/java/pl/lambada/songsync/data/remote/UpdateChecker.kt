package pl.lambada.songsync.data.remote

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import pl.lambada.songsync.data.remote.github.GithubAPI
import pl.lambada.songsync.domain.model.Release
import pl.lambada.songsync.util.ext.getVersion

/** How many app launches show the update popup on their own for one release. After that only the top-bar button stays. */
const val UPDATE_POPUP_MAX_SHOWS = 2

/**
 * Looks for a newer GitHub release once per app launch, in the background, and keeps the answer for Home's
 * "Update" button and popup. It never downloads or installs anything: the user is sent to the release page.
 */
object UpdateChecker {
    /** The newer release, or null while there is none (or it isn't known yet). */
    var available by mutableStateOf<Release?>(null)
        private set

    /** Set once the popup was shown on its own in this launch, so coming back to Home doesn't show it again. */
    var popupShownThisLaunch = false

    private var checked = false

    suspend fun checkOnce(context: Context) {
        if (checked) return
        checked = true
        val latest = withContext(Dispatchers.IO) { runCatching { GithubAPI.getLatestRelease() } }
        latest.onSuccess { release ->
            if (compareVersions(release.tagName, context.getVersion()) > 0) available = release
        }.onFailure {
            // Offline or rate-limited: try again the next time Home opens instead of giving up for the launch.
            checked = false
        }
    }

    /** A manual check from Settings found [release]: Home shows the button for it too. */
    fun report(release: Release) {
        available = release
    }
}

/**
 * Whether the popup should open by itself for release [tag], given the release it was last shown for and how many
 * times. A newer release starts the count over.
 */
internal fun shouldAutoShowUpdatePopup(tag: String, shownTag: String?, shownCount: Int): Boolean =
    tag != shownTag || shownCount < UPDATE_POPUP_MAX_SHOWS

/** One line of a release's notes, ready to show: a heading, a bullet point, or plain text. */
data class ChangelogLine(val text: String, val kind: Kind) {
    enum class Kind { HEADING, BULLET, TEXT }
}

/**
 * Turns the release notes (GitHub markdown) into lines for the update dialog: headings without their `#`s, `-`/`*`
 * items as bullets, and `**bold**`, `` `code` `` and `[links](url)` reduced to their text. Blank lines are dropped,
 * and the first heading is skipped when it only repeats the version ("MusicResync v1.9.0"), which the dialog
 * already shows.
 */
internal fun parseChangelog(markdown: String): List<ChangelogLine> {
    fun clean(s: String) = s
        .replace(Regex("""\[([^\]]+)]\([^)]*\)"""), "$1")
        .replace("**", "")
        .replace("__", "")
        .replace("`", "")
        .trim()

    val lines = markdown.lines().mapNotNull { raw ->
        val line = raw.trim()
        when {
            line.isEmpty() -> null
            line.startsWith("#") -> ChangelogLine(clean(line.trimStart('#')), ChangelogLine.Kind.HEADING)
            line.startsWith("- ") || line.startsWith("* ") ->
                ChangelogLine(clean(line.drop(2)), ChangelogLine.Kind.BULLET)
            else -> ChangelogLine(clean(line), ChangelogLine.Kind.TEXT)
        }
    }.filter { it.text.isNotEmpty() }

    val first = lines.firstOrNull()
    val versionOnly = Regex("""^(musicresync\s+)?v?\d+(\.\d+)+$""", RegexOption.IGNORE_CASE)
    return if (first?.kind == ChangelogLine.Kind.HEADING && versionOnly.matches(first.text)) lines.drop(1) else lines
}
