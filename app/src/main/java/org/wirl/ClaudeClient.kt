package org.wirl

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The one cleanup function. Hold-to-clean and dictation both call it, so the same text gets the same request and result.
 * Only dictation passes recognizer [alternatives]. The model is always [ClaudeApi.MODEL].
 */
class CleanupPipeline(
    private val api: ClaudeApi,
    private val apiKey: () -> String,
    private val styleNotes: () -> String,
    private val dictionary: () -> List<DictionaryEntry>,
) {
    /** Returns the cleaned text, or throws [CleanupException] with a message for the user. */
    suspend fun clean(
        text: String,
        alternatives: List<String> = emptyList(),
        mode: CleanupMode = CleanupMode.STANDARD,
        onTiming: (ClaudeCallTiming) -> Unit = {},
        noisy: Boolean = false,
    ): String = withContext(Dispatchers.IO) {
        val key = try {
            apiKey()
        } catch (e: Exception) {
            // Encrypted storage can fail on some devices; say so instead of failing silently.
            throw CleanupException("Can't read your saved key. Paste it again in Wirl.")
        }
        if (key.isBlank()) throw CleanupException("Add your API key in Wirl")
        val system = CleanupPrompt.build(styleNotes(), dictionary(), text, alternatives, mode)
        api.clean(key, system, text, if (noisy) ClaudeApi.NOISY_EFFORT else ClaudeApi.EFFORT, onTiming)
    }
}

object ClaudeClient {
    /**
     * Cleans [text]. Dictation passes its recognizer alternatives; hold-to-clean passes none. [mode] is the dictation's
     * language mode: Cantonese or Mandarin when that model, or Google's recognizer in that language, made the transcript.
     */
    suspend fun clean(
        context: Context,
        text: String,
        alternatives: List<String> = emptyList(),
        mode: CleanupMode = CleanupMode.STANDARD,
        noisy: Boolean = false,
        onTiming: (ClaudeCallTiming) -> Unit = {},
    ): String = pipeline(context).clean(text, alternatives, mode, onTiming, noisy)

    /**
     * Ask Claude: carries out the spoken [instruction] on [text] (the field's text, or the selected [part] of it) and
     * returns the text to put in its place. [images] and [clipboard] are what's on the clipboard page ([AskContext]); [photo] is the one attached with the paperclip. Throws [CleanupException] with a message for the user.
     */
    suspend fun edit(
        context: Context,
        instruction: String,
        text: String,
        part: Boolean,
        images: List<AskScreenshot.Image> = emptyList(),
        clipboard: List<String> = emptyList(),
        photo: AskScreenshot.Image? = null,
        onRetry: () -> Unit = {},
        onTiming: (ClaudeCallTiming) -> Unit = {},
    ): String = withContext(Dispatchers.IO) {
        val prefs = Prefs(context)
        val key = try {
            prefs.apiKey
        } catch (e: Exception) {
            throw CleanupException("Can't read your saved key. Paste it again in Wirl.")
        }
        if (key.isBlank()) throw CleanupException("Add your API key in Wirl")
        val system = EditPrompt.build(prefs.styleNotes, DictionaryRepository.get(context).entries.value, text, instruction)
        val turn = EditPrompt.userTurn(instruction, text, part, images.size, clipboard, photo != null)
        val pictures = listOfNotNull(photo) + images
        val first = ClaudeApi().edit(key, system, turn, pictures, ClaudeApi.ASK_EFFORT, onTiming)
        // Not sure what was meant: think harder once before the Ask pill says "Unclear".
        if (!EditPrompt.isUnclear(first, instruction, text)) {
            first
        } else {
            onRetry()
            ClaudeApi().edit(key, system, turn, pictures, ClaudeApi.ASK_RETRY_EFFORT, onTiming)
        }
    }

    /** Opens the connection to Claude in the background, so the first dictation doesn't pay for the handshake. */
    fun warmUp() {
        Thread({ ClaudeApi().warmUp() }, "wirl-claude-warmup").start()
    }

    private fun pipeline(context: Context) = CleanupPipeline(
        api = ClaudeApi(),
        apiKey = { Prefs(context).apiKey },
        styleNotes = { Prefs(context).styleNotes },
        dictionary = { DictionaryRepository.get(context).entries.value },
    )
}
