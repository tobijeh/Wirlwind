package org.wirl

import android.view.ContextThemeWrapper
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ListeningPillTest {
    private val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.Theme_Wirl)

    @Test fun withoutDisplayOverOtherAppsNothingShows() {
        shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>()).denyPermissions(android.Manifest.permission.SYSTEM_ALERT_WINDOW)
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(false)
        val pill = ListeningPill(context, onSend = {})
        pill.show(working = false)
        assertFalse(pill.isShowing)
        pill.hide()
    }

    @Test fun allowedItShowsAndGoes() {
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true)
        val pill = ListeningPill(context, onSend = {})
        pill.show(working = false)
        assertTrue(pill.isShowing)
        pill.show(working = true)
        assertTrue(pill.isShowing)
        pill.hide()
        assertFalse(pill.isShowing)
    }

    @Test fun aTapOnTheOnePillSends() {
        var sent = 0
        val row = ListeningPill(context, onSend = { sent++ }).build(working = false) as android.view.ViewGroup
        assertEquals("just the Send pill, no ✕", 1, row.childCount)
        row.findViewWithTag<View>("send").performClick()
        assertEquals(1, sent)
    }
}
