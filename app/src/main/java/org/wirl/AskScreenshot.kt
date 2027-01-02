package org.wirl

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import java.io.ByteArrayOutputStream

/**
 * An image Ask Claude sends with an instruction: a screenshot or copied image from the clipboard ([AskContext]), or the
 * photo given with Ask's photo button. Read only
 * when Ask is used, sent only with that request, and never saved. It's scaled down so the long side is at most [MAX_SIDE] pixels, which keeps the text readable and the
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

/**
 * What Ask Claude may refer to besides the text box: everything on the keyboard's clipboard page, the copies (recent and
 * pinned) and the screenshots and copied images. It goes with every Ask as reference, newest first; the prompt tells Claude
 * to use it only when the instruction mentions it ("the screenshot", "what I copied"). To keep Ask quick, pictures go only
 * from the last [IMAGE_WINDOW_MS], at most [MAX_IMAGES], and copied text at most [MAX_TEXT] characters in all. Clips marked
 * sensitive and copies made in password fields are never on the clipboard page, so they're never sent. Pure logic, so it's
 * tested without a phone.
 */
object AskContext {
    const val IMAGE_WINDOW_MS = 24 * 60 * 60 * 1000L
    const val MAX_IMAGES = 3
    const val MAX_TEXT = 8000

    data class Picked(val texts: List<ClipEntry>, val images: List<ClipEntry>)

    fun pick(page: ClipHistory.Page, now: Long): Picked {
        val all = (page.recent + page.pinned).distinctBy { it.id }.sortedByDescending { it.at }
        val texts = mutableListOf<ClipEntry>()
        var room = MAX_TEXT
        for (entry in all) {
            val text = entry.text?.takeIf { entry.kind == ClipEntry.Kind.TEXT && it.isNotBlank() } ?: continue
            if (text.length > room) continue
            texts += entry
            room -= text.length
        }
        val images = all
            .filter { (it.kind == ClipEntry.Kind.IMAGE || it.kind == ClipEntry.Kind.SCREENSHOT) && it.image != null && now - it.at in 0..IMAGE_WINDOW_MS }
            .take(MAX_IMAGES)
        return Picked(texts, images)
    }

    /** Photos taken in the last [SUGGEST_MS] are offered on the strip for one-tap attaching. */
    const val SUGGEST_MS = 5 * 60 * 1000L

    /** The photo to suggest: the newest of [photos] from the last [SUGGEST_MS] taken after [seenAt] (the newest already attached, used or removed). */
    fun suggestion(photos: List<ClipEntry>, seenAt: Long, now: Long): ClipEntry? =
        photos.filter { now - it.at in 0..SUGGEST_MS && it.at > seenAt }.maxByOrNull { it.at }

    /** How long ago [at] was, for Claude: "just now", "5 minutes ago", "3 hours ago", "2 days ago". */
    fun age(at: Long, now: Long): String {
        val minutes = ((now - at).coerceAtLeast(0) / 60_000).toInt()
        return when {
            minutes < 1 -> "just now"
            minutes < 60 -> if (minutes == 1) "1 minute ago" else "$minutes minutes ago"
            minutes < 48 * 60 -> (minutes / 60).let { if (it == 1) "1 hour ago" else "$it hours ago" }
            else -> "${minutes / (24 * 60)} days ago"
        }
    }
}
