package com.musicsync.tagio

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TagFilesTest {
    private val dir: File = Files.createTempDirectory("tagio").toFile().apply { deleteOnExit() }

    private fun fixture(name: String): File {
        val out = File(dir, name)
        javaClass.getResourceAsStream("/audio/$name")!!.use { input -> out.outputStream().use { input.copyTo(it) } }
        return out
    }

    private val cover = javaClass.getResourceAsStream("/audio/cover8.png")!!.readBytes()
    private val synced = "[00:00.10]Line one\n[00:00.30]Line two\n[00:00.50]Line three"

    private val everything = TagChange(
        mapOf(
            TagField.TITLE to "Огни над рекой", TagField.ARTIST to "Зима", TagField.ALBUM to "Огни над рекой",
            TagField.ALBUM_ARTIST to "Зима", TagField.DATE to "1989", TagField.TRACK to "3/12", TagField.DISC to "1/2",
            TagField.GENRE to "Rock", TagField.LYRICS to synced,
        ),
        CoverChange.Replace(Picture(cover, "image/png")),
    )

    @Test
    fun readsTagsCoverAndStreamInfo() {
        val flac = TagFiles.read(fixture("flac16.flac"))
        assertEquals("Old Title", flac[TagField.TITLE])
        assertEquals("Зима", flac[TagField.ARTIST])
        assertEquals("3", flac[TagField.TRACK])
        assertTrue(flac[TagField.LYRICS].startsWith("[00:00.10]"))
        assertContentEquals(cover, flac.cover!!.data)
        assertEquals(44100 to 16, flac.info!!.sampleRate to flac.info!!.bitsPerSample)

        val hires = TagFiles.read(fixture("flac24.flac")).info!!
        assertEquals(96000 to 24, hires.sampleRate to hires.bitsPerSample)
        assertTrue(hires.lossless)

        val mp3 = TagFiles.read(fixture("mp3v24.mp3"))
        assertEquals("Old plain lyrics\nsecond line", mp3[TagField.LYRICS])
        assertNotNull(mp3.cover)
        val m4a = TagFiles.read(fixture("aac.m4a"))
        assertEquals("Old plain lyrics", m4a[TagField.LYRICS])
        assertNull(TagFiles.read(fixture("notag.mp3")).cover)
    }

    @Test
    fun editsEveryFormat() {
        for (name in listOf("flac16.flac", "flac24.flac", "mp3v24.mp3", "mp3v23.mp3", "notag.mp3", "aac.m4a", "alac.m4a",
            "vorbis.ogg")) {
            val f = fixture(name)
            TagFiles.apply(f, everything)
            val back = TagFiles.read(f)
            for ((field, value) in everything.fields) assertEquals(value, back[field], "$name $field")
            assertContentEquals(cover, back.cover?.data, "$name cover")
            System.getenv("TAGIO_EXPORT")?.let { f.copyTo(File(it, name), overwrite = true) }
        }
    }

    @Test
    fun newLyricsDropStaleSyncedAlternates() {
        val flac = fixture("flac16.flac")
        TagFiles.apply(flac, TagChange(mapOf(TagField.LYRICS to "Plain line one\nPlain line two")))
        assertEquals("Plain line one\nPlain line two", TagFiles.read(flac)[TagField.LYRICS])
        assertTrue("SYNCEDLYRICS" !in String(flac.readBytes(), Charsets.ISO_8859_1).uppercase())

        val mp3 = fixture("mp3v24.mp3")
        TagFiles.apply(mp3, TagChange(mapOf(TagField.LYRICS to synced)))
        assertEquals(synced, TagFiles.read(mp3)[TagField.LYRICS])
        assertTrue("SYLT" !in String(mp3.readBytes(), Charsets.ISO_8859_1))
    }

    @Test
    fun emptyValuesDeleteAndCoverCanBeRemoved() {
        val f = fixture("flac16.flac")
        TagFiles.apply(f, TagChange(mapOf(TagField.TRACK to "", TagField.LYRICS to ""), CoverChange.Remove))
        val back = TagFiles.read(f)
        assertEquals("", back[TagField.TRACK])
        assertEquals("", back[TagField.LYRICS])
        assertNull(back.cover)
        assertEquals("Old Title", back[TagField.TITLE])
    }

    @Test
    fun invalidNumbersAreRejected() {
        val f = fixture("aac.m4a")
        assertFailsWith<InvalidTagValue> { TagFiles.apply(f, TagChange(mapOf(TagField.TRACK to "three"))) }
        TagFiles.apply(f, TagChange(mapOf(TagField.TRACK to " 07 / 012 ")))
        assertEquals("7/12", TagFiles.read(f)[TagField.TRACK])
    }

    @Test
    fun readOnlyFilesCanBeRead() {
        val f = fixture("mp3v24.mp3")
        f.setWritable(false)
        assertEquals("Old Title", TagFiles.read(f)[TagField.TITLE])
    }

    private fun edit(original: File, change: TagChange): File {
        val scratch = File(dir, "scratch-" + original.name)
        original.copyTo(scratch, overwrite = true)
        TagFiles.apply(scratch, change)
        return scratch
    }

    @Test
    fun writeBackTouchesOnlyTheChangedBytes() {
        val original = fixture("flac16.flac")
        val before = original.readBytes()
        val scratch = edit(original, TagChange(mapOf(TagField.TITLE to "New")))
        val result = RandomAccessFile(original, "rw").use { WriteBack.apply(scratch, ChannelTarget(it.channel), File(dir, "bak")) }
        assertContentEquals(scratch.readBytes(), original.readBytes())
        assertEquals(before.size, original.readBytes().size)
        assertTrue(result.bytesWritten < 4096, "wrote ${result.bytesWritten} bytes")
        assertTrue(!File(dir, "bak").exists())
        assertEquals("New", TagFiles.read(original)[TagField.TITLE])
    }

    @Test
    fun writeBackHandlesGrowingAndShrinkingFiles() {
        val original = fixture("notag.mp3")
        val big = edit(original, TagChange(mapOf(TagField.LYRICS to "x".repeat(20000)), CoverChange.Replace(Picture(cover, "image/png"))))
        RandomAccessFile(original, "rw").use { WriteBack.apply(big, ChannelTarget(it.channel), File(dir, "bak")) }
        assertContentEquals(big.readBytes(), original.readBytes())
        val small = fixture("flac16.flac").let { edit(it, TagChange(mapOf(TagField.LYRICS to ""), CoverChange.Remove)) }
        val target = fixture("flac16.flac")
        RandomAccessFile(target, "rw").use { WriteBack.apply(small, ChannelTarget(it.channel), File(dir, "bak")) }
        assertContentEquals(small.readBytes(), target.readBytes())
    }

    @Test
    fun failedWriteRestoresTheOriginal() {
        val original = fixture("mp3v23.mp3")
        val before = original.readBytes()
        val scratch = edit(original, TagChange(mapOf(TagField.LYRICS to "y".repeat(50000))))
        RandomAccessFile(original, "rw").use { raf ->
            val real = ChannelTarget(raf.channel)
            var failed = false
            val flaky = object : Target by real {
                override fun write(src: ByteBuffer, position: Long): Int {
                    if (!failed && src.remaining() > 1000) {
                        failed = true
                        src.limit(src.position() + src.remaining() / 2)
                        real.write(src, position)
                        throw IOException("disk full")
                    }
                    return real.write(src, position)
                }
            }
            assertFailsWith<IOException> { WriteBack.apply(scratch, flaky, File(dir, "bak")) }
        }
        assertContentEquals(before, original.readBytes())
    }

    @Test
    fun opusIsNotEditable() {
        assertTrue(!TagFiles.supports(File("a.opus")) && TagFiles.supports(File("a.FLAC")))
    }

    @Test
    fun unchangedFileWritesNothing() {
        val original = fixture("opus.opus")
        val copy = File(dir, "copy.opus").also { original.copyTo(it, overwrite = true) }
        val r = RandomAccessFile(original, "rw").use { WriteBack.apply(copy, ChannelTarget(it.channel), File(dir, "bak")) }
        assertEquals(0, r.bytesWritten)
    }
}
