package org.wirl

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat

/**
 * The floating Send pill: while Say keeps listening with the keyboard hidden (the home screen, an app with no text box),
 * it floats near the bottom of the screen so the user can see Wirl is still listening. It pulses like Say. A tap on it
 * sends what was said to the clipboard; the ✕ beside it cancels. It goes as soon as the keyboard is back.
 *
 * Android only lets an app float over others with "Display over other apps" ([allowed]); without it, nothing shows and
 * the listening notification is the only sign.
 */
class ListeningPill(private val context: Context, private val onSend: () -> Unit, private val onCancel: () -> Unit) {
    private val windows = context.getSystemService(WindowManager::class.java)
    private var root: View? = null
    private var pulse: ValueAnimator? = null
    private var word: TextView? = null

    val isShowing: Boolean get() = root != null

    /** Shows the pill, or updates it: [working] says Claude is cleaning up (no tap, the word says so). */
    fun show(working: Boolean) {
        if (!allowed(context)) return
        val existing = root
        if (existing != null) {
            word?.setText(if (working) R.string.listening_pill_working else R.string.keyboard_stop)
            existing.findViewWithTag<View>(SEND_TAG)?.isEnabled = !working
            return
        }
        val view = build(working)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(BOTTOM_DP)
        }
        if (runCatching { windows.addView(view, params) }.isFailure) return
        root = view
    }

    fun hide() {
        pulse?.cancel()
        pulse = null
        root?.let { runCatching { windows.removeView(it) } }
        root = null
        word = null
    }

    internal fun build(working: Boolean): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        // ✕: a grey disc, as on the keyboard's strip.
        row.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_keyboard_close)
            imageTintList = android.content.res.ColorStateList.valueOf(color(R.color.settings_text))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color(R.color.keyboard_key_function)) }
            val pad = dp(9f)
            setPadding(pad, pad, pad, pad)
            contentDescription = context.getString(R.string.keyboard_cancel)
            setOnClickListener { onCancel() }
        }, LinearLayout.LayoutParams(dp(PILL_H_DP), dp(PILL_H_DP)).apply { marginEnd = dp(8f) })
        // Send: Say's pill, purple with the swirl, breathing while it listens.
        val send = LinearLayout(context).apply {
            tag = SEND_TAG
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(14f), 0, dp(16f), 0)
            background = GradientDrawable().apply { cornerRadius = dp(PILL_H_DP / 2f).toFloat(); setColor(color(R.color.bubble_fill)) }
            contentDescription = context.getString(R.string.listening_pill_send)
            isEnabled = !working
            setOnClickListener { onSend() }
            elevation = dp(6f).toFloat()
        }
        send.addView(ImageView(context).apply { setImageResource(R.drawable.ic_keyboard_say) }, LinearLayout.LayoutParams(dp(22f), dp(22f)))
        word = TextView(context).apply {
            setText(if (working) R.string.listening_pill_working else R.string.keyboard_stop)
            setTextColor(color(R.color.settings_text))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setPadding(dp(6f), 0, 0, 0)
        }
        send.addView(word)
        row.addView(send, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(PILL_H_DP)))
        // The same breath as the keyboard's listening pill: a gentle swell and fade, unless the phone's animations are off.
        if (ValueAnimator.areAnimatorsEnabled()) {
            pulse = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = PULSE_MS
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                interpolator = AccelerateDecelerateInterpolator()
                addUpdateListener {
                    val t = it.animatedValue as Float
                    send.scaleX = 1f + 0.05f * t
                    send.scaleY = 1f + 0.05f * t
                    send.alpha = 0.8f + 0.2f * t
                }
                start()
            }
        }
        return row
    }

    private fun color(id: Int) = ContextCompat.getColor(context, id)
    private fun dp(v: Float): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, context.resources.displayMetrics).toInt()

    companion object {
        private const val SEND_TAG = "send"
        const val PILL_H_DP = 44f
        /** Above the navigation bar and the home screen's dock. */
        const val BOTTOM_DP = 120f
        const val PULSE_MS = 900L

        /** Whether Wirl may float over other apps ("Display over other apps"). */
        fun allowed(context: Context): Boolean = Settings.canDrawOverlays(context)
    }
}
