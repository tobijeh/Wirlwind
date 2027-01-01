package org.wirl

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The cleanup decision shared by the bubble and the Wirl keyboard, in the cases that don't call Claude. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DictationCleanupTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before fun setUp() {
        Prefs(context).dictationCleanup = true
    }

    @After fun tearDown() {
        Prefs(context).dictationCleanup = true
    }

    @Test fun shortCleanEnglishFromTheOnPhoneModelIsTypedAsHeard() = runBlocking {
        val result = DictationCleanup.run(context, "What is the abbreviation for Italy?", emptyList(), CleanupMode.STANDARD, fromOnPhoneModel = true)
        assertEquals(DictationOutcome.AsHeard("What is the abbreviation for Italy?"), result.outcome)
        assertNull("Claude isn't called", result.cleaned)
        assertTrue(result.line.startsWith("cleanup: skipped, short and clean"))
    }

    @Test fun cleanupOffTypesTheWordsAsSaid() = runBlocking {
        Prefs(context).dictationCleanup = false
        val result = DictationCleanup.run(context, "um so yeah", emptyList(), CleanupMode.STANDARD, fromOnPhoneModel = true)
        assertEquals(DictationOutcome.Raw("um so yeah", reason = null), result.outcome)
        assertEquals("cleanup: off", result.line)
    }
}
