package pl.lambada.songsync.matching

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.lambada.songsync.util.matching.LrcQuality
import pl.lambada.songsync.util.matching.LrcQuality.Verdict

class LrcQualityTest {
    private fun lines(vararg at: Int) = at.joinToString("\n") { "[%02d:%02d.00]line $it".format(it / 60, it % 60) }

    @Test
    fun `lyrics with every line at zero are not synced`() {
        val body = (1..30).joinToString("\n", prefix = "[ti:Plantaža]\n") { "[00:00.000]red $it" }
        assertFalse(LrcQuality.isTimed(body))
        assertEquals(Verdict.BAD, LrcQuality.check(body, 180.0))
        assertEquals((1..30).joinToString("\n") { "red $it" }, LrcQuality.toPlain(body))
    }

    @Test
    fun `plain text and headers alone are not synced`() {
        assertFalse(LrcQuality.isTimed("[ti:x]\n[ar:y]\nfirst\nsecond"))
        assertFalse(LrcQuality.isTimed(""))
        assertFalse(LrcQuality.isTimed("[00:01.00]\n[00:05.00]"))
    }

    @Test
    fun `timing must fit the file`() {
        assertEquals(Verdict.GOOD, LrcQuality.check(lines(10, 60, 120, 170), 180.0))
        assertEquals(Verdict.BAD, LrcQuality.check(lines(10, 60, 120, 215), 174.0))
        assertEquals(Verdict.SUSPECT, LrcQuality.check(lines(10, 30, 50), 200.0))
        assertEquals(Verdict.GOOD, LrcQuality.check(lines(10, 30, 50), null))
    }

    @Test
    fun `stamps without fractions, repeated stamps and word timing count`() {
        assertTrue(LrcQuality.isTimed("[00:10]a\n[00:20]b\n[00:30]c"))
        assertEquals(listOf(10.0, 70.5), LrcQuality.textStamps("[00:10.00][01:10.50]chorus"))
        assertTrue(LrcQuality.isTimed("[00:10.00]<00:10.00>a <00:11.00>b\n[00:12.00]<00:12.00>c"))
    }
}
