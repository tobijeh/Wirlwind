package org.wirl

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The Wirl keyboard on screen: a top strip with the Wirl button (the user's bubble face, which records like the
 * bubble), a status line and the language label, then either the keys or the emoji page. It only draws and reports
 * touches; [WirlKeyboardService] decides what they do.
 */
@SuppressLint("ViewConstructor")
class WirlKeyboardView(context: Context, private val listener: Listener) : LinearLayout(context) {
    interface Listener {
        fun onKey(action: KeyAction)
        fun onEmoji(emoji: String)
        fun onWirlTap()
        /** A swipe up (1) or down (-1) on the Wirl button: the next or previous language. */
        fun onWirlSwipe(step: Int)
        /** The Wirl button slid left while recording: cancel, as on the bubble. */
        fun onWirlCancel()
        /** The clipboard chip was tapped: paste what was copied. */
        fun onClipTap()
        /** The ?123 / ABC key was long-pressed: open Wirl's settings. */
        fun onSettingsTap()
        /** The clipboard button was tapped: paste what's on the clipboard, however long ago it was copied. */
        fun onClipboardTap()
        /** The ✦ button was tapped: speak an instruction for Claude about the text in the field (or stop speaking). */
        fun onAskTap()
        /** The Undo chip was tapped: put back the text Ask Claude replaced. */
        fun onUndoTap()
        /** The ✕ was tapped: cancel the recording, or Claude's work, whether Say or Ask. Nothing is typed or changed. */
        fun onCancelTap()
        /** A long press on 🌐: the system keyboard picker. */
        fun onLanguageKeyLongPress()
    }

