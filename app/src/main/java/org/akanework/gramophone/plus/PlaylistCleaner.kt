package org.akanework.gramophone.plus

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import com.musicsync.tagio.M3uText
import org.nift4.mediastorecompat.MediaStoreCompat
import java.io.File

/**
 * Removes deleted songs from the .m3u/.m3u8 playlists that list them. Deleting a song only removes
 * the audio file, so without this its playlist entries stay behind and music-sync copies them to
 * the Pi. Only the lines of the deleted songs (and their #EXTINF/comment lines) are dropped; the
 * rest of each playlist is written back exactly as it was.
 */
object PlaylistCleaner {
    private const val TAG = "PlaylistCleaner"
    private val EXTENSIONS = setOf("m3u", "m3u8")

    class Edit(val uri: Uri?, val file: File, val text: String)

    /** Edits waiting for the user's write consent (kept here so a configuration change doesn't lose them). */
    @Volatile
    var pending: List<Edit>? = null

    /** Playlists that list any of [deletedPaths], with their new text. */
    fun plan(context: Context, deletedPaths: Collection<String>): List<Edit> {
        if (deletedPaths.isEmpty()) return emptyList()
        val deleted = deletedPaths.mapTo(HashSet()) { M3uText.normalize(File(it)) }
        val out = ArrayList<Edit>()
        for ((path, uri) in playlists(context)) {
            val file = File(path)
            try {
                val text = file.readText()
                val cleaned = M3uText.removeEntries(text, file.parentFile ?: continue, deleted) ?: continue
                out.add(Edit(uri, file, cleaned))
            } catch (e: Exception) {
                Log.w(TAG, "can't check playlist $path", e)
            }
        }
        return out
    }

    /** Playlists among [edits] that need the user's consent before they can be written. */
    fun writeTokens(context: Context, edits: List<Edit>): List<MediaStoreCompat.RequestToken> =
        edits.mapNotNull { e -> e.uri?.let { MediaStoreCompat.needRequestBytesWrite(context, it) } }

    /** Writes the edits; returns how many playlists were changed. */
    fun apply(context: Context, edits: List<Edit>): Int {
        var written = 0
        for (e in edits) {
            try {
                val os = e.uri?.let { context.contentResolver.openOutputStream(it, "wt") }
                    ?: e.file.outputStream()
                os.use { it.write(e.text.toByteArray()) }
                MediaStoreCompat.scanFile(context, e.file.path)
                written++
            } catch (ex: Exception) {
                Log.w(TAG, "can't update playlist ${e.file}", ex)
            }
        }
        return written
    }

    private fun playlists(context: Context): List<Pair<String, Uri?>> {
        val out = ArrayList<Pair<String, Uri?>>()
        val r = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        val (uri, selection) = if (r) {
            MediaStoreCompat.FILES_EXTERNAL_CONTENT_URI to
                "${MediaStore.Files.FileColumns.MEDIA_TYPE} = ${MediaStoreCompat.MEDIA_TYPE_PLAYLIST}"
        } else {
            @Suppress("DEPRECATION") MediaStore.Audio.Playlists.EXTERNAL_CONTENT_URI to null
        }
        context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATA),
            selection, null, null)?.use { c ->
            val id = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val data = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATA)
            while (c.moveToNext()) {
                val path = c.getString(data)?.ifEmpty { null } ?: continue
                if (File(path).extension.lowercase() !in EXTENSIONS) continue
                // Before Android 11 the app writes with its legacy storage permission, so no uri is needed.
                out.add(path to if (r) ContentUris.withAppendedId(uri, c.getLong(id)) else null)
            }
        }
        return out
    }
}
