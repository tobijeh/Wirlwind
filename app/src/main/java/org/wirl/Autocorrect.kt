package org.wirl

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ln

/**
 * The English word list for the Wirl keyboard's autocorrect and suggestions, ranked by how often each word is used
 * (rank 0 is the most common). Bundled as `assets/words_en.txt`.
 */
class WordList(words: List<String>) {
    private val rank = HashMap<String, Int>(words.size * 2)
    /** "dont" → "don't", for contractions typed without the apostrophe, when the bare form isn't a word itself. */
    private val bare = HashMap<String, String>()
    private val sorted: Array<String>

    init {
        words.forEachIndexed { i, w -> rank.putIfAbsent(w, i) }
        for (w in rank.keys) if ('\'' in w) {
            val b = w.replace("'", "")
            if (b !in rank) bare.putIfAbsent(b, w)
        }
        sorted = rank.keys.sorted().toTypedArray()
    }

    val size get() = rank.size
    operator fun contains(word: String) = word in rank
    fun rankOf(word: String): Int? = rank[word]
    fun withApostrophe(word: String): String? = bare[word]

    /** The most common words starting with [prefix] (longer than it), most common first. */
    fun completions(prefix: String, limit: Int): List<String> {
        if (prefix.isEmpty()) return emptyList()
        var lo = 0
        var hi = sorted.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (sorted[mid] < prefix) lo = mid + 1 else hi = mid
        }
        val found = mutableListOf<String>()
        var i = lo
        while (i < sorted.size && sorted[i].startsWith(prefix) && found.size < SCAN) {
            if (sorted[i].length > prefix.length) found += sorted[i]
            i++
        }
        return found.sortedBy { rank[it] }.take(limit)
    }

    companion object {
        private const val SCAN = 600

        fun parse(text: String): WordList =
            WordList(text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toList())

        @Volatile private var english: WordList? = null

        /** The English list if it has been read already, without waiting for it. */
        fun loaded(): WordList? = english

        /** The bundled English list, read once (about 40,000 words). */
        fun english(context: Context): WordList =
            english ?: synchronized(this) {
                english ?: parse(context.assets.open("words_en.txt").bufferedReader().use { it.readText() }).also { english = it }
            }
    }
}

/**
 * Words the keyboard has learned from the user: words they keep typing that aren't in the list (known after
 * [KNOWN_AFTER] times), and corrections they took back (never made again). Kept only on the phone.
 */
