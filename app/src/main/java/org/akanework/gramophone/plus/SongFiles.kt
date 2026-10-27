package org.akanework.gramophone.plus

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.system.Os
import androidx.media3.common.MediaItem
import coil3.SingletonImageLoader
import com.musicsync.autotag.TrackTags
import com.musicsync.tagio.CoverChange
import com.musicsync.tagio.TagChange
import com.musicsync.tagio.TagField
import com.musicsync.tagio.TagFiles
import com.musicsync.tagio.TagSnapshot
import com.musicsync.tagio.Target
import com.musicsync.tagio.WriteBack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.akanework.gramophone.logic.getFile
import org.akanework.gramophone.logic.toMediaStoreId
import org.nift4.mediastorecompat.MediaStoreCompat
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.nio.ByteBuffer

/** Reading and writing the tags of library songs (FLAC, MP3, M4A, Ogg, WAV). */
object SongFiles {
    /** jaudiotagger needs java.nio.file. */
    val available get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O

    fun canEdit(item: MediaItem): Boolean =
        available && item.mediaId.toMediaStoreId() != null && item.getFile()?.let { TagFiles.supports(it) } == true

    fun mediaUri(item: MediaItem): Uri = ContentUris.withAppendedId(
        MediaStore.Audio.Media.getContentUri("external"), item.mediaId.toMediaStoreId()!!
    )

    suspend fun read(context: Context, item: MediaItem): TagSnapshot = withContext(Dispatchers.IO) {
        val file = item.getFile() ?: throw IOException("no file for ${item.mediaId}")
        try {
            TagFiles.read(file)
        } catch (e: Exception) {
            // Raw path not readable (e.g. a volume the app only sees through MediaStore).
            withScratch(context, file) { scratch ->
                copyIn(context, item, scratch)
                TagFiles.read(scratch)
            } ?: throw e
        }
    }

    /** Songs among [items] that need the user's consent before their bytes can be written. */
    fun writeTokens(context: Context, items: List<MediaItem>): List<MediaStoreCompat.RequestToken> =
        items.mapNotNull { MediaStoreCompat.needRequestBytesWrite(context, mediaUri(it)) }

    fun writeRequest(context: Context, tokens: List<MediaStoreCompat.RequestToken>) =
        MediaStoreCompat.createWriteRequest(context, tokens)

    private inline fun <T> withScratch(context: Context, file: File, block: (File) -> T): T? {
        val dir = File(context.cacheDir, "tagedit").apply { mkdirs() }
        val scratch = File(dir, "edit-${System.nanoTime()}.${file.extension.lowercase()}")
        return try {
            block(scratch)
        } finally {
            scratch.delete()
        }
    }

    private fun copyIn(context: Context, item: MediaItem, out: File) {
        val input = context.contentResolver.openInputStream(mediaUri(item))
            ?: item.getFile()!!.inputStream()
        input.use { i -> out.outputStream().use { i.copyTo(it, 256 * 1024) } }
    }

    private class FdTarget(private val fd: FileDescriptor) : Target {
        override fun size() = Os.fstat(fd).st_size
        override fun read(dst: ByteBuffer, position: Long): Int = Os.pread(fd, dst, position).let { if (it == 0) -1 else it }
        override fun write(src: ByteBuffer, position: Long) = Os.pwrite(fd, src, position)
        override fun truncate(size: Long) = Os.ftruncate(fd, size)
        override fun sync() = Os.fsync(fd)
    }

    /**
     * Applies [change] to the song: the tags are edited on a scratch copy, then only the changed
     * bytes are written back into the original, so the file keeps its MediaStore id (playlists,
     * favourites and the queue stay valid). Call after [writeTokens] consent was granted.
     */
    suspend fun write(context: Context, item: MediaItem, change: TagChange) = withContext(Dispatchers.IO) {
        if (change.isEmpty) return@withContext
        val file = item.getFile() ?: throw IOException("no file for ${item.mediaId}")
        withScratch(context, file) { scratch ->
            copyIn(context, item, scratch)
            TagFiles.apply(scratch, change)
            TagFiles.read(scratch)
            val backup = File(scratch.parentFile, scratch.name + ".bak")
            val pfd = context.contentResolver.openFileDescriptor(mediaUri(item), "rw")
                ?: throw IOException("cannot open ${file.path} for writing")
            pfd.use { WriteBack.apply(scratch, FdTarget(it.fileDescriptor), backup) }
        }
        MediaStoreCompat.scanFile(context, file.path)
        if (change.cover != CoverChange.Keep) SingletonImageLoader.get(context).memoryCache?.clear()
    }
}

fun TagSnapshot.toTrackTags(durationMs: Long?, fileName: String? = null): TrackTags = TrackTags(
    title = this[TagField.TITLE], artist = this[TagField.ARTIST], album = this[TagField.ALBUM],
    albumArtist = this[TagField.ALBUM_ARTIST], date = this[TagField.DATE], track = this[TagField.TRACK],
    disc = this[TagField.DISC], genre = this[TagField.GENRE], lyrics = this[TagField.LYRICS],
    hasCover = cover != null,
    duration = info?.durationSec?.takeIf { it > 0 } ?: durationMs?.let { it / 1000.0 },
    fileName = fileName,
)

fun com.musicsync.autotag.Field.toTagField(): TagField = TagField.valueOf(name)
