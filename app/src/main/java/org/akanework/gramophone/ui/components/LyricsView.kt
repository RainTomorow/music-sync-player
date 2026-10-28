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

package org.akanework.gramophone.ui.components

import android.content.Context
import android.content.SharedPreferences
import android.util.AttributeSet
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.media3.common.Player
import androidx.preference.PreferenceManager
import org.akanework.gramophone.R
import org.akanework.gramophone.logic.GramophonePlaybackService
import org.akanework.gramophone.logic.utils.SemanticLyrics
import org.akanework.gramophone.ui.MainActivity
import kotlin.math.max

class LyricsView(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs),
    SharedPreferences.OnSharedPreferenceChangeListener {


    private val prefs = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
    private var newView: NewLyricsView? = null
    var defaultTextColor = 0
        private set
    var highlightTextColor = 0
        private set
    var highlightTlTextColor = 0
        private set
    private var lyrics: SemanticLyrics? = null

    init {
        createView()
    }

    private fun createView() {
        removeAllViews()
        val oldPaddingTop = newView?.paddingTop ?: 0
        val oldPaddingBottom = newView?.paddingBottom ?: 0
        val oldPaddingLeft = newView?.paddingLeft ?: 0
        val oldPaddingRight = newView?.paddingRight ?: 0
        newView?.instance?.destroy()
        newView = null
        val cb = object : NewLyricsView.Callbacks, Player.Listener, LifecycleOwner {
            private var waitingForSeek = 0
            private var waitingForSeekPos = 0uL
            override val lifecycle = LifecycleRegistry(this)

            init {
                lifecycle.currentState = Lifecycle.State.CREATED
                (context as MainActivity).controllerViewModel.addRecreationalPlayerListener(
                    lifecycle, this) {}
            }

            // TODO https://github.com/androidx/media/issues/1578
            override fun getCurrentPosition(): ULong =
                if (waitingForSeek > 0) waitingForSeekPos else
                GramophonePlaybackService.instanceForWidgetAndLyricsOnly
                    ?.endedWorkaroundPlayer?.currentPosition?.toULong()
                    ?: (context as MainActivity).getPlayer()?.currentPosition?.toULong() ?: 0uL

            override fun isPlaying() = (context as MainActivity).getPlayer()?.isPlaying == true

            override fun seekTo(position: ULong) {
                // TODO: call handleSeek from onPositionDiscontinuity once there is a synchronized
                //  way of getting position (ie not relying on ExoPlayer and MediaController both
                //  anymore) - we can't call handleSeek a single frame too early or late from
                //  changing getCurrentPosition() or there are visible glitches
                newView?.handleSeek(getCurrentPosition(), position)
                waitingForSeek = max(0, waitingForSeek) + 1
                waitingForSeekPos = position
                (GramophonePlaybackService.instanceForWidgetAndLyricsOnly?.endedWorkaroundPlayer
                    ?: (context as MainActivity).getPlayer())?.seekTo(position.toLong())
            }

            override fun setPlayWhenReady(play: Boolean) {
                (context as MainActivity).getPlayer()?.playWhenReady = play
            }

            override fun speed(): Float {
                return (context as MainActivity).getPlayer()?.playbackParameters?.speed ?: 1f
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: @Player.DiscontinuityReason Int
            ) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                    waitingForSeek--
                }
            }

            override fun destroy() {
                lifecycle.currentState = Lifecycle.State.DESTROYED
            }
        }
        inflate(context, R.layout.lyric_view_v2, this)
        newView = findViewById(R.id.lyric_view)!!
        newView!!.setPadding(oldPaddingLeft, oldPaddingTop, oldPaddingRight, oldPaddingBottom)
        newView!!.instance = cb
        newView!!.updateTextColor(
            defaultTextColor, highlightTextColor, highlightTlTextColor
        )
        newView!!.updateLyrics(lyrics)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        prefs.registerOnSharedPreferenceChangeListener(this)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        prefs.unregisterOnSharedPreferenceChangeListener(this)
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        if (key == "lyric_bold" || key == "lyric_no_animation" ||
            key == "translation_auto_word" || key == "lyric_text_size"
        )
            newView?.onPrefsChanged(key)
    }

    fun updateLyricPositionFromPlaybackPos() {
        newView?.updateLyricPositionFromPlaybackPos()
    }

    fun updateLyrics(parsedLyrics: SemanticLyrics?) {
        lyrics = parsedLyrics
        newView?.updateLyrics(lyrics)
    }

    override fun setPadding(left: Int, top: Int, right: Int, bottom: Int) {
        newView?.setPadding(left, top, right, bottom)
    }

    fun updateTextColor(
        newColor: Int, newHighlightColor: Int, newHighlightTlColor: Int
    ) {
        defaultTextColor = newColor
        highlightTextColor = newHighlightColor
        highlightTlTextColor = newHighlightTlColor
        newView?.updateTextColor(
            defaultTextColor, highlightTextColor, highlightTlTextColor
        )
    }

    fun updateTextColor(newColor: Int) {
        defaultTextColor = newColor
        newView?.updateTextColor(defaultTextColor)
    }

    fun updateHighlightColor(newHighlightColor: Int) {
        highlightTextColor = newHighlightColor
        newView?.updateHighlightColor(highlightTextColor)
    }

    fun updateHighlightTlColor(newHighlightTlColor: Int) {
        highlightTlTextColor = newHighlightTlColor
        newView?.updateHighlightTlColor(highlightTlTextColor)
    }
}
