package org.wirl

import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar

/**
 * What the Wirl keyboard has learned (Settings › Keyboard › Learned words): the words it keeps as typed, and the
 * corrections it won't make. Each can be removed on its own, with Undo; Forget all asks first. Dark like Settings.
 */
class LearnedWordsActivity : AppCompatActivity() {
    private lateinit var store: LearnedWordStore
    private lateinit var body: LinearLayout
    private lateinit var root: FrameLayout

    /** What's shown, kept in step with storage. */
    internal var learned = LearnedWords()
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = LearnedWordStore(this)
        root = FrameLayout(this).apply {
            fitsSystemWindows = true
            setBackgroundColor(color(R.color.settings_bg))
        }
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(16), dp(24), dp(24))
        }
        root.addView(ScrollView(this).apply { isFillViewport = true; addView(body) })
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        learned = store.load()
        render()
    }

    private fun save(next: LearnedWords) {
        learned = next
        store.save(next)
        render()
    }

    internal fun render() {
        body.removeAllViews()
        body.addView(TextView(this).apply {
            id = R.id.learnedBack
            text = getString(R.string.settings_back)
            minHeight = dp(48)
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(color(R.color.settings_accent))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setOnClickListener { finish() }
        })
        body.addView(text(getString(R.string.learned_title), 24f, R.color.settings_text, bold = true))
        body.addView(text(getString(R.string.learned_intro), 14f, R.color.settings_text_secondary).apply { setPadding(0, dp(6), 0, dp(8)) })

        val words = learned.knownWords()
        val fixes = learned.blockedFixes()
        if (words.isEmpty() && fixes.isEmpty()) {
            body.addView(card().also { c ->
                c.addView(text(getString(R.string.learned_empty), 15f, R.color.settings_text_secondary).apply { setPadding(dp(16), dp(16), dp(16), dp(16)) })
            })
            return
        }
        if (words.isNotEmpty()) {
            body.addView(heading("${getString(R.string.learned_words_heading)} · ${words.size}"))
            body.addView(card().also { c ->
                val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                words.forEachIndexed { i, word ->
                    if (i > 0) list.addView(divider())
                    list.addView(row(word, null, getString(R.string.learned_remove, word)) { remove(word) })
                }
                c.addView(list)
            })
        }
        if (fixes.isNotEmpty()) {
            body.addView(heading("${getString(R.string.learned_fixes_heading)} · ${fixes.size}"))
            body.addView(text(getString(R.string.learned_fixes_help), 13f, R.color.settings_text_secondary).apply { setPadding(dp(6), 0, 0, dp(8)) })
            body.addView(card().also { c ->
                val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                fixes.forEachIndexed { i, (typed, fix) ->
                    if (i > 0) list.addView(divider())
                    list.addView(row(typed, fix, getString(R.string.learned_allow, typed, fix)) { allow(typed, fix) })
                }
                c.addView(list)
            })
        }
        body.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            id = R.id.learnedForgetAll
            text = getString(R.string.learned_forget_all)
            setTextColor(color(R.color.settings_warning))
            strokeColor = android.content.res.ColorStateList.valueOf(color(R.color.settings_warning))
            setOnClickListener { confirmForgetAll() }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(24) })
    }

    private fun remove(word: String) {
        val before = learned
        save(learned.forget(word))
        undoable(getString(R.string.learned_removed, word), before)
    }

    private fun allow(typed: String, fix: String) {
        val before = learned
        save(learned.allow(typed, fix))
        undoable(getString(R.string.learned_allowed, typed, fix), before)
    }

    private fun undoable(message: String, before: LearnedWords) {
        Snackbar.make(root, message, Snackbar.LENGTH_LONG).setAction(R.string.learned_undo) { save(before) }.show()
    }

    /** Forget all asks first, saying how much goes. */
    private fun confirmForgetAll() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.learned_forget_title)
            .setMessage(getString(R.string.learned_forget_message, learned.knownWords().size, learned.blockedFixes().size))
            .setNegativeButton(R.string.learned_cancel, null)
            .setPositiveButton(R.string.learned_forget_confirm) { _, _ ->
                store.clear()
                learned = LearnedWords()
                render()
                Snackbar.make(root, R.string.keyboard_words_forgotten, Snackbar.LENGTH_SHORT).show()
            }
            .show()
    }

    /** A word (or "typed → fix") and a ✕ that removes it. */
    private fun row(word: String, fix: String?, removeLabel: String, onRemove: () -> Unit): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(52)
            setPadding(dp(16), 0, dp(4), 0)
            addView(TextView(this@LearnedWordsActivity).apply {
                text = if (fix == null) word else "$word  →  $fix"
                setTextColor(color(R.color.settings_text))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(ImageButton(this@LearnedWordsActivity).apply {
                setImageResource(R.drawable.ic_keyboard_close)
                imageTintList = android.content.res.ColorStateList.valueOf(color(R.color.settings_text_secondary))
                background = null
                contentDescription = removeLabel
                setOnClickListener { onRemove() }
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
        }

    private fun card() = MaterialCardView(this).apply {
        setCardBackgroundColor(color(R.color.settings_card))
        radius = dp(20).toFloat()
        cardElevation = 0f
        strokeColor = color(R.color.settings_border)
        strokeWidth = dp(1)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
    }

    private fun heading(label: String) = text(label, 13f, R.color.settings_text_secondary, bold = true).apply {
        isAllCaps = true
        letterSpacing = 0.06f
        setPadding(dp(6), dp(20), 0, dp(8))
    }

    private fun divider() = View(this).apply {
        setBackgroundColor(color(R.color.settings_border))
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply { marginStart = dp(16) }
    }

    private fun text(value: String, sp: Float, colorRes: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color(colorRes))
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    private fun color(res: Int) = ContextCompat.getColor(this, res)
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
