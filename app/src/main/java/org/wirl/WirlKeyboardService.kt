package org.wirl

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputMethodManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The Wirl keyboard: a basic English and Hebrew keyboard with emoji, and Wirl's dictation on the button in its top
 * strip. It doesn't need accessibility, so phones that switch accessibility services off (some Oppo and other Chinese
 * phones) leave it alone. Dictation is the same as the bubble's: the same on-phone models ([SpeechModels]), the same
 * cleanup decision ([DictationCleanup]) and the same Diagnostics. The text is typed at the cursor through the keyboard,
 * so no clipboard and no paste check are needed. Google's recognizer isn't used here: without an on-phone model, the
 * button says to download one.
 */
class WirlKeyboardService : InputMethodService(), WirlKeyboardView.Listener {
    private enum class State { IDLE, RECORDING, PROCESSING }

    private lateinit var prefs: Prefs
    private var view: WirlKeyboardView? = null
    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var page = KeyboardPage.LETTERS
    private var emojiShown = false
    /** The clipboard page is showing in place of the keys. */
    private var clipPageShown = false
    private val clipStore by lazy { ClipStore(this) }
    private val shift = ShiftState()
    private var field = FieldKind.TEXT

    private var state = State.IDLE
    private var whisper: WhisperSession? = null
    private var job: Job? = null
    private var sound: DictationSound? = null
    private var model: WhisperModel? = null
    private var engineLines = ""
    private var attemptStart = 0L
    private var stopTappedAt = 0L

    /** True while the recording is an Ask Claude instruction rather than a dictation. */
    private var asking = false

    /** Wirl's last change (dictated text, or Claude's edit), for the undo button. Cleared on typing or a new field. */
    private var undo: FieldEdit.Undo? = null

    /** The field's selection, as last reported, for fields that don't give their whole text. */
    private var selStart = -1
    private var selEnd = -1

    private val backToIdle = Runnable {
        if (state == State.IDLE) view?.setWirlState(BubbleView.State.IDLE)
        refreshStrip()
    }

    override fun onCreate() {
        super.onCreate()
        active = this
        prefs = Prefs(this)
        // While Wirl is the phone's keyboard, Android lets it see each copy, so the clipboard page keeps a history.
        runCatching { clipboard.addPrimaryClipChangedListener(historyListener) }
        // Read the word list off the main thread, so the first word typed doesn't wait for it.
        scope.launch(Dispatchers.Default) {
            runCatching { WordList.english(this@WirlKeyboardService) }
            launch(Dispatchers.Main) { if (showing) prepareSpeller() }
        }
    }

    override fun onCreateInputView(): View = WirlKeyboardView(this, this).also {
        view = it
        it.keyHeightDp = prefs.keyboardKeyDp.toFloat()
        it.touchLift = touchLift.value
        it.askHoldCleans = prefs.askHoldCleans
        it.folded = folded
        // Touches in the app behind the keyboard: scrolling while Wirl listens folds it to the strip.
        window.window?.let { w ->
            w.addFlags(android.view.WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH)
            w.decorView.setOnTouchListener { _, e ->
                if (e.actionMasked == android.view.MotionEvent.ACTION_OUTSIDE) onOutsideTouch()
                false
            }
        }
        // Still listening from another field or app: the new view shows Send straight away.
        it.askActive = asking
        when (state) {
            State.RECORDING -> it.setWirlState(BubbleView.State.RECORDING)
            State.PROCESSING -> it.setWirlState(BubbleView.State.BUSY)
            State.IDLE -> Unit
        }
        render()
        refreshStrip()
    }

    /** Never the full-screen editor in landscape: the keyboard stays a keyboard. */
    override fun onEvaluateFullscreenMode(): Boolean = false

    private val clipboard by lazy { getSystemService(ClipboardManager::class.java) }
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener { refreshClip() }
    private val historyListener = ClipboardManager.OnPrimaryClipChangedListener { captureClip() }

    /** The copy time of the clip last pasted from the chip, so the chip goes once it's used. */
    private var pastedClipAt: Long? = null

