package pl.lambada.songsync.nowplaying

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class LiveLyricsFilesTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun preservesHiddenDirectoryAndExactStem() = runBlocking {
        val folder = temp.newFolder("Hidden Music").canonicalFile
        val marker = File(folder, ".nomedia").apply { writeText("keep") }
        val original = File(folder, "01. 星 - Test (Mix.2).M4A").apply { writeText("audio") }
        val duplicate = original.copyTo(File(temp.newFolder("Copy"), original.name)).canonicalFile
        assertEquals(setOf(original, duplicate), audioFiles(listOf(temp.root.canonicalFile)).toSet())
        assertTrue(saveSidecar(original, "[00:01.00]A\n[00:02.00]B", false))
        assertEquals("[00:01.00]A\r\n[00:02.00]B", File(folder, "01. 星 - Test (Mix.2).lrc").readText())
        assertFalse(duplicate.sidecar().exists())
        assertEquals("audio", original.readText())
        assertEquals("keep", marker.readText())
    }

    @Test fun existingSidecarRequiresExplicitConsent() {
        val audio = temp.newFile("Example.mp3").canonicalFile
        audio.sidecar().writeText("original")
        assertFalse(saveSidecar(audio, "replacement", false))
        assertEquals("original", audio.sidecar().readText())
        assertTrue(saveSidecar(audio, "replacement", true))
        assertEquals("replacement", audio.sidecar().readText())
        assertEquals(2, temp.root.listFiles()!!.size)
    }

    @Test fun refusesNonAudioOrMissingFiles() {
        for (file in listOf(temp.newFile(".nomedia"), temp.newFile("test.lrc"), File(temp.root, "missing.mp3"))) {
            assertThrows(IOException::class.java) { saveSidecar(file, "text", true) }
        }
    }
}