data class LearnedWords(
    val counts: Map<String, Int> = emptyMap(),
    /** typed word → corrections the user undid for it. */
    val rejected: Map<String, Set<String>> = emptyMap(),
) {
    fun isKnown(word: String) = (counts[word.lowercase()] ?: 0) >= KNOWN_AFTER

    fun rejects(typed: String, correction: String) = correction.lowercase() in rejected[typed.lowercase()].orEmpty()

    /** The user chose to keep [word] as typed (tapped it in the strip): it's known at once. */
    fun added(word: String): LearnedWords {
        val w = word.lowercase()
        return copy(counts = counts + (w to maxOf(KNOWN_AFTER, counts[w] ?: 0)))
    }

    /** The user typed [word] and kept it. */
    fun kept(word: String): LearnedWords {
        val w = word.lowercase()
        val next = counts + (w to (counts[w] ?: 0) + 1)
        return copy(counts = if (next.size > MAX_WORDS) next.entries.sortedByDescending { it.value }.take(MAX_WORDS).associate { it.toPair() } else next)
    }

    /** The user undid [correction] of [typed]: keep [typed] as a word, and never make that correction again. */
    fun undid(typed: String, correction: String): LearnedWords {
        val t = typed.lowercase()
        return copy(
            counts = counts + (t to maxOf(KNOWN_AFTER, counts[t] ?: 0)),
            rejected = rejected + (t to rejected[t].orEmpty() + correction.lowercase()),
        )
    }

    /** The words it keeps as typed, A to Z. */
    fun knownWords(): List<String> = counts.filter { it.value >= KNOWN_AFTER }.keys.sorted()

    /** The corrections it won't make, as (typed, correction), A to Z. */
    fun blockedFixes(): List<Pair<String, String>> =
        rejected.flatMap { (typed, fixes) -> fixes.map { typed to it } }.sortedWith(compareBy({ it.first }, { it.second }))

    /** Forgets [word]: it's treated as a typo again, and corrections it blocked are allowed again. */
    fun forget(word: String): LearnedWords {
        val w = word.lowercase()
        return copy(counts = counts - w, rejected = rejected - w)
    }

    /** Lets the keyboard correct [typed] to [correction] again. */
    fun allow(typed: String, correction: String): LearnedWords {
        val t = typed.lowercase()
        val left = rejected[t].orEmpty() - correction.lowercase()
        return copy(rejected = if (left.isEmpty()) rejected - t else rejected + (t to left))
    }

    val isEmpty: Boolean get() = knownWords().isEmpty() && rejected.isEmpty()

    fun toJson(): String = JSONObject().apply {
        put("counts", JSONObject(counts as Map<*, *>))
        put("rejected", JSONObject().apply { rejected.forEach { (k, v) -> put(k, JSONArray(v.toList())) } })
    }.toString()

    companion object {
        const val KNOWN_AFTER = 2
        const val MAX_WORDS = 3000

        fun fromJson(json: String?): LearnedWords = runCatching {
            val o = JSONObject(json ?: return LearnedWords())
            val c = o.optJSONObject("counts")
            val r = o.optJSONObject("rejected")
            LearnedWords(
                counts = c?.keys()?.asSequence()?.associateWith { c.optInt(it) }.orEmpty(),
                rejected = r?.keys()?.asSequence()?.associateWith { k ->
                    val a = r.optJSONArray(k) ?: JSONArray()
                    (0 until a.length()).map { a.optString(it) }.toSet()
                }.orEmpty(),
            )
        }.getOrDefault(LearnedWords())
    }
}

/** Where the learned words are kept: Wirl's private storage (backups are off). */
class LearnedWordStore(context: Context) {
    private val prefs = context.getSharedPreferences("wirl_words", Context.MODE_PRIVATE)
    fun load(): LearnedWords = LearnedWords.fromJson(prefs.getString(KEY, null))
    fun save(words: LearnedWords) = prefs.edit().putString(KEY, words.toJson()).apply()
    fun clear() = prefs.edit().clear().apply()

    private companion object { const val KEY = "learned" }
}

/**
 * The Wirl keyboard's autocorrect, for English: fixes obvious typos when a word ends (teh → the, recieve → receive,
 * dont → don't, i → I), and offers word suggestions while typing. It's careful: only words that aren't in the word
 * list, the user's Wirl dictionary or the words it has learned are changed, and only to a close, common word. Words
 * with capitals inside (iPhone), digits, or anything that isn't letters are left alone.
 */
