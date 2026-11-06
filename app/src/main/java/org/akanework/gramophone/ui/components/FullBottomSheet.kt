/*
 *     Copyright (C) 2023 Akane Foundation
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

import android.annotation.SuppressLint
import android.content.Context
import android.content.DialogInterface
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.os.Parcelable
import android.text.format.DateFormat
import android.util.AttributeSet
import android.view.AbsSavedState
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewPropertyAnimator
import android.view.WindowInsets
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.content.res.AppCompatResources
import androidx.appcompat.widget.TooltipCompat
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.edit
import androidx.core.graphics.Insets
import androidx.core.graphics.TypefaceCompat
import androidx.core.os.BundleCompat
import androidx.core.view.HapticFeedbackConstantsCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isInvisible
import androidx.core.widget.NestedScrollView
import androidx.core.widget.addTextChangedListener
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.Log
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import androidx.preference.PreferenceManager
import coil3.dispose
import coil3.request.error
import coil3.size.Scale
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider
import com.google.common.util.concurrent.Futures
import kotlinx.coroutines.cancel
import org.akanework.gramophone.R
import org.akanework.gramophone.logic.GramophonePlaybackService
import org.akanework.gramophone.logic.dpToPx
import org.akanework.gramophone.logic.fadInAnimation
import org.akanework.gramophone.logic.fadOutAnimation
import org.akanework.gramophone.logic.getAudioFormat
import org.akanework.gramophone.logic.getBooleanStrict
import org.akanework.gramophone.plus.CurrentListSheet
import org.akanework.gramophone.plus.LyricsPanel
import org.akanework.gramophone.plus.TagEditorActivity
import org.akanework.gramophone.plus.getLyricsAndSource
import org.akanework.gramophone.logic.getTimer
import org.akanework.gramophone.logic.playOrPause
import org.akanework.gramophone.logic.setTextAnimation
import org.akanework.gramophone.logic.setTimer
import org.akanework.gramophone.logic.startAnimation
import org.akanework.gramophone.logic.utils.AudioFormatDetector
import org.akanework.gramophone.logic.utils.AudioFormatDetector.AudioFormatInfo
import org.akanework.gramophone.logic.utils.AudioFormatDetector.AudioQuality
import org.akanework.gramophone.logic.utils.AudioFormatDetector.SpatialFormat
import org.akanework.gramophone.logic.utils.CalculationUtils
import org.akanework.gramophone.logic.utils.ColorUtils
import org.akanework.gramophone.logic.utils.Flags
import org.akanework.gramophone.ui.MainActivity
import org.akanework.gramophone.ui.fragments.ArtistSubFragment
import org.akanework.gramophone.ui.fragments.DetailDialogFragment
import org.akanework.gramophone.ui.fragments.GeneralSubFragment
import uk.akane.libphonograph.items.albumId
import uk.akane.libphonograph.items.artistId
import java.text.NumberFormat
import java.text.ParseException
import kotlin.math.min

@SuppressLint("NotifyDataSetChanged")
class FullBottomSheet
    (context: Context, attrs: AttributeSet?, defStyleAttr: Int, defStyleRes: Int) :
    ConstraintLayout(context, attrs, defStyleAttr, defStyleRes), Player.Listener {
    constructor(context: Context, attrs: AttributeSet?, defStyleAttr: Int) :
            this(context, attrs, defStyleAttr, 0)

    constructor(context: Context, attrs: AttributeSet?) : this(context, attrs, 0)

    private val activity
        get() = context as MainActivity
    private val instance: MediaBrowser?
        get() = activity.getPlayer()
    var minimize: (() -> Unit)? = null

    private var isUserTracking = false
    private var runnableRunning = false
    private var firstTime = false

    private val prefs = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
    private var currentFormat: AudioFormatDetector.AudioFormats? = null

    companion object {
        const val SLIDER_UPDATE_INTERVAL: Long = 100
        const val LYRIC_FADE_TRANSITION_SEC: Long = 125
        private const val TAG = "FullBottomSheet"
    }

    private val touchListener =
        object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {
                isUserTracking = true
            }

            override fun onStopTrackingTouch(slider: Slider) {
                val mediaId = instance?.currentMediaItem
                if (mediaId != null) {
                    instance?.seekTo((slider.value.toLong()))
                    bottomSheetFullLyricView.updateLyricPositionFromPlaybackPos()
                }
                isUserTracking = false
            }
        }
    private val formatUpdateRunnable = Runnable {
        updateQualityIndicators(AudioFormatDetector.detectAudioFormat(currentFormat))
    }
    var visibilityDueToBottomSheet: Int = GONE
        set(value) {
            if (field != value) {
                field = value
                visibility = value
                if (value == VISIBLE) startPositionUpdates()
            }
        }
    private val bottomSheetFullCover: ImageView
    private val bottomSheetFullTitle: TextView
    private val bottomSheetFullSubtitle: TextView
    private val bottomSheetFullControllerButton: MaterialButton
    private val bottomSheetFullNextButton: MaterialButton
    private val bottomSheetFullPreviousButton: MaterialButton
    private val bottomSheetFullDuration: TextView
    private val bottomSheetFullPosition: TextView
    private var bottomSheetFullQualityDetails: TextView
    private val bottomSheetFullSlideUpButton: MaterialButton
    private val bottomSheetShuffleButton: MaterialButton
    private val bottomSheetLoopButton: MaterialButton
    private val bottomSheetTimerButton: MaterialButton
    private val bottomSheetPlaybackSpeedButton: MaterialButton
    val bottomSheetLyricButton: MaterialButton
    private val bottomSheetPlaylistButton: MaterialButton
    private val bottomSheetFullSlider: Slider
    private val bottomSheetFullCoverFrame: MaterialCardView
    private val lyricsPanel: LyricsPanel
    val bottomSheetFullLyricView: LyricsView
    var lyricsShown = false
        private set
    private var currentListSheet: CurrentListSheet? = null

    init {
        inflate(context, R.layout.full_player, this)
        bottomSheetPlaylistButton = findViewById(R.id.playlist)
        bottomSheetFullCoverFrame = findViewById(R.id.album_cover_frame)
        bottomSheetFullCover = findViewById(R.id.full_sheet_cover)
        bottomSheetFullTitle = findViewById(R.id.full_song_name)
        bottomSheetFullSubtitle = findViewById(R.id.full_song_artist)
        bottomSheetFullPreviousButton = findViewById(R.id.sheet_previous_song)
        bottomSheetFullControllerButton = findViewById(R.id.sheet_mid_button)
        bottomSheetFullNextButton = findViewById(R.id.sheet_next_song)
        bottomSheetFullPosition = findViewById(R.id.position)
        bottomSheetFullDuration = findViewById(R.id.duration)
        bottomSheetFullSlider = findViewById(R.id.slider_vert)
        bottomSheetFullSlideUpButton = findViewById(R.id.slide_down)
        bottomSheetShuffleButton = findViewById(R.id.sheet_random)
        bottomSheetLoopButton = findViewById(R.id.sheet_loop)
        bottomSheetTimerButton = findViewById(R.id.timer)
        bottomSheetPlaybackSpeedButton = findViewById(R.id.playback_speed)
        bottomSheetLyricButton = findViewById(R.id.lyrics)
        bottomSheetFullQualityDetails = findViewById(R.id.quality_details)
        lyricsPanel = findViewById(R.id.lyrics_panel)
        bottomSheetFullLyricView = lyricsPanel.lyricsView
        // Former Player UI settings, now fixed: square cover, bold centred title, quality badge.
        bottomSheetFullCoverFrame.radius = 0f
        bottomSheetFullTitle.typeface = TypefaceCompat.create(context, null, 600, false)
        bottomSheetFullTitle.gravity = Gravity.CENTER
        bottomSheetFullSubtitle.gravity = Gravity.CENTER
        activity.controllerViewModel.customCommandListeners.addCallback(activity.lifecycle) { _, command, _ ->
            when (command.customAction) {
                GramophonePlaybackService.SERVICE_TIMER_CHANGED -> updateTimer()

                GramophonePlaybackService.SERVICE_GET_LYRICS -> {
                    val (parsedLyrics, fromFile) = instance?.getLyricsAndSource() ?: (null to false)
                    lyricsPanel.updateLyrics(parsedLyrics, fromFile)
                }

                GramophonePlaybackService.SERVICE_GET_AUDIO_FORMAT -> {
                    val format = instance?.getAudioFormat()
                    this.currentFormat = format
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
                        !handler.hasCallbacks(formatUpdateRunnable)
                    ) {
                        // TODO: is 300ms long enough wait for stuff like bitrate? 100ms isn't.
                        handler.postDelayed(formatUpdateRunnable, 300)
                    }
                }

                else -> {
                    return@addCallback Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
                }
            }
            return@addCallback Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        bottomSheetFullCover.setOnLongClickListener {
            instance?.currentMediaItem?.mediaId?.let { TagEditorActivity.open(context, it) }
            true
        }

        bottomSheetFullCover.setOnClickListener {
            activity.startFragment(DetailDialogFragment()) {
                putString("Id", instance?.currentMediaItem?.mediaId)
            }
        }

        bottomSheetFullTitle.setOnClickListener {
            minimize?.invoke()
            activity.startFragment(GeneralSubFragment()) {
                putString("Id", instance?.currentMediaItem?.mediaMetadata?.albumId?.toString())
                putInt("Item", R.id.album)
            }
        }

        if (Flags.FORMAT_INFO_DIALOG) {
            bottomSheetFullQualityDetails.setOnClickListener {
                MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.audio_signal_chain)
                    .setMessage(
                        currentFormat?.prettyToString(context)
                            ?: context.getString(R.string.audio_not_initialized)
                    )
                    .setPositiveButton(android.R.string.ok) { _, _ -> }
                    .show()
            }
        }

        bottomSheetFullSubtitle.setOnClickListener {
            minimize?.invoke()
            activity.startFragment(ArtistSubFragment()) {
                putString("Id", instance?.currentMediaItem?.mediaMetadata?.artistId?.toString())
                putInt("Item", R.id.artist)
            }
        }

        bottomSheetTimerButton.setOnClickListener {
            ViewCompat.performHapticFeedback(it, HapticFeedbackConstantsCompat.CONTEXT_CLICK)
            val t = instance?.getTimer()
            val currentText = if (t?.first != null) context.getString(R.string.timer_expiry,
                DateFormat.getTimeFormat(context).format(System.currentTimeMillis() + t.first!!)
            ) else if (t?.second == true) context.getString(R.string.timer_expiry_end_of_this_song)
            else null
            if (currentText != null) {
                val dialog = MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.timer)
                    .setView(R.layout.dialog_sleep_timer_active)
                    .setNeutralButton(R.string.unset)  { _, _ ->
                        instance?.setTimer(0, false)
                    }
                    .setPositiveButton(android.R.string.ok) { _, _ -> }
                    .show()
                dialog.findViewById<TextView>(R.id.textView)!!.text = currentText
                dialog.findViewById<CheckBox>(R.id.checkBox)!!.let {
                    if (t!!.first == null) {
                        it.visibility = GONE
                    } else {
                        it.isChecked = t.second
                        it.setOnCheckedChangeListener { _, value ->
                            val newTime = instance?.getTimer()
                            instance?.setTimer(newTime?.first ?: 0, value)
                        }
                    }
                }
            } else {
                val dialog = MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.timer)
                    .setView(R.layout.dialog_sleep_timer)
                    .setNegativeButton(android.R.string.cancel) { _, _ -> }
                    .show()
                val lv = dialog.findViewById<ListView>(R.id.listView)!!
                val checkbox = dialog.findViewById<CheckBox>(R.id.checkBox)!!
                checkbox.isChecked = prefs.getBooleanStrict("lastTimerEos", false)
                val minutes = listOf(0, 1, 3, 5, 10, 15, 20, 30, 45, 60, 90)
                val items = minutes.map {
                    if (it > 0)
                        context.resources.getQuantityString(
                            R.plurals.minutes, it,
                            it
                        )
                    else
                        context.resources.getString(R.string.timer_end_of_this_song)
                } + context.resources.getString(R.string.other)
                lv.adapter = ArrayAdapter(
                    context, android.R.layout.simple_list_item_1,
                    items
                )
                lv.onItemClickListener = AdapterView.OnItemClickListener { _, _, position, _ ->
                    dialog.dismiss()
                    if (position == minutes.size) {
                        lateinit var et: EditText
                        lateinit var cb: CheckBox
                        // TODO find out why wrapped context does not work
                        val dialog2 = MaterialAlertDialogBuilder(context)
                            .setTitle(R.string.timer)
                            .setView(R.layout.dialog_sleep_timer_custom)
                            .setPositiveButton(android.R.string.ok) { _, _ ->
                                try {
                                    instance?.setTimer((NumberFormat.getInstance().parse(
                                        et.editableText.toString())!!.toFloat() * 60f *
                                            1000f).toInt(), cb.isChecked)
                                } catch (_: ParseException) {
                                    // race condition with button enable
                                }
                            }
                            .setNegativeButton(android.R.string.cancel) { _, _ -> }
                            .show()
                        val b = dialog2.getButton(DialogInterface.BUTTON_POSITIVE)
                        b.isEnabled = false
                        et = dialog2.findViewById(R.id.editText)!!
                        et.addTextChangedListener {
                            b.isEnabled = try {
                                NumberFormat.getInstance().parse(it.toString())!!.toFloat()
                                true
                            } catch (_: ParseException) {
                                false
                            }
                        }
                        cb = dialog2.findViewById(R.id.checkBox)!!
                        cb.isChecked = checkbox.isChecked
                    } else {
                        val duration = minutes[position] * 60 * 1000
                        val eos = duration == 0 || checkbox.isChecked
                        instance?.setTimer(duration, eos)
                    }
                }
            }
        }

        bottomSheetLoopButton.setOnClickListener {
            ViewCompat.performHapticFeedback(it, HapticFeedbackConstantsCompat.CONTEXT_CLICK)
            instance?.repeatMode = when (instance?.repeatMode) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                Player.REPEAT_MODE_ONE -> Player.REPEAT_MODE_OFF
                else -> throw IllegalStateException()
            }
        }

        bottomSheetPlaybackSpeedButton.setOnClickListener {
            ViewCompat.performHapticFeedback(it, HapticFeedbackConstantsCompat.CONTEXT_CLICK)
            if (instance != null)
                showPlaybackSpeedDialog()
        }

        bottomSheetPlaylistButton.setOnClickListener {
            ViewCompat.performHapticFeedback(it, HapticFeedbackConstantsCompat.CONTEXT_CLICK)
            if (instance != null)
                currentListSheet = CurrentListSheet(context, activity).also { it.show() }
        }
        bottomSheetFullControllerButton.setOnClickListener {
            ViewCompat.performHapticFeedback(it, HapticFeedbackConstantsCompat.CONTEXT_CLICK)
            instance?.playOrPause()
        }
        bottomSheetFullPreviousButton.setOnClickListener {
            ViewCompat.performHapticFeedback(it, HapticFeedbackConstantsCompat.CONTEXT_CLICK)
            instance?.seekToPrevious()
        }
        bottomSheetFullPreviousButton.setOnLongClickListener {
            ViewCompat.performHapticFeedback(it, HapticFeedbackConstantsCompat.LONG_PRESS)
            instance?.seekBack()
            true
        }
        bottomSheetFullNextButton.setOnClickListener {
            ViewCompat.performHapticFeedback(it, HapticFeedbackConstantsCompat.CONTEXT_CLICK)
            instance?.seekToNext()
        }
        bottomSheetFullNextButton.setOnLongClickListener {
            ViewCompat.performHapticFeedback(it, HapticFeedbackConstantsCompat.LONG_PRESS)
            instance?.seekForward()
            true
        }
        bottomSheetShuffleButton.addOnCheckedChangeListener { _, isChecked ->
            instance?.shuffleModeEnabled = isChecked
        }

        bottomSheetFullSlider.addOnChangeListener { _, value, isUser ->
            if (isUser) {
                val dest = instance?.mediaMetadata?.durationMs
                if (dest != null) {
                    bottomSheetFullPosition.text =
                        CalculationUtils.convertDurationToTimeStamp((value).toLong())
                }
            }
        }

        bottomSheetFullSlider.addOnSliderTouchListener(touchListener)

        bottomSheetFullSlideUpButton.setOnClickListener {
            ViewCompat.performHapticFeedback(it, HapticFeedbackConstantsCompat.CONTEXT_CLICK)
            minimize?.invoke()
        }

        bottomSheetLyricButton.setOnClickListener {
            ViewCompat.performHapticFeedback(it, HapticFeedbackConstantsCompat.CONTEXT_CLICK)
            setLyricsShown(!lyricsShown)
        }
        lyricsPanel.onClose = { setLyricsShown(false) }
        lyricsPanel.onEdit = {
            instance?.currentMediaItem?.mediaId?.let { TagEditorActivity.open(context, it) }
        }

        bottomSheetShuffleButton.setOnClickListener {
            ViewCompat.performHapticFeedback(it, HapticFeedbackConstantsCompat.CONTEXT_CLICK)
        }

        val colorSecondaryContainer =
            MaterialColors.getColor(
                context,
                com.google.android.material.R.attr.colorSecondaryContainer,
                -1
            )
        val colorSurface = MaterialColors.getColor(
            context,
            com.google.android.material.R.attr.colorSurface,
            -1
        )
        val backgroundProcessedColor = ColorUtils.getColor(
            colorSurface,
            ColorUtils.ColorType.COLOR_BACKGROUND_ELEVATED,
            context
        )
        val colorContrastFainted = ColorUtils.getColor(
            colorSecondaryContainer,
            ColorUtils.ColorType.COLOR_CONTRAST_FAINTED,
            context
        )
        setBackgroundColor(backgroundProcessedColor)
        bottomSheetFullSlider.trackInactiveTintList = ColorStateList.valueOf(colorContrastFainted)

        activity.controllerViewModel.addRecreationalPlayerListener(activity.lifecycle, this) {
            firstTime = true
            updateTimer()
            onRepeatModeChanged(instance?.repeatMode ?: Player.REPEAT_MODE_OFF)
            onShuffleModeEnabledChanged(instance?.shuffleModeEnabled == true)
            onPlaybackStateChanged(instance?.playbackState ?: Player.STATE_IDLE)
            onMediaItemTransition(
                instance?.currentMediaItem,
                Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED
            )
            firstTime = false
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val colorPrimary =
            MaterialColors.getColor(
                context,
                androidx.appcompat.R.attr.colorPrimary,
                -1
            )
        val colorSurface = MaterialColors.getColor(
            context,
            com.google.android.material.R.attr.colorSurface,
            -1
        )
        val backgroundProcessedColor = ColorUtils.getColor(
            colorSurface,
            ColorUtils.ColorType.COLOR_BACKGROUND_ELEVATED,
            context
        )
        val colorOnSurface = MaterialColors.getColor(
            context,
            com.google.android.material.R.attr.colorOnSurface,
            -1
        )
        bottomSheetFullLyricView.updateTextColor(
            androidx.core.graphics.ColorUtils.setAlphaComponent(
                colorOnSurface, LyricsPanel.INACTIVE_ALPHA
            ),
            colorOnSurface,
            androidx.core.graphics.ColorUtils.setAlphaComponent(
                colorOnSurface, LyricsPanel.TRANSLATION_ALPHA
            ),
        )
        lyricsPanel.setBackdropColor(backgroundProcessedColor)
        lyricsPanel.setToolbarColor(colorOnSurface)
    }

    override fun onSaveInstanceState(): Parcelable {
        return Bundle().apply {
            putParcelable("Super", super.onSaveInstanceState())
            putBoolean("Lyrics", lyricsShown)
        }
    }

    override fun onRestoreInstanceState(state: Parcelable?) {
        state as Bundle?
        if (state != null) {
            setLyricsShown(state.getBoolean("Lyrics"), animate = false)
            super.onRestoreInstanceState(BundleCompat.getParcelable(state, "Super", AbsSavedState::class.java))
        } else {
            super.onRestoreInstanceState(null)
        }
    }

    /** Lyrics replace the cover and the buttons above it; the rest of the player stays usable. */
    fun setLyricsShown(shown: Boolean, animate: Boolean = true) {
        bottomSheetLyricButton.isChecked = shown
        if (shown == lyricsShown) return
        lyricsShown = shown
        val covered = listOf(
            bottomSheetFullCoverFrame, bottomSheetFullSlideUpButton,
            bottomSheetTimerButton, bottomSheetPlaybackSpeedButton
        )
        if (!animate) {
            lyricsPanel.visibility = if (shown) VISIBLE else GONE
            covered.forEach { it.visibility = if (shown) INVISIBLE else VISIBLE }
        } else if (shown) {
            lyricsPanel.fadInAnimation(LYRIC_FADE_TRANSITION_SEC)
            covered.forEach { it.fadOutAnimation(LYRIC_FADE_TRANSITION_SEC, INVISIBLE) }
        } else {
            lyricsPanel.fadOutAnimation(LYRIC_FADE_TRANSITION_SEC)
            covered.forEach { it.fadInAnimation(LYRIC_FADE_TRANSITION_SEC) }
        }
    }

    private fun updateTimer() {
        val t = instance?.getTimer()
        bottomSheetTimerButton.isChecked = t?.first != null || t?.second == true
        TooltipCompat.setTooltipText(
            bottomSheetTimerButton,
            if (t?.first != null) context.getString(
                if (t.second) R.string.timer_expiry_eos else R.string.timer_expiry,
                DateFormat.getTimeFormat(context).format(System.currentTimeMillis() + t.first!!)
            ) else if (t?.second == true) context.getString(R.string.timer_expiry_end_of_this_song)
            else context.getString(R.string.timer)
        )
    }

    private fun showPlaybackSpeedDialog() {
        val initialPlaybackParameters = instance!!.playbackParameters
        val wantsToBeLocked = prefs.getBoolean("playback_tempo_pitch_locked", true)
        val isLocked =
            initialPlaybackParameters.pitch == initialPlaybackParameters.speed && wantsToBeLocked

        val tempoSlider = Slider(context).apply {
            valueFrom = 0.25f
            valueTo = 4.0f
            stepSize = 0.01f
            value = initialPlaybackParameters.speed.coerceIn(0.25f, 4.0f)
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).also { layoutParams = it }
        }

        val tempoText = TextView(context).apply {
            text = context.getString(
                R.string.tempo_pitch_value,
                context.getString(R.string.tempo),
                tempoSlider.value
            )
            gravity = Gravity.CENTER
            textSize = 16f
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).also { layoutParams = it }
        }

        val pitchSlider = Slider(context).apply {
            valueFrom = 0.25f
            valueTo = 4.0f
            stepSize = 0.01f
            value = initialPlaybackParameters.pitch.coerceIn(0.25f, 4.0f)
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).also { layoutParams = it }
        }

        val pitchText = TextView(context).apply {
            text = context.getString(
                R.string.tempo_pitch_value,
                context.getString(R.string.pitch),
                pitchSlider.value
            )
            gravity = Gravity.CENTER
            textSize = 16f
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).also { layoutParams = it }
        }

        val lockCheckbox = MaterialCheckBox(context).apply {
            text = context.getString(R.string.lock_tempo_pitch)
            isChecked = isLocked
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).also { layoutParams = it }
        }

        pitchSlider.isEnabled = !isLocked
        pitchText.isEnabled = !isLocked

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                48.dpToPx(context), 16.dpToPx(context),
                48.dpToPx(context), 0
            )
            addView(tempoText)
            addView(tempoSlider)
            addView(pitchText)
            addView(pitchSlider)
            addView(lockCheckbox)
        }

        tempoSlider.addOnChangeListener { _, value, fromUser ->
            tempoText.text = context.getString(
                R.string.tempo_pitch_value,
                context.getString(R.string.tempo),
                value
            )
            if (fromUser) {
                if (lockCheckbox.isChecked) {
                    pitchSlider.value = value
                }
                instance?.playbackParameters =
                    PlaybackParameters(tempoSlider.value, pitchSlider.value)
            }
        }

        pitchSlider.addOnChangeListener { _, value, fromUser ->
            pitchText.text = context.getString(
                R.string.tempo_pitch_value,
                context.getString(R.string.pitch),
                value
            )
            if (fromUser) {
                instance?.playbackParameters =
                    PlaybackParameters(tempoSlider.value, pitchSlider.value)
            }
        }

        lockCheckbox.setOnCheckedChangeListener { _, isChecked ->
            pitchSlider.isEnabled = !isChecked
            pitchText.isEnabled = !isChecked
            if (isChecked) {
                pitchSlider.value = tempoSlider.value
                instance?.playbackParameters =
                    PlaybackParameters(tempoSlider.value, pitchSlider.value)
            }
        }

        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.playback_speed)
            .setView(NestedScrollView(context).apply { addView(container) })
            .setPositiveButton(android.R.string.ok) { _, _ ->
                prefs.edit {
                    putBoolean("playback_tempo_pitch_locked", lockCheckbox.isChecked)
                }
            }
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                instance?.playbackParameters = initialPlaybackParameters
                if (wantsToBeLocked != isLocked) { // if external app changed speed/pitch.
                    prefs.edit {
                        putBoolean("playback_tempo_pitch_locked", false)
                    }
                }
            }
            .setNeutralButton(R.string.reset) { _, _ ->
                prefs.edit {
                    putBoolean("playback_tempo_pitch_locked", true)
                }
                instance?.playbackParameters = PlaybackParameters(1f, 1f)
            }
            .show()
    }

    fun onStart() {
        startPositionUpdates()
    }

    fun onStop() {
        currentListSheet?.dismiss()
        runnableRunning = false
    }

    private fun startPositionUpdates() {
        val viewHandler = handler ?: return // not attached yet
        if (!runnableRunning && instance?.isPlaying == true) {
            runnableRunning = true
            viewHandler.postDelayed(positionRunnable, SLIDER_UPDATE_INTERVAL)
        }
    }

    override fun dispatchApplyWindowInsets(platformInsets: WindowInsets): WindowInsets {
        val insets = WindowInsetsCompat.toWindowInsetsCompat(platformInsets)
        val myInsets = insets.getInsets(
            WindowInsetsCompat.Type.systemBars()
                    or WindowInsetsCompat.Type.displayCutout()
        )
        setPadding(myInsets.left, myInsets.top, myInsets.right, myInsets.bottom)
        return WindowInsetsCompat.Builder(insets)
            .setInsets(
                WindowInsetsCompat.Type.systemBars()
                        or WindowInsetsCompat.Type.displayCutout(), Insets.NONE
            )
            .setInsetsIgnoringVisibility(
                WindowInsetsCompat.Type.systemBars()
                        or WindowInsetsCompat.Type.displayCutout(), Insets.NONE
            )
            .build()
            .toWindowInsets()!!
    }

    private fun updateQualityIndicators(info: AudioFormatInfo?) {
        val oldInfo =
            (bottomSheetFullQualityDetails.getTag(R.id.quality_details) as AudioFormatInfo?)
        if (oldInfo == info) return
        (bottomSheetFullQualityDetails.getTag(R.id.fade_in_animation) as ViewPropertyAnimator?)?.cancel()
        (bottomSheetFullQualityDetails.getTag(R.id.fade_out_animation) as ViewPropertyAnimator?)?.cancel()
        if (info == null && bottomSheetFullQualityDetails.isInvisible) return
        if (oldInfo != null)
            applyQualityInfo(oldInfo)
        bottomSheetFullQualityDetails.setTag(R.id.quality_details, info)
        bottomSheetFullQualityDetails.fadOutAnimation(300) {
            if (info == null)
                return@fadOutAnimation
            applyQualityInfo(info)
            bottomSheetFullQualityDetails.fadInAnimation(300)
        }
    }

    private fun applyQualityInfo(info: AudioFormatInfo) {
        val icon = when (info.spatialFormat) {
            SpatialFormat.SURROUND_5_0,
            SpatialFormat.SURROUND_5_1,
            SpatialFormat.SURROUND_6_1,
            SpatialFormat.SURROUND_7_1 -> R.drawable.ic_surround_sound

            SpatialFormat.DOLBY_AC3,
            SpatialFormat.DOLBY_EAC3,
            SpatialFormat.DOLBY_EAC3_JOC,
            SpatialFormat.DOLBY_AC4,
            SpatialFormat.DOLBY_TRUEHD -> R.drawable.ic_dolby

            SpatialFormat.DTS,
            SpatialFormat.DTS_EXPRESS,
            SpatialFormat.DTS_HD,
            SpatialFormat.DTS_UHD -> R.drawable.ic_dts

            else -> when (info.quality) {
                AudioQuality.HIRES -> R.drawable.ic_high_res
                AudioQuality.HD -> R.drawable.ic_hd
                AudioQuality.CD -> R.drawable.ic_cd
                AudioQuality.HQ -> R.drawable.ic_hq
                AudioQuality.LOSSY -> R.drawable.ic_lossy
                else -> null
            }
        }

        val drawable = icon?.let { iconRes ->
            AppCompatResources.getDrawable(context, iconRes)?.apply {
                setBounds(0, 0, 18.dpToPx(context), 18.dpToPx(context))
            }
        }
        bottomSheetFullQualityDetails.setCompoundDrawablesRelative(drawable, null, null, null)

        bottomSheetFullQualityDetails.text = buildString {
            var hadFirst = false
            info.bitDepth?.let {
                hadFirst = true
                append("${it}bit")
            }
            if (info.sampleRate != null) {
                if (hadFirst)
                    append(" / ")
                else
                    hadFirst = true
                append("${info.sampleRate / 1000f}kHz")
            }
            if (info.sourceChannels != null) {
                if (hadFirst)
                    append(" / ")
                else
                    hadFirst = true
                append("${info.sourceChannels}ch")
            }
            info.bitrate?.let {
                if (hadFirst)
                    append(" / ")
                append("${it / 1000}kbps")
            }
        }
    }

    @SuppressLint("NotifyDataSetChanged")
    override fun onMediaItemTransition(
        mediaItem: MediaItem?,
        reason: Int
    ) {
        if (instance?.mediaItemCount != 0) {
            bottomSheetFullCover.dispose()
            bottomSheetFullCover.loadNoPlaceholder(mediaItem?.mediaMetadata?.artworkUri) {
                scale(Scale.FILL)
                error(R.drawable.ic_default_cover)
            }
            lyricsPanel.setCover(mediaItem?.mediaMetadata?.artworkUri)
            bottomSheetFullTitle.setTextAnimation(
                mediaItem?.mediaMetadata?.title ?: "",
                skipAnimation = firstTime
            )
            bottomSheetFullSubtitle.setTextAnimation(
                mediaItem?.mediaMetadata?.artist ?: context.getString(R.string.unknown_artist),
                skipAnimation = firstTime
            )
            updateDuration()
        } else {
            bottomSheetFullCover.dispose()
        }
    }

    private fun updateDuration() {
        val duration = instance?.contentDuration?.let { if (it == C.TIME_UNSET) null else it }
            ?: instance?.currentMediaItem?.mediaMetadata?.durationMs
        if (duration != null && duration.toFloat().coerceAtLeast(1f) != bottomSheetFullSlider.valueTo) {
            bottomSheetFullDuration.setTextAnimation(
                CalculationUtils.convertDurationToTimeStamp(duration)
            )
            val position =
                CalculationUtils.convertDurationToTimeStamp(instance?.currentPosition ?: 0)
            if (!isUserTracking) {
                bottomSheetFullSlider.valueTo = duration.toFloat().coerceAtLeast(1f)
                bottomSheetFullSlider.value =
                    min(instance?.currentPosition?.toFloat() ?: 0f, bottomSheetFullSlider.valueTo)
                bottomSheetFullPosition.text = position
            }
            bottomSheetFullLyricView.updateLyricPositionFromPlaybackPos()
        }
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int
    ) {
        positionRunnable.run()
    }

    override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
        bottomSheetShuffleButton.isChecked = shuffleModeEnabled
    }

    override fun onRepeatModeChanged(repeatMode: Int) {
        when (repeatMode) {
            Player.REPEAT_MODE_ALL -> {
                bottomSheetLoopButton.isChecked = true
                bottomSheetLoopButton.icon =
                    AppCompatResources.getDrawable(context, R.drawable.ic_repeat)
            }

            Player.REPEAT_MODE_ONE -> {
                bottomSheetLoopButton.isChecked = true
                bottomSheetLoopButton.icon =
                    AppCompatResources.getDrawable(context, R.drawable.ic_repeat_one)
            }

            Player.REPEAT_MODE_OFF -> {
                bottomSheetLoopButton.isChecked = false
                bottomSheetLoopButton.icon =
                    AppCompatResources.getDrawable(context, R.drawable.ic_repeat)
            }
        }
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        onPlaybackStateChanged(instance?.playbackState ?: Player.STATE_IDLE)
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (instance?.isPlaying == true) {
            if (bottomSheetFullControllerButton.getTag(R.id.play_next) as Int? != 1) {
                bottomSheetFullControllerButton.icon =
                    AppCompatResources.getDrawable(
                        context,
                        R.drawable.play_anim
                    )
                bottomSheetFullControllerButton.background =
                    AppCompatResources.getDrawable(context, R.drawable.bg_play_anim)
                bottomSheetFullControllerButton.icon.startAnimation()
                bottomSheetFullControllerButton.background.startAnimation()
                bottomSheetFullControllerButton.setTag(R.id.play_next, 1)
            }
            startPositionUpdates()
        } else if (playbackState != Player.STATE_BUFFERING) {
            if (bottomSheetFullControllerButton.getTag(R.id.play_next) as Int? != 2) {
                bottomSheetFullControllerButton.icon =
                    AppCompatResources.getDrawable(
                        context,
                        R.drawable.pause_anim
                    )
                bottomSheetFullControllerButton.background =
                    AppCompatResources.getDrawable(context, R.drawable.bg_pause_anim)
                bottomSheetFullControllerButton.icon.startAnimation()
                bottomSheetFullControllerButton.background.startAnimation()
                bottomSheetFullControllerButton.setTag(R.id.play_next, 2)
            }
        }
    }

    // https://developer.android.com/media/implement/surfaces/pause-and-resume-media-playback-with-spacebar
    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        //androidx.media3.common.util.Log.e("hi","$keyCode") TODO this method is no-op, but why?
        return when (keyCode) {
            KeyEvent.KEYCODE_SPACE -> {
                instance?.playOrPause(); true
            }

            KeyEvent.KEYCODE_DPAD_LEFT -> {
                instance?.seekToPrevious(); true
            }

            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                instance?.seekToNext(); true
            }

            else -> super.onKeyUp(keyCode, event)
        }
    }

    private val positionRunnable = object : Runnable {
        override fun run() {
            updateDuration() // TODO: figure out which callback this can be put in.
            val position =
                CalculationUtils.convertDurationToTimeStamp(instance?.currentPosition ?: 0)
            if (!isUserTracking) {
                bottomSheetFullSlider.value =
                    min(instance?.currentPosition?.toFloat() ?: 0f, bottomSheetFullSlider.valueTo)
                bottomSheetFullPosition.text = position
            }
            bottomSheetFullLyricView.updateLyricPositionFromPlaybackPos()
            // Only tick while the full player is on screen; the collapsed sheet has no position.
            if (instance?.isPlaying == true && runnableRunning && isShown) {
                handler.postDelayed(this, SLIDER_UPDATE_INTERVAL)
            } else {
                runnableRunning = false
            }
        }
    }

}
