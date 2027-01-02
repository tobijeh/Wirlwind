package org.wirl

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * One thing on the Wirl keyboard's clipboard page: copied text, a copied image (saved as a file in Wirl's own storage),
 * or a screenshot (read from the phone's photos, never copied unless it's pinned).
 */
data class ClipEntry(
    val id: String,
    val kind: Kind,
    /** The copied text, for [Kind.TEXT]. */
    val text: String? = null,
    /** Where the image is: a file in Wirl's storage for [Kind.IMAGE], the picture's content address for [Kind.SCREENSHOT] and [Kind.PHOTO]. */
    val image: String? = null,
    /** The image's type, such as image/png. */
    val mime: String? = null,
    /** When it was copied or taken (ms). */
    val at: Long,
    val pinned: Boolean = false,
) {
    enum class Kind { TEXT, IMAGE, SCREENSHOT, PHOTO }
}

/**
 * The clipboard history's rules: newest first, the same text copied again moves to the top, and only the last
 * [MAX_RECENT] unpinned copies are kept, with the latest [MAX_SCREENSHOTS] screenshots. Pinned items stay until
 * unpinned. Nothing here leaves the phone.
 */
object ClipHistory {
    const val MAX_RECENT = 10
    const val MAX_PINNED = 30

    /** How many of the latest screenshots the page shows. */
    const val MAX_SCREENSHOTS = 3

    /** How far back the page looks for screenshots, so the photo search stays small. */
    const val SCREENSHOT_WINDOW_MS = 7 * 24 * 60 * 60 * 1000L

    /** Longest text kept, so a huge copy can't bloat storage. */
    const val MAX_TEXT = 20_000

    /** [list] with [entry] added at the top. Copying the same text again (or the same image) moves it up instead. */
    fun add(list: List<ClipEntry>, entry: ClipEntry, now: Long): List<ClipEntry> {
        if (entry.kind == ClipEntry.Kind.TEXT && entry.text.isNullOrBlank()) return prune(list, now)
        val same = list.firstOrNull { it.sameContent(entry) }
        val added = if (same != null) listOf(same.copy(at = entry.at)) else listOf(entry.copy(text = entry.text?.take(MAX_TEXT)))
        return prune(added + list.filterNot { it.sameContent(entry) }, now)
    }

    /** Drops what's too old or over the limits. */
    fun prune(list: List<ClipEntry>, now: Long): List<ClipEntry> {
        val pinned = list.filter { it.pinned }.take(MAX_PINNED)
        val recent = list.filter { !it.pinned }.sortedByDescending { it.at }.take(MAX_RECENT)
        return (recent + pinned).sortedByDescending { it.at }
    }

    fun setPinned(list: List<ClipEntry>, id: String, pinned: Boolean, now: Long): List<ClipEntry> =
        list.map { if (it.id == id) it.copy(pinned = pinned, at = if (pinned) it.at else now) else it }

    fun remove(list: List<ClipEntry>, id: String): List<ClipEntry> = list.filterNot { it.id == id }

    /**
     * What the page shows: recent items (the last copies and the latest [screenshots], newest first, minus [hidden]
     * screenshots) and pinned items.
     */
    fun page(list: List<ClipEntry>, screenshots: List<ClipEntry>, hidden: Set<String>, now: Long): Page {
        val kept = prune(list, now)
        val pinnedImages = kept.mapNotNull { it.image }.toSet()
        val shots = screenshots.filter { it.id !in hidden && it.image !in pinnedImages }.sortedByDescending { it.at }.take(MAX_SCREENSHOTS)
        val recent = (kept.filter { !it.pinned } + shots).sortedByDescending { it.at }
        return Page(recent, kept.filter { it.pinned })
    }

    data class Page(val recent: List<ClipEntry>, val pinned: List<ClipEntry>) {
        val isEmpty get() = recent.isEmpty() && pinned.isEmpty()
    }

    /** A card's text: the copy with runs of blank lines squeezed, shortened for the card. */
    fun preview(text: String, max: Int = 160): String {
        val squeezed = text.trim().replace(Regex("\\n\\s*\\n+"), "\n")
        return if (squeezed.length > max) squeezed.take(max - 1).trimEnd() + "…" else squeezed
    }

    private fun ClipEntry.sameContent(other: ClipEntry): Boolean = when {
        kind == ClipEntry.Kind.TEXT && other.kind == ClipEntry.Kind.TEXT -> text?.trim() == other.text?.trim()
        image != null && image == other.image -> true
        else -> false
    }

    fun toJson(list: List<ClipEntry>): String = JSONArray().apply {
        list.forEach { e ->
            put(
                JSONObject().apply {
                    put("id", e.id)
                    put("kind", e.kind.name)
                    e.text?.let { put("text", it) }
                    e.image?.let { put("image", it) }
                    e.mime?.let { put("mime", it) }
                    put("at", e.at)
                    put("pinned", e.pinned)
                },
            )
        }
    }.toString()

    fun fromJson(json: String?): List<ClipEntry> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(json)
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                val kind = ClipEntry.Kind.entries.firstOrNull { it.name == o.optString("kind") } ?: return@mapNotNull null
                ClipEntry(
                    id = o.optString("id").ifEmpty { return@mapNotNull null },
                    kind = kind,
                    text = o.optString("text").takeIf { o.has("text") },
                    image = o.optString("image").takeIf { o.has("image") },
                    mime = o.optString("mime").takeIf { o.has("mime") },
                    at = o.optLong("at"),
                    pinned = o.optBoolean("pinned"),
                )
            }
        }.getOrDefault(emptyList())
    }
}

