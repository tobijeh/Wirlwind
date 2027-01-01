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
}
