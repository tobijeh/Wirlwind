package org.wirl

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Wirl keyboard's layouts, shift, field kinds, enter key and emoji. Plain JUnit: no Android views. */
class WirlKeyboardTest {
    private fun labels(row: List<Key>) = row.filter { it.action != KeyAction.Gap }.map { it.label }

    @Test fun englishIsQwertyWithANumberRow() {
        val rows = KeyboardLayouts.rows(KeyboardPage.LETTERS, KeyboardLanguage.ENGLISH, FieldKind.TEXT, shifted = false)
        assertEquals(5, rows.size)
        assertEquals("1234567890".map { it.toString() }, labels(rows[0]))
        assertEquals("qwertyuiop".map { it.toString() }, labels(rows[1]))
        assertEquals("asdfghjkl".map { it.toString() }, labels(rows[2]))
        assertEquals(listOf("⇧") + "zxcvbnm".map { it.toString() } + listOf("⌫"), labels(rows[3]))
        assertEquals(listOf("?123", ",", "English", ".", "⏎"), labels(rows[4]))
    }

    @Test fun theSpaceBarIsWideAndInTheMiddle() {
        for (field in listOf(FieldKind.TEXT, FieldKind.NUMBER, FieldKind.PASSWORD)) {
            val bottom = KeyboardLayouts.rows(KeyboardPage.LETTERS, KeyboardLanguage.ENGLISH, field, shifted = false).last()
            val space = bottom.indexOfFirst { it.action == KeyAction.Space }
            val left = bottom.take(space).sumOf { it.weight.toDouble() }
            val right = bottom.drop(space + 1).sumOf { it.weight.toDouble() }
            assertEquals("centred in $field", left, right, 0.001)
            assertTrue("half the row in $field", bottom[space].weight >= 5f)
        }
        val comma = KeyboardLayouts.rows(KeyboardPage.LETTERS, KeyboardLanguage.ENGLISH, FieldKind.TEXT, false).last().first { it.label == "," }
        assertEquals("holding the comma opens emoji", KeyAction.Emoji, comma.longPress)
    }

    @Test fun shiftTurnsTheNumberRowIntoSymbols() {
        val shifted = KeyboardLayouts.rows(KeyboardPage.LETTERS, KeyboardLanguage.ENGLISH, FieldKind.TEXT, shifted = true)
        assertEquals("!@#$%^&*()".map { it.toString() }, labels(shifted[0]))
        val plain = KeyboardLayouts.rows(KeyboardPage.LETTERS, KeyboardLanguage.ENGLISH, FieldKind.TEXT, shifted = false)
        assertEquals("1234567890".map { it.toString() }, labels(plain[0]))
        val hebrew = KeyboardLayouts.rows(KeyboardPage.LETTERS, KeyboardLanguage.HEBREW, FieldKind.TEXT, shifted = true)
        assertEquals("1234567890".map { it.toString() }, labels(hebrew[0]))
    }

    @Test fun shiftShowsCapitals() {
        val rows = KeyboardLayouts.rows(KeyboardPage.LETTERS, KeyboardLanguage.ENGLISH, FieldKind.TEXT, shifted = true)
        assertEquals("QWERTYUIOP".map { it.toString() }, labels(rows[1]))
    }

    @Test fun hebrewFollowsTheGboardLayoutWithoutShift() {
        val rows = KeyboardLayouts.rows(KeyboardPage.LETTERS, KeyboardLanguage.HEBREW, FieldKind.TEXT, shifted = true)
        assertEquals(listOf("ק", "ר", "א", "ט", "ו", "ן", "ם", "פ", "⌫"), labels(rows[1]))
        assertEquals("שדגכעיחלךף".map { it.toString() }, labels(rows[2]))
        assertEquals("זסבהנמצתץ".map { it.toString() }, labels(rows[3]))
        assertFalse("no capitals in Hebrew", rows.flatten().any { it.action == KeyAction.Shift })
        assertTrue(labels(rows[4]).contains("עברית"))
        // Staggered like Gboard: the top and bottom letter rows start half a key in, the middle row is full.
        assertEquals(KeyAction.Gap, rows[1].first().action)
        assertEquals(KeyAction.Text("ש"), rows[2].first().action)
        assertEquals(KeyAction.Gap, rows[3].first().action)
    }

