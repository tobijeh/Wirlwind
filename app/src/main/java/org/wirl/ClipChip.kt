package org.wirl

/**
 * The Wirl keyboard's clipboard chip, like Gboard's: something copied in the last [RECENT_MS] shows in the strip, and a
 * tap pastes it (text is typed at the cursor; an image is handed to the app, so screenshots paste too). It goes once
 * it's been pasted, or when it's too old. Nothing from the clipboard leaves the phone or goes to Diagnostics.
 */
object ClipChip {
    /** How long after copying the chip stays, as on Gboard. */
    const val RECENT_MS = 5 * 60 * 1000L

    /** Longest preview of copied text. */
    const val MAX_CHARS = 30

    /** Whether to show a clip copied at [copiedAt] (ms), now [now], unless it was already pasted ([pastedAt]). */
    fun shows(now: Long, copiedAt: Long, pastedAt: Long?): Boolean =
        copiedAt > 0 && now - copiedAt in 0..RECENT_MS && copiedAt != pastedAt

    /**
     * The chip's words: the first line of [text], shortened; dots for something marked sensitive (a copied password);
     * "Image" for an image.
     */
    fun label(text: String?, image: Boolean, sensitive: Boolean, imageLabel: String = "Image"): String? = when {
        sensitive -> "••••••"
        image -> imageLabel
        text.isNullOrBlank() -> null
        else -> text.trim().lineSequence().first().trim().let { if (it.length > MAX_CHARS) it.take(MAX_CHARS - 1).trimEnd() + "…" else it }
    }
}