    private fun dp(v: Float): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).roundToInt()
    private fun color(id: Int) = ContextCompat.getColor(context, id)

    /** The dictation language on the Wirl button's corner while recording (EN, 粵…), like Gboard's microphone badge. */
    internal val languageBadge = TextView(context)
    internal val wirlBox = FrameLayout(context)

    /** In the strip's left corner: pastes what's on the clipboard. Dimmed when there's nothing to paste. */
    internal val clipboardButton = ImageView(context)

    /** While recording or while Claude works, ✕ takes the clipboard button's place: it cancels either pill. */
    internal val cancelButton = ImageView(context)

    /**
     * The Say pill: dictation, the Wirl button. Its colour and icon follow the bubble's states: recording, working, done.
     */
    internal val sayPill = LinearLayout(context)

    /** Say's icon: the white Wirl swirl, a spinner while working, a check when done. */
    internal val sayGlyph = ImageView(context)
    private val saySpinner = android.widget.ProgressBar(context)
    private val sayCheck = ImageView(context)
    private var sayPulse: android.animation.ValueAnimator? = null
    internal val sayLabel = TextView(context)
    private val sayBackground = android.graphics.drawable.GradientDrawable()
    private var sayState = BubbleView.State.IDLE
    private val restoreSayLabel = Runnable { sayLabel.text = sayText() }

    /** The Ask pill, left of Say: speak an instruction and Claude changes the text in the field. Same size and shape. */
    internal val askButton = LinearLayout(context)
    internal val askIcon = ImageView(context)

    /** After Ask Claude changes the text: tap to put the original back. Shown for a short while. */
    internal val undoChip = LinearLayout(context)

    /** The letter shown above a key while it's held, as on Gboard, since the finger covers the key. */
    internal val keyPreview = TextView(context)

    /** Shift's state, drawn on its key: an outline arrow, filled for one capital, and underlined when locked. */
    private var shiftMode = ShiftState.Mode.OFF

    /** What enter does in this field (an EditorInfo action), drawn on its key; null types a new line. */
    private var enterAction: Int? = null

    /** A recently copied text or image: tap to paste it (Gboard's clipboard chip). Hidden when there's nothing recent. */
    internal val clipChip = LinearLayout(context)
    internal val clipThumb = android.widget.ImageView(context)
    internal val clipText = TextView(context)
    internal val status = TextView(context)
    internal val keys = LinearLayout(context)
    internal val emojiPage = LinearLayout(context)
    private val emojiGrid = RecyclerView(context)
    internal val emojiTabs = LinearLayout(context)
    private val handler = Handler(Looper.getMainLooper())
    private var repeating: Runnable? = null

    /** The bubble's Slide to cancel pill, shorter: it slides out to the left of the Wirl button while recording. */
    internal val slideTrack = TextView(context)
    private val slideTrackBackground = android.graphics.drawable.GradientDrawable()

    /** True while recording: the Wirl button can then be slid left to cancel, along the pill. */
    var recording = false
        set(value) {
            if (field == value) return
            field = value
            if (value) showSlideTrack() else hideSlideTrack()
        }

    /** How tall each key is, from Settings › Keyboard. The emoji page follows it, so nothing jumps. */
    var keyHeightDp = KeyboardHeight.DEFAULT_DP.toFloat()
        set(value) {
            field = value
            emojiPage.layoutParams = emojiPage.layoutParams?.apply { height = dp(keysAreaDp(value)) }
        }

    init {
        orientation = VERTICAL
        setBackgroundColor(color(R.color.keyboard_bg))
        // Keys keep the same left-to-right order in Hebrew, as on Gboard.
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        setPadding(dp(4f), 0, dp(4f), dp(6f))
        addView(buildStrip(), LayoutParams(LayoutParams.MATCH_PARENT, dp(STRIP_DP)))
        keys.orientation = VERTICAL
        addView(keys, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        buildEmojiPage()
        emojiPage.visibility = GONE
        addView(emojiPage, LayoutParams(LayoutParams.MATCH_PARENT, dp(keysAreaDp(keyHeightDp))))
    }

    /** The strip above the keys, as thin as Gboard's: the status line (with the dictation language), and the Wirl button on the right. */
    private fun buildStrip(): View {
        val strip = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8f), 0, dp(6f), 0)
        }
        status.apply {
            setTextColor(color(R.color.settings_text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(8f), 0, dp(8f), 0)
        }
        stripIcon(clipboardButton, R.drawable.ic_keyboard_clipboard, R.string.keyboard_paste_clipboard) { listener.onClipboardTap() }
        strip.addView(clipboardButton, LayoutParams(dp(BUTTON_DP), dp(BUTTON_DP)).apply { marginEnd = dp(6f) })
        stripIcon(cancelButton, R.drawable.ic_keyboard_close, R.string.keyboard_cancel) { listener.onCancelTap() }
        cancelButton.visibility = GONE
        strip.addView(cancelButton, LayoutParams(dp(BUTTON_DP), dp(BUTTON_DP)).apply { marginEnd = dp(6f) })
        setClipboardAvailable(false)
        undoChip.apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8f), dp(4f), dp(12f), dp(4f))
            background = rounded(R.color.keyboard_key, 14f)
            contentDescription = context.getString(R.string.keyboard_undo_ask)
            visibility = GONE
            setOnClickListener { tap(this); listener.onUndoTap() }
            addView(
                ImageView(context).apply {
                    setImageResource(R.drawable.ic_keyboard_undo)
                    imageTintList = ColorStateList.valueOf(color(R.color.keyboard_key_text))
                },
                LayoutParams(dp(18f), dp(18f)).apply { marginEnd = dp(6f) },
            )
            addView(TextView(context).apply {
                text = context.getString(R.string.keyboard_undo)
                setTextColor(color(R.color.keyboard_key_text))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            })
        }
        strip.addView(undoChip, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6f) })
        clipChip.apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8f), dp(4f), dp(10f), dp(4f))
            background = rounded(R.color.keyboard_key, 14f)
            contentDescription = context.getString(R.string.keyboard_paste_clip)
            visibility = GONE
            setOnClickListener { tap(this); listener.onClipTap() }
        }
        clipThumb.apply {
            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) =
                    outline.setRoundRect(0, 0, view.width, view.height, dp(4f).toFloat())
            }
            visibility = GONE
        }
        clipChip.addView(clipThumb, LayoutParams(dp(24f), dp(24f)).apply { marginEnd = dp(6f) })
        clipText.apply {
            setTextColor(color(R.color.keyboard_key_text))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            maxWidth = dp(180f)
        }
        clipChip.addView(clipText, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        strip.addView(clipChip, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        strip.addView(status, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        // On the right, like Gboard's microphone, so sliding it left to cancel has room, as with the bubble.
        val size = dp(BUTTON_DP)
        languageBadge.apply {
            // The brand purple with white text, and a thin white edge so it stands off the button behind it.
            setTextColor(android.graphics.Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(3f), 0, dp(3f), 0)
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(3f).toFloat()
                setColor(color(R.color.bubble_fill))
                setStroke(dp(1f), android.graphics.Color.WHITE)
            }
            visibility = GONE
        }
        val pillW = dp(PILL_W_DP)
        // Say: the bubble's face as a small icon, then the word. The whole pill is the button: tap, swipe, slide.
        sayPill.apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            sayBackground.cornerRadius = size / 2f
            background = sayBackground
            contentDescription = context.getString(R.string.keyboard_wirl_button)
            isClickable = true
            setOnTouchListener(WirlButtonTouch())
        }
        val icon = FrameLayout(context).apply { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
        sayGlyph.setImageResource(R.drawable.ic_wirl_glyph)
        sayGlyph.scaleType = ImageView.ScaleType.FIT_CENTER
        icon.addView(sayGlyph, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        saySpinner.isIndeterminate = true
        saySpinner.indeterminateTintList = ColorStateList.valueOf(android.graphics.Color.WHITE)
        saySpinner.visibility = GONE
        icon.addView(saySpinner, FrameLayout.LayoutParams(dp(16f), dp(16f), Gravity.CENTER))
        sayCheck.setImageResource(R.drawable.ic_check)
        sayCheck.visibility = GONE
        icon.addView(sayCheck, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        sayPill.addView(icon, LayoutParams(dp(FACE_DP), dp(FACE_DP)).apply { marginEnd = dp(6f) })
        pillLabel(sayLabel)
        sayPill.addView(sayLabel, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        // The badge sits on the pill's top-right corner and slides with it.
        wirlBox.clipChildren = false
        wirlBox.addView(sayPill, FrameLayout.LayoutParams(pillW, size, Gravity.CENTER_VERTICAL or Gravity.START))
        wirlBox.addView(languageBadge, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(13f), Gravity.TOP or Gravity.END))
        languageBadge.translationY = 0f
        // The track, drawn as the bubble's: light purple with "‹  Cancel", red once sliding far enough. The Say pill is
        // its knob, at the right end, on top of it.
        slideTrack.apply {
            text = "‹  " + context.getString(R.string.slide_cancel)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setPadding(dp(12f), 0, pillW / 2 + dp(6f), 0)
            maxLines = 1
            slideTrackBackground.cornerRadius = size / 2f
            background = slideTrackBackground
            contentDescription = context.getString(R.string.slide_cancel_desc)
            visibility = GONE
        }
        setTrackArmed(false)
        val slideArea = FrameLayout(context).apply { clipChildren = false }
        slideArea.addView(
            slideTrack,
            FrameLayout.LayoutParams(dp(KeyboardSlide.TRAVEL_DP) + pillW, size, Gravity.CENTER_VERTICAL or Gravity.END).apply { marginEnd = dp(BADGE_ROOM_DP) },
        )
        // Ask: the same pill in the keys' grey, with the sparkle in Wirl's light purple. The track covers it while recording.
        askButton.apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            background = android.graphics.drawable.RippleDrawable(
                ColorStateList.valueOf(color(R.color.keyboard_key_pressed)),
                android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = size / 2f
                    setColor(color(R.color.keyboard_key_function))
                },
                null,
            )
            contentDescription = context.getString(R.string.keyboard_ask_claude)
            setOnClickListener { tap(this); listener.onAskTap() }
        }
        askIcon.setImageResource(R.drawable.ic_keyboard_ask)
        askIcon.imageTintList = ColorStateList.valueOf(color(R.color.settings_accent))
        askIcon.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        askButton.addView(askIcon, LayoutParams(dp(FACE_DP), dp(FACE_DP)).apply { marginEnd = dp(6f) })
        askButton.addView(pillLabel(TextView(context)).apply { text = context.getString(R.string.keyboard_ask) }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        slideArea.addView(
            askButton,
            FrameLayout.LayoutParams(pillW, size, Gravity.CENTER_VERTICAL or Gravity.END).apply { marginEnd = dp(BADGE_ROOM_DP) + pillW + dp(PILL_GAP_DP) },
        )
        slideArea.addView(wirlBox, FrameLayout.LayoutParams(pillW + dp(BADGE_ROOM_DP), size, Gravity.CENTER_VERTICAL or Gravity.END))
        strip.clipChildren = false
        strip.addView(slideArea, LayoutParams(dp(KeyboardSlide.TRAVEL_DP) + pillW + dp(BADGE_ROOM_DP), size))
        setWirlState(BubbleView.State.IDLE)
        return strip
    }

    private fun showSlideTrack() {
        askButton.animate().alpha(0f).setDuration(120).withEndAction { if (recording) askButton.visibility = INVISIBLE }.start()
        slideTrack.visibility = VISIBLE
        slideTrack.pivotX = slideTrack.width.takeIf { it > 0 }?.toFloat() ?: dp(KeyboardSlide.TRAVEL_DP + BUTTON_DP).toFloat()
        slideTrack.scaleX = 0f
        slideTrack.animate().scaleX(1f).setDuration(180).start()
    }

    private fun hideSlideTrack() {
        setTrackArmed(false)
        askButton.visibility = VISIBLE
        askButton.animate().alpha(if (askAvailable) 1f else 0.35f).setDuration(150).start()
        slideTrack.animate().scaleX(0f).setDuration(150).withEndAction { if (!recording) slideTrack.visibility = GONE }.start()
    }

    /** Armed: the pill turns red, to show that releasing will cancel. As on the bubble. */
    private fun setTrackArmed(armed: Boolean) {
        slideTrackBackground.setColor(color(if (armed) R.color.bubble_record else R.color.brand_light))
        slideTrack.setTextColor(color(if (armed) R.color.white else R.color.brand))
    }

    /** A round, flat icon button in the strip, tinted like the key labels. */
    private fun stripIcon(view: ImageView, icon: Int, description: Int, onTap: () -> Unit) = view.apply {
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(color(R.color.keyboard_key_text))
        alpha = ICON_ALPHA
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(dp(7f), dp(7f), dp(7f), dp(7f))
        background = android.graphics.drawable.RippleDrawable(
            ColorStateList.valueOf(color(R.color.keyboard_key_pressed)), null,
            android.graphics.drawable.ShapeDrawable(android.graphics.drawable.shapes.OvalShape()),
        )
        contentDescription = context.getString(description)
        setOnClickListener { tap(this); onTap() }
    }

    /** The white bold word in a pill, in the app's font. */
    private fun pillLabel(view: TextView) = view.apply {
        setTextColor(android.graphics.Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        maxLines = 1
        includeFontPadding = false
    }

    private fun sayText(): String = context.getString(if (sayState == BubbleView.State.RECORDING) R.string.keyboard_stop else R.string.keyboard_say)

    /**
     * The Say pill's state, as the bubble's: purple when idle, light while recording (the word becomes "Stop"), the
     * spinner while working, green with a check when done.
     */
    fun setWirlState(state: BubbleView.State) {
        sayState = state
        sayGlyph.visibility = if (state == BubbleView.State.IDLE || state == BubbleView.State.RECORDING) VISIBLE else INVISIBLE
        saySpinner.visibility = if (state == BubbleView.State.BUSY) VISIBLE else GONE
        sayCheck.visibility = if (state == BubbleView.State.DONE) VISIBLE else GONE
        // While recording the swirl breathes, as the bubble's ring pulses.
        sayPulse?.cancel()
        sayPulse = null
        sayGlyph.alpha = 1f
        if (state == BubbleView.State.RECORDING) {
            sayPulse = android.animation.ValueAnimator.ofFloat(1f, 0.45f).apply {
                duration = 700
                repeatMode = android.animation.ValueAnimator.REVERSE
                repeatCount = android.animation.ValueAnimator.INFINITE
                addUpdateListener { sayGlyph.alpha = it.animatedValue as Float }
                start()
            }
        }
        sayBackground.setColor(
            color(
                when (state) {
                    BubbleView.State.RECORDING -> R.color.brand
                    BubbleView.State.DONE -> R.color.bubble_green
                    else -> R.color.bubble_fill
                },
            ),
        )
        removeCallbacks(restoreSayLabel)
        sayLabel.text = sayText()
    }

    /** Shows the dictation language (EN, 粵…) in place of the word for about a second, after a switch. */
    fun flashTag(tag: String) {
        removeCallbacks(restoreSayLabel)
        sayLabel.text = tag
        postDelayed(restoreSayLabel, BubbleView.TAG_SHOW_MS + 250)
    }

    /** Shows ✕ in the clipboard button's place (while recording or working), or puts the clipboard button back. */
    fun showCancel(shown: Boolean) {
        cancelButton.visibility = if (shown) VISIBLE else GONE
        clipboardButton.visibility = if (shown) GONE else VISIBLE
    }

    /** Dims the Say pill when dictation can't start here. */
    fun setSayAvailable(available: Boolean) {
        sayPill.alpha = if (available) 1f else 0.45f
    }

    private var askAvailable = true

    /** Dims Ask Claude when it can't be used here (a password field, or no speech model). */
    fun setAskAvailable(available: Boolean) {
        askAvailable = available
        if (!recording) askButton.alpha = if (available) 1f else 0.35f
    }

    /** Shows or hides the Undo chip. */
    fun showUndo(shown: Boolean) {
        undoChip.visibility = if (shown) VISIBLE else GONE
    }

    /** Dims the clipboard button when there's nothing to paste. */
    fun setClipboardAvailable(available: Boolean) {
        clipboardButton.isEnabled = available
        clipboardButton.alpha = if (available) ICON_ALPHA else ICON_ALPHA * 0.35f
    }

    /** Shows the language badge with [tag] on the Wirl button, or hides it (null). */
    fun showLanguageBadge(tag: String?) {
        languageBadge.text = tag.orEmpty()
        languageBadge.visibility = if (tag == null) GONE else VISIBLE
    }

    /** Shows the clipboard chip with [label] (and [thumbnail] for an image), or hides it (null). */
    fun showClip(label: String?, thumbnail: android.graphics.Bitmap? = null) {
        clipChip.visibility = if (label == null) GONE else VISIBLE
        clipText.text = label.orEmpty()
        clipThumb.setImageBitmap(thumbnail)
        clipThumb.visibility = if (thumbnail == null) GONE else VISIBLE
    }

    /** Shows [rows] of keys in place of whatever was showing. */
    fun showKeys(rows: List<List<Key>>, shift: ShiftState.Mode = ShiftState.Mode.OFF, enter: Int? = null) {
        hidePreview()
        shiftMode = shift
        enterAction = enter
        stopRepeat()
        emojiPage.visibility = GONE
        keys.visibility = VISIBLE
        keys.removeAllViews()
        for (row in rows) {
            val line = LinearLayout(context).apply { orientation = HORIZONTAL }
            for (key in row) line.addView(keyView(key), LayoutParams(0, dp(keyHeightDp), key.weight).apply { setMargins(dp(3f), dp(3f), dp(3f), dp(3f)) })
            keys.addView(line, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun keyView(key: Key): View {
        if (key.action == KeyAction.Gap) return View(context)
        val icon = iconFor(key.action)
        val view: View = if (icon != null) {
            // Emoji and language keys are flat outline icons in the label colour, like Gboard's, not coloured emoji.
            ImageView(context).apply {
                setImageResource(icon)
                imageTintList = ColorStateList.valueOf(color(R.color.keyboard_key_text))
                scaleType = ImageView.ScaleType.CENTER
            }
        } else {
            TextView(context).apply {
                text = key.label
                gravity = Gravity.CENTER
                setTextColor(color(R.color.keyboard_key_text))
                val long = key.label.length > 1 && key.action is KeyAction.Text && key.label != ".com"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (key.label.length > 2 || long) 15f else 21f)
            }
        }
        return view.apply {
            background = keyBackground(key.function)
            contentDescription = describe(key)
            when (key.action) {
                // Delete repeats while held.
                KeyAction.Delete -> setOnTouchListener { v, e ->
                    when (e.actionMasked) {
                        MotionEvent.ACTION_DOWN -> { v.isPressed = true; tap(v); listener.onKey(KeyAction.Delete); startRepeat() }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { v.isPressed = false; stopRepeat() }
                    }
                    true
                }
                KeyAction.Language -> {
                    setOnClickListener { tap(it); listener.onKey(key.action) }
                    setOnLongClickListener { listener.onLanguageKeyLongPress(); true }
                }
                // A long press on ?123 / ABC opens Wirl's settings.
                KeyAction.Symbols -> {
                    setOnClickListener { tap(it); listener.onKey(key.action) }
                    setOnLongClickListener { it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); listener.onSettingsTap(); true }
                    // Screen readers announce the long press as "Open Wirl settings".
                    androidx.core.view.ViewCompat.replaceAccessibilityAction(
                        this,
                        androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_LONG_CLICK,
                        context.getString(R.string.keyboard_open_settings),
                        null,
                    )
                }
                else -> {
                    setOnClickListener { tap(it); listener.onKey(key.action) }
                    // A single character shows above the finger while held.
                    if (key.action is KeyAction.Text && key.label.length == 1) {
                        setOnTouchListener { v, e ->
                            when (e.actionMasked) {
                                MotionEvent.ACTION_DOWN -> showPreview(v, key.label)
                                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> hidePreview()
                            }
                            false
                        }
                    }
                }
            }
        }
    }

    /** Shows [label] in a raised key above [key], drawn in this view's overlay so it can rise over the row above. */
    private fun showPreview(key: View, label: String) {
        hidePreview()
        // The key's place in this view, found through its parents (reliable before and after it's on screen).
        val r = android.graphics.Rect(0, 0, key.width, key.height).also { offsetDescendantRectToMyCoords(key, it) }
        val x = r.left
        val y = r.top
        val w = key.width + dp(PREVIEW_EXTRA_DP) * 2
        val h = (key.height * 1.25f).toInt()
        keyPreview.apply {
            text = label
            gravity = Gravity.CENTER
            setTextColor(color(R.color.keyboard_key_text))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
            background = rounded(R.color.keyboard_key_pressed, 10f)
            elevation = dp(4f).toFloat()
            measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
            // Centred over the key, kept inside the keyboard's edges, its bottom a little over the key's top.
            val left = (x - dp(PREVIEW_EXTRA_DP)).coerceIn(0, maxOf(0, this@WirlKeyboardView.width - w))
            val top = maxOf(0, y - h + dp(6f))
            layout(left, top, left + w, top + h)
        }
        overlay.add(keyPreview)
    }

    private fun hidePreview() = overlay.remove(keyPreview)

    /** The outline icon drawn on a key in place of its label, or null for a text key. */
    private fun iconFor(action: KeyAction): Int? = when (action) {
        KeyAction.Emoji -> R.drawable.ic_keyboard_emoji
        KeyAction.Language -> R.drawable.ic_keyboard_language
        KeyAction.Delete -> R.drawable.ic_keyboard_delete
        KeyAction.Shift -> when (shiftMode) {
            ShiftState.Mode.OFF -> R.drawable.ic_keyboard_shift
            ShiftState.Mode.ONCE -> R.drawable.ic_keyboard_shift_on
            ShiftState.Mode.LOCKED -> R.drawable.ic_keyboard_shift_locked
        }
        // Enter shows what it does here, as on Gboard.
        KeyAction.Enter -> when (enterAction) {
            android.view.inputmethod.EditorInfo.IME_ACTION_SEND -> R.drawable.ic_keyboard_send
            android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH -> R.drawable.ic_keyboard_search
            android.view.inputmethod.EditorInfo.IME_ACTION_GO, android.view.inputmethod.EditorInfo.IME_ACTION_NEXT -> R.drawable.ic_keyboard_go
            android.view.inputmethod.EditorInfo.IME_ACTION_DONE -> R.drawable.ic_keyboard_done
            else -> R.drawable.ic_keyboard_return
        }
        else -> null
    }

    private fun describe(key: Key): String = when (key.action) {
        KeyAction.Shift -> context.getString(R.string.keyboard_shift)
        KeyAction.Delete -> context.getString(R.string.keyboard_delete)
        KeyAction.Enter -> context.getString(R.string.keyboard_enter)
        KeyAction.Space -> context.getString(R.string.keyboard_space)
        KeyAction.Language -> context.getString(R.string.keyboard_switch_language)
        KeyAction.Emoji -> context.getString(R.string.keyboard_emoji)
        else -> key.label
    }

    private fun startRepeat() {
        stopRepeat()
        val step = object : Runnable {
            override fun run() {
                listener.onKey(KeyAction.Delete)
                handler.postDelayed(this, REPEAT_MS)
            }
        }
        repeating = step
        handler.postDelayed(step, REPEAT_DELAY_MS)
    }

    private fun stopRepeat() {
        repeating?.let { handler.removeCallbacks(it) }
        repeating = null
    }

    private fun tap(v: View) {
        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }

    private fun rounded(colorId: Int, radiusDp: Float) = GradientDrawable().apply {
        cornerRadius = dp(radiusDp).toFloat()
        setColor(color(colorId))
    }

    private fun keyBackground(function: Boolean) = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), rounded(R.color.keyboard_key_pressed, 8f))
        addState(intArrayOf(), rounded(if (function) R.color.keyboard_key_function else R.color.keyboard_key, 8f))
    }

    // --- Emoji page -----------------------------------------------------------------------------

    private fun buildEmojiPage() {
        emojiPage.orientation = VERTICAL
        emojiGrid.layoutManager = GridLayoutManager(context, EMOJI_COLUMNS)
        emojiPage.addView(emojiGrid, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        emojiTabs.orientation = HORIZONTAL
        emojiPage.addView(emojiTabs, LayoutParams(LayoutParams.MATCH_PARENT, dp(KeyboardHeight.DEFAULT_DP + 6f)))
    }

    /** Shows the emoji page: [recent] first when there are any, otherwise the first category. */
    fun showEmoji(recent: List<String>) {
        stopRepeat()
        keys.visibility = GONE
        emojiPage.visibility = VISIBLE
        emojiTabs.removeAllViews()
        emojiTabs.gravity = Gravity.CENTER_VERTICAL
        emojiTabs.setPadding(dp(4f), 0, dp(4f), 0)
        // A flat bar like Gboard's: small outline icons, the open one in a soft pill with the accent colour.
        val categoryTabs = mutableListOf<ImageView>()
        fun select(selected: ImageView) = categoryTabs.forEach { tab ->
            val on = tab === selected
            tab.imageTintList = ColorStateList.valueOf(color(if (on) R.color.settings_accent else R.color.keyboard_key_text))
            tab.alpha = if (on) 1f else ICON_ALPHA
            tab.background = if (on) rounded(R.color.keyboard_key, 14f) else null
        }
        fun iconTab(icon: Int, description: String, category: Boolean, onTap: () -> Unit): ImageView = ImageView(context).apply {
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(color(R.color.keyboard_key_text))
            alpha = ICON_ALPHA
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(7f), dp(7f), dp(7f), dp(7f))
            contentDescription = description
            setOnClickListener { tap(it); if (category) select(this); onTap() }
            emojiTabs.addView(this, LayoutParams(0, dp(36f), 1f).apply { setMargins(dp(1f), 0, dp(1f), 0) })
            if (category) categoryTabs += this
        }
        emojiTabs.addView(
            TextView(context).apply {
                text = context.getString(R.string.keyboard_abc)
                gravity = Gravity.CENTER
                setTextColor(color(R.color.keyboard_key_text))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                background = keyBackground(true)
                contentDescription = context.getString(R.string.keyboard_back_to_letters)
                setOnClickListener { tap(it); listener.onKey(KeyAction.Emoji) }
            },
            LayoutParams(0, dp(36f), 1.4f).apply { marginEnd = dp(4f) },
        )
        val recentTab = iconTab(R.drawable.ic_emoji_tab_recent, context.getString(R.string.keyboard_emoji_recent), true) {
            fillEmoji(recent.ifEmpty { Emoji.CATEGORIES.first().emoji })
        }
        Emoji.CATEGORIES.forEachIndexed { i, category ->
            iconTab(CATEGORY_ICONS.getOrElse(i) { R.drawable.ic_keyboard_emoji }, category.icon, true) { fillEmoji(category.emoji) }
        }
        iconTab(R.drawable.ic_keyboard_delete, context.getString(R.string.keyboard_delete), false) { listener.onKey(KeyAction.Delete) }
        select(if (recent.isNotEmpty()) recentTab else categoryTabs[1])
        fillEmoji(recent.ifEmpty { Emoji.CATEGORIES.first().emoji })
    }

    private fun fillEmoji(list: List<String>) {
        emojiGrid.adapter = EmojiAdapter(list)
        emojiGrid.scrollToPosition(0)
    }

    private inner class EmojiAdapter(private val list: List<String>) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val cell = TextView(parent.context).apply {
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48f))
                background = StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_pressed), rounded(R.color.keyboard_key_pressed, 8f))
                }
            }
            return object : RecyclerView.ViewHolder(cell) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val emoji = list[position]
            (holder.itemView as TextView).apply {
                text = emoji
                setOnClickListener { tap(it); listener.onEmoji(emoji) }
            }
        }

        override fun getItemCount(): Int = list.size
    }

    // --- The Wirl button --------------------------------------------------------------------------

    /** A tap records or stops; a swipe up or down switches language; sliding left while recording cancels. As on the bubble. */
    private inner class WirlButtonTouch : OnTouchListener {
        private var downX = 0f
        private var downY = 0f
        private var swiped = false
        private var moved = false
        private var armed = false

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    swiped = false
                    moved = false
                    armed = false
                    v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(80).start()
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (abs(dx) > dp(8f) || abs(dy) > dp(8f)) moved = true
                    if (recording && !swiped && dx < 0 && abs(dx) > abs(dy)) {
                        // The button follows the finger left; past the threshold it ticks once, like the bubble's track.
                        wirlBox.translationX = maxOf(dx, -dp(KeyboardSlide.TRAVEL_DP).toFloat())
                        val nowArmed = KeyboardSlide.cancels(dx, dy, dp(KeyboardSlide.CANCEL_DP).toFloat())
                        if (nowArmed != armed) {
                            armed = nowArmed
                            setTrackArmed(armed)
                            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                    } else if (!swiped && wirlBox.translationX == 0f) {
                        val step = QuickSwitch.stepFor(dx, dy, dp(SWIPE_DP).toFloat())
                        if (step != 0) {
                            swiped = true
                            tap(v)
                            listener.onWirlSwipe(step)
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                    wirlBox.animate().translationX(0f).setDuration(120).start()
                    if (armed) setTrackArmed(false)
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    when {
                        e.actionMasked != MotionEvent.ACTION_UP -> Unit
                        recording && KeyboardSlide.cancels(dx, dy, dp(KeyboardSlide.CANCEL_DP).toFloat()) -> listener.onWirlCancel()
                        !swiped && !moved -> { tap(v); listener.onWirlTap() }
                    }
                }
            }
            return true
        }
    }

    companion object {
        /** As thin as Gboard's toolbar. */
        const val STRIP_DP = 44f
        /** The strip's and emoji tabs' icons are a touch softer than the key labels, as on Gboard. */
        const val ICON_ALPHA = 0.8f

        /** How much wider than its key the held-key preview is, on each side. */
        const val PREVIEW_EXTRA_DP = 4f

        /** The emoji page's category tabs, in the order of [Emoji.CATEGORIES]. */
        val CATEGORY_ICONS = listOf(
            R.drawable.ic_keyboard_emoji,
            R.drawable.ic_emoji_tab_people,
            R.drawable.ic_emoji_tab_hearts,
            R.drawable.ic_emoji_tab_nature,
            R.drawable.ic_emoji_tab_food,
            R.drawable.ic_emoji_tab_activity,
            R.drawable.ic_emoji_tab_travel,
            R.drawable.ic_emoji_tab_objects,
            R.drawable.ic_emoji_tab_symbols,
        )

        /** About the size of Gboard's microphone button. */
        const val BUTTON_DP = 34f

        /** Ask and Say are the same pill: this wide, [BUTTON_DP] tall, [PILL_GAP_DP] apart. */
        const val PILL_W_DP = 66f
        const val PILL_GAP_DP = 8f
        const val FACE_DP = 20f

        /** Room right of the Say pill for the language badge that hangs off its corner. */
        const val BADGE_ROOM_DP = 6f

        /** Five rows of keys with their margins: the emoji page takes the same height, so nothing jumps. */
        fun keysAreaDp(keyDp: Float) = 5 * (keyDp + 6f)
        const val EMOJI_COLUMNS = 8
        /** A shorter swipe than on the bubble: the strip is low on the screen. */
        const val SWIPE_DP = 28f
        const val REPEAT_DELAY_MS = 400L
        const val REPEAT_MS = 50L
    }
}