/**
 * Where the history is kept: Wirl's private storage on the phone (backups are off), with copied images as files in
 * `files/clips`. Files no longer in the history are deleted.
 */
class ClipStore(private val context: Context) {
    private val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    val imageDir get() = java.io.File(context.filesDir, "clips").apply { mkdirs() }

    fun load(now: Long = System.currentTimeMillis()): List<ClipEntry> = ClipHistory.prune(ClipHistory.fromJson(prefs.getString(KEY_ITEMS, null)), now)

    fun save(list: List<ClipEntry>) {
        prefs.edit().putString(KEY_ITEMS, ClipHistory.toJson(list)).apply()
        val kept = list.mapNotNull { it.image }.toSet()
        imageDir.listFiles()?.forEach { if (it.absolutePath !in kept) it.delete() }
    }

    /** Screenshots the user removed from the page, so they don't come back. */
    var hiddenScreenshots: Set<String>
        get() = prefs.getStringSet(KEY_HIDDEN, emptySet()).orEmpty()
        set(value) = prefs.edit().putStringSet(KEY_HIDDEN, value.toList().takeLast(100).toSet()).apply()

    /** The copy time of the last clip taken into the history, so the same copy isn't added twice. */
    var lastCopyAt: Long
        get() = prefs.getLong(KEY_LAST, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST, value).apply()

    fun clear() {
        prefs.edit().clear().apply()
        imageDir.listFiles()?.forEach { it.delete() }
    }

    companion object {
        const val FILE = "wirl_clipboard"
        private const val KEY_ITEMS = "items"
        private const val KEY_HIDDEN = "hidden_screenshots"
        private const val KEY_LAST = "last_copy_at"
    }
}

/**
 * Recent screenshots for the clipboard page, read from the phone's photos with the user's permission. Only the
 * Screenshots folder is read, and nothing is copied until it's pasted or pinned.
 */
object ClipScreenshots {
    val PERMISSION: String =
        if (android.os.Build.VERSION.SDK_INT >= 33) android.Manifest.permission.READ_MEDIA_IMAGES else android.Manifest.permission.READ_EXTERNAL_STORAGE

    fun allowed(context: Context): Boolean {
        if (androidx.core.content.ContextCompat.checkSelfPermission(context, PERMISSION) == android.content.pm.PackageManager.PERMISSION_GRANTED) return true
        // Android 14's "selected photos" access still shows the screenshots the user picked.
        return android.os.Build.VERSION.SDK_INT >= 34 &&
            androidx.core.content.ContextCompat.checkSelfPermission(context, "android.permission.READ_MEDIA_VISUAL_USER_SELECTED") ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    /** Whether a photo's folder is a screenshots folder ("Pictures/Screenshots/", "DCIM/Screenshots/"…). */
    fun isScreenshotFolder(folder: String?): Boolean = folder?.contains("screenshot", ignoreCase = true) == true

    /** Whether a photo's folder is the camera's ("DCIM/Camera/"), not a screenshots folder. */
    fun isCameraFolder(folder: String?): Boolean =
        folder?.contains("camera", ignoreCase = true) == true && !isScreenshotFolder(folder)

    /**
     * Screenshots (or, with [photos], camera photos, for Ask's photo button) taken since [since] (ms), newest first, at most
     * [limit]. Empty without permission.
     */
    fun recent(context: Context, since: Long, limit: Int = 12, photos: Boolean = false): List<ClipEntry> {
        if (!allowed(context)) return emptyList()
        val images = android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        @Suppress("DEPRECATION")
        val folderColumn = if (android.os.Build.VERSION.SDK_INT >= 29) android.provider.MediaStore.MediaColumns.RELATIVE_PATH else android.provider.MediaStore.MediaColumns.DATA
        val projection = arrayOf(
            android.provider.MediaStore.MediaColumns._ID,
            android.provider.MediaStore.MediaColumns.DATE_ADDED,
            android.provider.MediaStore.MediaColumns.MIME_TYPE,
            folderColumn,
        )
        val out = mutableListOf<ClipEntry>()
        runCatching {
            context.contentResolver.query(
                images,
                projection,
                "${android.provider.MediaStore.MediaColumns.DATE_ADDED} >= ?",
                arrayOf((since / 1000).toString()),
                "${android.provider.MediaStore.MediaColumns.DATE_ADDED} DESC",
            )?.use { c ->
                while (c.moveToNext() && out.size < limit) {
                    val folder = c.getString(3)
                    if (if (photos) !isCameraFolder(folder) else !isScreenshotFolder(folder)) continue
                    val id = c.getLong(0)
                    out += ClipEntry(
                        id = if (photos) "photo:$id" else "shot:$id",
                        kind = if (photos) ClipEntry.Kind.PHOTO else ClipEntry.Kind.SCREENSHOT,
                        image = android.content.ContentUris.withAppendedId(images, id).toString(),
                        mime = c.getString(2) ?: "image/png",
                        at = c.getLong(1) * 1000,
                    )
                }
            }
        }
        return out
    }
}
