package org.wirl

import kotlin.math.sqrt

/**
 * Finds where a chunk can end. Audio is read in frames of [SAMPLES_PER_FRAME] samples (30 ms at 16 kHz). A frame counts
 * as speech when its loudness is at least the current [threshold]: the fixed minimum, or three times the background
 * noise once there's 300 ms of it to measure ([noiseFloor]), so a car or a street doesn't count as speech. That keeps
 * pauses findable in noise, and keeps noise-only audio from going to the speech model (which fills it with invented
 * sentences).
 *
 * Whisper's cost is nearly the same for any chunk, so chunks are kept short: a chunk ends at a pause of
 * [minSilenceFrames] once it is at least [minChunkFrames] long (about 5 s), and after [softMaxFrames] (about 10 s) it
 * ends at a shorter pause of [softPauseFrames]. Whatever is happening, a chunk ends at [maxFrames] (about 20 s), so one
 * long monologue still gets transcribed as it goes; that cut is made at the quietest moment of the last few seconds
 * ([cutFrame]), so a word isn't split in two.
 */
class PauseDetector(
    private val minThreshold: Float = DEFAULT_THRESHOLD,
    private val minSilenceFrames: Int = 20,
    private val maxFrames: Int = 20_000 / FRAME_MS,
    /** Frames of speech a chunk needs before it counts as speech. One loud frame is a click, not a word. */
    private val minSpeechFrames: Int = 6,
    /** A chunk isn't ended at a pause before it is this long. */
    private val minChunkFrames: Int = 5_000 / FRAME_MS,
    /** From this length, a chunk ends at a shorter pause. */
    private val softMaxFrames: Int = 10_000 / FRAME_MS,
    private val softPauseFrames: Int = 300 / FRAME_MS,
) {
    private var frames = 0
    private var speechFrames = 0
    private var silentRun = 0
    /** This chunk's frame loudness, for finding the quietest place to cut. */
    private val chunkLoudness = FloatArray(maxFrames + 2)
    /** The last [FLOOR_WINDOW] frames' loudness, across chunks, for the background noise. */
    private val recent = FloatArray(FLOOR_WINDOW)
    private var recentCount = 0
    private var floorSum = 0.0
    private var floorFrames = 0

    /**
     * The background noise: a quiet frame among the last few seconds (the [FLOOR_PERCENTILE] quietest), once at least
     * [FLOOR_MIN_FRAMES] have been heard; 0 before that. Natural speech always has short gaps, so this stays at the
     * noise level, not the voice's.
     */
    fun noiseFloor(): Float {
        val n = minOf(recentCount, FLOOR_WINDOW)
        if (n < FLOOR_MIN_FRAMES) return 0f
        val sorted = recent.copyOf(n).apply { sort() }
        return sorted[(n * FLOOR_PERCENTILE).toInt()]
    }

    /** The loudness a frame needs to count as speech right now. */
    fun threshold(): Float = (noiseFloor() * NOISE_MARGIN).coerceIn(minThreshold, maxOf(minThreshold, MAX_THRESHOLD))

    /** The average background noise over the whole recording, for Diagnostics and for how hard cleanup thinks. */
    fun averageNoise(): Float = if (floorFrames == 0) 0f else (floorSum / floorFrames).toFloat()

    /** Feeds one frame's loudness. Returns true when the chunk should end after this frame. */
    fun onFrame(loudness: Float): Boolean = onFrame(loudness, heardBefore = false)

    /** [heardBefore] is for frames carried over from the previous chunk: already counted in the background noise. */
    fun onFrame(loudness: Float, heardBefore: Boolean): Boolean {
        if (!heardBefore) {
            recent[recentCount % FLOOR_WINDOW] = loudness
            recentCount++
            val floor = noiseFloor()
            if (recentCount >= FLOOR_MIN_FRAMES) {
                floorSum += floor
                floorFrames++
            }
        }
        val threshold = threshold()
        if (frames < chunkLoudness.size) chunkLoudness[frames] = loudness
        frames++
        if (loudness >= threshold) {
            speechFrames++
            silentRun = 0
        } else {
            silentRun++
        }
        val pauseAfterSpeech = hasSpeech() && (
            (frames >= minChunkFrames && silentRun >= minSilenceFrames) ||
                (frames >= softMaxFrames && silentRun >= softPauseFrames)
            )
        return pauseAfterSpeech || frames >= maxFrames
    }

    /** Enough speech for a real word: at least [minSpeechFrames], and a fifth of the chunk, so a short noisy tail isn't "speech". */
    private fun hasSpeech(): Boolean = speechFrames >= maxOf(minSpeechFrames, (frames * MIN_SPEECH_FRACTION).toInt())

    /**
     * Where to end the chunk, in frames: all of it when it ended at a pause, or, when it ran to the maximum length, just
     * after the quietest frame of its last [CUT_SEARCH_FRAMES], so the cut falls between words. The frames after the cut
     * start the next chunk.
     */
    fun cutFrame(): Int {
        if (frames < maxFrames) return frames
        val last = minOf(frames, chunkLoudness.size)
        val from = maxOf(1, last - CUT_SEARCH_FRAMES)
        var best = last - 1
        for (f in from until last) if (chunkLoudness[f] < chunkLoudness[best]) best = f
        return best + 1
    }

    /** Starts the next chunk. Returns whether the chunk just ended had any speech in it. */
    fun reset(): Boolean {
        val hadSpeech = hasSpeech()
        frames = 0
        speechFrames = 0
        silentRun = 0
        return hadSpeech
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val FRAME_MS = 30
        const val SAMPLES_PER_FRAME = SAMPLE_RATE * FRAME_MS / 1000
        const val DEFAULT_THRESHOLD = 0.01f

        /** Speech must be this many times louder than the background noise (about 10 dB). */
        const val NOISE_MARGIN = 3f

        /** The noise-relative threshold never goes above this, so a loud voice in a loud car still counts. */
        const val MAX_THRESHOLD = 0.05f

        /** About 5 s of frames for measuring the background noise. */
        const val FLOOR_WINDOW = 5_000 / FRAME_MS

        /** The background noise is measured from 300 ms on: people start speaking after the start tone, not at once. */
        const val FLOOR_MIN_FRAMES = 300 / FRAME_MS

        /** The background noise is the frame this far up the quietest-first list. */
        const val FLOOR_PERCENTILE = 0.05f

        /** A chunk needs at least this share of speech frames. */
        const val MIN_SPEECH_FRACTION = 0.2f

        /** A forced cut looks back this far (3 s) for the quietest moment. */
        const val CUT_SEARCH_FRAMES = 3_000 / FRAME_MS

        /** Average background noise from which a recording counts as noisy (a car, a street): cleanup thinks harder. */
        const val NOISY_FLOOR = 0.006f

        /** Root-mean-square loudness of samples in -1..1, from index [from] up to (not including) [to]. */
        fun loudness(samples: FloatArray, from: Int, to: Int): Float {
            if (to <= from) return 0f
            var sum = 0.0
            for (i in from until to) sum += samples[i].toDouble() * samples[i]
            return sqrt(sum / (to - from)).toFloat()
        }
    }
}