class Speller(
    private val words: WordList,
    private val learned: LearnedWords = LearnedWords(),
    /** The user's Wirl dictionary terms, lower-case: never corrected, and offered as suggestions. */
    private val extra: Set<String> = emptySet(),
) {
    /** What the strip shows while a word is being typed. */
    data class Suggestions(
        /** The word as typed. */
        val typed: String,
        /** What the word will become when it ends (space or punctuation), or null to leave it. */
        val correction: String?,
        /** Up to three words, the best first. */
        val words: List<String>,
    )

    fun isKnown(word: String): Boolean {
        val w = word.lowercase()
        return w in words || w in extra || learned.isKnown(w)
    }

    /** What [typed] should become when the word ends, or null to leave it as it is. */
    fun correctionFor(typed: String): String? {
        if (!correctable(typed)) return null
        val lower = typed.lowercase()
        // "i", "i'm", "i'll"… are always written with a capital I.
        pronounI(lower)?.let { return it.takeIf { it != typed } }
        if (isKnown(lower)) return null
        words.withApostrophe(lower)?.let { proper ->
            if (!learned.rejects(lower, proper)) return matchCase(typed, pronounI(proper) ?: proper)
        }
        if (lower.length < 2) return null
        // A possessive or contraction of a word the list doesn't have ("Wirl's") is usually a name: leave it.
        if ('\'' in lower) return null
        val best = ranked(lower, deep = lower.length >= 4).firstOrNull { (candidate, cost) ->
            cost <= maxCost(lower) && !learned.rejects(lower, candidate) && candidate !in BLOCKED
        } ?: return null
        // Still typing a longer word ("tomor" on the way to "tomorrow")? Don't turn it into a rarer one ("tumor").
        val completion = words.completions(lower, 1).firstOrNull()
        if (completion != null && rankFor(completion) <= rankFor(best.first)) return null
        return matchCase(typed, pronounI(best.first) ?: best.first)
    }

    /** Suggestions for the word being typed: its correction first if it has one, else the most likely completions. */
    fun suggest(typed: String): Suggestions {
        if (typed.isEmpty() || !typed.all { it.isLetter() || it == '\'' }) return Suggestions(typed, null, emptyList())
        val lower = typed.lowercase()
        val correction = correctionFor(typed)
        val out = LinkedHashSet<String>()
        if (correction != null) out += correction
        else if (isKnown(lower)) out += typed
        val fromDictionary = extra.filter { it.startsWith(lower) && it != lower }.take(2)
        // After a typo, other near misses come next; while a word is still being typed, the words it may become.
        val candidates = if (correction != null) {
            ranked(lower, deep = false).map { it.first }.take(4) + fromDictionary + words.completions(lower, 4)
        } else {
            val completions = fromDictionary + words.completions(lower, 6)
            completions + if (completions.size < 3 && !isKnown(lower)) ranked(lower, deep = false).filter { it.second <= 0.6 }.map { it.first } else emptyList()
        }
        for (w in candidates) {
            if (out.size >= 3) break
            if (w in BLOCKED || w == lower) continue
            out += matchCase(typed, pronounI(w) ?: w)
        }
        return Suggestions(typed, correction, out.toList().take(3))
    }

    private fun correctable(typed: String): Boolean {
        if (typed.isEmpty() || typed.length > 24) return false
        if (!typed.all { it in 'a'..'z' || it in 'A'..'Z' || it == '\'' }) return false
        if (typed.startsWith("'") || typed.endsWith("'")) return false
        // Capitals after the first letter: an acronym or a name like iPhone. Leave it.
        return typed.drop(1).none { it.isUpperCase() } || typed.length == 1
    }

    /** How far a correction may go: one small slip for short words, a bit more for long ones. */
    private fun maxCost(word: String) = when {
        word.length <= 3 -> 0.6
        word.length <= 5 -> 1.0
        else -> 1.6
    }

    /** Known words near [word], cheapest and most common first, with what the change cost. */
    private fun ranked(word: String, deep: Boolean): List<Pair<String, Double>> {
        val costs = HashMap<String, Double>()
        val first = edits(word)
        for ((w, c) in first) if (known(w)) costs.merge(w, c, ::minOf)
        // Two slips: only from a likely first slip (a swap, a doubled letter, a neighbouring key), so it stays quick.
        if (deep) for ((w1, c1) in first) if (c1 <= 0.6) for ((w2, c2) in edits(w1)) {
            val total = c1 + c2
            if (total <= 1.6 && w2 != word && known(w2)) costs.merge(w2, total, ::minOf)
        }
        return costs.entries
            .map { (w, c) -> w to c }
            .sortedBy { (w, c) -> c * COST_WEIGHT + ln((rankFor(w) + 2).toDouble()) }
    }

    private fun known(w: String) = w in words || w in extra || learned.isKnown(w)

    private fun rankFor(w: String): Int = words.rankOf(w) ?: if (w in extra || learned.isKnown(w)) 500 else 40_000

    /** Every word one slip away from [w], with how likely that slip is (lower is likelier). */
    private fun edits(w: String): List<Pair<String, Double>> {
        val out = ArrayList<Pair<String, Double>>(w.length * 60)
        for (i in 0..w.length) {
            val a = w.substring(0, i)
            val b = w.substring(i)
            if (b.isNotEmpty()) {
                // A letter typed by mistake; an extra copy of the letter before is the likeliest.
                out += (a + b.substring(1)) to (if (i > 0 && w[i - 1] == b[0]) 0.4 else 1.0)
                for (c in LETTERS) if (c != b[0]) out += (a + c + b.substring(1)) to (if (adjacent(b[0], c)) 0.6 else 1.0)
            }
            if (b.length > 1) out += (a + b[1] + b[0] + b.substring(2)) to 0.5
            // A letter left out; a doubled letter ("tomorow" → "tomorrow") is the likeliest.
            for (c in LETTERS) {
                val doubled = (i > 0 && w[i - 1] == c) || (b.isNotEmpty() && b[0] == c)
                out += (a + c + b) to (if (doubled) 0.3 else if (c == '\'') 0.5 else 1.0)
            }
        }
        return out
    }

    companion object {
        private const val LETTERS = "abcdefghijklmnopqrstuvwxyz'"
        private const val COST_WEIGHT = 4.0

        private val ROWS = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")

        /** Whether two letters sit next to each other on the keys (same row or the row above or below). */
        fun adjacent(a: Char, b: Char): Boolean {
            fun pos(c: Char): Pair<Int, Double>? {
                ROWS.forEachIndexed { r, row -> val i = row.indexOf(c); if (i >= 0) return r to (i + r * 0.5) }
                return null
            }
            val pa = pos(a) ?: return false
            val pb = pos(b) ?: return false
            return kotlin.math.abs(pa.first - pb.first) <= 1 && kotlin.math.abs(pa.second - pb.second) <= 1.0 && a != b
        }

        /** "i" → "I", "i'm" → "I'm"…; null for anything else. */
        fun pronounI(word: String): String? = when (word) {
            "i" -> "I"
            "i'm", "i'll", "i've", "i'd" -> "I" + word.substring(1)
            else -> null
        }

        /** [word] with [typed]'s capital at the start ("Teh" → "The"). */
        fun matchCase(typed: String, word: String): String =
            if (typed.firstOrNull()?.isUpperCase() == true) word.replaceFirstChar { it.uppercaseChar() } else word

        /** Words never offered or used as a correction unless the user types them in full. */
        val BLOCKED = setOf(
            "fuck", "fucking", "fucked", "fucker", "shit", "shitty", "bitch", "bitches", "cunt", "dick", "dickhead", "cock",
            "pussy", "asshole", "bastard", "slut", "whore", "fag", "faggot", "nigger", "nigga", "retard", "twat", "wanker",
            "motherfucker", "bullshit", "damn", "goddamn", "piss", "pissed", "tits", "boobs", "dildo", "jizz", "cum",
        )
    }
}

