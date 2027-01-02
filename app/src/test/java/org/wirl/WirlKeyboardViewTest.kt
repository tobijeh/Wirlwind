package org.wirl

import android.content.Context
import android.content.Intent
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Wirl keyboard on screen: keys report what they do, the emoji page swaps in, and Android sees it as a keyboard. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WirlKeyboardViewTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private class Recorder : WirlKeyboardView.Listener {
        val keys = mutableListOf<KeyAction>()
        val emoji = mutableListOf<String>()
        override fun onKey(action: KeyAction) { keys += action }
        var swipesUp = 0
        override fun onStripSwipeUp() { swipesUp++ }
        override fun onEmoji(emoji: String) { this.emoji += emoji }
        var wirlTaps = 0
        override fun onWirlTap() { wirlTaps++ }
        override fun onWirlSwipe(step: Int) = Unit
        override fun onClipTap() = Unit
        var settingsTapped = false
        override fun onSettingsTap() { settingsTapped = true }
        var clipboardTapped = false
        override fun onClipboardTap() { clipboardTapped = true }
        var askTapped = false
        override fun onAskTap() { askTapped = true }
        var undoTapped = false
        override fun onUndoTap() { undoTapped = true }
        var cancelTapped = false
        override fun onCancelTap() { cancelTapped = true }
        override fun onLanguageKeyLongPress() = Unit
        val suggestions = mutableListOf<Pair<String, Boolean>>()
        override fun onSuggestionTap(word: String, asTyped: Boolean) { suggestions += word to asTyped }
        var askHolds = 0
        override fun onAskHold() { askHolds++ }
    }

    private fun keyLabeled(view: WirlKeyboardView, label: String): View {
        for (r in 0 until view.keys.childCount) {
            val row = view.keys.getChildAt(r) as LinearLayout
            for (k in 0 until row.childCount) {
                val key = row.getChildAt(k)
                if (key is TextView && key.text.toString() == label) return key
                if (key.contentDescription?.toString() == label) return key
            }
        }
        error("no key $label")
    }

    @Test fun suggestionsReplaceTheStripsLeftSideWhileTyping() {
        val recorder = Recorder()
        val view = WirlKeyboardView(context, recorder)
        val words = { (0 until view.suggestionBar.childCount).map { view.suggestionBar.getChildAt(it) }.filterIsInstance<TextView>() }

        // A typo: the word as typed on the left (in quotes, to keep it), the correction bold in the middle.
        view.showSuggestions(Speller.Suggestions("teh", "the", listOf("the", "ten", "tea")))
        assertEquals(View.VISIBLE, view.suggestionBar.visibility)
        assertEquals(View.GONE, view.clipboardButton.parent.let { it as View }.visibility)
        assertEquals(listOf("\u201Cteh\u201D", "the", "ten"), words().map { it.text.toString() })
        assertEquals(android.graphics.Typeface.BOLD, words()[1].typeface?.style)
        assertFalse(words()[0].typeface?.isBold ?: false)
        words()[0].performClick()
        words()[1].performClick()
        assertEquals(listOf("teh" to true, "the" to false), recorder.suggestions)

        // No typo: the best word in the middle, as on Gboard.
        view.showSuggestions(Speller.Suggestions("thank", null, listOf("thank", "thanks", "thankful")))
        assertEquals(listOf("thanks", "thank", "thankful"), words().map { it.text.toString() })

        // Between words the strip is back.
        view.showSuggestions(null)
        assertEquals(View.GONE, view.suggestionBar.visibility)
        assertEquals(View.VISIBLE, view.clipboardButton.parent.let { it as View }.visibility)
    }

    @Test fun keysAreDrawnAndReportWhatTheyDo() {
        val recorder = Recorder()
        val view = WirlKeyboardView(context, recorder)
        view.showKeys(KeyboardLayouts.rows(KeyboardPage.LETTERS, KeyboardLanguage.ENGLISH, FieldKind.TEXT, shifted = false))
        assertEquals(5, view.keys.childCount)
        keyLabeled(view, "q").performClick()
        val space = keyLabeled(view, "English")
        touch(space, MotionEvent.ACTION_DOWN, 100f)
        touch(space, MotionEvent.ACTION_UP, 100f)
        // A sideways swipe on the space bar switches the language and types no space.
        touch(space, MotionEvent.ACTION_DOWN, 100f)
        touch(space, MotionEvent.ACTION_MOVE, 100f + 60f * context.resources.displayMetrics.density)
        touch(space, MotionEvent.ACTION_UP, 100f + 60f * context.resources.displayMetrics.density)
        assertEquals(listOf(KeyAction.Text("q"), KeyAction.Space, KeyAction.Language), recorder.keys)
        // Holding the space bar switches too, and types no space.
        recorder.keys.clear()
        touch(space, MotionEvent.ACTION_DOWN, 100f)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(WirlKeyboardView.SPACE_HOLD_MS + 50))
        touch(space, MotionEvent.ACTION_UP, 100f)
        assertEquals(listOf(KeyAction.Language), recorder.keys)
    }

    private fun touch(v: View, action: Int, x: Float) {
        val e = MotionEvent.obtain(0L, 0L, action, x, 10f, 0)
        v.dispatchTouchEvent(e)
        e.recycle()
    }

    private fun keyLabelled(root: View, label: String): View? {
        if (root is android.widget.TextView && root.text.toString() == label) return root
        if (root is android.view.ViewGroup) for (i in 0 until root.childCount) keyLabelled(root.getChildAt(i), label)?.let { return it }
        return null
    }

    private fun letters(shifted: Boolean) = KeyboardLayouts.rows(KeyboardPage.LETTERS, KeyboardLanguage.ENGLISH, FieldKind.TEXT, shifted)

    @Test fun capitalsGoingOffRelabelTheSameKeysSoAFingerOnOneIsntLost() {
        val recorder = Recorder()
        val view = WirlKeyboardView(context, recorder)
        view.showKeys(letters(shifted = true), ShiftState.Mode.ONCE)
        val o = keyLabelled(view.keys, "O")!!
        // A finger goes down on O while capitals go off (the first letter of a sentence was just typed).
        touch(o, MotionEvent.ACTION_DOWN, 10f)
        view.showKeys(letters(shifted = false), ShiftState.Mode.OFF)
        assertTrue("the same key view, now lower case", keyLabelled(view.keys, "o") === o)
        touch(o, MotionEvent.ACTION_UP, 10f)
        assertEquals(listOf<KeyAction>(KeyAction.Text("o")), recorder.keys)
    }

    @Test fun aLetterTypesWhenTheFingerLiftsEvenAfterRollingOffIt() {
        val recorder = Recorder()
        val view = WirlKeyboardView(context, recorder)
        view.showKeys(letters(shifted = false))
        val o = keyLabelled(view.keys, "o")!!
        touch(o, MotionEvent.ACTION_DOWN, 10f)
        touch(o, MotionEvent.ACTION_UP, -200f)
        assertEquals(listOf<KeyAction>(KeyAction.Text("o")), recorder.keys)
    }

    @Test fun aTouchInTheTopOfTheRowBelowStillTypesTheKeyAbove() {
        val recorder = Recorder()
        val view = WirlKeyboardView(context, recorder)
        view.showKeys(letters(shifted = false))
        view.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val o = keyLabelled(view.keys, "o")!!
        val l = keyLabelled(view.keys, "l")!!
        val oRow = o.parent as View
        val lRow = l.parent as View
        // Just inside the top of L's row, under O.
        val x = oRow.left + o.left + o.width / 2f
        val y = lRow.top + 4f
        listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).forEach { action ->
            val e = MotionEvent.obtain(0L, 0L, action, x, y, 0)
            view.keys.dispatchTouchEvent(e)
            e.recycle()
        }
        assertEquals(listOf<KeyAction>(KeyAction.Text("o")), recorder.keys)
    }

    private fun holdAsk(view: WirlKeyboardView) {
        touch(view.askButton, MotionEvent.ACTION_DOWN, 10f)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(600))
        touch(view.askButton, MotionEvent.ACTION_UP, 10f)
    }

    @Test fun holdingAskCleansUpByDefaultAndListensWhenSetToWalkieTalkie() {
        val recorder = Recorder()
        val view = WirlKeyboardView(context, recorder)
        holdAsk(view)
        // Cleans up at once; letting go starts nothing.
        assertEquals(1, recorder.askHolds)
        assertEquals(false, recorder.askTapped)
        view.askHoldCleans = false
        holdAsk(view)
        assertEquals(1, recorder.askHolds)
        assertEquals(true, recorder.askTapped)
    }

    @Test fun holdingAskCleansUpUntilTheSettingChanges() {
        val prefs = Prefs(context)
        assertEquals(true, prefs.askHoldCleans)
        prefs.askHoldCleans = false
        assertEquals(false, Prefs(context).askHoldCleans)
        assertEquals(true, Prefs.KEY_ASK_HOLD_CLEANS in Prefs.RESETTABLE_KEYS)
    }

    @Test fun holdingTheCommaOpensEmoji() {
        val recorder = Recorder()
        val view = WirlKeyboardView(context, recorder)
        view.showKeys(KeyboardLayouts.rows(KeyboardPage.LETTERS, KeyboardLanguage.ENGLISH, FieldKind.TEXT, shifted = false))
        val comma = keyLabeled(view, ",")
        comma.performClick()
        comma.performLongClick()
        assertEquals(listOf(KeyAction.Text(","), KeyAction.Emoji), recorder.keys)
    }

    @Test fun theEmojiPageTakesThePlaceOfTheKeys() {
        val view = WirlKeyboardView(context, Recorder())
        view.showKeys(KeyboardLayouts.rows(KeyboardPage.LETTERS, KeyboardLanguage.ENGLISH, FieldKind.TEXT, shifted = false))
        view.showEmoji(listOf("😀"))
        assertEquals(View.GONE, view.keys.visibility)
        assertEquals(View.VISIBLE, view.emojiPage.visibility)
        view.showKeys(KeyboardLayouts.rows(KeyboardPage.LETTERS, KeyboardLanguage.HEBREW, FieldKind.TEXT, shifted = false))
        assertEquals(View.VISIBLE, view.keys.visibility)
        assertEquals("ק", (keyLabeled(view, "ק") as TextView).text.toString())
    }

    @Test fun androidSeesTheWirlKeyboard() {
        val services = context.packageManager.queryIntentServices(Intent("android.view.InputMethod").setPackage(context.packageName), 0)
        assertTrue(services.any { it.serviceInfo.name == WirlKeyboardService::class.java.name && it.serviceInfo.permission == "android.permission.BIND_INPUT_METHOD" })
    }

    @Test fun foldedShowsOnlyTheStripAndUnfoldingBringsTheKeysBack() {
        val view = WirlKeyboardView(context, Recorder())
        view.showKeys(KeyboardLayouts.rows(KeyboardPage.LETTERS, KeyboardLanguage.ENGLISH, FieldKind.TEXT, shifted = false))
        view.folded = true
        assertEquals(View.GONE, view.body.visibility)
        assertEquals(View.VISIBLE, view.sayPill.visibility)
        // Capitals changing while folded don't bring the keys back.
        view.showKeys(KeyboardLayouts.rows(KeyboardPage.LETTERS, KeyboardLanguage.ENGLISH, FieldKind.TEXT, shifted = true))
        assertEquals(View.GONE, view.body.visibility)
        view.folded = false
        assertEquals(View.VISIBLE, view.body.visibility)
        assertEquals(View.VISIBLE, view.keys.visibility)
    }

    @Test fun aSwipeUpOnTheFoldedStripOpensTheKeyboardButNotOneStartedOnSay() {
        val recorder = Recorder()
        val view = WirlKeyboardView(context, recorder)
        view.showKeys(KeyboardLayouts.rows(KeyboardPage.LETTERS, KeyboardLanguage.ENGLISH, FieldKind.TEXT, shifted = false))
        view.folded = true
        view.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val px = context.resources.displayMetrics.density
        fun swipe(x: Float) {
            val y = 30 * px
            view.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, x, y, 0))
            view.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 10, android.view.MotionEvent.ACTION_MOVE, x, y - 40 * px, 0))
            view.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 20, android.view.MotionEvent.ACTION_UP, x, y - 40 * px, 0))
        }
        swipe(view.width / 2f)
        assertEquals("a swipe up in the middle of the strip opens the keys", 1, recorder.swipesUp)
        swipe(view.width - 10 * px)
        assertEquals("a swipe on Say is its language switch, not this", 1, recorder.swipesUp)
        // The handle draws without trouble.
        view.draw(android.graphics.Canvas(android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)))
    }

    @Test fun emojiAndLanguageKeysAreOutlineIconsNotColouredEmoji() {
        val view = WirlKeyboardView(context, Recorder())
        view.showKeys(KeyboardLayouts.rows(KeyboardPage.LETTERS, KeyboardLanguage.ENGLISH, FieldKind.TEXT, shifted = false))
        // The comma's emoji hint is an outline icon, never a coloured emoji glyph.
        val comma = keyLabeled(view, ",") as android.widget.FrameLayout
        assertTrue((0 until comma.childCount).any { comma.getChildAt(it) is android.widget.ImageView })
        view.showEmoji(emptyList())
        assertTrue(view.emojiTabs.childCount > 0)
    }

    @Test fun theBadgeAndClipChipShowAndHide() {
        val view = WirlKeyboardView(context, Recorder())
        assertEquals(View.GONE, view.languageBadge.visibility)
        view.showLanguageBadge("粵")
        assertEquals(View.VISIBLE, view.languageBadge.visibility)
        assertEquals("粵", view.languageBadge.text.toString())
        view.showLanguageBadge(null)
        assertEquals(View.GONE, view.languageBadge.visibility)
        assertEquals(View.GONE, view.clipChip.visibility)
        view.showClip("Meet at 5")
        assertEquals(View.VISIBLE, view.clipChip.visibility)
        assertEquals("Meet at 5", view.clipText.text.toString())
        view.showClip(null)
        assertEquals(View.GONE, view.clipChip.visibility)
    }

    @Test fun shiftDeleteAndEnterAreIconsThatShowTheirState() {
        val view = WirlKeyboardView(context, Recorder())
        fun iconOf(label: String): Int {
            val key = keyLabeled(view, label)
            assertTrue("$label is an icon", key is android.widget.ImageView)
            return org.robolectric.Shadows.shadowOf((key as android.widget.ImageView).drawable).createdFromResId
        }
        val rows = KeyboardLayouts.rows(KeyboardPage.LETTERS, KeyboardLanguage.ENGLISH, FieldKind.TEXT, false)
        view.showKeys(rows)
        assertEquals(R.drawable.ic_keyboard_shift, iconOf(context.getString(R.string.keyboard_shift)))
        assertEquals(R.drawable.ic_keyboard_delete, iconOf(context.getString(R.string.keyboard_delete)))
        assertEquals(R.drawable.ic_keyboard_return, iconOf(context.getString(R.string.keyboard_enter)))
        view.showKeys(rows, ShiftState.Mode.LOCKED, android.view.inputmethod.EditorInfo.IME_ACTION_SEND)
        assertEquals(R.drawable.ic_keyboard_shift_locked, iconOf(context.getString(R.string.keyboard_shift)))
        assertEquals(R.drawable.ic_keyboard_send, iconOf(context.getString(R.string.keyboard_enter)))
        view.showKeys(rows, ShiftState.Mode.ONCE, android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH)
        assertEquals(R.drawable.ic_keyboard_shift_on, iconOf(context.getString(R.string.keyboard_shift)))
        assertEquals(R.drawable.ic_keyboard_search, iconOf(context.getString(R.string.keyboard_enter)))
    }

    @Test fun longPressingTheNumbersKeyOpensWirl() {
        val recorder = Recorder()
        val view = WirlKeyboardView(context, recorder)
        view.showKeys(KeyboardLayouts.rows(KeyboardPage.LETTERS, KeyboardLanguage.ENGLISH, FieldKind.TEXT, false))
        keyLabeled(view, "?123").performLongClick()
        assertTrue(recorder.settingsTapped)
    }

    @Test fun theClipboardButtonIsDimmedUntilThereIsSomethingToPaste() {
        val recorder = Recorder()
        val view = WirlKeyboardView(context, recorder)
        assertEquals(false, view.clipboardButton.isEnabled)
        view.setClipboardAvailable(true)
        assertTrue(view.clipboardButton.isEnabled)
        view.clipboardButton.performClick()
        assertTrue(recorder.clipboardTapped)
    }

    @Test fun askClaudeSitsLeftOfTheWirlButtonAndHidesWhileRecording() {
        val recorder = Recorder()
        val view = WirlKeyboardView(context, recorder)
        view.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        assertEquals(View.VISIBLE, view.askButton.visibility)
        assertEquals(context.getString(R.string.keyboard_ask_claude), view.askButton.contentDescription)
        assertEquals(R.drawable.ic_keyboard_ask, org.robolectric.Shadows.shadowOf(view.askIcon.drawable).createdFromResId)
        assertTrue("left of the Wirl button", view.askButton.right <= view.wirlBox.left)
        view.askButton.performClick()
        assertTrue(recorder.askTapped)
        view.setAskAvailable(false)
        assertEquals(0.4f, view.askButton.alpha, 0.01f)
        view.setAskAvailable(true)
        assertEquals(1f, view.askButton.alpha, 0.01f)
    }

    @Test fun whileOnePillIsBusyTheOtherIsGreyAndOff() {
        val recorder = Recorder()
        val view = WirlKeyboardView(context, recorder)
        view.askActive = true
        view.setWirlState(BubbleView.State.RECORDING)
        assertEquals(WirlKeyboardView.OFF_ALPHA, view.sayPill.alpha, 0.01f)
        view.sayPill.performClick()
        assertEquals("Say does nothing while Ask listens", 0, recorder.wirlTaps)
        view.askButton.performClick()
        assertTrue("Ask itself still stops", recorder.askTapped)

        view.askActive = false
        view.setWirlState(BubbleView.State.RECORDING)
        recorder.askTapped = false
        assertEquals(WirlKeyboardView.OFF_ALPHA, view.askButton.alpha, 0.01f)
        view.askButton.performClick()
        assertFalse("Ask does nothing while Say listens", recorder.askTapped)

        view.setWirlState(BubbleView.State.IDLE)
        view.askButton.performClick()
        assertTrue("both work again once done", recorder.askTapped)
    }

    @Test fun askTurnsYellowAndSaysUnclearWhenItCouldNotFollow() {
        val view = WirlKeyboardView(context, Recorder())
        view.askActive = true
        view.setWirlState(BubbleView.State.IDLE)
        view.flashAskUnsure()
        val label = (view.askButton.getChildAt(1) as android.widget.TextView).text.toString()
        assertEquals("Unclear", label)
        org.robolectric.shadows.ShadowLooper.idleMainLooper(WirlKeyboardView.UNSURE_MS + 100, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals("Ask", (view.askButton.getChildAt(1) as android.widget.TextView).text.toString())
    }

    @Test fun askAndSayAreMatchingPills() {
        val view = WirlKeyboardView(context, Recorder())
        view.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        assertEquals(view.sayPill.width, view.askButton.width)
        assertEquals(view.sayPill.height, view.askButton.height)
        assertEquals("Say", view.sayLabel.text.toString())
        view.setWirlState(BubbleView.State.RECORDING)
        assertEquals("Send", view.sayLabel.text.toString())
        view.setWirlState(BubbleView.State.IDLE)
        assertEquals("Say", view.sayLabel.text.toString())
    }

    @Test fun theCrossReplacesTheClipboardButtonAndCancels() {
        val recorder = Recorder()
        val view = WirlKeyboardView(context, recorder)
        assertEquals(View.GONE, view.cancelButton.visibility)
        view.showCancel(true)
        assertEquals(View.VISIBLE, view.cancelButton.visibility)
        assertEquals(View.GONE, view.clipboardButton.visibility)
        view.cancelButton.performClick()
        assertTrue(recorder.cancelTapped)
        view.showCancel(false)
        assertEquals(View.VISIBLE, view.clipboardButton.visibility)
    }

    @Test fun tapsBetweenKeysAndAtRowEndsStillLandOnAKey() {
        val recorder = Recorder()
        val view = WirlKeyboardView(context, recorder)
        view.showKeys(KeyboardLayouts.rows(KeyboardPage.LETTERS, KeyboardLanguage.ENGLISH, FieldKind.TEXT, false))
        view.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val q = keyLabeled(view, "q")
        val w = keyLabeled(view, "w")
        assertEquals("no dead space between keys", q.right, w.left)
        val a = keyLabeled(view, "a")
        val row = a.parent as LinearLayout
        val indent = row.getChildAt(0)
        assertTrue("the A–L row starts with the indent", indent !== a)
        indent.performClick()
        assertEquals(KeyAction.Text("a"), recorder.keys.last())
    }

    @Test fun theClipboardPageShowsCardsAndPastesPinsAndDeletes() {
        val pasted = mutableListOf<ClipEntry>()
        val deleted = mutableListOf<ClipEntry>()
        val view = WirlKeyboardView(context, object : WirlKeyboardView.Listener by Recorder() {
            override fun onClipItemTap(entry: ClipEntry) { pasted += entry }
            override fun onClipItemDelete(entry: ClipEntry) { deleted += entry }
        })
        val copy = ClipEntry("a", ClipEntry.Kind.TEXT, text = "hello there", at = 2)
        val pin = ClipEntry("b", ClipEntry.Kind.TEXT, text = "pinned note", at = 1, pinned = true)
        view.showKeys(KeyboardLayouts.rows(KeyboardPage.LETTERS, KeyboardLanguage.ENGLISH, FieldKind.TEXT, shifted = false))
        view.showClipboard(ClipHistory.Page(listOf(copy), listOf(pin)), screenshotsAllowed = false)
        assertEquals(View.GONE, view.keys.visibility)
        assertEquals(View.VISIBLE, view.clipPage.visibility)
        assertEquals("only the cards, no bottom bar: the clipboard button closes the page", 1, view.clipPage.childCount)
        layOut(view)
        val card = cardFor(view, "hello there")
        card.performClick()
        assertEquals(listOf(copy), pasted)
        card.performLongClick()
        layOut(view)
        val actions = (cardFor(view, "hello there") as android.view.ViewGroup).let { it.getChildAt(it.childCount - 1) as android.view.ViewGroup }
        actions.getChildAt(1).performClick()
        assertEquals(listOf(copy), deleted)
        view.showKeys(KeyboardLayouts.rows(KeyboardPage.LETTERS, KeyboardLanguage.ENGLISH, FieldKind.TEXT, shifted = false))
        assertEquals(View.GONE, view.clipPage.visibility)
    }

    private fun layOut(view: View) {
        view.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1400, View.MeasureSpec.AT_MOST))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    /** Finds a card by its description anywhere on the clipboard page (the cards sit in a row that scrolls sideways). */
    private fun cardFor(view: WirlKeyboardView, description: String): View =
        find(view.clipGrid) { it.contentDescription?.toString() == description } ?: error("no card $description")

    private fun find(root: View, match: (View) -> Boolean): View? {
        if (match(root)) return root
        if (root is android.view.ViewGroup) for (i in 0 until root.childCount) find(root.getChildAt(i), match)?.let { return it }
        return null
    }

    @Test fun theClipboardPageHasACarouselThenARowOfPhotosToAttachForAsk() {
        val picked = mutableListOf<ClipEntry>()
        val view = WirlKeyboardView(context, object : WirlKeyboardView.Listener by Recorder() {
            override fun onAttachPick(entry: ClipEntry) { picked += entry }
        })
        val copy = ClipEntry("a", ClipEntry.Kind.TEXT, text = "hello there", at = 2)
        val photo = ClipEntry("photo:1", ClipEntry.Kind.PHOTO, image = "content://x/1", at = 1)
        view.showClipboard(ClipHistory.Page(listOf(copy), emptyList()), screenshotsAllowed = true, photos = listOf(photo))
        layOut(view)
        val grid = view.clipGrid
        val texts = mutableListOf<String>()
        fun collect(v: View) { if (v is TextView) texts += v.text.toString(); if (v is android.view.ViewGroup) for (i in 0 until v.childCount) collect(v.getChildAt(i)) }
        collect(grid)
        assertTrue(texts.indexOf("Clipboard") in 0 until texts.indexOf("Photos"))
        cardFor(view, "hello there")
        // The photo row is the page's last row: scroll down to it.
        grid.scrollToPosition(grid.adapter!!.itemCount - 1)
        layOut(view)
        find(grid) { it.contentDescription?.toString() == context.getString(R.string.keyboard_attach_suggest) }!!.performClick()
        assertEquals(listOf(photo), picked)
    }

    @Test fun theKeysStayAboveTheNavigationBar() {
        val view = WirlKeyboardView(context, Recorder())
        val insets = androidx.core.view.WindowInsetsCompat.Builder()
            .setInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars(), androidx.core.graphics.Insets.of(0, 0, 0, 120))
            .build()
        androidx.core.view.ViewCompat.dispatchApplyWindowInsets(view, insets)
        val base = (WirlKeyboardView.BOTTOM_DP * context.resources.displayMetrics.density).toInt()
        assertTrue("room for the navigation bar under the keys", view.paddingBottom >= 120 + base - 1)
    }

    @Test fun theUndoButtonIsDimmedUntilThereIsSomethingToUndo() {
        val recorder = Recorder()
        val view = WirlKeyboardView(context, recorder)
        assertEquals(false, view.undoButton.isEnabled)
        assertEquals(context.getString(R.string.keyboard_undo_last), view.undoButton.contentDescription)
        view.setUndoAvailable(true)
        assertTrue(view.undoButton.isEnabled)
        view.undoButton.performClick()
        assertTrue(recorder.undoTapped)
    }

    @Test fun holdingAPillRecordsUntilLetGoAndATapStartsOrSends() {
        val recorder = Recorder()
        val view = WirlKeyboardView(context, recorder)
        view.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        fun touch(action: Int, time: Long) = view.sayPill.dispatchTouchEvent(android.view.MotionEvent.obtain(0, time, action, 10f, 10f, 0))
        // A quick tap: one start.
        touch(android.view.MotionEvent.ACTION_DOWN, 0)
        touch(android.view.MotionEvent.ACTION_UP, 50)
        assertEquals(1, recorder.wirlTaps)
        // Hold: recording starts after the hold time, and letting go sends.
        touch(android.view.MotionEvent.ACTION_DOWN, 100)
        org.robolectric.shadows.ShadowLooper.idleMainLooper(WirlKeyboardView.HOLD_MS + 50, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(2, recorder.wirlTaps)
        view.recording = true
        touch(android.view.MotionEvent.ACTION_UP, 900)
        assertEquals(3, recorder.wirlTaps)
    }

    @Test fun holdingALetterShowsItAboveTheKey() {
        val view = WirlKeyboardView(context, Recorder())
        view.showKeys(KeyboardLayouts.rows(KeyboardPage.LETTERS, KeyboardLanguage.ENGLISH, FieldKind.TEXT, false))
        view.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val q = keyLabeled(view, "q")
        val down = android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, 5f, 5f, 0)
        q.dispatchTouchEvent(down)
        assertEquals("q", view.keyPreview.text.toString())
        assertTrue("the preview rises above the key", view.keyPreview.bottom <= q.top + (q.parent as View).top + 60)
        val up = android.view.MotionEvent.obtain(0, 10, android.view.MotionEvent.ACTION_UP, 5f, 5f, 0)
        q.dispatchTouchEvent(up)
    }

    @Test fun emojiTabsAreOutlineIcons() {
        val view = WirlKeyboardView(context, Recorder())
        view.showEmoji(emptyList())
        val tabs = (0 until view.emojiTabs.childCount).map { view.emojiTabs.getChildAt(it) }
        assertEquals("ABC, recent, 9 categories, delete", 12, tabs.size)
        assertTrue(tabs.drop(1).all { it is android.widget.ImageView })
    }
}
