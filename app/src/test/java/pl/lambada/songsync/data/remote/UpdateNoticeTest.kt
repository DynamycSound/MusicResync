package pl.lambada.songsync.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The new-version popup's show limit and the release-notes cleanup it displays. */
class UpdateNoticeTest {

    @Test
    fun `popup shows twice per release, then stops`() {
        assertTrue(shouldAutoShowUpdatePopup("v1.9.0", shownTag = null, shownCount = 0))
        assertTrue(shouldAutoShowUpdatePopup("v1.9.0", shownTag = "v1.9.0", shownCount = 1))
        assertFalse(shouldAutoShowUpdatePopup("v1.9.0", shownTag = "v1.9.0", shownCount = 2))
        assertFalse(shouldAutoShowUpdatePopup("v1.9.0", shownTag = "v1.9.0", shownCount = 5))
    }

    @Test
    fun `a newer release starts the count over`() {
        assertTrue(shouldAutoShowUpdatePopup("v2.0.0", shownTag = "v1.9.0", shownCount = 2))
    }

    @Test
    fun `release tags compare newer than the installed version`() {
        assertTrue(compareVersions("v1.9.0", "1.8.0") > 0)
        assertTrue(compareVersions("v1.10.0", "1.9.0") > 0)
        assertEquals(0, compareVersions("v1.9.0", "1.9.0"))
        assertTrue(compareVersions("v1.8.0", "1.9.0") < 0)
    }

    @Test
    fun `changelog markdown becomes clean lines`() {
        val md = """
            ## MusicResync v1.9.0

            ### Lyrics **inside** the song (#23)
            Pick where lyrics go in [Settings](https://example.com).
            - Back no longer saves `.lrc` files
            * Second point

        """.trimIndent()
        assertEquals(
            listOf(
                ChangelogLine("Lyrics inside the song (#23)", ChangelogLine.Kind.HEADING),
                ChangelogLine("Pick where lyrics go in Settings.", ChangelogLine.Kind.TEXT),
                ChangelogLine("Back no longer saves .lrc files", ChangelogLine.Kind.BULLET),
                ChangelogLine("Second point", ChangelogLine.Kind.BULLET),
            ),
            parseChangelog(md),
        )
    }

    @Test
    fun `a heading that is not just the version is kept`() {
        val lines = parseChangelog("### What changed\n- One")
        assertEquals("What changed", lines.first().text)
        assertEquals(2, lines.size)
    }
}
