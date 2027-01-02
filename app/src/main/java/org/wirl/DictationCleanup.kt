package org.wirl

import android.content.Context

/**
 * What a dictation inserts, decided the same way for the bubble and the Wirl keyboard: [outcome] is null when nothing
 * should be inserted (Claude replied with nothing, or with a remark about the recording). [line] is the CLEANUP line
 * for Diagnostics.
 */
data class CleanupResult(
    val outcome: DictationOutcome?,
    val cleaned: Result<String>?,
    val claude: ClaudeCallTiming?,
    val line: String,
)

object DictationCleanup {
    /**
     * Cleans up [spoken] with the one cleanup function, or types it as heard when it's short, clean English from the
     * on-phone model ([fromOnPhoneModel]) in standard mode. A word the dictionary may correct always goes through cleanup.
     * [alternatives] are the recognizer's other readings (Google's only). A [noisy] recording (a car, a street) always
     * goes through cleanup, which thinks harder.
     */
    suspend fun run(
        context: Context,
        spoken: String,
        alternatives: List<String>,
        mode: CleanupMode,
        fromOnPhoneModel: Boolean,
        noisy: Boolean = false,
    ): CleanupResult {
        val aiEnabled = Prefs(context).dictationCleanup
        var claude: ClaudeCallTiming? = null
        val dictionaryTerms = DictionaryMatcher.relevant(DictionaryRepository.get(context).entries.value, spoken).map { it.term }
        val asHeard = aiEnabled && fromOnPhoneModel && mode == CleanupMode.STANDARD && !noisy &&
            SpeechGate.typesAsHeard(spoken, dictionaryHit = dictionaryTerms.isNotEmpty())
        val cleaned = if (aiEnabled && !asHeard) {
            runCatching { ClaudeClient.clean(context, spoken, alternatives, mode = mode, noisy = noisy) { claude = it } }
        } else {
            null
        }
        if (SpeechGate.textToInsert(spoken, aiEnabled, cleaned) == null) {
            return CleanupResult(null, cleaned, claude, nothingLine(cleaned))
        }
        val decided = if (asHeard) DictationOutcome.AsHeard(spoken) else DictationDecision.decide(spoken, aiEnabled, cleaned, dictionaryTerms)
        // A spoken row of numbers is typed as one string of digits, whoever wrote the text.
        val outcome = decided.withText(DigitRuns.join(decided.text))
        return CleanupResult(outcome, cleaned, claude, line(aiEnabled, outcome, cleaned))
    }

    private fun nothingLine(cleaned: Result<String>?): String = when {
        cleaned?.getOrNull()?.let(SpeechGate::isRecordingRemark) == true ->
            "cleanup: reply was a remark about the recording, nothing inserted"
        else -> "cleanup: empty reply, nothing inserted"
    }

    private fun line(aiEnabled: Boolean, outcome: DictationOutcome, cleaned: Result<String>?): String = when {
        !aiEnabled -> "cleanup: off"
        outcome is DictationOutcome.Cleaned -> "cleanup: ok"
        outcome is DictationOutcome.AsHeard ->
            "cleanup: skipped, short and clean (${SpeechGate.AS_HEARD_MAX_WORDS} words or fewer, no filler, corrections, commands or dictionary words), typed as heard"
        outcome is DictationOutcome.Spoken ->
            "cleanup: Claude answered instead of cleaning up (it sounded like a request), so the spoken words were inserted. Reply: ${Visible.mark(cleaned?.getOrNull())}"
        else -> "cleanup: failed (${(outcome as DictationOutcome.Raw).reason})"
    }
}
