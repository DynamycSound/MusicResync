package pl.lambada.songsync.matching

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import pl.lambada.songsync.data.remote.lyrics_providers.judgeHit
import pl.lambada.songsync.data.remote.lyrics_providers.localViews
import pl.lambada.songsync.data.remote.lyrics_providers.scoreHitAgainstViews
import pl.lambada.songsync.util.matching.FilenameParser
import pl.lambada.songsync.util.matching.LocalTrack
import pl.lambada.songsync.util.matching.MatchTier
import pl.lambada.songsync.util.matching.ProviderResult

/** Real files whose lyrics came out wrong, and the hits that did it. */
class HitJudgeTest {

    private fun tier(title: String?, artist: String?, duration: Double, hit: ProviderResult): MatchTier {
        val path = "/storage/emulated/0/snaptube/download/SnapTube Audio/${listOfNotNull(artist, title).joinToString(" - ")}.mp3"
        val local = LocalTrack(title, artist, duration)
        val candidates = FilenameParser.candidates(title, artist, path)
        val views = localViews(local, candidates)
        return candidates.map { judgeHit(views, hit, scoreHitAgainstViews(local, hit, it)) }
            .maxBy { if (it.tier == MatchTier.REJECT) 0.0 else it.score }.tier
    }

    @Test
    fun `a song of the same length that only shares the artist's name is rejected`() {
        assertEquals(MatchTier.REJECT, tier("Buba Corelli - Divljam", null, 180.0,
            ProviderResult("Jala Brat & Buba Corelli - Bebi", "Jala Brat", 180.5)))
        assertEquals(MatchTier.REJECT, tier("BIGru i Paja Kratak - Gde su pare", null, 215.0,
            ProviderResult("BIGru i Paja Kratak - 15 - Who shot ya", "Bigru", 215.0)))
    }

    @Test
    fun `the right song still matches`() {
        assertEquals(MatchTier.AUTO_ACCEPT, tier("Buba Corelli - Divljam", null, 180.0,
            ProviderResult("Divljam", "Buba Corelli", 181.0)))
        assertEquals(MatchTier.AUTO_ACCEPT, tier("Not Like Us", "Kendrick Lamar", 274.0,
            ProviderResult("Not Like Us", "Kendrick Lamar", 274.0)))
        assertEquals(MatchTier.AUTO_ACCEPT, tier("Enter Sandman", "Metallica", 331.0,
            ProviderResult("Metallica - Enter Sandman", "Metallica", 331.0)))
        assertEquals(MatchTier.AUTO_ACCEPT, tier("Devito", "Devito", 150.0, ProviderResult("Devito", "Devito", 150.0)))
    }

    @Test
    fun `the same title by an unknown singer is never taken for granted`() {
        assertEquals(MatchTier.REVIEW, tier("All Star", "Nihil", 160.0, ProviderResult("All Star", "Zicer Inc.", 160.0)))
        assertEquals(MatchTier.REJECT, tier("All Star", "Nihil", 160.0, ProviderResult("All Star", "KKK", 171.0)))
    }

    @Test
    fun `a title alone is not enough when the length is off`() {
        assertNotEquals(MatchTier.AUTO_ACCEPT, tier("INSOMNIAC (feat. CAIRO!)", null, 140.0,
            ProviderResult("INSOMNIAC (feat. CAIRO!)", "bunii", 147.0)))
    }

    @Test
    fun `another version of the song needs a look`() {
        assertNotEquals(MatchTier.AUTO_ACCEPT, tier("Burma", "Devito", 170.0, ProviderResult("Burma (Remix)", "Devito", 175.0)))
        assertEquals(MatchTier.REVIEW, tier("Alright", "Kendrick Lamar", 219.0,
            ProviderResult("Alright (Instrumental)", "Kendrick Lamar", 219.0)))
        assertEquals(MatchTier.REVIEW, tier("Alors On Danse (Dubdogz Remix) (Bass Boosted)", "Stromae", 298.3,
            ProviderResult("Alors On Danse", "Stromae", 299.0)))
        assertEquals(MatchTier.AUTO_ACCEPT, tier("Burma (Remix)", "Devito", 175.0, ProviderResult("Burma - Remix", "Devito", 175.0)))
    }

    @Test
    fun `Serbian and Polish letters compare to their plain spelling`() {
        assertEquals(MatchTier.AUTO_ACCEPT, tier("Djavolje oko", "Djordje", 200.0, ProviderResult("Đavolje oko", "Đorđe", 200.0)))
    }
}
