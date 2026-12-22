package pl.lambada.songsync.domain.model

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * A song as the app or a lyrics provider knows it. Local songs have no [songLink].
 *
 * The `…ID`/`qqPayload` fields are the token the provider that found the song needs to fetch its lyrics.
 * [album] and [durationSec] are what the provider says about the recording it found, so the matcher can tell
 * the right version of a song from a namesake or a remix.
 */
@Parcelize
data class SongInfo(
    var songName: String?,
    var artistName: String? = null,
    var songLink: String? = null,
    var albumCoverLink: String? = null,
    var lrcLibID: Int? = null,
    var qqPayload: String? = null,
    var neteaseID: Long? = null,
    var appleID: Long? = null,
    var deezerID: Long? = null,
    var youTubeID: String? = null,
    var album: String? = null,
    var durationSec: Double? = null,
) : Parcelable {

    /** Title and artist as one search string, leaving out whichever is unknown. */
    fun searchText(): String =
        listOfNotNull(songName, artistName).filter { it.isNotBlank() }.joinToString(" ").trim()
}