/** The word right before the cursor, for autocorrect and suggestions. */
object TypedWord {
    /**
     * The letters (and apostrophes) just before the cursor, or null when there's no word there or it's part of
     * something that isn't prose: an address, a handle, a number or a path ("@teh", "site.com/teh", "4teh").
     */
    fun before(text: CharSequence?): String? {
        if (text.isNullOrEmpty()) return null
        var start = text.length
        while (start > 0 && (text[start - 1].isLetter() || text[start - 1] == '\'')) start--
        if (start == text.length) return null
        if (start > 0 && text[start - 1] in NOT_PROSE) return null
        return text.substring(start)
    }

    /** Whether the cursor is in the middle of a word (letters right after it): then nothing is corrected. */
    fun midWord(after: CharSequence?): Boolean = !after.isNullOrEmpty() && (after[0].isLetterOrDigit() || after[0] == '\'')

    /** Keys that end a word and may follow a corrected one. */
    const val ENDINGS = ".,!?;:)"

    private val NOT_PROSE = "0123456789@#/\\_.-:=+&%$~*<>[]{}|^`"
        .toSet()
}

/** A correction just made, so the next delete can take it back. */
data class LastCorrection(val typed: String, val corrected: String, val ending: String) {
    /** It can be taken back only while the text before the cursor still ends with what was put in. */
    fun stillThere(before: CharSequence?): Boolean = before?.endsWith(corrected + ending) == true
}
