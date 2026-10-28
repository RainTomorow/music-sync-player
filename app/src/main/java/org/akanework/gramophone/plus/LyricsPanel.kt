package org.akanework.gramophone.plus

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.TextView
import androidx.core.content.edit
import androidx.core.graphics.ColorUtils
import androidx.core.os.BundleCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.preference.PreferenceManager
import coil3.dispose
import com.google.android.material.button.MaterialButton
import org.akanework.gramophone.R
import org.akanework.gramophone.logic.GramophonePlaybackService
import org.akanework.gramophone.logic.dpToPx
import org.akanework.gramophone.logic.getIntStrict
import org.akanework.gramophone.logic.utils.SemanticLyrics
import org.akanework.gramophone.ui.components.LyricsView
import org.akanework.gramophone.ui.components.loadNoPlaceholder

/**
 * Musicolet-style lyrics: shown in place of the cover while the controls stay visible, over a
 * blurred, dimmed copy of the cover, with a toolbar for the source, tag editor, text size and close.
 */
class LyricsPanel(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
    companion object {
        /** Default of "lyric_text_size"; keep in sync with settings_lyric.xml and NewLyricsView. */
        const val DEFAULT_TEXT_SIZE = 20
        /** Alpha of colorOnSurface for synced lines that aren't playing; playing ones get full. */
        const val INACTIVE_ALPHA = 115
        const val TRANSLATION_ALPHA = 200
        private val TEXT_SIZES = listOf(
            16 to R.string.fork_lyrics_size_small,
            DEFAULT_TEXT_SIZE to R.string.fork_lyrics_size_medium,
            24 to R.string.fork_lyrics_size_large,
            30 to R.string.fork_lyrics_size_huge,
        )
    }

    private val prefs = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
    private val backdrop: ImageView
    private val scrim = ScrimDrawable()
    private val source: TextView
    private val buttons: List<MaterialButton>
    val lyricsView: LyricsView
    var onEdit: (() -> Unit)? = null
    var onClose: (() -> Unit)? = null

    init {
        inflate(context, R.layout.fork_lyrics_panel, this)
        // Taps on empty space must not reach the hidden cover underneath.
        isClickable = true
        backdrop = findViewById(R.id.lyrics_backdrop)
        findViewById<View>(R.id.lyrics_scrim).background = scrim
        source = findViewById(R.id.lyrics_source)
        source.setText(R.string.dialog_lyrics)
        lyricsView = findViewById(R.id.lyric_frame)
        val edit = findViewById<MaterialButton>(R.id.lyrics_edit)
        val textSize = findViewById<MaterialButton>(R.id.lyrics_text_size)
        val close = findViewById<MaterialButton>(R.id.lyrics_close)
        buttons = listOf(edit, textSize, close)
        edit.setOnClickListener { onEdit?.invoke() }
        textSize.setOnClickListener { showTextSizeMenu(it) }
        close.setOnClickListener { onClose?.invoke() }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val radius = 24f.dpToPx(context)
            backdrop.setRenderEffect(
                RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP)
            )
        }
    }

    fun updateLyrics(lyrics: SemanticLyrics?, fromFile: Boolean) {
        lyricsView.updateLyrics(lyrics)
        source.text = if (lyrics == null) context.getString(R.string.dialog_lyrics) else {
            val where = context.getString(
                if (fromFile) R.string.fork_lyrics_file else R.string.fork_lyrics_embedded
            )
            if (lyrics is SemanticLyrics.SyncedLyrics)
                context.getString(R.string.fork_lyrics_synced, where) else where
        }
    }

    /**
     * Decoded tiny on purpose: the blur hides detail anyway, and before Android 12 (no RenderEffect)
     * upscaling a 24 px bitmap is the blur.
     */
    fun setCover(uri: Uri?) {
        backdrop.dispose()
        backdrop.loadNoPlaceholder(uri) {
            size(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) 128 else 24)
        }
    }

    fun setBackdropColor(color: Int) {
        scrim.color = color
    }

    fun setToolbarColor(color: Int) {
        val tint = ColorStateList.valueOf(color)
        buttons.forEach { it.iconTint = tint }
        source.setTextColor(ColorUtils.setAlphaComponent(color, 190))
    }

    private fun showTextSizeMenu(anchor: View) {
        PopupMenu(context, anchor).apply {
            TEXT_SIZES.forEachIndexed { i, (size, title) -> menu.add(0, size, i, title) }
            menu.setGroupCheckable(0, true, true)
            menu.findItem(prefs.getIntStrict("lyric_text_size", DEFAULT_TEXT_SIZE))?.isChecked = true
            setOnMenuItemClickListener {
                prefs.edit { putInt("lyric_text_size", it.itemId) }
                true
            }
            show()
        }
    }
}

/** The player background over the blurred cover: see-through in the middle, solid at the bottom. */
private class ScrimDrawable : Drawable() {
    private val paint = Paint()
    var color = Color.TRANSPARENT
        set(value) {
            if (field != value) {
                field = value
                updateShader()
                invalidateSelf()
            }
        }

    override fun onBoundsChange(bounds: Rect) = updateShader()

    private fun updateShader() {
        if (bounds.isEmpty) return
        paint.shader = LinearGradient(
            0f, bounds.top.toFloat(), 0f, bounds.bottom.toFloat(),
            intArrayOf(withAlpha(0.85f), withAlpha(0.6f), withAlpha(0.6f), color),
            floatArrayOf(0f, 0.3f, 0.75f, 1f), Shader.TileMode.CLAMP
        )
    }

    private fun withAlpha(fraction: Float) =
        ColorUtils.setAlphaComponent(color, (Color.alpha(color) * fraction).toInt())

    override fun draw(canvas: Canvas) = canvas.drawRect(bounds, paint)

    override fun setAlpha(alpha: Int) {}

    override fun setColorFilter(colorFilter: ColorFilter?) {}

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** Fades the lyrics out at the top and bottom edges instead of cutting lines in half. */
class LyricsFadeLayout(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
    private val topFade = 20f.dpToPx(context)
    private val bottomFade = 64f.dpToPx(context)
    private val paint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT) }
    private var topShader: Shader? = null
    private var bottomShader: Shader? = null

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        topShader = LinearGradient(
            0f, 0f, 0f, topFade, Color.BLACK, Color.TRANSPARENT, Shader.TileMode.CLAMP
        )
        bottomShader = LinearGradient(
            0f, h - bottomFade, 0f, h.toFloat(), Color.TRANSPARENT, Color.BLACK,
            Shader.TileMode.CLAMP
        )
    }

    override fun dispatchDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val save = canvas.saveLayer(0f, 0f, w, h, null)
        super.dispatchDraw(canvas)
        paint.shader = topShader
        canvas.drawRect(0f, 0f, w, topFade, paint)
        paint.shader = bottomShader
        canvas.drawRect(0f, h - bottomFade, w, h, paint)
        canvas.restoreToCount(save)
    }
}

/** Like getLyrics(), plus whether they came from a sidecar file rather than the tags. */
fun MediaController.getLyricsAndSource(): Pair<SemanticLyrics?, Boolean> =
    sendCustomCommand(
        SessionCommand(GramophonePlaybackService.SERVICE_GET_LYRICS, Bundle.EMPTY),
        Bundle.EMPTY
    ).get().extras.let {
        BundleCompat.getParcelable(it, "lyrics", SemanticLyrics::class.java) to
                it.getBoolean("lyrics_from_file")
    }