    // --- Autocorrect ---
    /** Words learned from the user (kept on the phone). */
    private val learnedStore by lazy { LearnedWordStore(this) }
    private var learned = LearnedWords()
    /** The speller for this field, or null while the word list loads or where autocorrect is off. */
    private var speller: Speller? = null
    /** The correction just made, which the next delete takes back. */
    private var lastFix: LastCorrection? = null

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        view?.askHoldCleans = prefs.askHoldCleans
        runCatching { clipboard.addPrimaryClipChangedListener(clipListener) }
        captureClip()
        chipShot = ClipScreenshots.recent(this, System.currentTimeMillis() - ClipChip.RECENT_MS, limit = 1)
            .firstOrNull { it.id !in clipStore.hiddenScreenshots }
        suggestedPhoto = ClipScreenshots.recent(this, System.currentTimeMillis() - AskContext.SUGGEST_MS, limit = 1, photos = true).firstOrNull()
        // Say keeps listening across fields and apps until Send or ✕: Send types into whichever field is open then.
        // An Ask is about the field it started in, so moving away drops it.
        if (!restarting && state != State.IDLE && asking) discard("moved to another field")
        if (!restarting) clearUndo()
        // Say still listening from another field or app: the keyboard comes back as the strip, swiped up for the keys.
        if (!restarting && state != State.IDLE && !asking) fold(animate = false)
        selStart = info.initialSelStart
        selEnd = info.initialSelEnd
        showing = true
        view?.keyHeightDp = prefs.keyboardKeyDp.toFloat()
        field = FieldKind.of(info.inputType)
        page = KeyboardPage.LETTERS
        emojiShown = false
        clipPageShown = false
        shift.follow(capsMode())
        lastFix = null
        prepareSpeller()
        render()
        refreshStrip()
        refreshSuggestions()
        // Load the model while the user decides what to say, so the first chunk doesn't wait.
        if (field.allowsDictation) SpeechModels.preload(this, prefs.whisperModel, prefs.whisperThreads)
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        showing = false
        // Still listening: the keyboard comes back folded in the next field or app. Idle: it opens in full next time.
        if (state == State.IDLE) unfold()
        runCatching { clipboard.removePrimaryClipChangedListener(clipListener) }
        // Say carries on with the keyboard closed (the microphone service and its notification keep it going);
        // an Ask is dropped.
        if (state != State.IDLE && asking) discard("keyboard closed")
        super.onFinishInputView(finishingInput)
        // Hidden by the app while Say listens, with the same text box still open: many apps put the keyboard away as
        // soon as the page scrolls. It comes straight back as the strip, so Send stays in reach. Not when the text
        // box went away (finishingInput: the home screen, another app), where the notification shows it still listens, and
        // not more than once a second, so an app that keeps hiding it doesn't make it flicker.
        if (!finishingInput && state != State.IDLE && !asking && !hidingOnPurpose) {
            val now = System.currentTimeMillis()
            if (now - lastReshow > RESHOW_GAP_MS) {
                lastReshow = now
                fold(animate = false)
                handler.post { if (state != State.IDLE && !showing) if (android.os.Build.VERSION.SDK_INT >= 28) runCatching { requestShowSelf(0) } }
            }
        }
    }

    /** When the keyboard last brought itself back after an app hid it. */
    private var lastReshow = 0L

    /** True while Wirl itself closes the keyboard (Back's fold after sending), so it doesn't come back. */
    private var hidingOnPurpose = false

    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        selStart = newSelStart
        selEnd = newSelEnd
        val before = shift.shifted
        shift.follow(capsMode())
        if (shift.shifted != before) render()
        refreshSuggestions()
    }

    override fun onDestroy() {
        if (active === this) active = null
        runCatching { clipboard.removePrimaryClipChangedListener(historyListener) }
        showing = false
        discard("keyboard closed")
        scope.cancel()
        super.onDestroy()
    }

    // --- Keys -------------------------------------------------------------------------------------

    private fun capsMode(): Boolean {
        val info = currentInputEditorInfo ?: return false
        if (field != FieldKind.TEXT || prefs.keyboardLanguage != KeyboardLanguage.ENGLISH) return false
        return (currentInputConnection?.getCursorCapsMode(info.inputType) ?: 0) != 0
    }

    private fun render() {
        val v = view ?: return
        if (clipPageShown) {
            v.showClipboard(clipPage(), ClipScreenshots.allowed(this), recentPhotos())
        } else if (emojiShown) {
            v.showEmoji(prefs.recentEmoji)
        } else {
            v.showKeys(
                KeyboardLayouts.rows(page, prefs.keyboardLanguage, field, shift.shifted),
                shift.mode,
                KeyboardLayouts.enterAction(currentInputEditorInfo?.imeOptions ?: 0),
            )
        }
        refreshSuggestions()
    }

    /** This person's aim on the keys, learned as they type and saved now and then. */
    private val touchLift by lazy { TouchLift(prefs.keyboardTouchLift) }

    override fun onKeyTouched(offset: Float) = touchLift.touched(offset)

    override fun onKey(action: KeyAction) {
        touchLift.keyed(delete = action == KeyAction.Delete)
        if (touchLift.takeSave()) {
            prefs.keyboardTouchLift = touchLift.value
            view?.touchLift = touchLift.value
        }
        val ic = currentInputConnection ?: return
        // Typing on means the user has moved on from Claude's change: the Undo chip goes.
        if (undo != null && action !is KeyAction.Shift && action !is KeyAction.Symbols && action !is KeyAction.MoreSymbols && action !is KeyAction.Emoji) clearUndo()
        if (action !is KeyAction.Shift && action !is KeyAction.Delete) lastFix = null
        when (action) {
            is KeyAction.Text -> {
                if (action.text.length == 1 && action.text[0] in TypedWord.ENDINGS && endWord(ic, action.text)) return
                val letters = page == KeyboardPage.LETTERS && prefs.keyboardLanguage == KeyboardLanguage.ENGLISH
                ic.commitText(if (letters && shift.shifted) action.text.uppercase() else action.text, 1)
                if (letters && shift.shifted) {
                    shift.afterLetter()
                    if (!shift.shifted) render()
                }
            }
            KeyAction.Space -> if (!endWord(ic, " ")) ic.commitText(" ", 1)
            KeyAction.Delete -> {
                if (takeBackFix(ic)) return
                if (!ic.getSelectedText(0).isNullOrEmpty()) ic.commitText("", 1) else sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
            }
            KeyAction.Enter -> {
                val editorAction = KeyboardLayouts.enterAction(currentInputEditorInfo?.imeOptions ?: 0)
                if (editorAction != null) ic.performEditorAction(editorAction) else sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
            }
            KeyAction.Shift -> { shift.tap(System.currentTimeMillis()); render() }
            KeyAction.Symbols -> { page = if (page == KeyboardPage.LETTERS) KeyboardPage.SYMBOLS else KeyboardPage.LETTERS; render() }
            KeyAction.MoreSymbols -> { page = if (page == KeyboardPage.SYMBOLS) KeyboardPage.MORE_SYMBOLS else KeyboardPage.SYMBOLS; render() }
            KeyAction.Language -> {
                val next = KeyboardLanguage.next(prefs.keyboardLanguages, prefs.keyboardLanguage)
                if (next == prefs.keyboardLanguage) return
                prefs.keyboardLanguage = next
                lastFix = null
                prepareSpeller()
                page = KeyboardPage.LETTERS
                shift.follow(capsMode())
                render()
            }
            KeyAction.Emoji -> { emojiShown = !emojiShown; clipPageShown = false; render() }
            KeyAction.Gap -> Unit
        }
    }

    // --- Autocorrect ------------------------------------------------------------------------------------

    /** Autocorrect runs in ordinary English text fields, when it's on and the app hasn't asked for no suggestions. */
    private fun autocorrectHere(): Boolean {
        val info = currentInputEditorInfo ?: return false
        return prefs.keyboardAutocorrect &&
            field == FieldKind.TEXT &&
            prefs.keyboardLanguage == KeyboardLanguage.ENGLISH &&
            info.inputType and android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS == 0
    }

    /** Builds the speller for this field: the word list, the words learned, and the Wirl dictionary's terms. */
    private fun prepareSpeller() {
        speller = null
        if (!autocorrectHere()) return
        val words = WordList.loaded() ?: return
        learned = learnedStore.load()
        val terms = runCatching { DictionaryRepository.get(this).entries.value }.getOrDefault(emptyList())
            .flatMap { it.term.lowercase().split(Regex("[^\\p{L}']+")) }
            .filter { it.isNotEmpty() }
            .toSet()
        speller = Speller(words, learned, terms)
    }

    /**
     * A word ends with [ending] (a space or punctuation): fix it if it's an obvious typo. Returns true when it typed the
     * ending itself.
     */
    private fun endWord(ic: android.view.inputmethod.InputConnection, ending: String): Boolean {
        val s = speller ?: return false
        if (!ic.getSelectedText(0).isNullOrEmpty()) return false
        if (TypedWord.midWord(ic.getTextAfterCursor(1, 0))) return false
        val word = TypedWord.before(ic.getTextBeforeCursor(WORD_LOOKBACK, 0)) ?: return false
        val fix = s.correctionFor(word)
        if (fix == null) {
            if (!s.isKnown(word)) remember(learned.kept(word))
            return false
        }
        ic.beginBatchEdit()
        ic.deleteSurroundingText(word.length, 0)
        ic.commitText(fix + ending, 1)
        ic.endBatchEdit()
        lastFix = LastCorrection(word, fix, ending)
        return true
    }

    /** Delete right after a correction puts the word back as typed, and the keyboard won't make that correction again. */
    private fun takeBackFix(ic: android.view.inputmethod.InputConnection): Boolean {
        val fix = lastFix ?: return false
        lastFix = null
        if (!fix.stillThere(ic.getTextBeforeCursor(fix.corrected.length + fix.ending.length, 0))) return false
        ic.beginBatchEdit()
        ic.deleteSurroundingText(fix.corrected.length + fix.ending.length, 0)
        ic.commitText(fix.typed + fix.ending, 1)
        ic.endBatchEdit()
        remember(learned.undid(fix.typed, fix.corrected))
        return true
    }

    private fun remember(words: LearnedWords) {
        if (words == learned) return
        learned = words
        learnedStore.save(words)
        prepareSpeller()
    }

    /** Suggestions for the word being typed, in the strip; none while dictating, selecting or between words. */
    private fun refreshSuggestions() {
        val v = view ?: return
        val s = speller
        val ic = currentInputConnection
        if (s == null || ic == null || state != State.IDLE || clipPageShown || emojiShown || selStart != selEnd) {
            v.showSuggestions(null)
            return
        }
        val word = if (TypedWord.midWord(ic.getTextAfterCursor(1, 0))) null else TypedWord.before(ic.getTextBeforeCursor(WORD_LOOKBACK, 0))
        v.showSuggestions(word?.let { s.suggest(it) })
    }

    override fun onSuggestionTap(word: String, asTyped: Boolean) {
        val ic = currentInputConnection ?: return
        clearUndo()
        lastFix = null
        val typed = TypedWord.before(ic.getTextBeforeCursor(WORD_LOOKBACK, 0)) ?: ""
        ic.beginBatchEdit()
        if (typed.isNotEmpty()) ic.deleteSurroundingText(typed.length, 0)
        ic.commitText("$word ", 1)
        ic.endBatchEdit()
        if (asTyped) remember(learned.added(word))
    }

    override fun onEmoji(emoji: String) {
        currentInputConnection?.commitText(emoji, 1) ?: return
        clearUndo()
        prefs.recentEmoji = Emoji.addRecent(prefs.recentEmoji, emoji)
    }

    // --- Clipboard chip ------------------------------------------------------------------------------

    /** What's on the clipboard, if recent: a keyboard in use may read it (Android hides it from other background apps). */
    private fun recentClip(): android.content.ClipData? {
        val clip = runCatching { clipboard.primaryClip }.getOrNull() ?: return null
        if (clip.itemCount == 0) return null
        val copiedAt = clip.description.timestamp
        return clip.takeIf { ClipChip.shows(System.currentTimeMillis(), copiedAt, pastedClipAt) }
    }

    private fun isImage(clip: android.content.ClipData): Boolean =
        clip.getItemAt(0).uri != null && (0 until clip.description.mimeTypeCount).any { clip.description.getMimeType(it).startsWith("image/") }

    private fun refreshClip() {
        val v = view ?: return
        // The clipboard button opens the clipboard page, which has the history and screenshots even when nothing is copied.
        v.setClipboardAvailable(true)
        if (state != State.IDLE) return v.showClip(null)
        val clip = recentClip()
        // A screenshot taken after the last copy shows in the chip, so it's one tap to paste, like a fresh copy.
        val now = System.currentTimeMillis()
        val shot = chipShot?.takeIf { ClipChip.shows(now, it.at, pastedClipAt) && it.at > (clip?.description?.timestamp ?: 0L) }
        if (shot == null) chipShot = null
        if (shot != null) {
            val label = getString(R.string.keyboard_clip_screenshot)
            v.showClip(label)
            clipThumbnail(shot) { thumb -> if (thumb != null && view?.clipText?.text == label) view?.showClip(label, thumb) }
            return
        }
        if (clip == null) return v.showClip(null)
        val image = isImage(clip)
        val sensitive = android.os.Build.VERSION.SDK_INT >= 33 &&
            clip.description.extras?.getBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE) == true
        val text = if (image) null else clip.getItemAt(0).coerceToText(this)?.toString()
        val label = ClipChip.label(text, image, sensitive, getString(R.string.keyboard_clip_image)) ?: return v.showClip(null)
        v.showClip(label)
        if (image && android.os.Build.VERSION.SDK_INT >= 29) {
            val uri = clip.getItemAt(0).uri
            Thread {
                val thumb = runCatching { contentResolver.loadThumbnail(uri, android.util.Size(96, 96), null) }.getOrNull()
                handler.post { if (thumb != null && view?.clipText?.text == label) view?.showClip(label, thumb) }
            }.start()
        }
    }

    /** Pastes the chip: the recent copy, or a screenshot taken since. */
    override fun onClipTap() {
        chipShot?.let { shot ->
            pastedClipAt = shot.at
            pasteEntry(shot)
            return refreshClip()
        }
        paste(recentClip() ?: return refreshClip())
    }

    /** The clipboard button: opens the clipboard page (or closes it, back to the keys). */
    override fun onClipboardTap() {
        clipPageShown = !clipPageShown
        emojiShown = false
        if (clipPageShown) captureClip()
        render()
    }

    private fun paste(clip: android.content.ClipData) {
        val ic = currentInputConnection ?: return
        val item = clip.getItemAt(0)
        if (isImage(clip)) {
            if (!commitImage(item.uri, clip.description)) ic.performContextMenuAction(android.R.id.paste)
        } else {
            val text = item.coerceToText(this)?.toString().orEmpty()
            if (text.isNotEmpty()) ic.commitText(text, 1) else ic.performContextMenuAction(android.R.id.paste)
        }
        pastedClipAt = clip.description.timestamp
        refreshClip()
    }

    /** Hands an image to the app when the field takes images. False when it doesn't. */
    private fun commitImage(uri: android.net.Uri, description: android.content.ClipDescription): Boolean {
        val ic = currentInputConnection ?: return false
        val info = currentInputEditorInfo ?: return false
        val accepted = androidx.core.view.inputmethod.EditorInfoCompat.getContentMimeTypes(info)
            .any { wanted -> (0 until description.mimeTypeCount).any { android.content.ClipDescription.compareMimeTypes(description.getMimeType(it), wanted) } }
        return accepted && androidx.core.view.inputmethod.InputConnectionCompat.commitContent(
            ic,
            info,
            androidx.core.view.inputmethod.InputContentInfoCompat(uri, description, null),
            androidx.core.view.inputmethod.InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION,
            null,
        )
    }

    // --- Clipboard history and page ------------------------------------------------------------------

    // --- Photos for Ask (Ask's photo button) -----------------------------------------------------

    /** The photo attached to the next Ask, if any. Photos aren't part of the clipboard: only an attached one is sent. */
    private var attachedPhoto: ClipEntry? = null
    /** The newest photo already attached, used or removed: it isn't suggested again. */
    private var photoSeenAt = 0L
    /** A photo just taken, offered on the strip for one-tap attaching. */
    private var suggestedPhoto: ClipEntry? = null

    private fun recentPhotos(): List<ClipEntry> =
        ClipScreenshots.recent(this, System.currentTimeMillis() - ClipHistory.SCREENSHOT_WINDOW_MS, limit = PHOTO_PAGE_COUNT, photos = true)

    override fun onAttachPick(entry: ClipEntry) {
        attachPhoto(entry)
        // Attached from the clipboard page's photo row: back to the keys, ready to Ask.
        clipPageShown = false
        render()
    }

    override fun onAttachChipTap() {
        val attached = attachedPhoto
        if (attached != null) {
            attachedPhoto = null
            photoSeenAt = maxOf(photoSeenAt, attached.at)
        } else {
            suggestedPhoto?.let { attachPhoto(it) }
        }
        refreshAttachment()
    }

    private fun attachPhoto(entry: ClipEntry) {
        attachedPhoto = entry
        suggestedPhoto = null
        photoSeenAt = maxOf(photoSeenAt, entry.at)
        refreshAttachment()
    }

    /** The photo chip: the attached photo (✕ removes it), else a photo just taken (tap attaches it). Only while idle. */
    private fun refreshAttachment() {
        val v = view ?: return
        val photo = attachedPhoto ?: suggestedPhoto?.takeIf { AskContext.suggestion(listOf(it), photoSeenAt, System.currentTimeMillis()) != null }
        if (state != State.IDLE || photo == null) return v.showAttachment(null)
        val attached = photo == attachedPhoto
        val label = getString(if (attached) R.string.keyboard_clip_photo else R.string.keyboard_attach_chip)
        v.showAttachment(label, null, attached)
        clipThumbnail(photo) { thumb -> if (thumb != null && view?.attachText?.text == label) view?.showAttachment(label, thumb, photo == attachedPhoto) }
    }

    /** A screenshot newer than the last copy, shown in the chip for a few minutes, as a fresh copy would be. */
    private var chipShot: ClipEntry? = null

    /** Takes the current copy into the history, once. Passwords (clips marked sensitive) are never kept. */
    private fun captureClip() {
        val clip = runCatching { clipboard.primaryClip }.getOrNull()?.takeIf { it.itemCount > 0 } ?: return
        val copiedAt = clip.description.timestamp.takeIf { it > 0 } ?: System.currentTimeMillis()
        if (copiedAt <= clipStore.lastCopyAt) return
        clipStore.lastCopyAt = copiedAt
        val sensitive = android.os.Build.VERSION.SDK_INT >= 33 &&
            clip.description.extras?.getBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE) == true
        if (sensitive || !field.allowsDictation) return
        val id = java.util.UUID.randomUUID().toString()
        if (isImage(clip)) {
            val uri = clip.getItemAt(0).uri
            val mime = clip.description.getMimeType(0)
            // The copying app's permission to read the image may not last: keep a copy in Wirl's own storage.
            Thread {
                val file = java.io.File(clipStore.imageDir, "$id.${extensionFor(mime)}")
                val saved = runCatching { contentResolver.openInputStream(uri)?.use { input -> file.outputStream().use { input.copyTo(it) } } != null }.getOrDefault(false)
                if (saved) handler.post { addToHistory(ClipEntry(id, ClipEntry.Kind.IMAGE, image = file.absolutePath, mime = mime, at = copiedAt)) }
            }.start()
        } else {
            val text = clip.getItemAt(0).coerceToText(this)?.toString() ?: return
            addToHistory(ClipEntry(id, ClipEntry.Kind.TEXT, text = text, at = copiedAt))
        }
    }

    private fun addToHistory(entry: ClipEntry) {
        clipStore.save(ClipHistory.add(clipStore.load(), entry, System.currentTimeMillis()))
        if (clipPageShown) render()
    }

    private fun extensionFor(mime: String?): String = when (mime) {
        "image/jpeg" -> "jpg"
        "image/gif" -> "gif"
        "image/webp" -> "webp"
        else -> "png"
    }

    private fun clipPage(): ClipHistory.Page {
        val now = System.currentTimeMillis()
        val shots = ClipScreenshots.recent(this, now - ClipHistory.SCREENSHOT_WINDOW_MS, limit = ClipHistory.MAX_SCREENSHOTS + clipStore.hiddenScreenshots.size)
        return ClipHistory.page(clipStore.load(now), shots, clipStore.hiddenScreenshots, now)
    }

    /** A card was tapped: paste it, then go back to the keys. */
    override fun onClipItemTap(entry: ClipEntry) {
        pasteEntry(entry)
        clipPageShown = false
        render()
    }

    private fun pasteEntry(entry: ClipEntry) {
        val ic = currentInputConnection ?: return
        clearUndo()
        if (entry.kind == ClipEntry.Kind.TEXT) {
            ic.commitText(entry.text.orEmpty(), 1)
            return
        }
        val uri = shareableImage(entry) ?: return refreshStrip(getString(R.string.keyboard_clip_gone))
        val mime = entry.mime ?: "image/png"
        val description = android.content.ClipDescription(getString(R.string.keyboard_clip_image), arrayOf(mime))
        if (!commitImage(uri, description)) {
            // The field doesn't take images: put it on the clipboard and let the app paste it (it may, as on Gboard).
            runCatching { clipboard.setPrimaryClip(android.content.ClipData(description, android.content.ClipData.Item(uri))) }
            clipStore.lastCopyAt = System.currentTimeMillis()
            ic.performContextMenuAction(android.R.id.paste)
        }
    }

    /** An address the app being typed in may read: Wirl's saved copy, or a screenshot copied into Wirl for this paste. */
    private fun shareableImage(entry: ClipEntry): android.net.Uri? = runCatching {
        val file = when (entry.kind) {
            ClipEntry.Kind.IMAGE -> java.io.File(entry.image ?: return null).takeIf { it.exists() } ?: return null
            ClipEntry.Kind.SCREENSHOT, ClipEntry.Kind.PHOTO -> {
                val dir = java.io.File(cacheDir, "paste").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
                val out = java.io.File(dir, "screenshot-${System.currentTimeMillis()}.${extensionFor(entry.mime)}")
                contentResolver.openInputStream(android.net.Uri.parse(entry.image))?.use { input -> out.outputStream().use { input.copyTo(it) } } ?: return null
                out
            }
            ClipEntry.Kind.TEXT -> return null
        }
        androidx.core.content.FileProvider.getUriForFile(this, "$packageName.clips", file)
    }.getOrNull()

    override fun onClipItemPin(entry: ClipEntry, pinned: Boolean) {
        val now = System.currentTimeMillis()
        if (entry.kind == ClipEntry.Kind.SCREENSHOT) {
            // A pinned screenshot is copied into Wirl, so it stays even when newer ones come (or the photo is deleted).
            val file = java.io.File(clipStore.imageDir, "${java.util.UUID.randomUUID()}.${extensionFor(entry.mime)}")
            val saved = runCatching {
                contentResolver.openInputStream(android.net.Uri.parse(entry.image))?.use { input -> file.outputStream().use { input.copyTo(it) } } != null
            }.getOrDefault(false)
            if (!saved) return refreshStrip(getString(R.string.keyboard_clip_gone))
            clipStore.hiddenScreenshots = clipStore.hiddenScreenshots + entry.id
            clipStore.save(clipStore.load(now) + ClipEntry(java.util.UUID.randomUUID().toString(), ClipEntry.Kind.IMAGE, image = file.absolutePath, mime = entry.mime, at = entry.at, pinned = true))
        } else {
            clipStore.save(ClipHistory.setPinned(clipStore.load(now), entry.id, pinned, now))
        }
        render()
    }

    override fun onClipItemDelete(entry: ClipEntry) {
        if (entry.kind == ClipEntry.Kind.SCREENSHOT) {
            // Only hidden from the page: the photo itself stays on the phone.
            clipStore.hiddenScreenshots = clipStore.hiddenScreenshots + entry.id
        } else {
            clipStore.save(ClipHistory.remove(clipStore.load(), entry.id))
        }
        render()
    }

    override fun onClipAllowScreenshots() {
        requestHideSelf(0)
        startActivity(
            Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_PAGE, MainActivity.PAGE_KEYBOARD_SCREENSHOTS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        )
    }

    override fun clipThumbnail(entry: ClipEntry, done: (android.graphics.Bitmap?) -> Unit) {
        val size = (160 * resources.displayMetrics.density).toInt()
        Thread {
            val bitmap = runCatching {
                when (entry.kind) {
                    ClipEntry.Kind.IMAGE -> decodeScaled(java.io.File(entry.image ?: return@runCatching null), size)
                    ClipEntry.Kind.SCREENSHOT, ClipEntry.Kind.PHOTO ->
                        if (android.os.Build.VERSION.SDK_INT >= 29) contentResolver.loadThumbnail(android.net.Uri.parse(entry.image), android.util.Size(size, size), null)
                        else contentResolver.openInputStream(android.net.Uri.parse(entry.image))?.use { android.graphics.BitmapFactory.decodeStream(it, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = 4 }) }
                    ClipEntry.Kind.TEXT -> null
                }
            }.getOrNull()
            handler.post { done(bitmap) }
        }.start()
    }

    private fun decodeScaled(file: java.io.File, size: Int): android.graphics.Bitmap? {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(file.absolutePath, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= size && bounds.outHeight / (sample * 2) >= size) sample *= 2
        return android.graphics.BitmapFactory.decodeFile(file.absolutePath, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
    }

    override fun onLanguageKeyLongPress() {
        getSystemService(InputMethodManager::class.java).showInputMethodPicker()
    }

    // --- The strip ----------------------------------------------------------------------------------

    private fun modelReady(m: WhisperModel): Boolean = WhisperApp.store(this).isReady(m.spec) && ModelLibraries.loads(m)

    private fun micAllowed(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Why dictation can't start right now, or null when it can. */
    private fun blocker(): Int? = when {
        !field.allowsDictation -> R.string.keyboard_password_field
        !micAllowed() -> R.string.keyboard_needs_mic
        !modelReady(prefs.whisperModel) -> R.string.keyboard_needs_model
        else -> null
    }

    private fun refreshStrip(message: String? = null) {
        val v = view ?: return
        if (state != State.IDLE) v.showSuggestions(null)
        val blocked = blocker()
        v.setSayAvailable(!(blocked != null && state == State.IDLE))
        v.recording = state == State.RECORDING
        // While recording, the dictation language sits on the button's corner, as on Gboard.
        // The language shows on Say while dictating. Ask lights up on its own when it's the one listening.
        v.showLanguageBadge(if (state == State.RECORDING && !asking) prefs.whisperModel.tag else null)
        v.setAskAvailable(blocked == null)
        v.showCancel(state != State.IDLE)
        v.setUndoAvailable(undo != null && state == State.IDLE)
        // The clipboard chip shows only while idle, so the status has room while recording.
        if (state != State.IDLE) v.showClip(null) else refreshClip()
        refreshAttachment()
        // Only messages that need attention (a result like "Raw: cleanup failed", or why dictation can't start). Otherwise
        // the strip stays empty: the button, its pill and its spinner say the rest.
        // Ask says where it is in the strip (listening, what it heard, thinking, thinking harder), so the user can see what
        // went wrong and try again: the space the strip has, used as a small "what Claude is doing" line.
        v.status.text = message ?: (if (state != State.IDLE) step else null) ?: if (state == State.IDLE && blocked != null) getString(blocked) else ""
        // A blocked button says where to fix it: tapping the line opens Wirl.
        v.status.setOnClickListener(
            when {
                blocked != null && blocked != R.string.keyboard_password_field && state == State.IDLE -> View.OnClickListener { openWirl() }
                // After an Ask, a tap on the line shows what it heard, for when the result isn't what was meant.
                lastHeard != null && state == State.IDLE -> View.OnClickListener {
                    lastHeard?.let { refreshStrip(getString(R.string.keyboard_step_heard, quote(it))) }
                    handler.removeCallbacks(backToIdle)
                    handler.postDelayed(backToIdle, MESSAGE_MS)
                }
                else -> null
            },
        )
    }

    private fun openWirl() {
        val intent = if (!micAllowed()) Intent(this, SetupActivity::class.java) else Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_PAGE, MainActivity.PAGE_DICTATION)
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** A long press on ?123 / ABC: opens Wirl's settings, and puts the keyboard away. A dictation in progress is discarded when it hides. */
    override fun onSettingsTap() {
        requestHideSelf(0)
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Slid left while recording: nothing is typed, as with the bubble's Slide to cancel. */
    /** Quick switch, as on the bubble: the next or previous ticked model. While recording, it starts again in it. */
    override fun onWirlSwipe(step: Int) {
        if (state == State.PROCESSING) return
        val current = prefs.whisperModel
        val next = ModelCycle.step(prefs.activeModels, current, { WhisperApp.store(this).isReady(it.spec) }, step)
        if (next == current) return
        val wasRecording = state == State.RECORDING
        // An instruction for Claude stays one when the language changes mid-way.
        val wasAsking = asking
        if (wasRecording) discard("switched to ${next.label} by swiping the Wirl button")
        prefs.whisperModel = next
        refreshStrip()
        view?.flashTag(next.tag)
        if (wasRecording) {
            asking = wasAsking
            startDictation()
            if (state != State.RECORDING) asking = false
        } else {
            SpeechModels.preload(this, next, prefs.whisperThreads)
        }
    }

    // --- Dictation ----------------------------------------------------------------------------------

    /** ✦: speak an instruction for Claude. A second tap (on ✦ or the Wirl button) stops, as with dictation. */
    override fun onAskTap() {
        when (state) {
            State.IDLE -> {
                clearUndo()
                asking = true
                startDictation()
                if (state != State.RECORDING) asking = false
            }
            State.RECORDING -> stopDictation()
            State.PROCESSING -> Unit
        }
    }

    /** Ask held (the default): clean up the text in the box, or the selected part, with the same cleanup as dictation. */
    override fun onAskHold() {
        if (state != State.IDLE) return
        if (!field.allowsDictation) return refreshStrip(getString(R.string.keyboard_password_field))
        clearUndo()
        runClean()
    }

    override fun onCancelTap() {
        if (state != State.IDLE) discard(if (state == State.RECORDING) "cancelled with ✕ while recording" else "cancelled with ✕ while Claude was working")
    }

    override fun onUndoTap() {
        val change = undo ?: return
        clearUndo()
        val ic = currentInputConnection
        val read = readField()
        if (ic == null || read == null || !FieldEdit.canUndo(change, fieldKey(), read.text)) {
            refreshStrip()
            return
        }
        ic.beginBatchEdit()
        ic.setSelection(change.start, change.start + change.replacement.length)
        ic.commitText(change.original, 1)
        ic.endBatchEdit()
        refreshStrip()
    }

    private fun clearUndo() {
        if (undo == null) return
        undo = null
        refreshStrip()
    }

    override fun onWirlTap() {
        when (state) {
            State.IDLE -> startDictation()
            State.RECORDING -> stopDictation()
            State.PROCESSING -> Unit
        }
    }

    private fun startDictation() {
        val blocked = blocker()
        if (blocked != null) {
            refreshStrip()
            if (blocked != R.string.keyboard_password_field) openWirl()
            return
        }
        handler.removeCallbacks(backToIdle)
        val chosen = prefs.whisperModel
        val threads = prefs.whisperThreads
        val language = WhisperPrompt.languageFor(chosen)
        // SenseVoice takes no prompt; dictionary terms reach it through Claude's cleanup instead.
        val prompt = if (chosen.engine == ModelEngine.SENSE_VOICE) null else WhisperPrompt.build(DictionaryRepository.get(this).entries.value.map { it.term })
        attemptStart = System.currentTimeMillis()
        stopTappedAt = 0L
        model = chosen
        ClaudeClient.warmUp()
        // Android stops background microphone use unless a microphone foreground service is running.
        runCatching { ContextCompat.startForegroundService(this, DictationService.forKeyboard(this, asking)) }
        val created = WhisperSession(SpeechModels.holderFor(this, chosen, threads), language, prompt, now = { System.currentTimeMillis() })
        if (!created.start()) {
            created.stop(System.currentTimeMillis()) {}
            stopDictationService()
            refreshStrip(getString(R.string.keyboard_mic_busy))
            return
        }
        whisper = created
        engineLines = DiagnosticsText.engineLines(chosen, language, threads, prompt)
        DictationTones.play(DictationTones.START)
        val audio = getSystemService(AudioManager::class.java)
        sound = DictationSound(
            enabled = true,
            focus = AndroidAudioFocus(audio),
            muter = AndroidStreamMuter(audio),
            store = prefs.mutedStreams,
            now = { System.currentTimeMillis() },
        ).also { it.begin() }
        state = State.RECORDING
        // No "Listening…": the pulsing pill already says it (the owner's call).
        step = null
        view?.askActive = asking
        view?.setWirlState(BubbleView.State.RECORDING)
        QuickSwitch.startLabel(ModelCycle.canSwitch(prefs.activeModels, chosen) { WhisperApp.store(this).isReady(it.spec) }, chosen)
            ?.let { view?.flashTag(it) }
        refreshStrip()
    }

    /** The notification's Send, with no text box open: what was said goes through cleanup onto the clipboard. */
    fun sendFromNotification() {
        if (state == State.RECORDING) stopDictation()
    }

    /** The notification's Cancel: nothing is typed or copied. */
    fun cancelFromNotification() {
        if (state != State.IDLE) discard("cancelled from the notification")
    }

    private fun stopDictation() {
        val current = whisper ?: return
        // A stray tap, under a second: discarded without processing or a message.
        if (RecordingRules.tooShort(System.currentTimeMillis() - attemptStart)) return discard("recording under 1 second")
        stopTappedAt = System.currentTimeMillis()
        DictationTones.play(DictationTones.END)
        state = State.PROCESSING
        if (asking) step = getString(R.string.keyboard_step_hearing)
        view?.setWirlState(BubbleView.State.BUSY)
        refreshStrip()
        current.stop(stopTappedAt) { outcome -> handler.post { finishRecording(current, outcome) } }
    }

    private fun finishRecording(current: WhisperSession, outcome: WhisperOutcome) {
        // Discarded while transcribing: this outcome is dropped.
        if (whisper !== current) return
        whisper = null
        stopDictationService()
        val used = model ?: prefs.whisperModel
        val engine = DiagnosticsText.modelLines(engineLines, outcome)
        val modelTiming = outcome.timing(DiagnosticsText.stageName(used))
        val soundLines = endSound()
        val spoken = SpeechGate.spokenWords(outcome.text)
        if (outcome.text.isBlank() || !SpeechGate.callsClaude(spoken)) {
            val failure = outcome.chunks.firstNotNullOfOrNull { it.error }
            val timing = DictationTiming(thermal = thermalNow(), whisper = modelTiming, stopToInsertMs = sinceStop())
            if (failure != null) {
                val message = getString(R.string.whisper_failed, if (used.engine == ModelEngine.SENSE_VOICE) "SenseVoice" else "Whisper", failure)
                record(message, DiagnosticsText.attempt(timing, listOf(DiagnosticsText.section("ENGINE", engine.lines()), DiagnosticsText.section("TRANSCRIPT", listOf("(empty)"))), soundLines))
                finish(inserted = false, message = message)
            } else {
                // Silence, noise, or only sound annotations: nothing goes to Claude and nothing is typed.
                record(
                    DictationError.messageFor(DictationError.NO_SPEECH, null),
                    DiagnosticsText.attempt(timing, listOf(DiagnosticsText.section("ENGINE", engine.lines()), DiagnosticsText.section("TRANSCRIPT", listOf("no words spoken", "raw: ${Visible.mark(outcome.text)}"))), soundLines),
                )
                // Ask says it heard nothing, so the user knows to try again; dictation stays quiet, as the bubble does.
                finish(inserted = false, message = if (asking) getString(R.string.keyboard_step_no_words) else null)
            }
            return
        }
        if (asking) return runAsk(spoken, engine, modelTiming, soundLines)
        job = scope.launch {
            val result = DictationCleanup.run(this@WirlKeyboardService, spoken, emptyList(), used.language.cleanupMode, fromOnPhoneModel = true, noisy = outcome.noisy)
            // Discarded while Claude was answering (keyboard closed, moved to another field): type nothing.
            ensureActive()
            val chosen = result.outcome
            if (chosen == null) {
                val timing = DictationTiming(thermal = thermalNow(), whisper = modelTiming, claude = result.claude, stopToInsertMs = sinceStop())
                record(
                    DictationError.messageFor(DictationError.NO_SPEECH, null),
                    DiagnosticsText.attempt(timing, listOf(DiagnosticsText.section("ENGINE", engine.lines()), DiagnosticsText.section("CLEANUP", listOf(result.line))), soundLines),
                )
                finish(inserted = false, message = null)
                return@launch
            }
            val insertStart = System.nanoTime()
            val placed = type(chosen.text)
            val insertMs = (System.nanoTime() - insertStart) / 1_000_000
            val note = when {
                placed == null -> getString(R.string.copied_paste)
                chosen is DictationOutcome.Raw && chosen.reason != null -> getString(R.string.raw_cleanup_failed, chosen.reason)
                else -> null
            }
            val timing = DictationTiming(thermal = thermalNow(), whisper = modelTiming, claude = result.claude, insertMs = insertMs, stopToInsertMs = sinceStop())
            val insertLines = listOf(
                "raw transcript: ${Visible.mark(spoken)}",
                "cleaned output: ${(chosen as? DictationOutcome.Cleaned)?.text?.let { Visible.mark(it) } ?: "not used"}",
                "placed for insert: ${Visible.mark(placed ?: chosen.text)}",
                if (placed != null) "method: keyboard (typed at the cursor)" else "method: clipboard (the field was gone)",
            )
            record(
                note ?: "Typed by the Wirl keyboard",
                DiagnosticsText.attempt(
                    timing,
                    listOf(
                        DiagnosticsText.section("ENGINE", engine.lines()),
                        DiagnosticsText.section("CLEANUP", listOf(result.line)),
                        DiagnosticsText.section("INSERT", insertLines),
                    ),
                    soundLines,
                ),
                result.cleaned?.exceptionOrNull(),
            )
            finish(inserted = placed != null, message = note)
        }
    }

    /** The field's whole text and selection, in the field's own positions, or null when it can't be read. */
    private data class FieldText(val text: String, val selStart: Int, val selEnd: Int, val styled: CharSequence = text)

    private fun readField(): FieldText? {
        val ic = currentInputConnection ?: return null
        // With its styles, so Ask keeps bold, italics and underline that are already there (rich text boxes only).
        val request = ExtractedTextRequest().apply { hintMaxChars = 0; flags = android.view.inputmethod.InputConnection.GET_TEXT_WITH_STYLES }
        val extracted = runCatching { ic.getExtractedText(request, 0) }.getOrNull()
        if (extracted?.text != null && extracted.startOffset == 0) {
            return FieldText(extracted.text.toString(), extracted.selectionStart, extracted.selectionEnd, extracted.text)
        }
        // Some fields don't give their text this way: read around the cursor instead, from the last known selection.
        if (selStart < 0 || selEnd < 0) return null
        val before = ic.getTextBeforeCursor(EditPrompt.MAX_CHARS + 1, 0)?.toString() ?: return null
        val selected = ic.getSelectedText(0)?.toString().orEmpty()
        val after = ic.getTextAfterCursor(EditPrompt.MAX_CHARS + 1, 0)?.toString().orEmpty()
        val start = minOf(selStart, selEnd)
        // Only when the text before the cursor is the whole start of the field can positions be trusted.
        if (before.length != start) return null
        return FieldText(before + selected + after, start, start + selected.length)
    }

    private fun fieldKey(): String = currentInputEditorInfo?.let { "${it.packageName}/${it.fieldId}" }.orEmpty()

    /**
     * Ask Claude: [instruction] (what was spoken) goes to Claude with the selection, or the whole field, and the reply
     * replaces it. The original is kept for Undo. If the user changed the text meanwhile, nothing is overwritten.
     */
    private fun runAsk(instruction: String, engine: String, modelTiming: WhisperTiming?, soundLines: List<String>) {
        val read = readField()
        val timing = { claude: ClaudeCallTiming? -> DictationTiming(thermal = thermalNow(), whisper = modelTiming, claude = claude, stopToInsertMs = sinceStop()) }
        val askLines = mutableListOf("instruction: ${Visible.mark(instruction)}")
        if (read == null) {
            record("Ask Claude: couldn't read the text box", DiagnosticsText.attempt(timing(null), listOf(DiagnosticsText.section("ENGINE", engine.lines()), DiagnosticsText.section("ASK CLAUDE", askLines + "field: unreadable")), soundLines))
            return finish(inserted = false, message = getString(R.string.keyboard_ask_failed, "can't read this text box"))
        }
        val plainSpan = FieldEdit.target(read.text, read.selStart, read.selEnd)
        // Claude sees bold, italics and underline that are already there as tags, so it keeps them.
        val styledPart = if (read.styled.length == read.text.length) read.styled.subSequence(plainSpan.start, plainSpan.end) else plainSpan.text
        // Chat apps that format with symbols (WhatsApp's *bold*): Claude sees the symbols as tags and writes tags back,
        // which go in as the app's symbols. Everywhere else, real styles.
        val markup = ChatMarkup.forApp(currentInputEditorInfo?.packageName)
        val span = plainSpan.copy(text = if (markup != null) ChatMarkup.toTags(plainSpan.text, markup) else RichText.toTags(styledPart))
        askLines += "scope: ${if (span.part) "selection (${span.text.length} characters)" else "whole field (${span.text.length} characters)"}"
        if (span.text.length > EditPrompt.MAX_CHARS) {
            record("Ask Claude: text too long", DiagnosticsText.attempt(timing(null), listOf(DiagnosticsText.section("ASK CLAUDE", askLines)), soundLines))
            return finish(inserted = false, message = getString(R.string.keyboard_ask_too_long))
        }
        val key = fieldKey()
        // Everything on the clipboard page goes along for reference; Claude uses it only when the instruction mentions it.
        captureClip()
        val now = System.currentTimeMillis()
        val picked = AskContext.pick(clipPage(), now)
        val clipboardText = picked.texts.map { EditPrompt.clipboardItem(it.text.orEmpty(), AskContext.age(it.at, now), it.pinned) }
        val photoEntry = attachedPhoto
        lastHeard = instruction
        showStep(getString(R.string.keyboard_step_thinking))
        job = scope.launch {
            var claude: ClaudeCallTiming? = null
            val images = withContext(Dispatchers.IO) {
                picked.images.mapNotNull { entry ->
                    val where = entry.image ?: return@mapNotNull null
                    val uri = if (entry.kind == ClipEntry.Kind.IMAGE) android.net.Uri.fromFile(java.io.File(where)) else android.net.Uri.parse(where)
                    AskScreenshot.load(this@WirlKeyboardService, uri)
                }
            }
            val photo = photoEntry?.image?.let { where -> withContext(Dispatchers.IO) { AskScreenshot.load(this@WirlKeyboardService, android.net.Uri.parse(where)) } }
            askLines += "photo: " + when {
                photoEntry == null -> "none"
                photo == null -> "couldn't be read, sent without it"
                else -> "attached (${photo.width}×${photo.height})"
            }
            askLines += "clipboard sent: ${picked.texts.size} copies, ${images.size} of ${picked.images.size} pictures" +
                images.joinToString("") { " (${it.width}×${it.height})" }
            val reply = runCatching {
                ClaudeClient.edit(this@WirlKeyboardService, instruction, span.text, span.part, images, clipboardText, photo, onRetry = {
                    handler.post { if (state == State.PROCESSING) showStep(getString(R.string.keyboard_step_harder)) }
                }) { claude = it }
            }
            // The attached photo goes with one Ask, then it's done.
            if (photoEntry != null && reply.isSuccess && attachedPhoto == photoEntry) attachedPhoto = null
            // Discarded while Claude was working (keyboard closed, moved to another field): change nothing.
            ensureActive()
            val failure = reply.exceptionOrNull()
            if (failure != null) {
                val reason = (failure as? CleanupException)?.message ?: "unexpected error"
                record("Ask Claude failed: $reason", DiagnosticsText.attempt(timing(claude), listOf(DiagnosticsText.section("ENGINE", engine.lines()), DiagnosticsText.section("ASK CLAUDE", askLines)), soundLines), failure)
                return@launch finish(inserted = false, message = getString(R.string.keyboard_ask_failed, reason))
            }
            // Claude couldn't tell what was wanted, or talked about the task instead of doing it: nothing is typed, and the
            // Ask pill says it's unsure.
            if (EditPrompt.isUnclear(reply.getOrThrow(), instruction, span.text)) {
                askLines += "reply: unclear (${reply.getOrThrow().length} characters, not applied)"
                record("Ask Claude: unclear", DiagnosticsText.attempt(timing(claude), listOf(DiagnosticsText.section("ASK CLAUDE", askLines)), soundLines))
                val why = EditPrompt.unclearReason(reply.getOrThrow())
                finish(
                    inserted = false,
                    message = if (why != null) getString(R.string.keyboard_step_unclear, why) else getString(R.string.keyboard_step_unclear),
                )
                view?.flashAskUnsure()
                return@launch
            }
            val replacement = FieldEdit.replacement(span, reply.getOrThrow())
            askLines += "reply: ${replacement?.let { "${it.length} characters" } ?: "no change"}"
            if (replacement == null) {
                record("Ask Claude: no change", DiagnosticsText.attempt(timing(claude), listOf(DiagnosticsText.section("ASK CLAUDE", askLines)), soundLines))
                return@launch finish(inserted = false, message = getString(R.string.keyboard_ask_nothing))
            }
            val ic = currentInputConnection
            val now = readField()
            if (ic == null || now == null || now.text != read.text || fieldKey() != key) {
                // The text changed while Claude worked: never overwrite what the user typed. The result goes on the clipboard.
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Claude", RichText.plain(replacement)))
                askLines += "applied: no, the text changed meanwhile (put on the clipboard)"
                record("Ask Claude: text changed meanwhile", DiagnosticsText.attempt(timing(claude), listOf(DiagnosticsText.section("ASK CLAUDE", askLines)), soundLines))
                return@launch finish(inserted = false, message = getString(R.string.keyboard_ask_field_changed))
            }
            // Tags become real bold, italics and underline; a plain text box just gets the words.
            val styledReply: CharSequence = if (markup != null) ChatMarkup.fromTags(replacement, markup) else RichText.parse(replacement)
            if (RichText.hasTags(replacement)) askLines += "formatting: bold, italics or underline" + if (markup != null) " (as the app's symbols)" else ""
            ic.beginBatchEdit()
            ic.setSelection(span.start, span.end)
            ic.commitText(styledReply, 1)
            ic.endBatchEdit()
            undo = FieldEdit.Undo(key, span.start, styledPart, styledReply.toString())
            askLines += "applied: yes"
            // Claude's own few words on what it did ("Bolding Thursday"), else a plain word.
            val done = EditPrompt.action(reply.getOrThrow()) ?: when {
                replacement.isEmpty() -> getString(R.string.keyboard_step_cleared)
                RichText.hasTags(replacement) -> getString(R.string.keyboard_step_formatted)
                else -> getString(R.string.keyboard_step_edited)
            }
            record("Changed by Ask Claude", DiagnosticsText.attempt(timing(claude), listOf(DiagnosticsText.section("ENGINE", engine.lines()), DiagnosticsText.section("ASK CLAUDE", askLines)), soundLines))
            finish(inserted = true, message = done)
        }
    }

    /**
     * Cleans up the field's text (or the selection) with [ClaudeClient.clean], the one cleanup every dictation uses, and
     * puts the result in its place in one edit that the undo button can take back. An empty reply, a remark about the
     * recording or a reply that answers the text instead of cleaning it up changes nothing.
     */
    private fun runClean() {
        handler.removeCallbacks(backToIdle)
        attemptStart = System.currentTimeMillis()
        stopTappedAt = attemptStart
        val read = readField()
        val lines = mutableListOf<String>()
        val timing = { claude: ClaudeCallTiming? -> DictationTiming(thermal = thermalNow(), claude = claude, stopToInsertMs = sinceStop()) }
        val entry = { message: String, claude: ClaudeCallTiming?, failure: Throwable? ->
            record(message, DiagnosticsText.attempt(timing(claude), listOf(DiagnosticsText.section("CLEAN UP (holding Ask)", lines)), emptyList()), failure)
        }
        if (read == null) {
            lines += "field: unreadable"
            entry("Clean up: couldn't read the text box", null, null)
            return refreshStrip(getString(R.string.keyboard_clean_failed, "can't read this text box"))
        }
        val span = FieldEdit.target(read.text, read.selStart, read.selEnd)
        lines += "scope: ${if (span.part) "selection" else "whole field"} (${span.text.length} characters)"
        if (span.text.isBlank()) return refreshStrip(getString(R.string.keyboard_clean_nothing))
        if (span.text.length > EditPrompt.MAX_CHARS) {
            entry("Clean up: text too long", null, null)
            return refreshStrip(getString(R.string.keyboard_ask_too_long))
        }
        val key = fieldKey()
        state = State.PROCESSING
        step = getString(R.string.keyboard_step_cleaning)
        asking = true
        view?.askActive = true
        view?.setWirlState(BubbleView.State.BUSY)
        refreshStrip()
        job = scope.launch {
            var claude: ClaudeCallTiming? = null
            val reply = runCatching { ClaudeClient.clean(this@WirlKeyboardService, span.text) { claude = it } }
            ensureActive()
            val failure = reply.exceptionOrNull()
            if (failure != null) {
                val reason = (failure as? CleanupException)?.message ?: "unexpected error"
                lines += "failed: $reason"
                entry("Clean up failed: $reason", claude, failure)
                return@launch finish(inserted = false, message = getString(R.string.keyboard_clean_failed, reason))
            }
            val cleaned = reply.getOrThrow().trim()
            lines += "reply: ${cleaned.length} characters"
            // Never clear the text for an empty reply or a remark about a recording.
            if (cleaned.isEmpty() || SpeechGate.isRecordingRemark(cleaned)) {
                lines += "applied: no, empty reply"
                entry("Clean up: no change", claude, null)
                return@launch finish(inserted = false, message = getString(R.string.keyboard_ask_nothing))
            }
            val terms = DictionaryMatcher.relevant(DictionaryRepository.get(this@WirlKeyboardService).entries.value, span.text).map { it.term }
            if (SpeechGate.isReplyToSpeaker(span.text, cleaned, terms)) {
                lines += "applied: no, Claude answered the text instead of cleaning it up"
                entry("Clean up: Claude answered instead", claude, null)
                return@launch finish(inserted = false, message = getString(R.string.keyboard_clean_refused))
            }
            val replacement = FieldEdit.replacement(span, cleaned)
            if (replacement == null) {
                lines += "applied: no change needed"
                entry("Clean up: no change", claude, null)
                return@launch finish(inserted = false, message = getString(R.string.keyboard_ask_nothing))
            }
            val ic = currentInputConnection
            val now = readField()
            if (ic == null || now == null || now.text != read.text || fieldKey() != key) {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Cleaned up", replacement))
                lines += "applied: no, the text changed meanwhile (put on the clipboard)"
                entry("Clean up: text changed meanwhile", claude, null)
                return@launch finish(inserted = false, message = getString(R.string.keyboard_ask_field_changed))
            }
            ic.beginBatchEdit()
            ic.setSelection(span.start, span.end)
            ic.commitText(replacement, 1)
            ic.endBatchEdit()
            undo = FieldEdit.Undo(key, span.start, span.text, replacement)
            lines += "applied: yes"
            entry("Cleaned up by holding Ask", claude, null)
            finish(inserted = true, message = getString(R.string.keyboard_step_cleaned))
        }
    }

    /**
     * Types [text] at the cursor, with a space before it only where words would run together. Returns what was typed,
     * or null when the field was gone, in which case the text goes on the clipboard instead.
     */
    private fun type(text: String): String? {
        val ic = currentInputConnection
        // No text box open (sent from the notification, or the keyboard was closed while Claude worked), or a password
        // box: the words go on the clipboard instead.
        if (ic == null || !showing || !field.allowsDictation) {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Dictation", text))
            return null
        }
        val before = ic.getTextBeforeCursor(TEXT_AROUND, 0)?.toString().orEmpty()
        val selected = ic.getSelectedText(0)?.toString().orEmpty()
        val after = ic.getTextAfterCursor(TEXT_AROUND, 0)?.toString().orEmpty()
        val piece = TextInsertion.pieceFor(before + selected + after, before.length, before.length + selected.length, text, allowLeadingSpace = before.isNotEmpty())
        // Where the text goes in the field, so the undo button can take it back.
        val start = readField()?.let { minOf(it.selStart, it.selEnd) }?.takeIf { it >= 0 }
        ic.commitText(piece, 1)
        undo = start?.let { FieldEdit.Undo(fieldKey(), it, selected, piece) }
        return piece
    }

    /** Back to idle after a dictation: a green check for a moment when text went in, and a message if there is one. */
    /** Ask's current step for the strip ("Listening…", "Thinking… “…”"), or null for dictation and when idle. */
    private var step: String? = null

    private fun showStep(text: String?) {
        step = text
        refreshStrip()
    }

    /** Ask's last spoken instruction: tapping the strip's line shows it, to check what was heard. */
    private var lastHeard: String? = null

    /** A spoken instruction, short enough to quote in the strip. */
    private fun quote(said: String): String = said.trim().let { if (it.length > 60) it.take(57).trimEnd() + "…" else it }

    private fun finish(inserted: Boolean, message: String?) {
        step = null
        state = State.IDLE
        // Sent from the notification, with no keyboard to show it: say where it went.
        if (!showing && message != null) android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show()
        asking = false
        job = null
        view?.setWirlState(if (inserted) BubbleView.State.DONE else BubbleView.State.IDLE)
        refreshStrip(message)
        val shown = if (message != null) MESSAGE_MS else DONE_MS
        handler.postDelayed(backToIdle, shown)
        // Folded by Back: the strip shows the result for a moment, then the keyboard goes away as asked. Folded by scrolling
        // or by moving to another app or field: the full keyboard comes back once it's sent, for typing on.
        if (folded) handler.postDelayed({ if (state == State.IDLE) { if (foldedByBack) closeFolded() else unfold() } }, shown)
    }

    /**
     * True while the keyboard is folded to its strip: Back or the hide-keyboard button was pressed during a dictation or
     * an Ask, which carries on (Say still shows Send) until it sends or ✕ cancels it, and then the keyboard closes.
     */
    private var folded = false

    /** Folded by Back or the hide-keyboard button (the keyboard closes once it's sent), rather than by scrolling or moving on. */
    private var foldedByBack = false

    private fun fold(byBack: Boolean = false, animate: Boolean = true) {
        if (!folded) foldedByBack = byBack
        folded = true
        view?.setFolded(true, animate)
        // While it follows the user from app to app, the keyboard's own slide in and out is switched off, so coming
        // back reads as a blink rather than a slide down and up again (phones whose apps don't drive the animation).
        if (!animate) quietWindow(true)
    }

    /** The keyboard window's own show and hide animation, saved while it's switched off. */
    private var savedWindowAnimations: Int? = null

    private fun quietWindow(quiet: Boolean) {
        val w = window.window ?: return
        if (quiet) {
            if (savedWindowAnimations == null) savedWindowAnimations = w.attributes.windowAnimations
            w.setWindowAnimations(0)
        } else {
            savedWindowAnimations?.let { w.setWindowAnimations(it) }
            savedWindowAnimations = null
        }
    }

    private fun unfold() {
        folded = false
        foldedByBack = false
        view?.folded = false
        quietWindow(false)
    }

    /** A swipe up on the folded strip opens the full keyboard; the dictation carries on. */
    override fun onStripSwipeUp() {
        if (folded) unfold()
    }

    /**
     * A touch in the app behind the keyboard (scrolling, reading) while Wirl listens or works: fold to the strip, so the
     * screen is free and Say still shows Send.
     */
    private fun onOutsideTouch() {
        if (state != State.IDLE && !folded && isInputViewShown) fold()
    }

    private fun closeFolded() {
        unfold()
        hidingOnPurpose = true
        requestHideSelf(0)
        hidingOnPurpose = false
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        // Back (or the navigation bar's hide-keyboard button) while Wirl is listening or working: fold to the strip
        // rather than close, so what's being said isn't lost.
        if (keyCode == KeyEvent.KEYCODE_BACK && isInputViewShown && state != State.IDLE) {
            if (event.repeatCount == 0 && (!folded || !foldedByBack)) { fold(byBack = true); foldedByBack = true }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && folded) return true
        return super.onKeyUp(keyCode, event)
    }

    /** Stops whatever is recording or cleaning up and throws it away: nothing is typed. [reason] goes to Diagnostics. */
    private fun discard(reason: String) {
        val active = state != State.IDLE
        step = null
        job?.cancel()
        job = null
        whisper?.cancel()
        whisper = null
        stopDictationService()
        val soundLines = endSound()
        if (active) {
            record(
                "Discarded: $reason",
                DiagnosticsText.attempt(DictationTiming(thermal = thermalNow()), listOf(DiagnosticsText.section("TRANSCRIPT", listOf(reason))), soundLines),
            )
        }
        state = State.IDLE
        asking = false
        view?.setWirlState(BubbleView.State.IDLE)
        refreshStrip()
        // Cancelled while folded by Back: the keyboard was on its way out, so it goes now. Folded any other way, the full
        // keyboard comes back.
        if (folded) {
            if (showing && foldedByBack) closeFolded() else unfold()
        }
    }

    private fun endSound(): List<String> {
        val current = sound ?: return emptyList()
        sound = null
        current.end()
        return current.log
    }

    private fun stopDictationService() {
        runCatching { stopService(Intent(this, DictationService::class.java)) }
    }

    private fun sinceStop(): Long? = if (stopTappedAt > 0) System.currentTimeMillis() - stopTappedAt else null

    private fun thermalNow(): String = ThermalStatus.read(getSystemService(PowerManager::class.java))

    private fun record(message: String, details: String, throwable: Throwable? = null) {
        val entry = DiagnosticEntry(
            time = if (attemptStart == 0L) System.currentTimeMillis() else attemptStart,
            engines = "Wirl keyboard",
            errorCode = null,
            message = message,
            stackTrace = throwable?.let { android.util.Log.getStackTraceString(it) },
            details = details,
        )
        prefs.diagnostics = DiagnosticsLog.add(prefs.diagnostics, entry)
    }

    companion object {
        /** At most one return a second after an app hides the keyboard while Say listens. */
        const val RESHOW_GAP_MS = 1_000L
        /** How far back to look for the word being typed. */
        private const val WORD_LOOKBACK = 48

        /** How many recent photos Ask's photo page shows. */
        private const val PHOTO_PAGE_COUNT = 12

        /** The running keyboard, for the listening notification's Send and Cancel. */
        @Volatile var active: WirlKeyboardService? = null
            private set

        /** True while the Wirl keyboard is on screen. The bubble hides then, so there's one Wirl button, not two. */
        @Volatile var showing = false
            private set

        private const val TEXT_AROUND = 200
        private const val DONE_MS = 1200L
        private const val MESSAGE_MS = 3500L



    }
}

/** Whether the Wirl keyboard is switched on in the phone's keyboard settings, and whether it's the one in use. */
object WirlKeyboardStatus {
    private fun id(context: android.content.Context) =
        android.content.ComponentName(context, WirlKeyboardService::class.java).flattenToShortString()

    /** Switched on in Settings › Keyboards, so it can be chosen. */
    fun isEnabled(context: android.content.Context): Boolean = runCatching {
        context.getSystemService(InputMethodManager::class.java).enabledInputMethodList.any { it.id == id(context) }
    }.getOrDefault(false)

    /** The keyboard the phone uses now. */
    fun isDefault(context: android.content.Context): Boolean {
        val current = android.provider.Settings.Secure.getString(context.contentResolver, android.provider.Settings.Secure.DEFAULT_INPUT_METHOD)
            ?: return false
        return android.content.ComponentName.unflattenFromString(current) == android.content.ComponentName(context, WirlKeyboardService::class.java)
    }
}
