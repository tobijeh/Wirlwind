package org.wirl

/** How a dictation attempt reads in Diagnostics, the same for the bubble and the Wirl keyboard. */
object DiagnosticsText {
    /** One section: a title, then its lines indented. */
    fun section(title: String, lines: List<String>): String =
        (listOf(title) + lines.filter { it.isNotBlank() }.map { "  $it" }).joinToString("\n")

    /** The full text for one attempt: timing first, then the sections, then the sound log. */
    fun attempt(timing: DictationTiming, sections: List<String>, soundLines: List<String>): String =
        (listOf(section("TIMING", timing.lines())) + sections + listOf(section("SOUND", soundLines.ifEmpty { listOf("none") })))
            .joinToString("\n\n")

    /** The engine lines of an on-phone model ([engineLines]), then what happened to each chunk. */
    fun modelLines(engineLines: String, outcome: WhisperOutcome): String = buildString {
        appendLine(engineLines)
        val afterStop = outcome.chunks.size - outcome.duringRecording
        appendLine(
            "chunks: ${outcome.chunks.size} total, ${outcome.duringRecording} transcribed during recording, " +
                "$afterStop after stop, failed: ${outcome.chunks.count { it.error != null }}, missing: ${outcome.missing}",
        )
        for (chunk in outcome.chunks) {
            val error = chunk.error?.let { ", error: $it" }.orEmpty()
            val dropped = chunk.dropReason?.let { ", dropped: $it" }.orEmpty()
            val repeats = chunk.repeatNote?.let { ", $it" }.orEmpty()
            appendLine("chunk ${chunk.seq}: ${chunk.transcribeMs} ms for ${chunk.samples} samples$error$dropped$repeats: [${Visible.mark(chunk.text)}]")
        }
        appendLine(
            "background noise: ${"%.4f".format(java.util.Locale.ROOT, outcome.noiseFloor)} RMS" +
                if (outcome.noisy) " (noisy: cleanup at ${ClaudeApi.NOISY_EFFORT} effort)" else " (quiet)",
        )
        append("stop to text: ${outcome.stopToTextMs} ms")
        if (!outcome.finished) append("\nwarning: transcription didn't finish in time")
    }

    /** The engine lines when an on-phone model starts: which model, language, threads and prompt. */
    fun engineLines(model: WhisperModel, language: String, threads: Int, prompt: String?): String =
        if (model.engine == ModelEngine.SENSE_VOICE) {
            listOf(
                "engine: sensevoice (sherpa-onnx), model: ${model.label} (${model.fileName.substringBefore(".tar")}), language: $language",
                "threads: $threads, use_itn: ${SenseVoice.USE_ITN}, cleanup: ${model.language.cleanupMode.name.lowercase()} mode",
            ).joinToString("\n")
        } else {
            listOf(
                "engine: whisper, model: ${model.label} (${model.fileName}), language: $language",
                "threads: $threads, initial prompt: ${if (prompt == null) "none" else "dictionary terms"}",
            ).joinToString("\n")
        }

    /** The stage name in the TIMING section. */
    fun stageName(model: WhisperModel): String = if (model.engine == ModelEngine.SENSE_VOICE) "sensevoice" else "whisper"
}
