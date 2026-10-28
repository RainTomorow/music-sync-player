/*
 *     Copyright (C) 2025 nift4
 *
 *     Gramophone is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     Gramophone is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package uk.akane.libphonograph.reader

import android.content.Context
import android.provider.MediaStore
import androidx.media3.common.MediaItem
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted.Companion.Eagerly
import kotlinx.coroutines.flow.SharingStarted.Companion.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import org.akanework.gramophone.logic.emitOrDie
import org.akanework.gramophone.logic.hasAudioPermission
import org.akanework.gramophone.logic.utils.flows.Invalidation
import org.akanework.gramophone.logic.utils.flows.PauseManagingSharedFlow.Companion.sharePauseableIn
import org.akanework.gramophone.logic.utils.flows.conflateAndBlockWhenPaused
import org.akanework.gramophone.logic.utils.flows.provideReplayCacheInvalidationManager
import org.akanework.gramophone.logic.utils.flows.repeatUntilDoneWhenUnpaused
import org.akanework.gramophone.logic.utils.flows.requireReplayCacheInvalidationManager
import uk.akane.libphonograph.items.Album
import uk.akane.libphonograph.items.Artist
import uk.akane.libphonograph.items.Date
import uk.akane.libphonograph.items.FileNode
import uk.akane.libphonograph.items.Genre

/**
 * SimpleReader reimplementation using flows with focus on efficiency.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FlowReader(
    context: Context,
    minSongLengthSecondsFlow: SharedFlow<Long>,
    blackListSetFlow: SharedFlow<Set<String>>,
    whiteListSetFlow: SharedFlow<Set<String>>,
) {
    // IMPORTANT: Do not use distinctUntilChanged() or StateFlow here because equals() on thousands
    // of MediaItems is very, very expensive!
    private var awaitingRefresh = false
    var hadFirstRefresh = false
        private set
    private val scope = CoroutineScope(Dispatchers.IO + CoroutineName("FlowReader"))
    private val finishRefreshTrigger = MutableSharedFlow<Unit>(replay = 0)
    private val manualRefreshTrigger = MutableSharedFlow<Unit>(replay = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST)

    init {
        manualRefreshTrigger.emitOrDie(Unit)
    }

    // Gramophone+: no ContentObservers. The library is read when the app opens and when the app
    // changes something itself (refresh()), never because MediaStore changed in the background.
    private val rawPlaylistVersionFlow = flowOf(0L)
    private val mediaVersionFlow = flowOf(0L)

    private suspend fun maybeDoRead(
        context: Context,
        minSongLengthSeconds: Long,
        blackListSet: Set<String>,
        whiteListSet: Set<String>,
    ) =
        // TODO repeatUntilDoneWhenUnpaused makes no sense with non-cancelable
        //  function, make it cancelable
        try {
            if (context.hasAudioPermission())
                Reader.readFromMediaStore(
                    context,
                    minSongLengthSeconds,
                    blackListSet,
                    whiteListSet,
                    false
                )
            else ReaderResult.emptyReaderResult()
        } catch (e: IllegalArgumentException) {
            // MediaStore.getExternalVolumeNames().contains("external_primary") can return
            // true but this exception might still be thrown. There's no API returning the
            // exact state that MediaProvider uses, so any checking is prone to races. This
            // case is one where try-catch works the best.
            if (e.message == "Volume external_primary not found")
                ReaderResult.emptyReaderResult()
            else
                throw e
        }

    // These expensive Reader calls are only done if we have someone (UI) observing the result AND
    // something changed. The PauseableFlows mechanism allows us to skip any unnecessary work.
    private val rawPlaylistFlow = rawPlaylistVersionFlow
        .onEach { requireReplayCacheInvalidationManager().invalidate() }
        .conflateAndBlockWhenPaused()
        .flatMapLatest {
            manualRefreshTrigger.mapLatest { _ ->
                try {
                    if (context.hasAudioPermission())
                        Reader.fetchPlaylists(context).first
                    else emptyList()
                } catch (e: IllegalArgumentException) {
                    // MediaStore.getExternalVolumeNames().contains("external_primary") can return
                    // true but this exception might still be thrown. There's no API returning the
                    // exact state that MediaProvider uses, so any checking is prone to races. This
                    // case is one where try-catch works the best.
                    if (e.message == "Volume external_primary not found")
                        emptyList()
                    else
                        throw e
                }
            }
        }
        .provideReplayCacheInvalidationManager(copyDownstream = Invalidation.Optional)
        // Eagerly: re-subscribing must not re-read an unchanged library.
        .sharePauseableIn(scope, Eagerly, WhileSubscribed(2000), replay = 1)
    private val readerFlow: Flow<ReaderResult> =
                minSongLengthSecondsFlow.distinctUntilChanged()
                    .flatMapLatest { minSongLengthSeconds ->
                        blackListSetFlow.distinctUntilChanged()
                            .flatMapLatest { blackListSet ->
                                whiteListSetFlow.distinctUntilChanged()
                                    .flatMapLatest { whiteListSet ->
                                        mediaVersionFlow
                                            .onEach { requireReplayCacheInvalidationManager().invalidate() }
                                            .conflateAndBlockWhenPaused()
                                            .flatMapLatest {
                                                // manual refresh may for whatever reason
                                                // run in background, but all others
                                                // shouldn't trigger background runs
                                                manualRefreshTrigger.mapLatest { _ ->
                                                    repeatUntilDoneWhenUnpaused {
                                                        maybeDoRead(
                                                            context,
                                                            minSongLengthSeconds,
                                                            blackListSet,
                                                            whiteListSet,
                                                        )
                                                    }
                                                }
                                            }
                                    }
                            }
                    }
            .onEach {
                finishRefreshTrigger.emit(Unit)
                awaitingRefresh = true
            }
            .provideReplayCacheInvalidationManager(copyDownstream = Invalidation.Optional)
            .sharePauseableIn(scope, Eagerly, WhileSubscribed(2000), replay = 1)
    val idMapFlow: Flow<Map<Long, MediaItem>> = readerFlow.map { it.idMap!! }
    val pathMapFlow = readerFlow.map { it.pathMap!! }
    val songListFlow: Flow<List<MediaItem>> = readerFlow.map { it.songList }
    private val mappedPlaylistsFlow =
        pathMapFlow.combine(rawPlaylistFlow) { pathMap, rawPlaylists ->
            rawPlaylists.mapNotNull { it.toPlaylist(pathMap) }
        }
    val albumListFlow: Flow<List<Album>> = readerFlow.map { it.albumList!! }
    val albumArtistListFlow: Flow<List<Artist>> = readerFlow.map { it.albumArtistList!! }
    val artistListFlow: Flow<List<Artist>> = readerFlow.map { it.artistList!! }
    val genreListFlow: Flow<List<Genre>> = readerFlow.map { it.genreList!! }
    val dateListFlow: Flow<List<Date>> = readerFlow.map { it.dateList!! }
    val playlistListFlow = mappedPlaylistsFlow
    val folderStructureFlow: Flow<FileNode> = readerFlow.map { it.folderStructure!! }
    val shallowFolderFlow: Flow<FileNode> = readerFlow.map { it.shallowFolder!! }
    val foldersFlow: Flow<Set<String>> = readerFlow.map { it.folders!! }
    val foldersForWhitelistFlow: Flow<Set<String>> = readerFlow.map { it.foldersForWhitelist!! }

    /**
     * If the library hasn't been loaded yet, forces a load of the library. Otherwise forces a
     * manual refresh of the library. Suspends until new data is available.
     */
    suspend fun refresh() {
        hadFirstRefresh = true
        coroutineScope {
            if (!awaitingRefresh) {
                // The playlist flow uses pull principle, and causes readerFlow to refresh, so
                // getting a value here means all data is up to date
                playlistListFlow.first()
                return@coroutineScope
            }
            val waiter = launch {
                finishRefreshTrigger.first()
            }
            manualRefreshTrigger.emit(Unit)
            waiter.join()
        }
    }
}