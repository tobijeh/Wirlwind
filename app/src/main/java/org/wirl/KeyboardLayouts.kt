package org.wirl

import android.text.InputType
import android.view.inputmethod.EditorInfo

/** What a key on the Wirl keyboard does. */
sealed interface KeyAction {
    /** Types [text] (upper-cased while shift is on, for letters). */
    data class Text(val text: String) : KeyAction
    data object Shift : KeyAction
    data object Delete : KeyAction
    data object Enter : KeyAction
    data object Space : KeyAction
    /** Letters → the first symbols page, or back to letters from any symbols page. */
    data object Symbols : KeyAction
    /** Between the two symbols pages. */
    data object MoreSymbols : KeyAction
    /** English ↔ Hebrew: a sideways swipe on the space bar. A long press on it opens the system keyboard picker. */
    data object Language : KeyAction
    data object Emoji : KeyAction
    /** An empty gap, for the half-key indents of the middle letter rows. */
    data object Gap : KeyAction
}

/**
 * One key: its label, what it does, its width relative to a letter key, and whether it's a function key (tinted).
 * [longPress] is what holding it does (shown as a small [hint] in its corner), as the comma opens emoji on Gboard.
 */
data class Key(
    val label: String,
    val action: KeyAction,
    val weight: Float = 1f,
    val function: Boolean = false,
    val longPress: KeyAction? = null,
    val hint: String? = null,
)

/** The kind of field being typed into, from its input type. */
enum class FieldKind {
    TEXT, EMAIL, PASSWORD, NUMBER, URI;

    /** Dictation is off in password fields: a password is never dictated or sent for cleanup. */
    val allowsDictation: Boolean get() = this != PASSWORD

    companion object {
        fun of(inputType: Int): FieldKind {
            val variation = inputType and InputType.TYPE_MASK_VARIATION
            return when (inputType and InputType.TYPE_MASK_CLASS) {
                InputType.TYPE_CLASS_TEXT -> when (variation) {
                    InputType.TYPE_TEXT_VARIATION_PASSWORD,
                    InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                    InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD -> PASSWORD
                    InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                    InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> EMAIL
                    InputType.TYPE_TEXT_VARIATION_URI -> URI
                    else -> TEXT
                }
                InputType.TYPE_CLASS_NUMBER ->
                    if (variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) PASSWORD else NUMBER
                InputType.TYPE_CLASS_PHONE, InputType.TYPE_CLASS_DATETIME -> NUMBER
                else -> TEXT
            }
        }
    }
}

enum class KeyboardLanguage(val spaceLabel: String) {
    ENGLISH("English"), HEBREW("עברית");

    companion object {
        /**
         * The next of the user's keyboard languages after [current] (a hold or sideways swipe on the space bar), in
         * this list's order. With one language on, it stays.
         */
        fun next(enabled: Set<KeyboardLanguage>, current: KeyboardLanguage): KeyboardLanguage {
            val on = entries.filter { it in enabled }
            if (on.isEmpty()) return current
            val i = on.indexOf(current)
            return if (i < 0) on.first() else on[(i + 1) % on.size]
        }
    }
}

enum class KeyboardPage { LETTERS, SYMBOLS, MORE_SYMBOLS }

/** How tall the Wirl keyboard's keys can be, in dp (the slider on Settings › Keyboard). 48 matches Gboard's default. */
object KeyboardHeight {
    const val MIN_DP = 38
    const val MAX_DP = 62
    const val DEFAULT_DP = 48

    fun clamp(dp: Int): Int = dp.coerceIn(MIN_DP, MAX_DP)
}

/**
 * The Wirl keyboard's layouts: a number row on every page, then three rows and the bottom row. English is QWERTY and
 * Hebrew is the standard Israeli layout, as on Gboard. No autocorrect, suggestions or swipe typing: dictation is the main
 * way in, and the keys are for passwords, addresses and small fixes.
 */
object KeyboardLayouts {
    private val NUMBERS = "1234567890".map { key(it) }

    /** With shift on, the number row types the symbols above the numbers, as on Gboard. */
    private val SHIFTED_NUMBERS = "!@#$%^&*()".map { key(it) }

    private val ENGLISH = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
    private val HEBREW = listOf("קראטוןםפ", "שדגכעיחלךף", "זסבהנמצתץ")

    private fun key(c: Char) = Key(c.toString(), KeyAction.Text(c.toString()))
    private fun keys(s: String) = s.map { key(it) }
    private fun keysOf(vararg labels: String) = labels.map { Key(it, KeyAction.Text(it)) }

    private val shift = Key("⇧", KeyAction.Shift, 1.5f, function = true)
    private val delete = Key("⌫", KeyAction.Delete, 1.5f, function = true)
    private val halfGap = Key("", KeyAction.Gap, 0.5f)

    fun rows(page: KeyboardPage, language: KeyboardLanguage, field: FieldKind, shifted: Boolean): List<List<Key>> =
        listOf(numberRow(page, language, shifted)) + middleRows(page, language, shifted) + listOf(bottomRow(page, language, field))

    private fun numberRow(page: KeyboardPage, language: KeyboardLanguage, shifted: Boolean): List<Key> =
        if (shifted && page == KeyboardPage.LETTERS && language == KeyboardLanguage.ENGLISH) SHIFTED_NUMBERS else NUMBERS

