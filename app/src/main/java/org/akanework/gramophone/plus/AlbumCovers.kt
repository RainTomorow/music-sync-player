package org.akanework.gramophone.plus

import android.content.Context
import androidx.media3.common.MediaItem
import com.musicsync.autotag.Cover
import org.akanework.gramophone.logic.getFile
import java.security.MessageDigest

/**
 * The cover an album's other tracks share, the player's version of the Pi's per-album cover
 * cache: tracks in the same folder with the same album tag, at least two of them, and more than
 * half of those that have a cover. The tagger uses it before any store cover, and in place of a
 * cover that came with another song's tags. Covers are compared by digest, so a whole batch run
 * keeps only one digest per track in memory.
 */
class AlbumCovers(private val context: Context, songs: List<MediaItem>) {
    private val albums = songs.groupBy(::key)
    private val digests = HashMap<String, Map<String, String?>>()

    private fun key(item: MediaItem): String? {
        val album = item.mediaMetadata.albumTitle?.toString()?.trim()?.lowercase()?.ifEmpty { null } ?: return null
        val folder = item.getFile()?.parent ?: return null
        return "$folder\u0000$album"
    }

    private fun digest(data: ByteArray) = MessageDigest.getInstance("SHA-1").digest(data).joinToString("") { "%02x".format(it) }

    private suspend fun coverOf(item: MediaItem) = runCatching { SongFiles.read(context, item).cover?.data }.getOrNull()

    private suspend fun covers(key: String, members: List<MediaItem>) =
        digests.getOrPut(key) { members.associate { it.mediaId to coverOf(it)?.let(::digest) } }

    /** The cover [song]'s album shares, whether or not the song has it already. */
    suspend fun shared(song: MediaItem): Cover? = winner(song)?.second

    /** The album's shared cover when [song]'s file doesn't have it yet. */
    suspend fun forSong(song: MediaItem): Cover? = winner(song)?.takeIf { (current, _) -> !current }?.second

    /** (whether the song's file already has it, the cover the other tracks share) */
    private suspend fun winner(song: MediaItem): Pair<Boolean, Cover>? {
        val key = key(song) ?: return null
        val members = albums[key].orEmpty().filter { SongFiles.canEdit(it) }
        val byId = covers(key, members)
        val votes = byId.filterKeys { it != song.mediaId }.values.filterNotNull()
        val (winner, count) = votes.groupingBy { it }.eachCount().maxByOrNull { it.value } ?: return null
        if (count < 2 || count * 2 <= votes.size) return null
        val donor = members.firstOrNull { it.mediaId != song.mediaId && byId[it.mediaId] == winner } ?: return null
        val data = coverOf(donor)?.takeIf { digest(it) == winner } ?: return null
        val cover = Cover.of(data, Cover.ALBUM_TRACKS, song.mediaMetadata.albumTitle?.toString()) ?: return null
        return (byId[song.mediaId] == winner) to cover
    }
}
