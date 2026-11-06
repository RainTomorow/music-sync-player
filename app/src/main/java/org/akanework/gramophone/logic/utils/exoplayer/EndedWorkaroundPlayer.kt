/*
 *     Copyright (C) 2024 nift4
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

package org.akanework.gramophone.logic.utils.exoplayer

import android.content.Context
import android.os.Bundle
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.Log
import androidx.media3.exoplayer.ExoPlayer
import android.content.SharedPreferences
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.akanework.gramophone.BuildConfig
import org.akanework.gramophone.logic.utils.CircularShuffleOrder
import org.akanework.gramophone.logic.utils.SemanticLyrics
import org.json.JSONObject
import org.akanework.gramophone.logic.getBooleanStrict
import uk.akane.libphonograph.items.EXTRA_HD_ARTWORK_URI
import uk.akane.libphonograph.items.hdArtworkUri
import java.util.Objects


/**
 * If player in STATE_ENDED is resumed, state will be STATE_READY, on play button press it will
 * update to STATE_ENDED and only then media3 will wrap around playlist for us. This is a workaround
 * to restore STATE_ENDED as well and fake it for media3 until it indeed wraps around playlist.
 */
class EndedWorkaroundPlayer(
    val context: Context,
    private val prefs: SharedPreferences,
    exoPlayer: ExoPlayer,
    private val getLyric: () -> SemanticLyrics?,
) : ForwardingSimpleBasePlayer(exoPlayer),
    Player.Listener {

    companion object {
        private const val TAG = "EndedWorkaroundPlayer"

    }

    private val remoteDeviceInfo = DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).build()

    init {
        player.addListener(this)
    }

    val exoPlayer
        get() = player as ExoPlayer

    var nextShuffleOrder: CircularShuffleOrder.Persistent? = null
    private var isEnded = false
        set(value) {
            if (BuildConfig.DEBUG) {
                Log.d(TAG, "isEnded set to $value (was $field)")
            }
            field = value
        }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int
    ) {
        if (reason == DISCONTINUITY_REASON_SEEK) {
            isEnded = false
        }
        super.onPositionDiscontinuity(oldPosition, newPosition, reason)
    }

    fun updateLyricNow() {
        if (context.packageName == "com.tencent.qqmusic") {
            invalidateState()
        }
    }

    override fun getState(): State {
        var superState = super.state
        if (superState.currentMetadata.artworkUri != null &&
            superState.currentMetadata.hdArtworkUri != null
        ) {
            superState = superState.buildUpon()
                .setPlaylist(
                    superState.timeline, superState.currentTracks,
                    superState.currentMetadata.buildUpon()
                        .setArtworkUri(superState.currentMetadata.hdArtworkUri)
                        .setExtras(Bundle(superState.currentMetadata.extras!!).apply {
                            remove(EXTRA_HD_ARTWORK_URI)
                        })
                        .build()
                )
                .build()
        }
        if (context.packageName == "com.tencent.qqmusic") {
            // Oplus uses package name whitelist for their lockscreen lyric feature
            // (don't use BuildConfig in order to allow late patching of package name, after build)
            val lyric = getLyric()
            if (lyric != null && lyric is SemanticLyrics.SyncedLyrics) {
                superState = superState.buildUpon()
                    .setPlaylist(
                        superState.timeline, superState.currentTracks,
                        superState.currentMetadata.buildUpon()
                            .setExtras((superState.currentMetadata.extras?.let { Bundle(it) }
                                ?: Bundle()).apply {
                                putString("lyricInfo", JSONObject().apply {
                                    put("songName", superState.currentMetadata.title)
                                    put("artist", superState.currentMetadata.artist)
                                    // Put lyric hash code into songId as well to be able to reset
                                    // lyrics if they load late or get changed.
                                    put(
                                        "songId", superState.playlist.getOrNull(
                                            superState.currentMediaItemIndex
                                        )?.mediaItem?.mediaId
                                            .toString() + Objects.toIdentityString(lyric)
                                    )
                                    // This can parse some odd Netease-specific JSON list or normal
                                    // LRC without bells and whistles (fwiw, the Netease format is
                                    // not even better than plain LRC), no word sync as of right now
                                    put(
                                        "lyric", lyric.text.joinToString(
                                            "\n"
                                        ) {
                                            val s = it.start.toLong() / 1000
                                            "[%02d:%02d.%02d]".format(
                                                s / 60, s % 60,
                                                (it.start.toLong() % 1000) / 10
                                            ) + it.text
                                        })
                                }.toString())
                            }).build()
                    ).build()
            }
        }
        if (isEnded) {
            if (superState.playerError != null) {
                isEnded = false
                return superState
            }
            return superState.buildUpon().setPlaybackState(STATE_ENDED).setIsLoading(false).build()
        }
        if (player.currentTimeline.isEmpty) {
            return superState.buildUpon().setDeviceInfo(remoteDeviceInfo).build()
        }
        return superState
    }


    /**
     * Variant of [Player.setMediaItems] that also restores the rest of the playback state.
     */
    fun setMediaItems(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
        ended: Boolean,
        repeatMode: Int?,
        shuffleModeEnabled: Boolean?,
        newShuffleOrder: CircularShuffleOrder.Persistent?,
        playbackParameters: PlaybackParameters?,
    ) {
        if (nextShuffleOrder != null)
            throw IllegalStateException("shuffleFactory was found orphaned")
        if (repeatMode != null) super.handleSetRepeatMode(repeatMode)
        if (shuffleModeEnabled != null) super.handleSetShuffleModeEnabled(shuffleModeEnabled)
        if (playbackParameters != null) super.handleSetPlaybackParameters(playbackParameters)
        nextShuffleOrder = newShuffleOrder
        super.handleSetMediaItems(mediaItems, startIndex, startPositionMs)
        if (nextShuffleOrder != null)
            throw IllegalStateException("shuffleFactory was not consumed during set")
        isEnded = ended
    }

    /**
     * Variant [setMediaItems]. Load media items into the player without interrupting playback, if possible.
     *
     * This function can be used to in place of [Player.setMediaItems]
     */
    fun setMediaItemsSeamlessly(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long?,
        ended: Boolean,
        repeatMode: Int?,
        shuffleModeEnabled: Boolean?,
        newShuffleOrder: CircularShuffleOrder.Persistent?,
        playbackParameters: PlaybackParameters?,
    ) {
        if (startIndex == C.INDEX_UNSET)
            throw IllegalArgumentException("Can't seamlessly set playlist with default position")
        if (nextShuffleOrder != null)
            throw IllegalStateException("shuffleFactory was found orphaned")
        if (currentMediaItem?.mediaId == mediaItems[startIndex].mediaId) {
            val index = currentMediaItemIndex
            val count = mediaItemCount
            val isLast = count - index == 1
            val savedShuffleOrder = if (count == mediaItems.size) (exoPlayer.shuffleOrder as
                    CircularShuffleOrder).lastSeed?.let { CircularShuffleOrder.Persistent(it) } else null
            if (repeatMode != null) super.handleSetRepeatMode(repeatMode)
            if (shuffleModeEnabled != null) super.handleSetShuffleModeEnabled(shuffleModeEnabled)
            if (playbackParameters != null) super.handleSetPlaybackParameters(playbackParameters)
            if (index == 0)
                super.handleAddMediaItems(0, mediaItems.subList(0, startIndex))
            else
                super.handleReplaceMediaItems(
                    0, index,
                    mediaItems.subList(0, startIndex)
                )
            super.handleReplaceMediaItems(
                startIndex, startIndex + 1,
                listOf(mediaItems[startIndex])
            )
            if (isLast) {
                if (mediaItems.size > startIndex + 1) {
                    nextShuffleOrder = newShuffleOrder // savedShuffleOrder is null due to grow
                    super.handleAddMediaItems(
                        Int.MAX_VALUE, mediaItems
                            .subList(startIndex + 1, mediaItems.size)
                    )
                }
            } else
                super.handleReplaceMediaItems(
                    startIndex + 1, Int.MAX_VALUE,
                    if (mediaItems.size > startIndex + 1) mediaItems.subList(
                        startIndex + 1, mediaItems.size
                    ) else emptyList()
                )
            if (!isLast || mediaItems.size <= startIndex + 1) {
                (newShuffleOrder ?: savedShuffleOrder)?.let {
                    exoPlayer.shuffleOrder = it.create(startIndex,
                        exoPlayer.mediaItemCount, this)
                }
            }
        } else {
            setMediaItems(
                mediaItems, startIndex, startPositionMs ?: C.TIME_UNSET, ended, repeatMode,
                shuffleModeEnabled, newShuffleOrder, playbackParameters
            )
        }
    }

    override fun handleSetMediaItems(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long
    ): ListenableFuture<*> {
        setMediaItems(
            mediaItems, startIndex, startPositionMs, false, null, null,
            null, null
        )
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(
        mediaItemIndex: Int,
        positionMs: Long,
        seekCommand: Int
    ): ListenableFuture<*> {
        val alwaysSkipPrevious = prefs.getBooleanStrict("always_skip_previous", false)
        if (seekCommand == Player.COMMAND_SEEK_TO_PREVIOUS && alwaysSkipPrevious) {
            player.seekToPreviousMediaItem()
            return Futures.immediateVoidFuture()
        }
        return super.handleSeek(mediaItemIndex, positionMs, seekCommand)
    }
}
