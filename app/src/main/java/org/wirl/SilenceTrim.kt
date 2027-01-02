package org.wirl

/**
 * Cuts the silence off both ends of a chunk before it goes to the speech model. A chunk ends at a pause, so it used to
 * carry 300 to 600 ms of quiet at its end, and Whisper likes to fill quiet with a sentence nobody said ("That will wear
 * them out."). A little quiet is kept on each side so the first and last sounds aren't clipped.
 */
object SilenceTrim {
    /** Quiet kept before the first loud frame. */
    const val KEEP_BEFORE_MS = 300

    /**
     * Quiet kept after the last loud frame. Generous: the last words of a sentence are often said softly, under the
     * loudness threshold, and a tighter trim cut them off.
     */
    const val KEEP_AFTER_MS = 800

    /** The first [size] samples of [chunk], without the quiet at either end beyond what's kept. */
    fun trim(chunk: FloatArray, size: Int, threshold: Float = PauseDetector.DEFAULT_THRESHOLD): FloatArray {
        val frame = PauseDetector.SAMPLES_PER_FRAME
        val frames = (size + frame - 1) / frame
        var first = -1
        var last = -1
        for (f in 0 until frames) {
            val from = f * frame
            if (PauseDetector.loudness(chunk, from, minOf(size, from + frame)) >= threshold) {
                if (first < 0) first = f
                last = f
            }
        }
        if (first < 0) return chunk.copyOf(size)
        val perMs = PauseDetector.SAMPLE_RATE / 1000
        val start = maxOf(0, first * frame - KEEP_BEFORE_MS * perMs)
        val end = minOf(size, (last + 1) * frame + KEEP_AFTER_MS * perMs)
        return chunk.copyOfRange(start, end)
    }
}
