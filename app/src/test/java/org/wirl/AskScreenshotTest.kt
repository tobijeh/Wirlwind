package org.wirl

import org.junit.Assert.assertEquals
import org.junit.Test

class AskScreenshotTest {
    @Test fun aPhoneScreenshotIsScaledSoTheLongSideFits() {
        assertEquals(706 to 1568, AskScreenshot.scaled(1080, 2400))
        assertEquals(1568 to 706, AskScreenshot.scaled(2400, 1080))
    }

    @Test fun aSmallImageIsLeftAsItIs() {
        assertEquals(720 to 1280, AskScreenshot.scaled(720, 1280))
        assertEquals(0 to 0, AskScreenshot.scaled(0, 0))
    }

    @Test fun askSendsTheWholeClipboardWithRecentPicturesOnly() {
        val now = 100_000_000L
        val hour = 60 * 60 * 1000L
        val text = ClipEntry("t1", ClipEntry.Kind.TEXT, text = "newest copy", at = now - 60_000)
        val olderText = ClipEntry("t2", ClipEntry.Kind.TEXT, text = "older copy", at = now - 3 * hour)
        val pinned = ClipEntry("p1", ClipEntry.Kind.TEXT, text = "pinned address", at = now - 90 * 24 * hour, pinned = true)
        val image = ClipEntry("i1", ClipEntry.Kind.IMAGE, image = "/files/clips/i1.png", at = now - 2 * hour)
        val shot = ClipEntry("shot:1", ClipEntry.Kind.SCREENSHOT, image = "content://media/1", at = now - 30_000)
        val oldShot = ClipEntry("shot:2", ClipEntry.Kind.SCREENSHOT, image = "content://media/2", at = now - 3 * 24 * hour)

        val picked = AskContext.pick(ClipHistory.Page(listOf(shot, text, image, olderText, oldShot), listOf(pinned)), now)
        // Every copy, newest first, pinned ones included.
        assertEquals(listOf(text, olderText, pinned), picked.texts)
        // Pictures from the last day only, newest first.
        assertEquals(listOf(shot, image), picked.images)
        assertEquals(AskContext.Picked(emptyList(), emptyList()), AskContext.pick(ClipHistory.Page(emptyList(), emptyList()), now))
    }

    @Test fun copiedTextIsCappedSoAskStaysQuick() {
        val now = 1_000_000L
        val big = ClipEntry("big", ClipEntry.Kind.TEXT, text = "x".repeat(AskContext.MAX_TEXT), at = now - 1000)
        val small = ClipEntry("small", ClipEntry.Kind.TEXT, text = "hello", at = now - 2000)
        assertEquals(listOf(big), AskContext.pick(ClipHistory.Page(listOf(big, small), emptyList()), now).texts)
    }

    @Test fun agesReadNaturally() {
        val now = 10L * 24 * 60 * 60 * 1000
        assertEquals("just now", AskContext.age(now - 10_000, now))
        assertEquals("1 minute ago", AskContext.age(now - 60_000, now))
        assertEquals("5 minutes ago", AskContext.age(now - 5 * 60_000, now))
        assertEquals("3 hours ago", AskContext.age(now - 3 * 60 * 60_000, now))
        assertEquals("3 days ago", AskContext.age(now - 3L * 24 * 60 * 60_000, now))
    }

    @Test fun aPhotoJustTakenIsSuggestedOnce() {
        val now = 10_000_000L
        val photo = ClipEntry("photo:1", ClipEntry.Kind.PHOTO, image = "content://media/9", at = now - 60_000)
        assertEquals(photo, AskContext.suggestion(listOf(photo), seenAt = 0, now = now))
        // Already attached (or removed): not suggested again.
        assertEquals(null, AskContext.suggestion(listOf(photo), seenAt = photo.at, now = now))
        // Too old to suggest.
        assertEquals(null, AskContext.suggestion(listOf(photo.copy(at = now - AskContext.SUGGEST_MS - 1)), seenAt = 0, now = now))
    }
}
