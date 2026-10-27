package org.akanework.gramophone.plus

import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.nift4.mediastorecompat.MediaStoreCompat
import java.io.File
import kotlin.coroutines.resume
import kotlin.math.abs

/**
 * Keeps playlists in step with .m3u/.m3u8 files changed outside the app (music-sync, a file
 * manager, a PC over USB). Gramophone parses playlist files itself whenever MediaStore reports a
 * playlist change, but MediaStore only notices a file it is asked to scan. This rescans playlist
 * files that are new, edited (mtime differs from MediaStore's) or deleted, which makes MediaStore
 * notify and the library reload.
 */
object PlaylistWatcher {
    private const val TAG = "PlaylistWatcher"
    private val EXTENSIONS = setOf("m3u", "m3u8")

    private fun knownPlaylists(context: Context): Map<String, Long> {
        val out = HashMap<String, Long>()
        val (uri, selection) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            MediaStoreCompat.FILES_EXTERNAL_CONTENT_URI to
                "${MediaStore.Files.FileColumns.MEDIA_TYPE} = ${MediaStoreCompat.MEDIA_TYPE_PLAYLIST}"
        } else {
            @Suppress("DEPRECATION") MediaStore.Audio.Playlists.EXTERNAL_CONTENT_URI to null
        }
        context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.DATE_MODIFIED),
            selection, null, null)?.use { c ->
            val data = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATA)
            val modified = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
            while (c.moveToNext()) {
                val path = c.getString(data)?.ifEmpty { null } ?: continue
                out[path] = c.getLong(modified)
            }
        }
        return out
    }

    /** Roots of all mounted shared-storage volumes (internal storage and SD cards). */
    private fun volumeRoots(context: Context): List<File> =
        context.getExternalFilesDirs(null).filterNotNull().mapNotNull { dir ->
            dir.path.substringBefore("/Android/data/", "").ifEmpty { null }?.let { File(it) }
        }

    private fun playlistFiles(dir: File): List<File> =
        dir.listFiles { f -> f.isFile && f.extension.lowercase() in EXTENSIONS && !f.name.startsWith(".") }?.toList()
            ?: emptyList()

    /** Paths that MediaStore needs to (re)scan for playlists to match the files on disk. */
    fun stalePaths(context: Context): List<String> {
        val known = knownPlaylists(context)
        val stale = LinkedHashSet<String>()
        for ((path, modifiedSec) in known) {
            val f = File(path)
            // FAT/exFAT SD cards keep 2-second mtimes.
            if (!f.exists() || abs(f.lastModified() / 1000 - modifiedSec) >= 2) stale.add(path)
        }
        val dirs = LinkedHashSet<File>()
        known.keys.mapNotNullTo(dirs) { File(it).parentFile }
        for (root in volumeRoots(context)) {
            for (name in listOf("Music", "Music/Playlists", "Playlists")) dirs.add(File(root, name))
            File(root, "Music").listFiles { f -> f.isDirectory && !f.name.startsWith(".") }?.let { dirs.addAll(it) }
        }
        for (dir in dirs) for (f in playlistFiles(dir)) if (f.path !in known) stale.add(f.path)
        return stale.toList()
    }

    private suspend fun scan(context: Context, paths: List<String>) = withTimeoutOrNull(30_000) {
        suspendCancellableCoroutine { cont ->
            var left = paths.size
            MediaScannerConnection.scanFile(context, paths.toTypedArray(), null) { _, _ ->
                synchronized(this) {
                    if (--left == 0 && cont.isActive) cont.resume(Unit)
                }
            }
        }
    }

    /** Returns how many playlist files were rescanned. */
    suspend fun sync(context: Context): Int = withContext(Dispatchers.IO) {
        try {
            val paths = stalePaths(context)
            if (paths.isNotEmpty()) {
                Log.i(TAG, "rescanning ${paths.size} playlist file(s): $paths")
                scan(context.applicationContext, paths)
            }
            paths.size
        } catch (e: Exception) {
            Log.w(TAG, "playlist check failed", e)
            0
        }
    }
}
