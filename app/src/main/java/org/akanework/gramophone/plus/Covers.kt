package org.akanework.gramophone.plus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.musicsync.autotag.imageInfo
import com.musicsync.tagio.Picture
import java.io.ByteArrayOutputStream
import java.io.IOException

object Covers {
    private const val MAX_BYTES = 4 shl 20
    private const val MAX_SIDE = 2000

    /**
     * A picked image as an embeddable cover: JPEG/PNG of sane size are kept byte for byte;
     * anything else (WebP, HEIC, huge photos) is re-encoded as JPEG.
     */
    fun fromUri(context: Context, uri: Uri): Picture {
        val data = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IOException("cannot open $uri")
        val info = imageInfo(data)
        if (info != null && data.size <= MAX_BYTES && maxOf(info.width, info.height) <= MAX_SIDE) {
            return Picture(data, info.mime)
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        if (bounds.outWidth <= 0) throw IOException("unsupported image format")
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE / 2) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw IOException("unsupported image format")
        val scale = MAX_SIDE.toFloat() / maxOf(bitmap.width, bitmap.height)
        val sized = if (scale < 1f) Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt(), (bitmap.height * scale).toInt(), true) else bitmap
        val out = ByteArrayOutputStream()
        sized.compress(Bitmap.CompressFormat.JPEG, 92, out)
        return Picture(out.toByteArray(), "image/jpeg")
    }
}
