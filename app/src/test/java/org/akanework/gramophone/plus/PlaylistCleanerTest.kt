package org.akanework.gramophone.plus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class PlaylistCleanerTest {
    private val base = File("/storage/1234-5678/Music")
    private fun deleted(vararg rel: String) = rel.mapTo(HashSet()) { PlaylistCleaner.normalize(File(base, it)) }

    @Test
    fun removesOnlyTheDeletedEntriesAndTheirExtinf() {
        val text = "#EXTM3U\n#PLAYLIST:Mix\n#EXTINF:166,Cream - N.S.U.\nRock/0EC10N.S.U.flac\n" +
            "#EXTINF:200,Kept - Song\nRock/kept.flac\n" +
            "#EXTINF:125,Shoji Meguro - Mistic\n/storage/1234-5678/Music/Rock/mistic.flac\n"
        val out = PlaylistCleaner.removeEntries(text, base, deleted("Rock/0EC10N.S.U.flac", "Rock/mistic.flac"))
        assertEquals("#EXTM3U\n#PLAYLIST:Mix\n#EXTINF:200,Kept - Song\nRock/kept.flac\n", out)
    }

    @Test
    fun keepsLineEndingsAndHandlesFileUrisAndDotDotPaths() {
        val text = "#EXTM3U\r\n#EXTINF:1,A\r\nfile:///storage/1234-5678/Music/Rock/a%20b.flac\r\n" +
            "#EXTINF:2,B\r\n../Music/Jazz/b.flac\r\n#EXTINF:3,C\r\nJazz/c.flac"
        val out = PlaylistCleaner.removeEntries(text, base, deleted("Rock/a b.flac", "Jazz/b.flac"))
        assertEquals("#EXTM3U\r\n#EXTINF:3,C\r\nJazz/c.flac", out)
    }

    @Test
    fun unchangedPlaylistIsNotRewritten() {
        val text = "#EXTM3U\n#EXTINF:1,A\nRock/a.flac\n"
        assertNull(PlaylistCleaner.removeEntries(text, base, deleted("Rock/other.flac")))
    }

    @Test
    fun removesEveryCopyOfADuplicatedSong() {
        val text = "Rock/a.flac\nRock/b.flac\nRock/a.flac\n"
        assertEquals("Rock/b.flac\n", PlaylistCleaner.removeEntries(text, base, deleted("Rock/a.flac")))
    }
}
