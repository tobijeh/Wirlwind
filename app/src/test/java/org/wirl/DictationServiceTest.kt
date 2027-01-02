package org.wirl

import android.app.Notification
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DictationServiceTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun notificationFor(intent: android.content.Intent): Notification {
        val controller = Robolectric.buildService(DictationService::class.java, intent).create().startCommand(0, 1)
        return shadowOf(controller.get()).lastForegroundNotification
    }

    @Test fun sayKeepsListeningWithSendAndCancelOnTheNotification() {
        val n = notificationFor(DictationService.forKeyboard(context, asking = false))
        assertEquals(listOf("Send to clipboard", "Cancel"), n.actions.map { it.title.toString() })
        assertTrue(n.extras.getString(Notification.EXTRA_TEXT)!!.contains("any text box"))
    }

    @Test fun anAskAndTheBubbleHaveNoActions() {
        assertTrue(notificationFor(DictationService.forKeyboard(context, asking = true)).actions.isNullOrEmpty())
        assertTrue(notificationFor(android.content.Intent(context, DictationService::class.java)).actions.isNullOrEmpty())
    }
}
