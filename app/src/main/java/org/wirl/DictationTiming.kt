package org.wirl

/** Timing of one Claude request. */
data class ClaudeCallTiming(
    /** From sending the request to the first byte of the reply. */
    val firstByteMs: Long,
    val totalMs: Long,
    /** False when this request had to open a new connection (TLS handshake included). */
    val connectionReused: Boolean,
    val outputTokens: Int?,
    /** Whether the reply used extended thinking. Wirl doesn't request thinking, so this is normally false. */
    val thinkingUsed: Boolean,
    /** The effort sent: "low", or "medium" for a noisy recording. */
    val effort: String = ClaudeApi.EFFORT,
)

/** Timing of one on-device dictation (Whisper, or SenseVoice for Cantonese). [stage] names it in Diagnostics. */
data class WhisperTiming(
    /** Time waited for the model to be ready. Near zero when the model was already loaded. */
    val modelWaitMs: Long,
    /** How long the chunk cut at stop took to transcribe. */
    val finalChunkMs: Long?,
    /** From the tap to stop until every chunk was transcribed. */
    val totalMs: Long,
    val chunks: Int,
    val duringRecording: Int,
    val stage: String = "whisper",
)

/** Every stage of one dictation, in the order it happens. Stages that didn't run are left out of the lines. */
data class DictationTiming(
    val whisper: WhisperTiming? = null,
    val claude: ClaudeCallTiming? = null,
    val insertMs: Long? = null,
    val stopToInsertMs: Long? = null,
    /** The phone's thermal state when this dictation finished. */
    val thermal: String? = null,
) {
    fun lines(): List<String> = buildList {
        whisper?.let {
            add("${it.stage} model wait: ${it.modelWaitMs} ms")
            add("${it.stage} final chunk: ${it.finalChunkMs?.let { ms -> "$ms ms" } ?: "none"}")
            add("${it.stage} total: ${it.totalMs} ms, ${it.chunks} chunks (${it.duringRecording} during recording)")
        }
        claude?.let {
            add("claude first byte: ${it.firstByteMs} ms, total: ${it.totalMs} ms, connection: ${if (it.connectionReused) "reused" else "new"}")
            val thinking = if (it.thinkingUsed) "used" else "not used"
            add("claude output tokens: ${it.outputTokens ?: "unknown"}, thinking: adaptive at ${it.effort} effort, reply $thinking")
        }
        insertMs?.let { add("insert: $it ms") }
        stopToInsertMs?.let { add("stop to insert: $it ms") }
        thermal?.let { add("thermal status: $it") }
    }
}