    @Test fun everyRowFitsTheWidth() {
        for (page in KeyboardPage.entries) for (language in KeyboardLanguage.entries) for (field in FieldKind.entries) {
            for (row in KeyboardLayouts.rows(page, language, field, shifted = false)) {
                // Every row fills the width exactly, so keys are the same size on every row and the rows line up.
                assertEquals("$page $language $field", 10.0, row.sumOf { it.weight.toDouble() }, 0.001)
            }
        }
    }

    @Test fun symbolsPagesSwapAndComeBackToLetters() {
        val symbols = KeyboardLayouts.rows(KeyboardPage.SYMBOLS, KeyboardLanguage.ENGLISH, FieldKind.TEXT, shifted = false)
        assertTrue(labels(symbols[1]).containsAll(listOf("@", "#", "$", "&")))
        assertEquals("ABC", symbols[4].first().label)
        assertEquals(KeyAction.MoreSymbols, symbols[3].first().action)
        val more = KeyboardLayouts.rows(KeyboardPage.MORE_SYMBOLS, KeyboardLanguage.ENGLISH, FieldKind.TEXT, shifted = false)
        assertTrue(labels(more[2]).contains("€"))
    }

    @Test fun emailFieldsGetAtAndDotCom() {
        val bottom = KeyboardLayouts.rows(KeyboardPage.LETTERS, KeyboardLanguage.ENGLISH, FieldKind.EMAIL, shifted = false).last()
        assertTrue(labels(bottom).containsAll(listOf("@", ".com", ".")))
        assertFalse(bottom.any { it.action == KeyAction.Emoji })
    }

    @Test fun fieldKindsComeFromTheInputType() {
        val text = InputType.TYPE_CLASS_TEXT
        assertEquals(FieldKind.PASSWORD, FieldKind.of(text or InputType.TYPE_TEXT_VARIATION_PASSWORD))
        assertEquals(FieldKind.PASSWORD, FieldKind.of(text or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD))
        assertEquals(FieldKind.PASSWORD, FieldKind.of(text or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD))
        assertEquals(FieldKind.PASSWORD, FieldKind.of(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD))
        assertEquals(FieldKind.EMAIL, FieldKind.of(text or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS))
        assertEquals(FieldKind.NUMBER, FieldKind.of(InputType.TYPE_CLASS_PHONE))
        assertEquals(FieldKind.TEXT, FieldKind.of(text or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES))
        assertFalse("passwords are never dictated", FieldKind.PASSWORD.allowsDictation)
        assertTrue(FieldKind.EMAIL.allowsDictation)
    }

    @Test fun enterDoesTheFieldsActionOrANewLine() {
        assertEquals(EditorInfo.IME_ACTION_SEND, KeyboardLayouts.enterAction(EditorInfo.IME_ACTION_SEND))
        assertEquals(EditorInfo.IME_ACTION_SEARCH, KeyboardLayouts.enterAction(EditorInfo.IME_ACTION_SEARCH))
        assertNull(KeyboardLayouts.enterAction(EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_ENTER_ACTION))
        assertNull(KeyboardLayouts.enterAction(EditorInfo.IME_ACTION_NONE))
        assertNull(KeyboardLayouts.enterAction(EditorInfo.IME_ACTION_UNSPECIFIED))
    }

