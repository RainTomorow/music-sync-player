package org.akanework.gramophone.plus

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import org.akanework.gramophone.R
import org.akanework.gramophone.ui.MainActivity
import org.akanework.gramophone.ui.adapters.SongAdapter
import org.akanework.gramophone.ui.fragments.AdapterFragment
import org.akanework.gramophone.ui.fragments.ArtistSubFragment
import org.akanework.gramophone.ui.fragments.GeneralSubFragment
import org.akanework.gramophone.ui.fragments.SearchFragment
import org.akanework.gramophone.ui.fragments.ViewPagerFragment
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import uk.akane.libphonograph.items.Playlist
import uk.akane.libphonograph.items.albumId

/**
 * The library screen playback was started from (a playlist, album, artist, folder, tab or search),
 * so the full player's list button can go back to that real screen, with its menus, and centre the
 * current song there. Kept in prefs: the player restores the last song after a restart too.
 */
object PlaybackSource {
    private const val TAG = "PlaybackSource"
    private const val PREFS = "fork_playback_source"
    private const val KEY = "source"

    private const val KIND_LIST = "list"
    private const val KIND_ARTIST = "artist"
    private const val KIND_TAB = "tab"
    private const val KIND_SEARCH = "search"

    // R.id values change between builds, so the prefs hold these names instead.
    private val ids
        get() = mapOf(
            "album" to R.id.album, "artist" to R.id.artist, "album_artist" to R.id.album_artist,
            "genre" to R.id.genre, "date" to R.id.date, "playlist" to R.id.playlist,
            "songs" to R.id.songs, "albums" to R.id.albums, "artists" to R.id.artists,
            "genres" to R.id.genres, "dates" to R.id.dates, "folders" to R.id.folders,
            "detailed_folders" to R.id.detailed_folders, "playlists" to R.id.playlists,
        )

    private fun nameOf(id: Int?) = ids.entries.firstOrNull { it.value == id }?.key

    private fun save(context: Context, source: JSONObject?) {
        context.getSharedPreferences(PREFS, 0).edit { putString(KEY, source?.toString()) }
    }

    /** Call when playback starts from the list in [fragment]. */
    fun remember(fragment: Fragment?) {
        if (fragment == null) return
        val args = fragment.arguments
        val source = when (fragment) {
            is GeneralSubFragment -> JSONObject().put("kind", KIND_LIST)
                .put("item", nameOf(args?.getInt("Item")))
                .put("id", args?.getString("Id"))
                .put("class", args?.getString("Class"))

            is ArtistSubFragment -> JSONObject().put("kind", KIND_ARTIST)
                .put("item", nameOf(args?.getInt("Item")))
                .put("id", args?.getString("Id"))

            is SearchFragment -> JSONObject().put("kind", KIND_SEARCH)
                .put("query", fragment.currentQuery)

            is AdapterFragment -> tab(args?.getInt("ID")).apply {
                fragment.currentFolderPath()?.let { put("path", JSONArray(it)) }
            }

            else -> null
        }
        save(fragment.requireContext(), source)
    }

    /** Call when playback starts from a library tab without going through its list. */
    fun rememberTab(context: Context, tabId: Int) = save(context, tab(tabId))

    private fun tab(tabId: Int?) = JSONObject().put("kind", KIND_TAB).put("tab", nameOf(tabId))

    /** Closes the full player and shows the list playback came from, current song centred. */
    fun open(activity: MainActivity) {
        val saved = activity.getSharedPreferences(PREFS, 0).getString(KEY, null)
        val source = try {
            saved?.let { JSONObject(it) }
        } catch (e: Exception) {
            Log.w(TAG, "bad saved source: $saved", e)
            null
        } ?: findPlaylist(activity)?.let { playlist ->
            JSONObject().put("kind", KIND_LIST).put("item", "playlist")
                .put("id", playlist.id?.toString()).put("class", playlist.javaClass.name)
                .also { save(activity, it) }
        }
        activity.playerBottomSheet.close()
        activity.supportFragmentManager
            .popBackStackImmediate(null, FragmentManager.POP_BACK_STACK_INCLUSIVE)
        if (source == null) {
            showAlbumOrSongs(activity)
            return
        }
        val kind = source.optString("kind")
        val item = ids[source.optString("item")]
        when {
            kind == KIND_LIST && item != null ->
                activity.startFragment(GeneralSubFragment()) {
                    putString("Id", source.textOrNull("id"))
                    putInt("Item", item)
                    putString("Class", source.textOrNull("class"))
                    putBoolean(SongAdapter.ARG_SCROLL_TO_PLAYING, true)
                }

            kind == KIND_ARTIST && item != null ->
                activity.startFragment(ArtistSubFragment()) {
                    putString("Id", source.textOrNull("id"))
                    putInt("Item", item)
                    putBoolean(SongAdapter.ARG_SCROLL_TO_PLAYING, true)
                }

            kind == KIND_SEARCH ->
                activity.startFragment(SearchFragment()) {
                    putString("query", source.optString("query"))
                    putBoolean(SongAdapter.ARG_SCROLL_TO_PLAYING, true)
                }

            kind == KIND_TAB ->
                showTab(activity, ids[source.optString("tab")] ?: R.id.songs,
                    source.optJSONArray("path")?.let { path ->
                        List(path.length()) { path.getString(it) }
                    })

            else -> showAlbumOrSongs(activity)
        }
    }

    // Nothing remembered: the player may still hold exactly one of the playlists, for example the
    // song restored after updating from a version that did not remember where it came from.
    private fun findPlaylist(activity: MainActivity): Playlist? {
        val player = activity.getPlayer() ?: return null
        val playing = List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId }.toSet()
        if (playing.isEmpty()) return null
        val playlists = runBlocking {
            withTimeoutOrNull(1000) { activity.reader.playlistListFlow.first() }
        }
        return playlists?.firstOrNull { playlist ->
            playlist.songList.mapTo(HashSet()) { it.mediaId } == playing
        }
    }

    // Still nothing, e.g. playback was started by another app.
    private fun showAlbumOrSongs(activity: MainActivity) {
        val albumId = activity.getPlayer()?.currentMediaItem?.mediaMetadata?.albumId
        if (albumId != null) {
            activity.startFragment(GeneralSubFragment()) {
                putString("Id", albumId.toString())
                putInt("Item", R.id.album)
                putBoolean(SongAdapter.ARG_SCROLL_TO_PLAYING, true)
            }
        } else {
            showTab(activity, R.id.songs, null)
        }
    }

    private fun showTab(activity: MainActivity, tabId: Int, folderPath: List<String>?) {
        activity.supportFragmentManager.fragments.filterIsInstance<ViewPagerFragment>()
            .firstOrNull()?.showTab(tabId)?.showPlayingSong(folderPath)
    }

    // JSONObject.put() drops nulls, and optString() would turn a missing value into "".
    private fun JSONObject.textOrNull(key: String) = if (has(key)) getString(key) else null
}
