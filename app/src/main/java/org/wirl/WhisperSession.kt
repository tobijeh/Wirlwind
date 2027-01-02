package org.wirl

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import kotlin.math.max

/**
 * The outcome of one Whisper dictation: the text, and what happened to each chunk, for Diagnostics. [duringRecording] is how
 * many chunks had already been transcribed when the user tapped stop. Only the rest were left for the stop.
 */
data class WhisperOutcome(
    val text: String,
    val chunks: List<ChunkResult>,
    val missing: List<Int>,
    val finished: Boolean,
    val stopToTextMs: Long,
    val duringRecording: Int,
    /** Time spent waiting for the model across all chunks. Near zero when it was already loaded. */
    val modelWaitMs: Long,
    /** The recording's average background noise (RMS), 0 when too short to measure. */
    val noiseFloor: Float = 0f,
) {
    /** A car, a street: cleanup thinks harder, and short text isn't typed as heard. */
    val noisy: Boolean get() = noiseFloor >= PauseDetector.NOISY_FLOOR

    /** The chunk cut at stop: the one with the highest number. Null if there were no chunks. */
    fun finalChunk(): ChunkResult? = chunks.maxByOrNull { it.seq }

    /** [stage] is "whisper", or "sensevoice" for the Cantonese model. */
    fun timing(stage: String = "whisper"): WhisperTiming = WhisperTiming(
        modelWaitMs = modelWaitMs,
        finalChunkMs = finalChunk()?.transcribeMs,
        totalMs = stopToTextMs,
        chunks = chunks.size,
        duringRecording = duringRecording,
        stage = stage,
    )
}

/**
 * One dictation with an on-device model: Whisper, or SenseVoice for Cantonese ([models] decides which). The microphone is recorded continuously until [stop]. Each pause ends a chunk,
 * and that chunk is transcribed in the background while recording goes on. No audio is written to disk: a chunk's samples
 * are dropped once it's transcribed.
 */
class WhisperSession(
    models: ModelHolder,
    language: String,
    prompt: String?,
    private val now: () -> Long,
) {
    private val modelWaitNs = java.util.concurrent.atomic.AtomicLong(0)

    // No live preview: the bubble alone shows recording. Chunks are transcribed as they're cut, in the background.
    private val pipeline = ChunkPipeline(
        model = {
            val started = System.nanoTime()
            try {
                models.get()
            } finally {
                modelWaitNs.addAndGet(System.nanoTime() - started)
            }
        },
        language = language,
        prompt = prompt,
        now = now,
        onResult = {},
    )
    @Volatile private var record: AudioRecord? = null
    private var reader: Thread? = null

    /** Starts recording. Returns false if the microphone can't be opened. */
    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        val minBuffer = AudioRecord.getMinBufferSize(PauseDetector.SAMPLE_RATE, CHANNEL, ENCODING)
        if (minBuffer <= 0) return false
        val rec = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            PauseDetector.SAMPLE_RATE,
            CHANNEL,
            ENCODING,
            max(minBuffer, PauseDetector.SAMPLES_PER_FRAME * 2 * 4),
        )
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            return false
        }
        rec.startRecording()
        record = rec
        reader = Thread({ readLoop(rec) }, "wirl-record").also { it.start() }
        return true
    }

    /**
     * Stops recording and waits for the last chunks to be transcribed, on a background thread. [onDone] runs on that thread.
     * [tappedAt] is when the user tapped stop, for the timing in Diagnostics.
     */
    fun stop(tappedAt: Long, onDone: (WhisperOutcome) -> Unit) {
        // Read now, on the caller's thread: these are the chunks done before the user tapped stop.
        val duringRecording = pipeline.completedCount()
        Thread({
            val rec = record
            record = null
            // The reader sends its last chunk before it exits, so wait for it before the queue is closed.
            reader?.join(READER_TIMEOUT_MS)
            if (rec != null) {
                runCatching { rec.stop() }
                rec.release()
            }
            val finished = pipeline.finish(FINISH_TIMEOUT_MS)
            val noise = noiseLevel
            onDone(
                WhisperOutcome(
                    text = pipeline.text(),
                    chunks = pipeline.results(),
                    missing = pipeline.missing(),
                    finished = finished,
                    stopToTextMs = now() - tappedAt,
                    duringRecording = duringRecording,
                    modelWaitMs = modelWaitNs.get() / 1_000_000,
                    noiseFloor = noise,
                ),
            )
        }, "wirl-stop").start()
    }

    /**
     * Stops recording at once and discards everything: no chunk is transcribed and nothing is returned. Used when the user
     * cancels, or turns Wirl off, mid-dictation.
     */
    fun cancel() {
        val rec = record
        record = null
        pipeline.cancel()
        Thread({
            reader?.join(READER_TIMEOUT_MS)
            if (rec != null) {
                runCatching { rec.stop() }
                rec.release()
            }
        }, "wirl-cancel").start()
    }

    /** Written by the reader when it exits, read after it's joined. */
    @Volatile private var noiseLevel = 0f

    private fun readLoop(rec: AudioRecord) {
        val frame = ShortArray(PauseDetector.SAMPLES_PER_FRAME)
        val detector = PauseDetector()
        // Room for a full chunk: the detector ends one at the latest after its maximum length, plus the frame that ends it.
        val chunk = FloatArray(MAX_CHUNK_SAMPLES)
        var size = 0
        while (record === rec) {
            val read = rec.read(frame, 0, frame.size)
            if (read < 0) {
                Log.e(TAG, "Microphone read failed: $read")
                break
            }
            if (read == 0) continue
            for (i in 0 until read) chunk[size + i] = frame[i] / 32768f
            val loudness = PauseDetector.loudness(chunk, size, size + read)
            size += read
            if (detector.onFrame(loudness)) {
                size = endChunk(chunk, size, detector, detector.cutFrame())
            }
        }
        // Whatever is left when recording stops is the last chunk.
        if (size > 0) endChunk(chunk, size, detector, Int.MAX_VALUE)
        noiseLevel = detector.averageNoise()
    }

    /**
     * Sends the chunk's first [cutFrame] frames for transcription if they had speech, and moves the rest (after a cut at
     * the quietest moment) to the start of the next chunk. Returns the new size.
     */
    private fun endChunk(chunk: FloatArray, size: Int, detector: PauseDetector, cutFrame: Int): Int {
        val frame = PauseDetector.SAMPLES_PER_FRAME
        val cut = minOf(size, cutFrame.toLong().times(frame).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        val threshold = detector.threshold()
        val hadSpeech = detector.reset()
        // Without the long quiet at either end: Whisper invents sentences for silence.
        if (hadSpeech) pipeline.submit(SilenceTrim.trim(chunk, cut, threshold))
        val rest = size - cut
        if (rest <= 0) return 0
        System.arraycopy(chunk, cut, chunk, 0, rest)
        var f = 0
        while (f < rest) {
            detector.onFrame(PauseDetector.loudness(chunk, f, minOf(rest, f + frame)), heardBefore = true)
            f += frame
        }
        return rest
    }

    private companion object {
        const val TAG = "Wirl"
        const val CHANNEL = AudioFormat.CHANNEL_IN_MONO
        const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
        const val READER_TIMEOUT_MS = 2_000L
        /** A dictation can end with a long chunk still being transcribed. Give it this long before reporting it unfinished. */
        const val FINISH_TIMEOUT_MS = 60_000L
        /** The longest chunk, plus the frame that ends it. */
        const val MAX_CHUNK_SAMPLES = (20_000 / PauseDetector.FRAME_MS + 2) * PauseDetector.SAMPLES_PER_FRAME
    }
}