    @Test fun shiftCapitalizesOneLetterLocksOnDoubleTapAndFollowsSentences() {
        val shift = ShiftState()
        shift.tap(0)
        assertEquals(ShiftState.Mode.ONCE, shift.mode)
        shift.afterLetter()
        assertEquals(ShiftState.Mode.OFF, shift.mode)

        shift.tap(1000)
        shift.tap(1200)
        assertEquals("double tap locks", ShiftState.Mode.LOCKED, shift.mode)
        shift.afterLetter()
        assertEquals(ShiftState.Mode.LOCKED, shift.mode)
        shift.tap(5000)
        assertEquals(ShiftState.Mode.OFF, shift.mode)

        shift.follow(capsMode = true)
        assertEquals("sentence start", ShiftState.Mode.ONCE, shift.mode)
        shift.follow(capsMode = false)
        assertEquals("taken back mid-sentence", ShiftState.Mode.OFF, shift.mode)

        shift.tap(9000)
        shift.follow(capsMode = false)
        assertEquals("a tapped shift stays", ShiftState.Mode.ONCE, shift.mode)
    }

    @Test fun recentEmojiComeFirstWithoutRepeats() {
        var recent = emptyList<String>()
        recent = Emoji.addRecent(recent, "😀")
        recent = Emoji.addRecent(recent, "❤️")
        recent = Emoji.addRecent(recent, "😀")
        assertEquals(listOf("😀", "❤️"), recent)
        repeat(50) { recent = Emoji.addRecent(recent, "x$it") }
        assertEquals(Emoji.RECENT_MAX, recent.size)
    }

    @Test fun everyEmojiCategoryHasSingleEmoji() {
        assertEquals(9, Emoji.CATEGORIES.size)
        for (category in Emoji.CATEGORIES) {
            assertTrue(category.emoji.size >= 20)
            assertTrue(category.emoji.none { it.isBlank() || it.contains(' ') })
        }
    }

    @Test fun keyHeightStaysWithinTheSlider() {
        assertEquals(48, KeyboardHeight.DEFAULT_DP)
        assertEquals(KeyboardHeight.MIN_DP, KeyboardHeight.clamp(10))
        assertEquals(KeyboardHeight.MAX_DP, KeyboardHeight.clamp(200))
        assertEquals(50, KeyboardHeight.clamp(50))
    }

    @Test fun aRecentClipShowsUntilPastedOrOld() {
        val now = 1_000_000_000L
        assertTrue(ClipChip.shows(now, now - 60_000, pastedAt = null))
        assertFalse("too old", ClipChip.shows(now, now - ClipChip.RECENT_MS - 1, pastedAt = null))
        assertFalse("already pasted", ClipChip.shows(now, now - 60_000, pastedAt = now - 60_000))
        assertTrue("a newer copy after a paste", ClipChip.shows(now, now - 10_000, pastedAt = now - 60_000))
        assertFalse("no copy time", ClipChip.shows(now, 0, pastedAt = null))
    }

    @Test fun theClipChipPreviewsTextHidesPasswordsAndNamesImages() {
        assertEquals("Meet at the clinic at 5", ClipChip.label("  Meet at the clinic at 5\nsecond line", image = false, sensitive = false))
        val long = ClipChip.label("a".repeat(50), image = false, sensitive = false)!!
        assertEquals(ClipChip.MAX_CHARS, long.length)
        assertTrue(long.endsWith("…"))
        assertEquals("••••••", ClipChip.label("hunter2", image = false, sensitive = true))
        assertEquals("Image", ClipChip.label(null, image = true, sensitive = false))
        assertEquals(null, ClipChip.label("   ", image = false, sensitive = false))
    }

    @Test fun theSpaceBarCyclesOnlyTheLanguagesTurnedOn() {
        val both = setOf(KeyboardLanguage.ENGLISH, KeyboardLanguage.HEBREW)
        assertEquals(KeyboardLanguage.HEBREW, KeyboardLanguage.next(both, KeyboardLanguage.ENGLISH))
        assertEquals(KeyboardLanguage.ENGLISH, KeyboardLanguage.next(both, KeyboardLanguage.HEBREW))
        assertEquals("one language: stays", KeyboardLanguage.ENGLISH, KeyboardLanguage.next(setOf(KeyboardLanguage.ENGLISH), KeyboardLanguage.ENGLISH))
        assertEquals(KeyboardLanguage.HEBREW, KeyboardLanguage.next(setOf(KeyboardLanguage.HEBREW), KeyboardLanguage.ENGLISH))
    }
}