    private fun middleRows(page: KeyboardPage, language: KeyboardLanguage, shifted: Boolean): List<List<Key>> = when (page) {
        KeyboardPage.LETTERS -> when (language) {
            KeyboardLanguage.ENGLISH -> {
                val cased = ENGLISH.map { if (shifted) it.uppercase() else it }
                listOf(
                    keys(cased[0]),
                    listOf(halfGap) + keys(cased[1]) + listOf(halfGap),
                    listOf(shift) + keys(cased[2]) + listOf(delete),
                )
            }
            // Hebrew has no capitals, so no shift; delete sits at the end of the top row, as on Gboard. Each row is staggered
            // half a key from the one below it: the top row starts half a key in, the middle row is full, the bottom row is indented.
            KeyboardLanguage.HEBREW -> listOf(
                listOf(halfGap) + keys(HEBREW[0]) + listOf(delete),
                keys(HEBREW[1]),
                listOf(halfGap) + keys(HEBREW[2]) + listOf(halfGap),
            )
        }
        KeyboardPage.SYMBOLS -> listOf(
            keysOf("@", "#", "$", "_", "&", "-", "+", "(", ")", "/"),
            keysOf("%", "=", "*", "\"", "'", ":", ";", "!", "?", "~"),
            listOf(Key("=\\<", KeyAction.MoreSymbols, 1.5f, function = true)) +
                keysOf("<", ">", "[", "]", "{", "}", "\\") + listOf(delete),
        )
        KeyboardPage.MORE_SYMBOLS -> listOf(
            keysOf("`", "|", "•", "√", "π", "÷", "×", "¶", "∆", "^"),
            keysOf("£", "¢", "€", "¥", "°", "©", "®", "™", "✓", "§"),
            listOf(Key("?123", KeyAction.MoreSymbols, 1.5f, function = true)) +
                keysOf("«", "»", "…", "¿", "¡", "¬", "¦") + listOf(delete),
        )
    }

    /**
     * ?123 (or ABC), comma, space, period and enter, with the space bar wide and in the middle of the row. Emoji is a long
     * press on the comma, and the language a sideways swipe on the space bar, as Gboard can do. Email and web-address
     * fields get @ and .com in place of the comma. Widths add to 10.
     */
    private fun bottomRow(page: KeyboardPage, language: KeyboardLanguage, field: FieldKind): List<Key> {
        val pageKey = Key(if (page == KeyboardPage.LETTERS) "?123" else "ABC", KeyAction.Symbols, 1.5f, function = true)
        val period = Key(".", KeyAction.Text("."))
        val enter = Key("⏎", KeyAction.Enter, 1.5f, function = true)
        return if (field == FieldKind.EMAIL || field == FieldKind.URI) {
            listOf(
                pageKey,
                Key("@", KeyAction.Text("@")),
                Key(language.spaceLabel, KeyAction.Space, 3.5f),
                Key(".com", KeyAction.Text(".com"), 1.5f),
                period,
                enter,
            )
        } else {
            listOf(
                pageKey,
                Key(",", KeyAction.Text(","), longPress = KeyAction.Emoji, hint = "😊"),
                Key(language.spaceLabel, KeyAction.Space, 5f),
                period,
                enter,
            )
        }
    }

    /**
     * The editor action the enter key performs (search, send, go, next, done), or null to type a new line: when the field
     * asks for no enter action, or gives none.
     */
    fun enterAction(imeOptions: Int): Int? {
        if (imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0) return null
        return when (val action = imeOptions and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_NONE, EditorInfo.IME_ACTION_UNSPECIFIED -> null
            else -> action
        }
    }
}

/**
 * Shift on the Wirl keyboard: a tap capitalizes the next letter, a quick second tap locks capitals, and a tap while
 * locked turns it off. At the start of a sentence (the field's caps mode) the next letter is capitalized on its own.
 */
class ShiftState(private val doubleTapMs: Long = 400L) {
    enum class Mode { OFF, ONCE, LOCKED }

    var mode: Mode = Mode.OFF
        private set

    private var lastTap = 0L

    /** True when the current ONCE came from the sentence start rather than a tap, so it can be taken back. */
    private var automatic = false

    val shifted: Boolean get() = mode != Mode.OFF

    fun tap(now: Long) {
        mode = when (mode) {
            Mode.OFF -> Mode.ONCE
            Mode.ONCE -> if (!automatic && now - lastTap <= doubleTapMs) Mode.LOCKED else Mode.OFF
            Mode.LOCKED -> Mode.OFF
        }
        automatic = false
        lastTap = now
    }

    /** A letter was typed: a one-letter shift ends. */
    fun afterLetter() {
        if (mode == Mode.ONCE) mode = Mode.OFF
        automatic = false
    }

    /** The cursor moved: capitalize at a sentence start ([capsMode]), and take back an automatic capital elsewhere. */
    fun follow(capsMode: Boolean) {
        when {
            mode == Mode.LOCKED -> Unit
            capsMode && mode == Mode.OFF -> { mode = Mode.ONCE; automatic = true }
            !capsMode && mode == Mode.ONCE && automatic -> { mode = Mode.OFF; automatic = false }
        }
    }
}
