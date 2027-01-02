package org.wirl

/**
 * Catches Whisper's repetition loops: greedy decoding can get stuck and write the same phrase again and again ("so I
 * went there and so I went there and so I went there…"). A person can repeat a word or two ("very very", "no no no"),
 * so short repeats are left for cleanup; only a phrase of [MIN_PHRASE_WORDS]+ words said back to back, or any phrase
 * repeated [MIN_LOOP] or more times, counts as a loop and is cut to one copy. Text without spaces (Chinese) is checked
 * by character.
 */
object RepeatGuard {
    /** A phrase this long, said twice in a row, is a loop. Nobody dictates the same four words twice on purpose. */
    const val MIN_PHRASE_WORDS = 4

    /** Any phrase (one word or more) this many times in a row is a loop. */
    const val MIN_LOOP = 3

    /**
     * A single word needs more copies before it counts as a loop: people say "no no no" or "yes yes yes" on purpose,
     * and cutting it to one "no" left too few letters, so the dictation was dropped.
     */
    const val MIN_WORD_LOOP = 4

    /** The longest phrase looked for, in words. */
    private const val MAX_PHRASE_WORDS = 16

    /** For text without spaces: a run of at least this many characters, [MIN_LOOP]+ times in a row. */
    private const val MIN_CJK_CHARS = 2
    private const val MAX_CJK_CHARS = 30

    data class Result(val text: String, val removed: Int) {
        val looped get() = removed > 0
    }

    /** [text] with every loop cut to one copy, and how many copies were removed. */
    fun collapse(text: String): Result {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return Result(text, 0)
        return if (' ' in trimmed) collapseWords(trimmed) else collapseChars(trimmed)
    }

    /** Whether [text] has a loop. */
    fun loops(text: String): Boolean = collapse(text).looped

    private fun norm(word: String) = word.lowercase().trim { !it.isLetterOrDigit() }

    private fun collapseWords(text: String): Result {
        val words = text.split(Regex("\\s+")).toMutableList()
        var removed = 0
        var changed = true
        while (changed) {
            changed = false
            // Longest phrases first, so a looping sentence is cut as a whole rather than word by word.
            loop@ for (n in minOf(MAX_PHRASE_WORDS, words.size / 2) downTo 1) {
                var i = 0
                while (i + 2 * n <= words.size) {
                    var copies = 1
                    while (i + (copies + 1) * n <= words.size && same(words, i, i + copies * n, n)) copies++
                    val isLoop = copies >= (if (n == 1) MIN_WORD_LOOP else MIN_LOOP) || (copies >= 2 && n >= MIN_PHRASE_WORDS)
                    if (isLoop) {
                        // Keep the first copy, but the last copy's ending punctuation, so the sentence still ends.
                        val lastEnd = words[i + copies * n - 1]
                        repeat((copies - 1) * n) { words.removeAt(i + n) }
                        words[i + n - 1] = words[i + n - 1].trimEnd { !it.isLetterOrDigit() } + lastEnd.takeLastWhile { !it.isLetterOrDigit() }
                        removed += copies - 1
                        changed = true
                        break@loop
                    }
                    i++
                }
            }
        }
        return Result(words.joinToString(" "), removed)
    }

    private fun same(words: List<String>, a: Int, b: Int, n: Int): Boolean {
        for (k in 0 until n) if (norm(words[a + k]) != norm(words[b + k]) || norm(words[a + k]).isEmpty()) return false
        return true
    }

    private fun collapseChars(text: String): Result {
        var s = text
        var removed = 0
        var changed = true
        while (changed) {
            changed = false
            loop@ for (n in minOf(MAX_CJK_CHARS, s.length / MIN_LOOP) downTo MIN_CJK_CHARS) {
                var i = 0
                while (i + MIN_LOOP * n <= s.length) {
                    val unit = s.substring(i, i + n)
                    var copies = 1
                    while (s.startsWith(unit, i + copies * n)) copies++
                    if (copies >= MIN_LOOP && unit.any { it.isLetter() }) {
                        s = s.substring(0, i + n) + s.substring(i + copies * n)
                        removed += copies - 1
                        changed = true
                        break@loop
                    }
                    i++
                }
            }
        }
        return Result(s, removed)
    }

    /** A short sentence ending this many chunks, nearly word for word, was invented for the pause at each chunk's end. */
    const val MIN_ECHOES = 2

    /** The longest sentence treated as a possible echo, in words. */
    private const val MAX_ECHO_WORDS = 8

    /**
     * [chunks] without the sentence Whisper keeps inventing at chunk ends: when the last sentence of two or more chunks
     * is the same short sentence word for word, it comes out of every chunk it ends, along with near copies of it ("That
     * will wear them out."). Two sentences that are merely alike, with no exact repeat, are both kept: they're real. A real sentence is rarely said twice at the end of a pause.
     */
    fun dropEchoes(chunks: List<String>): List<String> {
        val tails = chunks.map { lastSentence(it) }
        val echo = BooleanArray(chunks.size)
        for (i in chunks.indices) {
            val a = tails[i] ?: continue
            // Only a sentence Whisper repeated word for word counts as invented; then its near copies go with it.
            val same = chunks.indices.count { j -> tails[j]?.let { words(a) == words(it) } == true }
            if (same < MIN_ECHOES) continue
            chunks.indices.filter { j -> tails[j]?.let { alike(a, it) } == true }.forEach { echo[it] = true }
        }
        return chunks.mapIndexed { i, text ->
            if (!echo[i]) text else text.trimEnd().removeSuffix(tails[i]!!).trimEnd()
        }
    }

    /** The chunk's last sentence as written, if it's short enough to be an invented one. */
    private fun lastSentence(chunk: String): String? {
        val t = chunk.trimEnd()
        if (t.isEmpty()) return null
        val body = t.dropLastWhile { it in ".!?" }
        val start = body.indexOfLast { it in ".!?" } + 1
        val sentence = t.substring(start).trim()
        val words = sentence.split(Regex("\\s+")).map(::norm).filter { it.isNotEmpty() }
        return sentence.takeIf { words.size in 3..MAX_ECHO_WORDS }
    }

    private fun words(s: String) = s.split(Regex("\\s+")).map(::norm).filter { it.isNotEmpty() }

    /** Nearly the same sentence: most of their words shared, lengths within one ("That will wear them out."). */
    private fun alike(a: String, b: String): Boolean {
        val wa = words(a)
        val wb = words(b)
        if (wa == wb) return true
        val shared = wa.toSet().intersect(wb.toSet()).size
        return shared * 2 >= maxOf(wa.size, wb.size) + 1 && kotlin.math.abs(wa.size - wb.size) <= 1
    }
}
