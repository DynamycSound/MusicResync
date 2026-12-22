package pl.lambada.songsync.matching

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import pl.lambada.songsync.data.remote.lyrics_providers.others.LyricsPlusAPI
import pl.lambada.songsync.domain.model.lyrics_providers.others.LyricsPlusResponse
import pl.lambada.songsync.util.networking.Ktor

/**
 * "Alors On Danse (Dubdogz Remix)", 298 s, was given the original's lyrics as a sure match: for QQ Music songs the
 * service answers with the length it was asked for, so the wrong song looked like an exact fit.
 */
class LyricsPlusLengthTest {

    private fun lengthOf(source: String) = LyricsPlusAPI().toResult(
        Ktor.json.decodeFromString<LyricsPlusResponse>(
            """{"type":"Line","lyrics":[{"time":7915,"text":"Alors on danse"}],"processingTime":{"selectedSongMetadata":
               {"source":"$source","title":"Alors on danse","artist":"Stromae","duration":298}}}"""
        ), false,
    )!!.durationSec

    @Test
    fun `a length the service only repeats is no evidence`() = assertNull(lengthOf("QQ Music"))

    @Test
    fun `a length from the song itself is kept`() = assertEquals(298.0, lengthOf("lrc.red")!!, 0.0)
}
