package org.wirl

import android.content.Context
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Settings › Keyboard: its own page, optional, with the key height. Bubble-only users never need it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeyboardPageTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val savedFactory = Prefs.secureFactory

    @Before fun setUp() {
        Prefs.secureFactory = { app -> app.getSharedPreferences("test_secure", Context.MODE_PRIVATE) }
        Prefs(context).setupShown = true
        Prefs(context).keyboardKeyDp = KeyboardHeight.DEFAULT_DP
    }

    @After fun tearDown() {
        Prefs(context).keyboardKeyDp = KeyboardHeight.DEFAULT_DP
        Prefs.secureFactory = savedFactory
    }

    @Test fun theHomeRowOpensTheKeyboardPageAndTheHeightSaves() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals("Optional · not in use", activity.findViewById<TextView>(R.id.keyboardSummary).text.toString())
                activity.findViewById<View>(R.id.rowKeyboard).performClick()
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.pageKeyboard).visibility)
                assertEquals("The Wirl keyboard is off.", activity.findViewById<TextView>(R.id.keyboardState).text.toString())
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.keyboardTurnOn).visibility)
                val slider = activity.findViewById<com.google.android.material.slider.Slider>(R.id.keyboardHeight)
                assertEquals(48f, slider.value)
                val preview = activity.findViewById<android.widget.LinearLayout>(R.id.keyboardHeightPreview)
                assertEquals("a preview row of keys", 10, preview.childCount)
                Prefs(context).keyboardKeyDp = 56
                assertEquals(56, Prefs(context).keyboardKeyDp)
                activity.findViewById<View>(R.id.backKeyboard).performClick()
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.pageHome).visibility)
            }
        }
    }

    @Test fun theHeightSettingIsNotOnTheDictationPage() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                shadowOf(Looper.getMainLooper()).idle()
                var p = activity.findViewById<View>(R.id.keyboardHeight).parent
                while (p is View && p.id != R.id.pageKeyboard) p = p.parent
                assertEquals(R.id.pageKeyboard, (p as View).id)
            }
        }
    }
}
