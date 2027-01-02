package org.wirl

/**
 * How far the Wirl keyboard moves a touch up before it finds its key, as a share of a row, learned from how this person
 * types. Fingers land below where their owner aims, by an amount that differs from person to person. The top third of
 * every key always types the key above ([MIN], the owner's choice: learning from centred touches had shrunk the lift to
 * nothing, and the top edge of K still typed K); learning can only add to that, up to [MAX].
 *
 * Each character typed gives a sample: how far below the key's centre the finger landed ([touched]). A sample counts only
 * once the next key is anything but delete ([keyed]); a letter that was deleted straight away may have been the wrong
 * key, so it teaches nothing. Kept on the phone only.
 */
class TouchLift(start: Float = START) {
    var value: Float = start.coerceIn(MIN, MAX)
        private set

    private var touch: Float? = null
    private var typed: Float? = null
    private var samples = 0

    /** A finger went down on a character key, [offset] rows below its centre (negative: above). */
    fun touched(offset: Float) {
        touch = offset
    }

    /** A key was typed. [delete] says whether it was delete, which throws away the last letter's sample. */
    fun keyed(delete: Boolean) {
        if (delete) {
            typed = null
            touch = null
            return
        }
        typed?.let { learn(it) }
        typed = touch
        touch = null
    }

    private fun learn(offset: Float) {
        // A wild touch (the finger slid, or landed between rows) says nothing about aim.
        if (offset < -0.5f || offset > 0.5f) return
        value = (value + RATE * (offset - value)).coerceIn(MIN, MAX)
        samples++
    }

    /** True once every [SAVE_EVERY] samples, when the value is worth saving. */
    fun takeSave(): Boolean {
        if (samples < SAVE_EVERY) return false
        samples = 0
        return true
    }

    companion object {
        const val MIN = 1f / 3f
        const val START = MIN
        const val MAX = 0.45f
        /** Each sample moves the value this share of the way: about a hundred letters to settle. */
        const val RATE = 0.02f
        const val SAVE_EVERY = 20

        /**
         * How far up a touch at [y] (pixels from the top of the keys) is moved before it finds its key: [full] (the
         * learned lift), but never above the top row, and not at all on the bottom row. The space bar is wide and pressed
         * from below, so lifting a touch on its top part sent it to C, V or B instead (the owner's report).
         */
        fun liftFor(y: Float, full: Float, bottomRowTop: Float): Float =
            if (y >= bottomRowTop) 0f else minOf(full, y - 1f).coerceAtLeast(0f)
    }
}
