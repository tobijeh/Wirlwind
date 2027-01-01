package org.wirl

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Local only, not committed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KeyboardScreenshots {
    private val context: Context = ApplicationProvider.getApplicationContext<Context>().also { it.setTheme(R.style.Theme_Wirl) }
    private val noop = object : WirlKeyboardView.Listener {
        override fun onKey(action: KeyAction) = Unit
        override fun onEmoji(emoji: String) = Unit
        override fun onWirlTap() = Unit
        override fun onWirlSwipe(step: Int) = Unit
        override fun onLanguageLabelTap() = Unit
        override fun onLanguageKeyLongPress() = Unit
    }

    @Test fun shots() {
        val v = WirlKeyboardView(context, noop).apply {
            showKeys(KeyboardLayouts.rows(KeyboardPage.LETTERS, KeyboardLanguage.ENGLISH, FieldKind.TEXT, false))
            status.text = "Tap to dictate"; languageLabel.text = "EN"
        }
        val w = context.resources.displayMetrics.widthPixels
        repeat(2) {
            v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            v.layout(0, 0, v.measuredWidth, v.measuredHeight); shadowOf(Looper.getMainLooper()).idle()
        }
        val b = Bitmap.createBitmap(v.measuredWidth, v.measuredHeight, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        File("/tmp/claude-0/s/623374062016/scratchpad/shots/14-outline-icons.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
