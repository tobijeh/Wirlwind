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
        /** The Say pill was tapped (or let go after a hold): start dictating, or send it. */
        fun onWirlTap()
        /** A swipe up (1) or down (-1) on the Wirl button: the next or previous language. */
        fun onWirlSwipe(step: Int)
        /** The clipboard chip was tapped: paste what was copied. */
        fun onClipTap()
        /** The ?123 / ABC key was long-pressed: open Wirl's settings. */
        fun onSettingsTap()
        /** The clipboard button (or ABC on the clipboard page) was tapped: open or close the clipboard page. */
        fun onClipboardTap()
        /** A card on the clipboard page was tapped: paste it. */
        fun onClipItemTap(entry: ClipEntry) = Unit
        /** Pin or unpin a card (from its long-press actions). */
        fun onClipItemPin(entry: ClipEntry, pinned: Boolean) = Unit
        /** Delete a card (from its long-press actions). */
        fun onClipItemDelete(entry: ClipEntry) = Unit
        /** The clipboard page's "Allow" for showing recent screenshots. */
        fun onClipAllowScreenshots() = Unit
        /** A small picture for an image card, delivered on the main thread (null if it can't be read). */
        fun clipThumbnail(entry: ClipEntry, done: (android.graphics.Bitmap?) -> Unit) = done(null)
        /** Ask's photo button was tapped: open or close the photos page. */
        /** A photo on the photos page was tapped: attach it to the next Ask. */
        fun onAttachPick(entry: ClipEntry) = Unit
        /** The photo chip was tapped: attach the suggested photo, or remove the attached one. */
        fun onAttachChipTap() = Unit
        /** The Ask pill was tapped (or let go after a hold): speak an instruction for Claude about the text, or send it. */
        fun onAskTap()
        /** The undo button was tapped: take back Wirl's last change (dictated text, or Claude's edit). */
        fun onUndoTap()
        /** The ✕ was tapped: cancel the recording, or Claude's work, whether Say or Ask. Nothing is typed or changed. */
        fun onCancelTap()
        /** A word in the suggestion strip was tapped. [asTyped] is true for the word exactly as typed (keep it). */
        fun onSuggestionTap(word: String, asTyped: Boolean) = Unit
        /** Ask was held while [askHoldCleans]: clean up the text in the box, with nothing to say. */
        fun onAskHold() = Unit

        /** A finger went down on a character key, [offset] rows below the key's centre (for [TouchLift]). */
        fun onKeyTouched(offset: Float) = Unit

        /** A swipe up on the folded strip: open the full keyboard again. */
        fun onStripSwipeUp() = Unit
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
     * Ask and Say: two matching pills. Hold to speak and let go to send, or tap to start and tap again to send; ✕ cancels.
     * Say (purple) is dictation, the Wirl button. Ask (grey) speaks an instruction for Claude about the text.
     */
    private val say = Pill(R.color.bubble_fill, null, R.drawable.ic_keyboard_say, R.string.keyboard_say, R.string.keyboard_wirl_button)
    private val ask = Pill(R.color.keyboard_key_function, R.color.settings_accent, R.drawable.ic_keyboard_ask, R.string.keyboard_ask, R.string.keyboard_ask_claude)
    internal val sayPill: LinearLayout get() = say.root
    internal val sayLabel: TextView get() = say.label
    internal val askButton: LinearLayout get() = ask.root

    /** Holding Ask cleans up the text at once (true, the default), or listens while held (false, walkie-talkie). */
    var askHoldCleans = true
    internal val askIcon: ImageView get() = ask.glyph

    /** True when the recording (and the work after it) belongs to Ask: that pill lights up, not Say. Set by the service. */
    var askActive = false

    /** In the strip's left corner, next to the clipboard: undoes Wirl's last change (dictated text, or Claude's edit). */
    internal val undoButton = ImageView(context)

    /** The letter shown above a key while it's held, as on Gboard, since the finger covers the key. */
    internal val keyPreview = TextView(context)

    /** Shift's state, drawn on its key: an outline arrow, filled for one capital, and underlined when locked. */
    private var shiftMode = ShiftState.Mode.OFF

    /** What enter does in this field (an EditorInfo action), drawn on its key; null types a new line. */
    private var enterAction: Int? = null

    /** A recently copied text or image: tap to paste it (Gboard's clipboard chip). Hidden when there's nothing recent. */
    /** The photo on the strip: a suggested one (tap attaches it) or the attached one (tap removes it). */
    internal val attachChip = LinearLayout(context)
    private val attachThumb = ImageView(context)
    internal val attachText = TextView(context)
    private val attachIcon = ImageView(context)
    /** Whether the clipboard page is showing, and whether a photo is attached: they tint the coil button. */
    private var pageOpen = false
    private var attachedNow = false
    internal val clipChip = LinearLayout(context)
    internal val clipThumb = android.widget.ImageView(context)
    internal val clipText = TextView(context)
    internal val status = TextView(context)
    /** Word suggestions while typing, in place of the strip's left side (the pills stay). */
    internal val suggestionBar = LinearLayout(context)
    /** The strip's left side: clipboard or ✕, undo, the clipboard chip and the status line. */
    private val stripStart = LinearLayout(context)
    /**
     * The key rows. A finger lands a little below where its owner aims (the touch point is the pad's centre, the eye aims
     * with the tip), so a press meant for O came out as L. Touches are moved up by [touchLift] of a row before they find
     * their key, never above the top row. The keyboard learns the person's own offset ([TouchLift]).
     */
    internal val keys = object : LinearLayout(context) {
        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            val full = dp((keyHeightDp + 2 * KEY_GAP_DP) * touchLift).toFloat()
            val bottomRowTop = if (childCount > 1) getChildAt(childCount - 1).top.toFloat() else Float.MAX_VALUE
            val lift = TouchLift.liftFor(ev.getY(ev.actionIndex), full, bottomRowTop)
            liftNow = lift
            liftFull = lift >= full - 0.5f
            ev.offsetLocation(0f, -lift)
            return super.dispatchTouchEvent(ev).also { ev.offsetLocation(0f, lift) }
        }
    }
    /** Everything under the strip: the keys, the emoji page and the clipboard page. */
    internal val body = LinearLayout(context)

    internal val emojiPage = LinearLayout(context)
    private val emojiGrid = RecyclerView(context)
    internal val emojiTabs = LinearLayout(context)
    /** The clipboard page: copies and screenshots from the last hour, and pinned items. */
    internal val clipPage = LinearLayout(context)
    internal val clipGrid = RecyclerView(context)
    private val handler = Handler(Looper.getMainLooper())
    private var repeating: Runnable? = null

    /** True while recording, from either pill: the next tap (or letting go after a hold) sends. ✕ cancels. */
    var recording = false

    /** How tall each key is, from Settings › Keyboard. The emoji page follows it, so nothing jumps. */
    var keyHeightDp = KeyboardHeight.DEFAULT_DP.toFloat()
        set(value) {
            field = value
            emojiPage.layoutParams = emojiPage.layoutParams?.apply { height = dp(keysAreaDp(value)) }
            clipPage.layoutParams = clipPage.layoutParams?.apply { height = dp(keysAreaDp(value)) }
        }

    init {
        orientation = VERTICAL
        setBackgroundColor(color(R.color.keyboard_bg))
        // Keys keep the same left-to-right order in Hebrew, as on Gboard.
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        setPadding(dp(4f), 0, dp(4f), dp(BOTTOM_DP))
        // From Android 15 the keyboard's window reaches under the navigation bar, where the system draws its own
        // buttons (hide keyboard, switch keyboard). Keep the keys above it, as Gboard does, so nothing covers them.
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(this) { v, insets ->
            val bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars())
            v.setPadding(dp(4f) + bars.left, 0, dp(4f) + bars.right, dp(BOTTOM_DP) + bars.bottom)
            insets
        }
        addView(buildStrip(), LayoutParams(LayoutParams.MATCH_PARENT, dp(STRIP_DP)))
        keys.orientation = VERTICAL
        body.orientation = VERTICAL
        body.addView(keys, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        buildEmojiPage()
        emojiPage.visibility = GONE
        body.addView(emojiPage, LayoutParams(LayoutParams.MATCH_PARENT, dp(keysAreaDp(keyHeightDp))))
        buildClipPage()
        clipPage.visibility = GONE
        body.addView(clipPage, LayoutParams(LayoutParams.MATCH_PARENT, dp(keysAreaDp(keyHeightDp))))
        addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    /**
     * Folded: only the strip shows, as a dictation carries on after Back or the hide-keyboard button (the keys, emoji and
     * clipboard pages are put away until it sends or is cancelled).
     */
    var folded: Boolean
        get() = foldedState
        set(value) = setFolded(value, animate = true)

    /**
     * Folds or unfolds the keys. [animate] slides them; without it they change at once, as when the keyboard comes
     * back after an app hid it (it should reappear already folded, not play the fold again).
     */
    fun setFolded(value: Boolean, animate: Boolean) {
        val changed = foldedState != value
        foldedState = value
        invalidate()
        foldAnimator?.cancel()
        foldAnimator = null
        // Folding and unfolding slide: the keys shrink down into the strip, or grow back up out of it, rather than
        // vanishing in one frame. Not when the view isn't on screen yet, or the phone's animations are off.
        if (!animate || !changed || !isAttachedToWindow || !isLaidOut || !android.animation.ValueAnimator.areAnimatorsEnabled()) {
            settleBody(value)
            return
        }
        val from = if (body.visibility == VISIBLE) body.height else 0
        val to = if (value) 0 else {
            body.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            body.measuredHeight
        }
        body.visibility = VISIBLE
        body.layoutParams.height = from
        body.requestLayout()
        foldAnimator = android.animation.ValueAnimator.ofInt(from, to).apply {
            duration = FOLD_MS
            interpolator = android.view.animation.DecelerateInterpolator(1.6f)
            addUpdateListener {
                body.layoutParams.height = it.animatedValue as Int
                body.alpha = if (to >= from) it.animatedFraction else 1f - it.animatedFraction
                body.requestLayout()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: android.animation.Animator) { cancelled = true }
                override fun onAnimationEnd(animation: android.animation.Animator) { if (!cancelled) settleBody(folded) }
            })
            start()
        }
    }

    private var foldedState = false

    private var foldAnimator: android.animation.ValueAnimator? = null

    /** The keys' final state, folded away or fully open, with no animation in between. */
    private fun settleBody(folded: Boolean) {
        body.layoutParams.height = LayoutParams.WRAP_CONTENT
        body.alpha = 1f
        body.visibility = if (folded) GONE else VISIBLE
        body.requestLayout()
    }

    /** The small handle drawn at the top of the folded strip, which says it can be swiped up. */
    private val handlePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.settings_text_secondary)
        alpha = 140
    }

    override fun dispatchDraw(canvas: android.graphics.Canvas) {
        super.dispatchDraw(canvas)
        if (!folded) return
        val w = dp(HANDLE_W_DP).toFloat()
        val h = dp(HANDLE_H_DP).toFloat()
        val left = (width - w) / 2f
        val top = dp(HANDLE_TOP_DP).toFloat()
        canvas.drawRoundRect(left, top, left + w, top + h, h / 2f, h / 2f, handlePaint)
    }

    /** Where a touch on the folded strip went down, and whether it started on a pill (Say's own swipe switches language). */
    private var foldDownY = Float.NaN
    private var foldSwiped = false

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (folded) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    foldSwiped = false
                    foldDownY = if (onPill(ev)) Float.NaN else ev.y
                }
                MotionEvent.ACTION_MOVE -> if (!foldSwiped && !foldDownY.isNaN() && foldDownY - ev.y > dp(SWIPE_OPEN_DP)) {
                    foldSwiped = true
                    // The strip's buttons under the finger don't get a tap out of it.
                    val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                    super.dispatchTouchEvent(cancel)
                    cancel.recycle()
                    listener.onStripSwipeUp()
                    return true
                }
            }
            if (foldSwiped) return true
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun onPill(ev: MotionEvent): Boolean = listOf(sayPill, askButton).any { pill ->
        if (pill.parent == null || pill.width == 0) return@any false
        val r = android.graphics.Rect(0, 0, pill.width, pill.height)
        offsetDescendantRectToMyCoords(pill, r)
        // A little slack around the pill, since a swipe on Say often starts just beside it.
        r.inset(-dp(6f), -dp(6f))
        r.contains(ev.x.toInt(), ev.y.toInt())
    }

    /** The strip above the keys, as thin as Gboard's: the status line (with the dictation language), and the Wirl button on the right. */
    private fun buildStrip(): View {
        val strip = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // No padding on the right: Say lines up with the keys' right edge (its badge room is the only gap), which leaves
            // more of the strip for word suggestions.
            setPadding(dp(4f), 0, 0, 0)
        }
        status.apply {
            setTextColor(color(R.color.settings_text_secondary))
            // Two short lines fit the strip, so Ask's steps can quote what it heard.
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setLineSpacing(0f, 0.95f)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(8f), 0, dp(8f), 0)
        }
        // One button for the clipboard and Ask's photos: the coil, in Ask's purple. Its page is the clipboard, with a small row
        // of recent photos to attach for Ask at the top.
        stripIcon(clipboardButton, R.drawable.ic_keyboard_context, R.string.keyboard_clipboard_open) { listener.onClipboardTap() }
        // The strip's icon buttons sit close together, as on Gboard's toolbar: no gaps between them.
        stripStart.addView(clipboardButton, LayoutParams(dp(STRIP_ICON_W_DP), dp(BUTTON_DP)))
        // It's Ask's button, so it wears Ask's colour.
        stripIcon(cancelButton, R.drawable.ic_keyboard_close, R.string.keyboard_cancel) { listener.onCancelTap() }
        // ✕ is a small grey disc, so it reads as a button at a glance.
        cancelButton.alpha = 1f
        cancelButton.background = android.graphics.drawable.RippleDrawable(
            ColorStateList.valueOf(color(R.color.keyboard_key_pressed)),
            android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(color(R.color.keyboard_key_function))
            },
            null,
        )
        cancelButton.visibility = GONE
        stripStart.addView(cancelButton, LayoutParams(dp(BUTTON_DP), dp(BUTTON_DP)).apply { marginEnd = dp(2f) })
        setClipboardAvailable(false)
        stripIcon(undoButton, R.drawable.ic_keyboard_undo, R.string.keyboard_undo_last) { listener.onUndoTap() }
        stripStart.addView(undoButton, LayoutParams(dp(STRIP_ICON_W_DP), dp(BUTTON_DP)).apply { marginEnd = dp(4f) })
        setUndoAvailable(false)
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
        stripStart.addView(clipChip, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        attachChip.apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4f), dp(4f), dp(8f), dp(4f))
            background = rounded(R.color.keyboard_key, 14f)
            visibility = GONE
            setOnClickListener { tap(this); listener.onAttachChipTap() }
        }
        attachThumb.apply {
            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) =
                    outline.setRoundRect(0, 0, view.width, view.height, dp(4f).toFloat())
            }
            visibility = GONE
        }
        attachChip.addView(attachThumb, LayoutParams(dp(24f), dp(24f)).apply { marginEnd = dp(6f) })
        attachText.apply {
            setTextColor(color(R.color.keyboard_key_text))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 1
        }
        attachChip.addView(attachText, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        attachIcon.apply {
            imageTintList = ColorStateList.valueOf(color(R.color.keyboard_key_text))
            alpha = ICON_ALPHA
        }
        attachChip.addView(attachIcon, LayoutParams(dp(16f), dp(16f)).apply { marginStart = dp(4f) })
        stripStart.addView(attachChip, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = dp(4f) })
        stripStart.addView(status, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        stripStart.orientation = HORIZONTAL
        stripStart.gravity = Gravity.CENTER_VERTICAL
        strip.addView(stripStart, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        suggestionBar.orientation = HORIZONTAL
        suggestionBar.gravity = Gravity.CENTER_VERTICAL
        suggestionBar.visibility = GONE
        strip.addView(suggestionBar, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(4f) })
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
        say.root.setOnTouchListener(PillTouch(forSay = true))
        ask.root.setOnTouchListener(PillTouch(forSay = false))
        // For TalkBack and switch access, which click rather than touch: a click starts or sends.
        say.root.setOnClickListener { if (!say.off) listener.onWirlTap() }
        ask.root.setOnClickListener { if (!ask.off) listener.onAskTap() }
        // The badge hangs off Say's top-right corner.
        wirlBox.clipChildren = false
        wirlBox.addView(sayPill, FrameLayout.LayoutParams(pillW, size, Gravity.CENTER_VERTICAL or Gravity.START))
        wirlBox.addView(languageBadge, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(13f), Gravity.TOP or Gravity.END))
        // Ask, then Say, on the right: the same pill, [PILL_GAP_DP] apart.
        val pills = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
        }
        pills.addView(askButton, LayoutParams(pillW, size).apply { marginEnd = dp(PILL_GAP_DP) })
        pills.addView(wirlBox, LayoutParams(pillW + dp(BADGE_ROOM_DP), size))
        strip.clipChildren = false
        strip.addView(pills, LayoutParams(LayoutParams.WRAP_CONTENT, size))
        return strip
    }

    /** A round, flat icon button in the strip, tinted like the key labels. */
    private fun stripIcon(view: ImageView, icon: Int, description: Int, onTap: () -> Unit) = view.apply {
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(color(R.color.keyboard_key_text))
        alpha = ICON_ALPHA
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(dp(6f), dp(7f), dp(6f), dp(7f))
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
        // A quiet word next to the icon: regular weight, a touch smaller than the keys' labels.
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        typeface = android.graphics.Typeface.create(typeface, android.graphics.Typeface.NORMAL)
        maxLines = 1
        includeFontPadding = false
    }

    /**
     * The active pill's state, as the bubble's: light while recording (its word becomes "Stop"), a spinner while working,
     * green with a check when done. The other pill rests. Which is active is [askActive].
     */
    fun setWirlState(state: BubbleView.State) {
        val (active, other) = if (askActive) ask to say else say to ask
        active.setState(state)
        active.setOff(false)
        other.setState(BubbleView.State.IDLE)
        // While one pill listens or works, the other is off: greyed out, and a tap on it does nothing.
        val busy = state == BubbleView.State.RECORDING || state == BubbleView.State.BUSY
        other.setOff(busy)
        other.root.alpha = if (busy) OFF_ALPHA else other.restingAlpha()
        active.root.alpha = 1f
    }

    /** Shows the dictation language (EN, 粵…) in place of Say's word for about a second, after a switch. */
    fun flashTag(tag: String) = say.flash(tag)

    /** Ask didn't understand the instruction: its pill says so for a couple of seconds, and nothing was changed. */
    fun flashAskUnsure() = ask.showUnsure(UNSURE_MS)

    /** Shows ✕ in the clipboard button's place (while recording or working), or puts the clipboard button back. */
    fun showCancel(shown: Boolean) {
        cancelButton.visibility = if (shown) VISIBLE else GONE
        clipboardButton.visibility = if (shown) GONE else VISIBLE
    }

    /**
     * Shows the photo chip: the attached photo ([attached]: its [thumbnail] and a ✕, tap removes it) or a suggested one (its
     * [thumbnail] and [label], tap attaches it); or hides it (null).
     */
    fun showAttachment(label: String?, thumbnail: android.graphics.Bitmap? = null, attached: Boolean = false) {
        attachChip.visibility = if (label == null) GONE else VISIBLE
        attachText.text = label.orEmpty()
        // Attached: just the picture and a ✕, to leave the strip room. Suggested: the picture and its word, tap to attach.
        attachText.visibility = if (attached) GONE else VISIBLE
        attachIcon.visibility = if (attached) VISIBLE else GONE
        attachThumb.setImageBitmap(thumbnail)
        attachThumb.visibility = if (thumbnail == null) GONE else VISIBLE
        attachIcon.setImageResource(R.drawable.ic_keyboard_close)
        attachChip.contentDescription = context.getString(if (attached) R.string.keyboard_attach_remove else R.string.keyboard_attach_suggest)
        attachChip.background = rounded(if (attached) R.color.keyboard_key_function else R.color.keyboard_key, 14f)
        attachedNow = attached && label != null
        tintPageButtons()
    }

    /** The clipboard button is accent-tinted while its page is open; Ask's photo button has a soft pill while its page is open or a photo is given. */
    private fun tintPageButtons() {
        // Always Ask's purple; a soft pill behind it while its page is open or a photo is attached.
        clipboardButton.imageTintList = ColorStateList.valueOf(color(R.color.settings_accent))
        val lit = pageOpen || attachedNow
        clipboardButton.background = android.graphics.drawable.RippleDrawable(
            ColorStateList.valueOf(color(R.color.keyboard_key_pressed)),
            if (lit) rounded(R.color.keyboard_key_function, BUTTON_DP / 2) else null,
            android.graphics.drawable.ShapeDrawable(android.graphics.drawable.shapes.OvalShape()),
        )
    }

    /** Dims the Say pill when dictation can't start here. */
    fun setSayAvailable(available: Boolean) {
        say.available = available
        if (say.state == BubbleView.State.IDLE && !recording) say.root.alpha = say.restingAlpha()
    }

    /** Dims Ask when it can't be used here (a password field, or no speech model). */
    fun setAskAvailable(available: Boolean) {
        ask.available = available
        if (ask.state == BubbleView.State.IDLE && !recording) ask.root.alpha = ask.restingAlpha()
    }

    /** Dims the undo button when there's nothing of Wirl's to undo. */
    fun setUndoAvailable(available: Boolean) {
        undoButton.isEnabled = available
        undoButton.alpha = if (available) ICON_ALPHA else ICON_ALPHA * 0.35f
    }

    /** Dims the clipboard button when there's nothing to paste. */
    fun setClipboardAvailable(available: Boolean) {
        clipboardButton.isEnabled = available
        clipboardButton.alpha = if (available) 1f else 0.35f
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
        clipPage.visibility = GONE
        showClipboardOpen(false)
        keys.visibility = VISIBLE
        // Capitals going on or off (after a sentence's first letter, or at a new sentence) only relabel the keys. A
        // rebuild would drop a finger already on the next key, so fast typing lost letters.
        if (keys.childCount == rows.size && sameLayout(shownRows, rows)) {
            relabel(shownRows, rows)
            shownRows = rows
            return
        }
        shownRows = rows
        keys.removeAllViews()
        for (row in rows) {
            val line = LinearLayout(context).apply { orientation = HORIZONTAL }
            // Keys touch edge to edge, with the rounded key drawn inset: a tap between two keys still lands on one.
            // A gap at a row's end (the half-key indent of A–L) belongs to the key next to it.
            row.forEachIndexed { index, key ->
                val view = if (key.action == KeyAction.Gap) gapView(row, index) else keyView(key)
                line.addView(view, LayoutParams(0, dp(keyHeightDp + 2 * KEY_GAP_DP), key.weight))
            }
            keys.addView(line, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
    }

    /** The share of a row a touch is moved up, learned as the person types ([TouchLift]). */
    var touchLift = TouchLift.START

    /** The lift the current touch got, and whether it was the full amount (not cut short at the top row). */
    private var liftNow = 0f
    private var liftFull = true

    /** The rows on screen, to tell a change of capitals from a new layout. */
    private var shownRows: List<List<Key>> = emptyList()

    /** The same keys in the same places, apart from what the character keys type (case, 1 / !) and the shift key's look. */
    private fun sameLayout(a: List<List<Key>>, b: List<List<Key>>): Boolean =
        a.size == b.size && a.indices.all { r ->
            a[r].size == b[r].size && a[r].indices.all { i ->
                val x = a[r][i]
                val y = b[r][i]
                x.weight == y.weight && x.function == y.function && x.hint == y.hint && x.longPress == y.longPress && when {
                    // A letter's case, or the number row's shifted symbols (1 / !).
                    x.action is KeyAction.Text && y.action is KeyAction.Text -> true
                    else -> x.action == y.action
                }
            }
        }

    /** Updates the keys in place: new letters (and what they type), and the shift and enter icons. */
    private fun relabel(old: List<List<Key>>, new: List<List<Key>>) {
        for (r in new.indices) {
            val line = keys.getChildAt(r) as? ViewGroup ?: continue
            for (i in new[r].indices) {
                val key = new[r][i]
                val view = line.getChildAt(i) ?: continue
                when {
                    key.action is KeyAction.Text -> {
                        view.setTag(R.id.keyboard_key, key)
                        val label = view as? TextView ?: (view as? ViewGroup)?.getChildAt(0) as? TextView
                        label?.setTag(R.id.keyboard_key, key)
                        if (key != old[r][i]) label?.text = key.label
                        view.contentDescription = describe(key)
                    }
                    key.action == KeyAction.Shift || key.action == KeyAction.Enter ->
                        iconFor(key.action)?.let { (view as? ImageView)?.setImageResource(it) }
                }
            }
        }
    }

    /** The key a view types now: it changes in place when capitals go on or off. */
    private fun keyOf(view: View, fallback: Key): Key = view.getTag(R.id.keyboard_key) as? Key ?: fallback

    /**
     * Touch on a letter, number or symbol: it types when the finger lifts, wherever it has slid to, so a quick tap that
     * rolls onto the next key still counts. Holding shows the letter above the finger, and a key with a hold action
     * (the comma's emoji) does it after the long-press time.
     */
    private inner class TextKeyTouch(private val fallback: Key) : OnTouchListener {
        private var heldDone = false
        private var pressed: View? = null
        private val hold = Runnable {
            val v = pressed ?: return@Runnable
            val held = keyOf(v, fallback).longPress ?: return@Runnable
            heldDone = true
            hidePreview()
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            listener.onKey(held)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    heldDone = false
                    pressed = v
                    v.isPressed = true
                    val key = keyOf(v, fallback)
                    if (key.label.length == 1) showPreview(v, key.label)
                    // Where the finger really landed, against the key's centre, for learning this person's aim.
                    if (liftFull && v.height > 0) listener.onKeyTouched((e.y + liftNow - v.height / 2f) / v.height)
                    if (key.longPress != null) handler.postDelayed(hold, android.view.ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(hold)
                    v.isPressed = false
                    hidePreview()
                    if (!heldDone) {
                        tap(v)
                        listener.onKey(keyOf(v, fallback).action)
                    }
                    pressed = null
                }
                MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(hold)
                    v.isPressed = false
                    hidePreview()
                    pressed = null
                }
            }
            return true
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    /** An empty end of a row: taps go to the nearest key in that row, so the edge isn't dead. */
    private fun gapView(row: List<Key>, index: Int): View {
        val neighbour = (if (index == 0) row.drop(1) else row.take(index).reversed()).firstOrNull { it.action != KeyAction.Gap }
            ?: return View(context)
        return View(context).apply {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            setOnClickListener { tap(this); listener.onKey(neighbour.action) }
        }
    }

    private fun keyView(key: Key): View {
        if (key.action == KeyAction.Gap) return View(context)
        if (key.hint != null) return hintedKey(key)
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
                // The language name on the space bar is small and soft, as on Gboard.
                if (key.action == KeyAction.Space) {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    alpha = 0.7f
                }
            }
        }
        return view.apply {
            background = android.graphics.drawable.InsetDrawable(keyBackground(key.function), dp(KEY_GAP_DP))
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
                // Tap for a space; hold or swipe sideways for the next keyboard language.
                KeyAction.Space -> {
                    setOnTouchListener(SpaceTouch())
                    androidx.core.view.ViewCompat.addAccessibilityAction(this, context.getString(R.string.keyboard_switch_language)) { _, _ ->
                        listener.onKey(KeyAction.Language); true
                    }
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
                    setTag(R.id.keyboard_key, key)
                    // Screen readers and tests click; fingers go through the touch listener below.
                    setOnClickListener { tap(it); listener.onKey(keyOf(it, key).action) }
                    // Holding the comma opens emoji, as on Gboard.
                    key.longPress?.let { held ->
                        setOnLongClickListener {
                            hidePreview()
                            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            listener.onKey(held)
                            true
                        }
                    }
                    setOnTouchListener(TextKeyTouch(key))
                }
            }
        }
    }

    /**
     * A key with a small outline icon in its corner for what holding it does (the comma's emoji). The frame takes the
     * touches; the label sits inside.
     */
    private fun hintedKey(key: Key): View {
        val plain = keyView(key.copy(hint = null))
        val frame = FrameLayout(context)
        frame.background = plain.background
        plain.background = null
        frame.contentDescription = plain.contentDescription
        plain.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        frame.addView(plain, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        frame.addView(
            ImageView(context).apply {
                setImageResource(iconFor(key.longPress ?: KeyAction.Emoji) ?: R.drawable.ic_keyboard_emoji)
                imageTintList = ColorStateList.valueOf(color(R.color.keyboard_key_text))
                alpha = 0.55f
            },
            FrameLayout.LayoutParams(dp(11f), dp(11f), Gravity.TOP or Gravity.END).apply { setMargins(0, dp(KEY_GAP_DP + 4f), dp(KEY_GAP_DP + 5f), 0) },
        )
        // The label view keeps the tap, long press and preview; the frame passes its touches on.
        frame.setOnTouchListener { _, e -> plain.dispatchTouchEvent(e).also { frame.isPressed = plain.isPressed } }
        // Screen readers and tests click the frame itself.
        frame.setOnClickListener { plain.performClick() }
        frame.setOnLongClickListener { plain.performLongClick() }
        return frame
    }

    /** The space bar: a tap types a space; a hold or a sideways swipe switches to the next of the user's keyboard languages. */
    private inner class SpaceTouch : OnTouchListener {
        private var downX = 0f
        private var swiped = false
        private var held = false
        private var target: View? = null
        private val hold = Runnable {
            if (swiped) return@Runnable
            held = true
            target?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            listener.onKey(KeyAction.Language)
        }

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.x; swiped = false; held = false; target = v
                    v.isPressed = true
                    handler.postDelayed(hold, SPACE_HOLD_MS)
                }
                MotionEvent.ACTION_MOVE -> if (!swiped && !held && abs(e.x - downX) >= dp(SPACE_SWIPE_DP)) {
                    swiped = true
                    handler.removeCallbacks(hold)
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    listener.onKey(KeyAction.Language)
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(hold)
                    v.isPressed = false
                    if (!swiped && !held) { tap(v); listener.onKey(KeyAction.Space) }
                }
                MotionEvent.ACTION_CANCEL -> { handler.removeCallbacks(hold); v.isPressed = false }
            }
            return true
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
        clipPage.visibility = GONE
        showClipboardOpen(false)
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

    // --- Clipboard page -------------------------------------------------------------------------

    private fun buildClipPage() {
        clipPage.orientation = VERTICAL
        clipGrid.clipToPadding = false
        clipGrid.setPadding(dp(2f), dp(4f), dp(2f), dp(4f))
        clipPage.addView(clipGrid, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        // No bottom bar: the clipboard button in the strip opens and closes this page, like a toggle.
    }

    /**
     * Shows word suggestions in the strip while a word is typed, or the usual strip again (null). As on Gboard the best
     * word is in the middle; when the word will be corrected, the middle one (bold) is the correction and the word as
     * typed is on the left, in quotes, to keep it.
     */
    fun showSuggestions(suggestions: Speller.Suggestions?) {
        val show = suggestions != null && suggestions.words.isNotEmpty()
        stripStart.visibility = if (show) GONE else VISIBLE
        suggestionBar.visibility = if (show) VISIBLE else GONE
        suggestionBar.removeAllViews()
        if (!show) return
        val s = suggestions!!
        val words = s.words
        val slots: List<Triple<String, String, Boolean>?> = if (s.correction != null) {
            listOf(
                Triple("\u201C${s.typed}\u201D", s.typed, true),
                Triple(s.correction, s.correction, false),
                words.drop(1).firstOrNull()?.let { Triple(it, it, false) },
            )
        } else {
            listOf(words.getOrNull(1), words.getOrNull(0), words.getOrNull(2)).map { w -> w?.let { Triple(it, it, it == s.typed) } }
        }
        slots.forEachIndexed { i, slot ->
            if (i > 0) suggestionBar.addView(View(context).apply { setBackgroundColor(color(R.color.keyboard_key_function)) }, LayoutParams(dp(1f), dp(18f)))
            suggestionBar.addView(
                TextView(context).apply {
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setTextColor(color(R.color.keyboard_key_text))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    if (slot != null) {
                        text = slot.first
                        // The word that will go in when the word ends is bold, as on Gboard.
                        if (i == 1 && s.correction != null) setTypeface(typeface, android.graphics.Typeface.BOLD)
                        contentDescription = if (slot.third && s.correction != null) context.getString(R.string.keyboard_suggestion_keep, slot.second) else slot.second
                        background = StateListDrawable().apply {
                            addState(intArrayOf(android.R.attr.state_pressed), rounded(R.color.keyboard_key_pressed, 8f))
                        }
                        setOnClickListener { tap(it); listener.onSuggestionTap(slot.second, slot.third) }
                    }
                },
                LayoutParams(0, LayoutParams.MATCH_PARENT, 1f),
            )
        }
    }

    /** The clipboard button is accent-tinted while its page is open, like the open emoji tab. */
    private fun showClipboardOpen(open: Boolean) {
        pageOpen = open
        tintPageButtons()
    }

    /** The card whose Pin / Delete actions are showing (after a long press), if any. */
    private var clipActionsFor: String? = null

    /**
     * Shows the clipboard page in place of the keys: the last copies and screenshots, newest first, then pinned items. When
     * screenshots can't be read yet, a card offers to allow them ([screenshotsAllowed]).
     */
    fun showClipboard(page: ClipHistory.Page, screenshotsAllowed: Boolean, photos: List<ClipEntry> = emptyList()) {
        val rows = mutableListOf<ClipRow>()
        // Two sections built the same way: a heading, one line with a small Ask chip saying how Ask uses it, then the row.
        // The clipboard first: Ask can see everything in it.
        rows += ClipRow.AskTip(context.getString(R.string.keyboard_clipboard_title), chip = true, text = context.getString(R.string.keyboard_clipboard_ask_tip))
        // The clipboard runs sideways, like a carousel: tall cards fit screenshots (which are tall), and copied text wraps.
        if (page.isEmpty) rows += ClipRow.Note(context.getString(R.string.keyboard_clipboard_empty))
        // Pinned items follow the recent ones in the same row, each marked with its pin.
        if (!page.isEmpty) rows += ClipRow.Carousel(page.recent + page.pinned)
        // Then a smaller row of recent photos to attach for Ask (photos aren't part of the clipboard). Without the photos
        // permission, one card offers it for both photos and screenshots.
        if (screenshotsAllowed) {
            rows += ClipRow.AskTip(context.getString(R.string.keyboard_photos_title), chip = true, text = context.getString(R.string.keyboard_photos_tip), chipLast = true)
            rows += if (photos.isEmpty()) ClipRow.Note(context.getString(R.string.keyboard_attach_empty)) else ClipRow.Photos(photos)
        } else {
            rows += ClipRow.Header(context.getString(R.string.keyboard_photos_title))
            rows += ClipRow.Allow
        }
        showCards(rows)
    }

    private fun carouselHeightDp() = carouselDpFor(keyHeightDp)

    private fun showCards(rows: List<ClipRow>) {
        stopRepeat()
        hidePreview()
        keys.visibility = GONE
        emojiPage.visibility = GONE
        clipPage.visibility = VISIBLE
        showClipboardOpen(true)
        clipActionsFor = null
        val layout = GridLayoutManager(context, 2)
        layout.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int = if (rows[position] is ClipRow.Card) 1 else 2
        }
        clipGrid.layoutManager = layout
        clipGrid.adapter = ClipAdapter(rows)
    }

    internal sealed interface ClipRow {
        data class Header(val text: String) : ClipRow
        data class Note(val text: String) : ClipRow
        data class Card(val entry: ClipEntry) : ClipRow
        data object Allow : ClipRow
        /** A section's one line: its heading, then what it's for, naming Ask (its cloud and bold word) first or, with [chipLast], last. */
        data class AskTip(val title: String, val chip: Boolean, val text: String, val chipLast: Boolean = false) : ClipRow
        /** The clipboard page's top row: recent photos, a tap attaches one for Ask. */
        data class Photos(val photos: List<ClipEntry>) : ClipRow
        /** Clipboard cards in a row that scrolls sideways. */
        data class Carousel(val entries: List<ClipEntry>) : ClipRow
    }

    private inner class ClipAdapter(val rows: List<ClipRow>) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemViewType(position: Int): Int = when (rows[position]) {
            is ClipRow.Header -> 0
            is ClipRow.Note -> 1
            is ClipRow.Card -> 2
            ClipRow.Allow -> 3
            is ClipRow.AskTip -> 4
            is ClipRow.Photos -> 5
            is ClipRow.Carousel -> 6
        }

        override fun getItemCount(): Int = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val view: View = when (viewType) {
                0 -> TextView(parent.context).apply {
                    setTextColor(color(R.color.settings_text_secondary))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    isAllCaps = true
                    letterSpacing = 0.06f
                    setPadding(dp(SECTION_INSET_DP), dp(8f), dp(SECTION_INSET_DP), dp(3f))
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                }
                1 -> TextView(parent.context).apply {
                    setTextColor(color(R.color.settings_text_secondary))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setPadding(dp(SECTION_INSET_DP), dp(10f), dp(SECTION_INSET_DP), dp(8f))
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                }
                3 -> allowCard(parent)
                4 -> LinearLayout(parent.context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(SECTION_INSET_DP), 0, dp(SECTION_INSET_DP), dp(8f))
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                }
                6 -> android.widget.HorizontalScrollView(parent.context).apply {
                    isHorizontalScrollBarEnabled = false
                    clipToPadding = false
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    addView(LinearLayout(parent.context).apply { orientation = HORIZONTAL; setPadding(dp(SECTION_INSET_DP), 0, dp(SECTION_INSET_DP), dp(4f)) })
                }
                5 -> LinearLayout(parent.context).apply {
                    orientation = VERTICAL
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                }
                else -> FrameLayout(parent.context).apply {
                    layoutParams = ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(CLIP_CARD_DP)).apply {
                        setMargins(dp(3f), dp(3f), dp(3f), dp(3f))
                    }
                }
            }
            return object : RecyclerView.ViewHolder(view) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = rows[position]) {
                is ClipRow.Header -> (holder.itemView as TextView).text = row.text
                is ClipRow.Note -> (holder.itemView as TextView).text = row.text
                is ClipRow.Card -> bindCard(holder.itemView as FrameLayout, row.entry) { notifyItemChanged(holder.bindingAdapterPosition) }
                ClipRow.Allow -> Unit
                is ClipRow.AskTip -> bindTip(holder.itemView as LinearLayout, row)
                is ClipRow.Photos -> bindPhotos(holder.itemView as LinearLayout, row.photos)
                is ClipRow.Carousel -> {
                    val strip = (holder.itemView as ViewGroup).getChildAt(0) as LinearLayout
                    strip.removeAllViews()
                    row.entries.forEach { entry ->
                        val card = FrameLayout(context)
                        strip.addView(card, LayoutParams(dp(CAROUSEL_W_DP), dp(carouselHeightDp())).apply { marginEnd = dp(6f) })
                        bindCard(card, entry) { notifyItemChanged(holder.bindingAdapterPosition) }
                    }
                }
            }
        }

        /** The photo row: recent photos in a row that scrolls sideways (a tap attaches one for Ask). */
        private fun bindPhotos(box: LinearLayout, photos: List<ClipEntry>) {
            box.removeAllViews()
            val row = LinearLayout(context).apply { orientation = HORIZONTAL; setPadding(dp(SECTION_INSET_DP), 0, dp(SECTION_INSET_DP), dp(10f)) }
            photos.forEach { entry ->
                val picture = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    background = rounded(R.color.keyboard_key, 10f)
                    outlineProvider = object : android.view.ViewOutlineProvider() {
                        override fun getOutline(view: View, outline: android.graphics.Outline) =
                            outline.setRoundRect(0, 0, view.width, view.height, dp(10f).toFloat())
                    }
                    clipToOutline = true
                    contentDescription = context.getString(R.string.keyboard_attach_suggest)
                    setOnClickListener { tap(it); listener.onAttachPick(entry) }
                }
                listener.clipThumbnail(entry) { bitmap -> if (bitmap != null) picture.setImageBitmap(bitmap) }
                row.addView(picture, LayoutParams(dp(PHOTO_THUMB_DP), dp(PHOTO_THUMB_DP)).apply { marginEnd = dp(6f) })
            }
            box.addView(android.widget.HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                addView(row)
            })
        }

        /** A section's line: the heading in small capitals, then a small Ask chip (when it's about Ask) and what it's for. */
        private fun bindTip(line: LinearLayout, tip: ClipRow.AskTip) {
            line.removeAllViews()
            line.addView(TextView(context).apply {
                text = tip.title
                setTextColor(color(R.color.settings_text_secondary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                isAllCaps = true
                letterSpacing = 0.06f
            }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8f) })
            if (tip.chip && !tip.chipLast) line.addView(askChip(), LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(4f) })
            line.addView(TextView(context).apply {
                text = tip.text
                setTextColor(color(R.color.settings_text_secondary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            }, if (tip.chipLast) LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT) else LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            if (tip.chip && tip.chipLast) line.addView(askChip(), LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = dp(4f) })
        }

        /** Ask named in a note: its cloud and the word "Ask" in bold, inline with the text, so the note points at that button. */
        private fun askChip(): View = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_keyboard_ask)
                imageTintList = ColorStateList.valueOf(color(R.color.settings_accent))
            }, LayoutParams(dp(15f), dp(15f)).apply { marginEnd = dp(3f) })
            addView(TextView(context).apply {
                text = context.getString(R.string.keyboard_ask)
                setTextColor(color(R.color.settings_text))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
        }

        private fun allowCard(parent: ViewGroup): View = LinearLayout(parent.context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(R.color.keyboard_key, 12f)
            setPadding(dp(12f), dp(8f), dp(8f), dp(8f))
            layoutParams = ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(dp(3f), dp(6f), dp(3f), dp(3f))
            }
            addView(TextView(context).apply {
                text = context.getString(R.string.keyboard_clipboard_photos_off)
                setTextColor(color(R.color.settings_text_secondary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(context).apply {
                text = context.getString(R.string.keyboard_clipboard_allow)
                gravity = Gravity.CENTER
                setTextColor(color(R.color.white))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                background = rounded(R.color.bubble_fill, 16f)
                setPadding(dp(14f), 0, dp(14f), 0)
                setOnClickListener { tap(it); listener.onClipAllowScreenshots() }
            }, LayoutParams(LayoutParams.WRAP_CONTENT, dp(32f)).apply { marginStart = dp(8f) })
        }

        private fun bindCard(card: FrameLayout, entry: ClipEntry, refresh: () -> Unit) {
            card.removeAllViews()
            card.background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), rounded(R.color.keyboard_key_pressed, 12f))
                addState(intArrayOf(), rounded(R.color.keyboard_key, 12f))
            }
            // Pictures are clipped to the card's rounded corners.
            card.outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) =
                    outline.setRoundRect(0, 0, view.width, view.height, dp(12f).toFloat())
            }
            card.clipToOutline = true
            val describe = when (entry.kind) {
                ClipEntry.Kind.TEXT -> entry.text.orEmpty()
                ClipEntry.Kind.IMAGE -> context.getString(R.string.keyboard_clip_image)
                ClipEntry.Kind.SCREENSHOT -> context.getString(R.string.keyboard_clip_screenshot)
                ClipEntry.Kind.PHOTO -> context.getString(R.string.keyboard_clip_photo)
            }
            card.contentDescription = describe
            if (entry.kind == ClipEntry.Kind.TEXT) {
                card.addView(TextView(context).apply {
                    text = ClipHistory.preview(entry.text.orEmpty())
                    setTextColor(color(R.color.keyboard_key_text))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    // Tall cards: copied text wraps down the card.
                    maxLines = 4
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
                }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            } else {
                val picture = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
                card.addView(picture, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
                listener.clipThumbnail(entry) { bitmap -> if (bitmap != null && card.contentDescription == describe) picture.setImageBitmap(bitmap) }
                if (entry.kind == ClipEntry.Kind.SCREENSHOT) {
                    card.addView(TextView(context).apply {
                        text = context.getString(R.string.keyboard_clip_screenshot)
                        setTextColor(color(R.color.white))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                        background = rounded(R.color.keyboard_scrim, 8f)
                        setPadding(dp(6f), dp(2f), dp(6f), dp(2f))
                    }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply {
                        setMargins(dp(6f), 0, 0, dp(6f))
                    })
                }
            }
            if (entry.pinned) {
                card.addView(ImageView(context).apply {
                    setImageResource(R.drawable.ic_keyboard_pin)
                    imageTintList = ColorStateList.valueOf(color(R.color.settings_accent))
                    contentDescription = context.getString(R.string.keyboard_clip_pinned)
                }, FrameLayout.LayoutParams(dp(16f), dp(16f), Gravity.TOP or Gravity.END).apply { setMargins(0, dp(6f), dp(6f), 0) })
            }
            if (clipActionsFor == entry.id) {
                // After a long press: Pin (or Unpin) and Delete over the card, as big as half the card each.
                card.addView(LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    background = rounded(R.color.keyboard_scrim, 12f)
                    addView(clipAction(if (entry.pinned) R.string.keyboard_clip_unpin else R.string.keyboard_clip_pin, R.drawable.ic_keyboard_pin) {
                        clipActionsFor = null
                        listener.onClipItemPin(entry, !entry.pinned)
                    }, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
                    addView(clipAction(R.string.keyboard_clip_delete, R.drawable.ic_keyboard_trash) {
                        clipActionsFor = null
                        listener.onClipItemDelete(entry)
                    }, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
                }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            }
            card.setOnClickListener {
                tap(it)
                if (clipActionsFor != null) {
                    clipActionsFor = null
                    clipGrid.adapter?.notifyDataSetChanged()
                } else {
                    listener.onClipItemTap(entry)
                }
            }
            card.setOnLongClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                clipActionsFor = entry.id
                clipGrid.adapter?.notifyDataSetChanged()
                true
            }
        }

        private fun clipAction(label: Int, icon: Int, onTap: () -> Unit): View = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            contentDescription = context.getString(label)
            addView(ImageView(context).apply {
                setImageResource(icon)
                imageTintList = ColorStateList.valueOf(color(R.color.white))
            }, LayoutParams(dp(22f), dp(22f)))
            addView(TextView(context).apply {
                text = context.getString(label)
                setTextColor(color(R.color.white))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(0, dp(4f), 0, 0)
            })
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), rounded(R.color.keyboard_key_pressed, 12f))
            }
            setOnClickListener { tap(it); onTap() }
        }
    }

    // --- The Wirl button --------------------------------------------------------------------------

    /**
     * One of the two matching pills: an icon and a word, [BUTTON_DP] tall and [PILL_W_DP] wide. Idle in [idleColor], with
     * the icon in [idleTint] (white when null); light purple with "Stop" while recording; a spinner while working; green
     * with a check when done.
     */
    private inner class Pill(private val idleColor: Int, private val idleTint: Int?, icon: Int, private val word: Int, description: Int) {
        val root = LinearLayout(context)
        val glyph = ImageView(context)
        val label = TextView(context)
        private val spinner = android.widget.ProgressBar(context)
        private val check = ImageView(context)
        private val fill = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(PILL_RADIUS_DP).toFloat() }
        private var pulse: android.animation.ValueAnimator? = null
        private val restore = Runnable { label.text = wordNow() }
        private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        var state = BubbleView.State.IDLE
            private set
        var available = true

        /** Off while the other pill listens or works: grey, and taps do nothing. */
        var off = false
            private set

        fun setOff(value: Boolean) {
            off = value
            if (state != BubbleView.State.IDLE) return
            fill.setColor(color(if (off) R.color.keyboard_key_function else idleColor))
            glyph.imageTintList = when {
                off -> ColorStateList.valueOf(color(R.color.settings_text_secondary))
                idleTint != null -> ColorStateList.valueOf(color(idleTint))
                else -> null
            }
            label.setTextColor(color(if (off) R.color.settings_text_secondary else android.R.color.white))
        }

        init {
            root.orientation = HORIZONTAL
            root.gravity = Gravity.CENTER
            root.background = android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(color(R.color.keyboard_key_pressed)), fill, null)
            root.contentDescription = context.getString(description)
            root.isClickable = true
            val box = FrameLayout(context).apply { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
            glyph.setImageResource(icon)
            glyph.scaleType = ImageView.ScaleType.FIT_CENTER
            box.addView(glyph, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            spinner.isIndeterminate = true
            spinner.indeterminateTintList = ColorStateList.valueOf(android.graphics.Color.WHITE)
            spinner.visibility = GONE
            box.addView(spinner, FrameLayout.LayoutParams(dp(16f), dp(16f), Gravity.CENTER))
            check.setImageResource(R.drawable.ic_check)
            check.visibility = GONE
            box.addView(check, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            root.addView(box, LayoutParams(dp(FACE_DP), dp(FACE_DP)).apply { marginEnd = dp(PILL_ICON_GAP_DP) })
            pillLabel(label)
            root.addView(label, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            setState(BubbleView.State.IDLE)
        }

        fun restingAlpha() = if (available) 1f else 0.4f

        private fun wordNow(): String = context.getString(if (state == BubbleView.State.RECORDING) R.string.keyboard_stop else word)

        fun setState(newState: BubbleView.State) {
            if (newState != state) mainHandler.removeCallbacks(unsureEnd)
            state = newState
            val recordingNow = newState == BubbleView.State.RECORDING
            glyph.visibility = if (newState == BubbleView.State.IDLE || recordingNow) VISIBLE else INVISIBLE
            spinner.visibility = if (newState == BubbleView.State.BUSY) VISIBLE else GONE
            check.visibility = if (newState == BubbleView.State.DONE) VISIBLE else GONE
            glyph.imageTintList = if (idleTint != null && !recordingNow) ColorStateList.valueOf(color(idleTint)) else null
            // While listening the whole pill pulses: its colour breathes between light and deep purple and it swells a
            // little, as the bubble's ring pulses.
            pulse?.cancel()
            pulse = null
            root.scaleX = 1f
            root.scaleY = 1f
            if (recordingNow) {
                val light = color(R.color.brand)
                val deep = color(R.color.bubble_fill)
                val mix = android.animation.ArgbEvaluator()
                pulse = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = PULSE_MS
                    repeatMode = android.animation.ValueAnimator.REVERSE
                    repeatCount = android.animation.ValueAnimator.INFINITE
                    interpolator = android.view.animation.AccelerateDecelerateInterpolator()
                    addUpdateListener {
                        val t = it.animatedValue as Float
                        fill.setColor(mix.evaluate(t, light, deep) as Int)
                        val scale = 1f + PULSE_SWELL * (1f - t)
                        root.scaleX = scale
                        root.scaleY = scale
                    }
                    start()
                }
                return run { removeCallbacks(restore); label.text = wordNow() }
            }
            fill.setColor(
                color(
                    when (newState) {
                        BubbleView.State.RECORDING -> R.color.brand
                        BubbleView.State.DONE -> R.color.bubble_green
                        BubbleView.State.BUSY -> R.color.bubble_fill
                        BubbleView.State.IDLE -> idleColor
                    },
                ),
            )
            removeCallbacks(restore)
            label.text = wordNow()
        }

        /**
         * Amber with "Unsure", as the green check says done: Claude couldn't follow the instruction and nothing was
         * changed. It goes back to rest after [showMs].
         */
        fun showUnsure(showMs: Long) {
            removeCallbacks(restore)
            mainHandler.removeCallbacks(unsureEnd)
            fill.setColor(color(R.color.settings_warning))
            glyph.visibility = VISIBLE
            glyph.imageTintList = ColorStateList.valueOf(android.graphics.Color.WHITE)
            check.visibility = GONE
            spinner.visibility = GONE
            label.setTextColor(color(android.R.color.white))
            label.text = context.getString(R.string.keyboard_ask_unsure)
            mainHandler.postDelayed(unsureEnd, showMs)
        }

        private val unsureEnd = Runnable { setState(state); setOff(off) }

        fun flash(text: String, showMs: Long = BubbleView.TAG_SHOW_MS + 250) {
            removeCallbacks(restore)
            label.text = text
            postDelayed(restore, showMs)
        }
    }

    /**
     * Touch on a pill. Hold still for [HOLD_MS] to record until you let go (release sends); or tap to start and tap again
     * to send. On Say, a swipe up or down switches language. Cancelling is ✕'s job, never a gesture.
     */
    private inner class PillTouch(private val forSay: Boolean) : OnTouchListener {
        private var downX = 0f
        private var downY = 0f
        private var swiped = false
        private var moved = false
        private var holding = false
        private var cleaned = false
        private var wasRecording = false
        private var pressed: View? = null

        private fun pill() = if (forSay) say else ask

        private fun toggle() {
            if (pill().off) return
            if (forSay) listener.onWirlTap() else listener.onAskTap()
        }

        private val startHold = Runnable {
            val v = pressed ?: return@Runnable
            if (moved || swiped || recording) return@Runnable
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            if (pill().off) return@Runnable
            if (!forSay && askHoldCleans) {
                // Holding Ask cleans up the text box; letting go does nothing more.
                cleaned = true
                listener.onAskHold()
                return@Runnable
            }
            holding = true
            toggle()
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    swiped = false
                    moved = false
                    holding = false
                    cleaned = false
                    wasRecording = recording
                    pressed = v
                    v.animate().scaleX(0.94f).scaleY(0.94f).setDuration(80).start()
                    if (!wasRecording) handler.postDelayed(startHold, HOLD_MS)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (abs(dx) > dp(8f) || abs(dy) > dp(8f)) {
                        moved = true
                        handler.removeCallbacks(startHold)
                    }
                    if (!forSay) return true
                    if (!swiped) {
                        val step = QuickSwitch.stepFor(dx, dy, dp(SWIPE_DP).toFloat())
                        if (step != 0) {
                            swiped = true
                            tap(v)
                            listener.onWirlSwipe(step)
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(startHold)
                    pressed = null
                    v.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                    when {
                        e.actionMasked != MotionEvent.ACTION_UP -> Unit
                        swiped || cleaned -> Unit
                        // Let go after holding: send.
                        holding -> if (recording) { tap(v); toggle() }
                        // A tap: start, or send when already recording.
                        !moved -> { tap(v); toggle() }
                    }
                    holding = false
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
        /** The width of each icon button on the strip's left (clipboard, Ask's photos, undo): close together. */
        const val STRIP_ICON_W_DP = 32f
        /** The photo row's pictures on the clipboard page: small squares, so the clipboard stays the main thing. */
        const val PHOTO_THUMB_DP = 52f
        /** The clipboard page's left and right inset, shared by headings, notes and rows so they line up. */
        const val SECTION_INSET_DP = 10f

        /** Ask and Say are the same pill: this wide, [BUTTON_DP] tall, [PILL_GAP_DP] apart. */
        const val PILL_W_DP = 66f
        /** The pills' corners: rounded, a little squarer than a full capsule. */
        const val PILL_RADIUS_DP = 12f
        /** Between a pill's icon and its word: close, so the pair sits centred with room on both sides. */
        const val PILL_ICON_GAP_DP = 4f
        const val PILL_GAP_DP = 6f
        const val FACE_DP = 20f

        /** Room right of the Say pill for the language badge that hangs off its corner. */
        const val BADGE_ROOM_DP = 6f

        /** Five rows of keys with their margins: the emoji page takes the same height, so nothing jumps. */
        fun keysAreaDp(keyDp: Float) = 5 * (keyDp + 6f)
        const val EMOJI_COLUMNS = 8
        /** A shorter swipe than on the bubble: the strip is low on the screen. */
        const val SWIPE_DP = 28f

        /** Holding a pill still this long starts recording until you let go. A shorter press is a tap. */
        const val HOLD_MS = 300L

        /** One breath of the listening pill, light to deep purple (and back). */
        const val PULSE_MS = 650L


        /** The other pill while one listens or works. */
        const val OFF_ALPHA = 0.6f

        /** How much the listening pill swells at the top of each breath. */
        const val PULSE_SWELL = 0.05f

        /** How tall a card on the clipboard page is. */
        const val CLIP_CARD_DP = 84f
        /** The clipboard carousel's cards: tall, so screenshots fit, and narrow, so two and a bit show at once. */
        const val CAROUSEL_W_DP = 96f
        /** The clipboard cards' tallest and shortest: they fill what the page leaves, between these. */
        const val CAROUSEL_MAX_DP = 150f
        const val CAROUSEL_MIN_DP = 72f
        /**
         * Everything on the clipboard page but the cards: two section lines (about 30 dp each), the cards' bottom gap and the
         * photo row with its gap.
         */
        const val CLIP_PAGE_FIXED_DP = 2 * 30f + 4f + (PHOTO_THUMB_DP + 10f)
        /** How tall the clipboard cards are for keys [keyDp] tall, so the clipboard and the photo row both fit the page. */
        fun carouselDpFor(keyDp: Float) = (keysAreaDp(keyDp) - CLIP_PAGE_FIXED_DP).coerceIn(CAROUSEL_MIN_DP, CAROUSEL_MAX_DP)

        /** The space drawn around each key. It still belongs to the key, so taps in it count. */
        /** The folded strip's handle, and how far up a swipe on it opens the keyboard. */
        /** How long the keys take to slide into the strip or back out. */
        /** How long the Ask pill says "Unsure" after an instruction it couldn't follow. */
        const val UNSURE_MS = 2_500L
        const val FOLD_MS = 220L
        const val HANDLE_W_DP = 32f
        const val HANDLE_H_DP = 4f
        const val HANDLE_TOP_DP = 3f
        const val SWIPE_OPEN_DP = 24f
        const val KEY_GAP_DP = 3f

        /** Space under the bottom row, above the navigation bar. */
        const val BOTTOM_DP = 6f

        /** How far a finger moves along the space bar to switch the language. */
        const val SPACE_SWIPE_DP = 40f

        /** How long the space bar is held to open the keyboard picker. */
        const val SPACE_HOLD_MS = 500L
        const val REPEAT_DELAY_MS = 400L
        const val REPEAT_MS = 50L
    }
}
