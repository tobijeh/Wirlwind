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

    @Test fun askTakesTheNewestCopyAndTheNewestImageFromTheLastQuarterHour() {
        val now = 10_000_000L
        val old = ClipEntry("t0", ClipEntry.Kind.TEXT, text = "old", at = now - AskContext.WINDOW_MS - 1)
        val text = ClipEntry("t1", ClipEntry.Kind.TEXT, text = "newest copy", at = now - 60_000)
        val olderText = ClipEntry("t2", ClipEntry.Kind.TEXT, text = "older copy", at = now - 120_000)
        val image = ClipEntry("i1", ClipEntry.Kind.IMAGE, image = "/files/clips/i1.png", at = now - 90_000)
        val shot = ClipEntry("shot:1", ClipEntry.Kind.SCREENSHOT, image = "content://media/1", at = now - 30_000)
        val hidden = ClipEntry("shot:2", ClipEntry.Kind.SCREENSHOT, image = "content://media/2", at = now - 10_000)

        val picked = AskContext.pick(listOf(old, olderText, text, image), listOf(hidden, shot), setOf("shot:2"), now)
        assertEquals(text, picked.copied)
        assertEquals(shot, picked.image)

        // Nothing recent: nothing goes along.
        assertEquals(AskContext.Picked(null, null), AskContext.pick(listOf(old), emptyList(), emptySet(), now))
        // A copied image newer than any screenshot is the one sent.
        assertEquals(image, AskContext.pick(listOf(image), emptyList(), emptySet(), now).image)
    }
}
