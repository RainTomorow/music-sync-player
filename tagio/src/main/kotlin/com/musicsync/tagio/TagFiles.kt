package com.musicsync.tagio

import org.jaudiotagger.audio.AudioFile
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.audio.flac.metadatablock.MetadataBlockDataPicture
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.Tag
import org.jaudiotagger.tag.TagOptionSingleton
import org.jaudiotagger.tag.flac.FlacTag
import org.jaudiotagger.tag.id3.AbstractID3v2Tag
import org.jaudiotagger.tag.images.AndroidArtwork
import org.jaudiotagger.tag.reference.ID3V2Version
import org.jaudiotagger.tag.reference.PictureTypes
import org.jaudiotagger.tag.vorbiscomment.VorbisCommentFieldKey
import org.jaudiotagger.tag.vorbiscomment.VorbisCommentTag
import org.jaudiotagger.tag.vorbiscomment.util.Base64Coder
import java.io.File
import java.util.logging.Level
import java.util.logging.Logger

enum class TagField { TITLE, ARTIST, ALBUM, ALBUM_ARTIST, DATE, TRACK, DISC, GENRE, LYRICS }

class Picture(val data: ByteArray, val mime: String)

class AudioInfo(
    val format: String,
    val sampleRate: Int,
    val bitsPerSample: Int,
    val channels: String,
    val durationSec: Double,
    val bitrateKbps: Long,
    val lossless: Boolean,
)

class TagSnapshot(val fields: Map<TagField, String>, val cover: Picture?, val info: AudioInfo?) {
    operator fun get(field: TagField): String = fields[field] ?: ""
}

sealed interface CoverChange {
    data object Keep : CoverChange
    data object Remove : CoverChange
    class Replace(val picture: Picture) : CoverChange
}

/** Field values to set (an empty value deletes the field) and what to do with the cover. */
data class TagChange(val fields: Map<TagField, String> = emptyMap(), val cover: CoverChange = CoverChange.Keep) {
    val isEmpty get() = fields.isEmpty() && cover == CoverChange.Keep
}

class InvalidTagValue(message: String) : IllegalArgumentException(message)

/**
 * Tag reading and editing for FLAC, MP3, M4A/ALAC, Ogg Vorbis/Opus and WAV via jaudiotagger,
 * with the same field mapping as music-sync's manual_tagger (Vorbis LYRICS, ID3 USLT, MP4 ©lyr).
 */
object TagFiles {
    val EXTENSIONS = setOf("flac", "mp3", "m4a", "mp4", "m4b", "ogg", "oga", "wav", "aif", "aiff", "dsf", "wma")

    init {
        TagOptionSingleton.getInstance().apply {
            isAndroid = true
            setID3V2Version(ID3V2Version.ID3_V24)
        }
        Logger.getLogger("org.jaudiotagger").level = Level.OFF
    }

    private val KEYS = mapOf(
        TagField.TITLE to FieldKey.TITLE, TagField.ARTIST to FieldKey.ARTIST, TagField.ALBUM to FieldKey.ALBUM,
        TagField.ALBUM_ARTIST to FieldKey.ALBUM_ARTIST, TagField.DATE to FieldKey.YEAR, TagField.GENRE to FieldKey.GENRE,
        TagField.LYRICS to FieldKey.LYRICS,
    )

    fun supports(file: File) = file.extension.lowercase() in EXTENSIONS

    private fun open(file: File): AudioFile = AudioFileIO.read(file)

    private fun Tag.first(key: FieldKey): String = try {
        getFirst(key) ?: ""
    } catch (_: Exception) {
        ""
    }

    private fun pair(number: String, total: String): String = when {
        number.isEmpty() -> ""
        total.isEmpty() || total == "0" -> number
        else -> "$number/$total"
    }

