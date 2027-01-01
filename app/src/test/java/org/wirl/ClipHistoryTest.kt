package org.wirl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ClipHistoryTest {
    private fun text(id: String, text: String, at: Long, pinned: Boolean = false) = ClipEntry(id, ClipEntry.Kind.TEXT, text = text, at = at, pinned = pinned)

    @Test fun newestFirstAndCopyingAgainMovesUp() {
        var list = emptyList<ClipEntry>()
        list = ClipHistory.add(list, text("a", "hello", 1_000), 1_000)
        list = ClipHistory.add(list, text("b", "world", 2_000), 2_000)
        assertEquals(listOf("world", "hello"), list.map { it.text })
        list = ClipHistory.add(list, text("c", "  hello ", 3_000), 3_000)
        assertEquals(listOf("hello", "world"), list.map { it.text?.trim() })
        assertEquals("the same copy isn't listed twice", 2, list.size)
        assertEquals("it keeps its first id", "a", list.first().id)
    }

    @Test fun onlyTheLastTenCopiesStayPinnedOnesToo() {
        val list = (0 until 15).map { text("$it", "copy $it", it.toLong()) } + text("pin", "pinned", 0, pinned = true)
        val kept = ClipHistory.prune(list, Long.MAX_VALUE)
        assertEquals(ClipHistory.MAX_RECENT + 1, kept.size)
        assertTrue("old copies don't expire by time", kept.any { it.id == "14" })
        assertTrue(kept.any { it.id == "pin" })
        assertFalse(kept.any { it.id == "0" })
    }

    @Test fun blankCopiesAreIgnoredAndLongOnesShortened() {
        assertTrue(ClipHistory.add(emptyList(), text("a", "   ", 1), 1).isEmpty())
        val long = ClipHistory.add(emptyList(), text("a", "x".repeat(ClipHistory.MAX_TEXT + 50), 1), 1)
        assertEquals(ClipHistory.MAX_TEXT, long.single().text!!.length)
    }

    @Test fun atMostTenRecentItems() {
        var list = emptyList<ClipEntry>()
        repeat(40) { list = ClipHistory.add(list, text("$it", "copy $it", it.toLong()), 100) }
        assertEquals(ClipHistory.MAX_RECENT, list.size)
        assertEquals("copy 39", list.first().text)
    }

    @Test fun pinUnpinAndDelete() {
        var list = listOf(text("a", "one", 10), text("b", "two", 20))
        list = ClipHistory.setPinned(list, "a", true, 30)
        assertTrue(list.first { it.id == "a" }.pinned)
        list = ClipHistory.setPinned(list, "a", false, 30)
        assertFalse(list.first { it.id == "a" }.pinned)
        assertEquals("unpinning starts its hour again", 30, list.first { it.id == "a" }.at)
        assertEquals(listOf("b"), ClipHistory.remove(list, "a").map { it.id })
    }

    @Test fun thePageMixesScreenshotsIntoRecentAndKeepsPinnedApart() {
        val now = 1_000_000L
        val history = listOf(text("t", "copied", now - 1_000), text("p", "pinned", 0, pinned = true))
        val shots = (1..6).map { ClipEntry("shot:$it", ClipEntry.Kind.SCREENSHOT, image = "content://media/$it", at = now - 500 * it) }
        val page = ClipHistory.page(history, shots, hidden = setOf("shot:2"), now = now)
        assertEquals("the latest three screenshots, minus the hidden one, mixed in by time", listOf("shot:1", "t", "shot:3", "shot:4"), page.recent.map { it.id })
        assertEquals(listOf("p"), page.pinned.map { it.id })
        assertFalse(page.isEmpty)
        assertTrue(ClipHistory.page(emptyList(), emptyList(), emptySet(), now).isEmpty)
    }

    @Test fun cardPreviewSqueezesBlankLinesAndShortens() {
        assertEquals("a\nb", ClipHistory.preview("  a\n\n\n b ".replace(" b", "b")))
        assertTrue(ClipHistory.preview("y".repeat(500)).endsWith("…"))
    }

    @Test fun savedAndReadBack() {
        val list = listOf(
            text("a", "hello \"there\"\nline", 5, pinned = true),
            ClipEntry("b", ClipEntry.Kind.IMAGE, image = "/data/clips/b.png", mime = "image/png", at = 6),
        )
        assertEquals(list, ClipHistory.fromJson(ClipHistory.toJson(list)))
        assertTrue(ClipHistory.fromJson("not json").isEmpty())
    }

    @Test fun theStoreKeepsOnlyFilesStillInTheHistory() {
        val context = RuntimeEnvironment.getApplication()
        val store = ClipStore(context)
        val kept = java.io.File(store.imageDir, "kept.png").apply { writeText("x") }
        val stale = java.io.File(store.imageDir, "stale.png").apply { writeText("x") }
        val now = System.currentTimeMillis()
        store.save(listOf(ClipEntry("k", ClipEntry.Kind.IMAGE, image = kept.absolutePath, at = now)))
        assertTrue(kept.exists())
        assertFalse(stale.exists())
        assertEquals(listOf("k"), store.load(now).map { it.id })
        store.clear()
        assertTrue(store.load(now).isEmpty())
        assertFalse(kept.exists())
    }

    @Test fun onlyScreenshotFoldersCount() {
        assertTrue(ClipScreenshots.isScreenshotFolder("Pictures/Screenshots/"))
        assertTrue(ClipScreenshots.isScreenshotFolder("DCIM/Screenshots/"))
        assertFalse(ClipScreenshots.isScreenshotFolder("DCIM/Camera/"))
        assertFalse(ClipScreenshots.isScreenshotFolder(null))
    }
}
