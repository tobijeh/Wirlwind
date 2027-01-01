package org.wirl

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import java.io.ByteArrayOutputStream

/**
 * The screenshot Ask Claude sends with an instruction: the one showing in the keyboard's clipboard chip (taken in the last
 * few minutes, newer than the last copy), or a copied image there. Read only when Ask is used, sent only with that request,
 * and never saved. It's scaled down so the long side is at most [MAX_SIDE] pixels, which keeps the text readable and the
 * request small.
 */
object AskScreenshot {
    /** Claude reads images up to about this size without scaling them itself. */
    const val MAX_SIDE = 1568
    private const val JPEG_QUALITY = 85

    class Image(val base64: String, val mediaType: String, val width: Int, val height: Int)

    /** The size to send a [width] × [height] image at: the same, or scaled down so the long side is [max]. */
    fun scaled(width: Int, height: Int, max: Int = MAX_SIDE): Pair<Int, Int> {
        val long = maxOf(width, height)
        if (long <= max || long <= 0) return width to height
        val ratio = max.toDouble() / long
        return maxOf(1, Math.round(width * ratio).toInt()) to maxOf(1, Math.round(height * ratio).toInt())
    }

    /** Loads and shrinks the image at [uri], or null when it can't be read. Runs off the main thread. */
    fun load(context: Context, uri: Uri): Image? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
        val decoded = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null
        val (w, h) = scaled(decoded.width, decoded.height)
        val bitmap = if (w == decoded.width && h == decoded.height) decoded else Bitmap.createScaledBitmap(decoded, w, h, true)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
        Image(Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP), "image/jpeg", bitmap.width, bitmap.height)
    }.getOrNull()
}