    private fun lyricsOf(tag: Tag): String {
        tag.first(FieldKey.LYRICS).takeIf { it.isNotBlank() }?.let { return it }
        val vorbis = (tag as? FlacTag)?.vorbisCommentTag ?: tag as? VorbisCommentTag ?: return ""
        for (key in listOf("SYNCEDLYRICS", "UNSYNCEDLYRICS")) {
            vorbis.getFirst(key)?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return ""
    }

    fun read(file: File): TagSnapshot {
        val af = open(file)
        val tag = af.tag
        val fields = LinkedHashMap<TagField, String>()
        if (tag != null) {
            for ((field, key) in KEYS) if (field != TagField.LYRICS) fields[field] = tag.first(key)
            fields[TagField.LYRICS] = lyricsOf(tag)
            fields[TagField.TRACK] = pair(tag.first(FieldKey.TRACK).substringBefore('/'), tag.first(FieldKey.TRACK_TOTAL))
            fields[TagField.DISC] = pair(tag.first(FieldKey.DISC_NO).substringBefore('/'), tag.first(FieldKey.DISC_TOTAL))
        }
        val art = try {
            tag?.firstArtwork
        } catch (_: Exception) {
            null
        }
        val cover = art?.binaryData?.takeIf { it.isNotEmpty() }?.let { Picture(it, art.mimeType ?: "image/jpeg") }
        val h = af.audioHeader
        val info = h?.let {
            AudioInfo(
                format = it.format ?: file.extension,
                sampleRate = it.sampleRateAsNumber,
                bitsPerSample = it.bitsPerSample,
                channels = it.channels ?: "",
                durationSec = it.preciseTrackLength,
                bitrateKbps = it.bitRateAsNumber,
                lossless = it.isLossless,
            )
        }
        return TagSnapshot(fields, cover, info)
    }

    private fun numberPair(value: String, what: String): Pair<String, String> {
        val v = value.trim()
        val m = Regex("^(\\d{1,4})(?:\\s*/\\s*(\\d{1,4}))?$").find(v)
            ?: throw InvalidTagValue("'$value' is not a valid $what number (use 3 or 3/12).")
        return m.groupValues[1].trimStart('0').ifEmpty { "0" } to m.groupValues[2].trimStart('0')
    }

    private fun Tag.put(key: FieldKey, value: String) {
        if (value.isEmpty()) {
            try {
                deleteField(key)
            } catch (_: Exception) {
            }
        } else {
            setField(key, value)
        }
    }

    /**
     * Applies [change] to [file] in place. Use it on a scratch copy: jaudiotagger may rewrite
     * the whole file through temporary files next to it.
     */
    fun apply(file: File, change: TagChange) {
        if (change.isEmpty) return
        val af = open(file)
        val tag = af.tagOrCreateAndSetDefault
        for ((field, raw) in change.fields) {
            val value = raw.trim().let { if (field == TagField.LYRICS) raw.replace("\r\n", "\n").trim('\n', ' ') else it }
            when (field) {
                TagField.TRACK, TagField.DISC -> {
                    val (numKey, totalKey) = if (field == TagField.TRACK) FieldKey.TRACK to FieldKey.TRACK_TOTAL
                    else FieldKey.DISC_NO to FieldKey.DISC_TOTAL
                    if (value.isEmpty()) {
                        tag.put(numKey, "")
                        tag.put(totalKey, "")
                    } else {
                        val (n, t) = numberPair(value, if (field == TagField.TRACK) "track" else "disc")
                        tag.put(numKey, n)
                        tag.put(totalKey, t)
                    }
                }
                TagField.LYRICS -> {
                    // Stale alternates would contradict the new text in other players.
                    (tag as? AbstractID3v2Tag)?.removeFrame("SYLT")
                    ((tag as? FlacTag)?.vorbisCommentTag ?: tag as? VorbisCommentTag)?.let { v ->
                        v.deleteField("SYNCEDLYRICS")
                        v.deleteField("UNSYNCEDLYRICS")
                    }
                    tag.put(FieldKey.LYRICS, value)
                }
                else -> tag.put(KEYS.getValue(field), value)
            }
        }
        when (val c = change.cover) {
            CoverChange.Keep -> {}
            CoverChange.Remove -> tag.deleteArtworkField()
            is CoverChange.Replace -> {
                tag.deleteArtworkField()
                val size = imageSize(c.picture.data)
                // FLAC and Vorbis tags would ask AndroidArtwork to decode the image, which it can't.
                val block = MetadataBlockDataPicture(c.picture.data, PictureTypes.DEFAULT_ID, c.picture.mime, "",
                    size?.first ?: 0, size?.second ?: 0, 24, 0)
                if (tag is FlacTag) {
                    tag.setField(block)
                    af.commit()
                    return
                }
                if (tag is VorbisCommentTag) {
                    tag.setField(tag.createField(VorbisCommentFieldKey.METADATA_BLOCK_PICTURE,
                        String(Base64Coder.encode(block.rawContent))))
                    af.commit()
                    return
                }
                val art = AndroidArtwork()
                art.binaryData = c.picture.data
                art.mimeType = c.picture.mime
                art.pictureType = PictureTypes.DEFAULT_ID
                art.description = ""
                size?.let { (w, h) ->
                    art.width = w
                    art.height = h
                }
                tag.setField(art)
            }
        }
        af.commit()
    }

    private fun u16(b: ByteArray, i: Int) = ((b[i].toInt() and 0xff) shl 8) or (b[i + 1].toInt() and 0xff)

    private fun imageSize(b: ByteArray): Pair<Int, Int>? {
        if (b.size >= 24 && b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte()) {
            return ((u16(b, 16) shl 16) or u16(b, 18)) to ((u16(b, 20) shl 16) or u16(b, 22))
        }
        if (b.size < 4 || b[0] != 0xFF.toByte() || b[1] != 0xD8.toByte()) return null
        var i = 2
        while (i + 9 < b.size && b[i] == 0xFF.toByte()) {
            val marker = b[i + 1].toInt() and 0xff
            if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
                return u16(b, i + 7) to u16(b, i + 5)
            }
            i += 2 + u16(b, i + 2)
        }
        return null
    }
}
