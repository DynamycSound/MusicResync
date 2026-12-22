package pl.lambada.songsync.util

import org.junit.Assert.assertEquals
import org.junit.Test

class LrcLinesTest {
    @Test
    fun `multi-person tags and word stamps never reach the screen`() {
        val lrc = """
            [ar:Somebody]
            [00:10.000]v1:<00:10.000>Hello <00:10.500><00:10.500>there <00:11.000>
            [bg:<00:11.000>ooh <00:11.500><00:11.500>yeah <00:12.000>]
            [00:12.500]v2:Hi
        """.trimIndent()
        assertEquals(
            listOf("00:10.000" to "Hello there", "00:11.000" to "ooh yeah", "00:12.500" to "Hi"),
            parseLyrics(lrc),
        )
    }
}
