package org.wirl

/**
 * Decides whether a dictation inserts anything. Silence, noise, and sound descriptions never reach Claude and never
 * reach the field. Dictation is for words, so a recording without words is discarded quietly: nothing is inserted and
 * nothing is shown.
 */
object SpeechGate {
    /** Fewer letters than this is not a sentence. It's noise or a stray sound, so Claude isn't called. */
    const val MIN_LETTERS = 3

    /** Replies that talk about the recording instead of giving text. The whole reply must be one of these. */
    private val META_REPLY = Regex(
        "^(?:no (?:speech|words|audio|intended words)(?: (?:was |were )?(?:detected|heard|found|recorded))?|" +
            "nothing (?:was )?(?:said|spoken|heard)|silence|silent|" +
            "(?:the )?(?:audio|recording|speech) (?:is|was|seems|sounds) (?:unclear|silent|empty|inaudible)|" +
            "unclear (?:audio|speech)(?:, please try again)?|inaudible|" +
            "i (?:can't|cannot|couldn't|could not) (?:hear|make out) (?:anything|the audio|you)|" +
            "(?:please )?try (?:recording|speaking) again|sorry,? i (?:didn't|did not|can't|cannot) hear)[.!]?$",
        RegexOption.IGNORE_CASE,
    )

    /** The words that were spoken. Empty when nothing was said. */
    fun spokenWords(transcript: String): String = TranscriptFilter.clean(transcript)

    /**
     * Claude is called only when there are enough letters to be a sentence, not counting filler ("hmm", "um"). A recording
     * opened by accident often hears only a murmur, and Claude, given "Hmm.", answers it ("I'm not sure.").
     */
    fun callsClaude(spoken: String): Boolean =
        words(spoken).filterNot { it in FILLERS }.sumOf { word -> word.count { it.isLetter() } } >= MIN_LETTERS

    /**
     * True when Claude's reply is a remark about the recording ("No speech detected.", "Unclear audio, please try again.")
     * instead of text for the field. Only short replies are checked, so a real sentence that mentions silence is kept.
     */
    fun isRecordingRemark(reply: String): Boolean {
        val text = reply.trim()
        if (text.isEmpty() || text.split(Regex("\\s+")).size > MAX_REMARK_WORDS) return false
        return META_REPLY.containsMatchIn(text)
    }

    private const val MAX_REMARK_WORDS = 12

    /** How a chat reply to the speaker usually starts ("I can't…", "Sure, here's…"). A clean-up starts with the speaker's own words. */
    private val CHAT_REPLY_START = Regex(
        "^\\W*(?:i(?:'|’)(?:m|d|ll)\\b|i (?:am|would|will|can't|can’t|cannot|couldn't|couldn’t|could not|don't|don’t|do not|need)\\b|" +
            "sorry|sure|certainly|of course|absolutely|happy to|unfortunately|" +
            "here(?:'s|’s| is| are)|it (?:looks|seems|appears)|(?:could|can|would) you|please (?:paste|provide|share|send|include)|" +
            "your (?:message|dictation|text|request)|the (?:dictation|transcript|text) (?:you|is|was|only|doesn't|does not))",
        RegexOption.IGNORE_CASE,
    )

    private fun words(text: String): List<String> =
        text.replace('’', '\'').split(Regex("[^\\p{L}\\p{N}']+"))
            .map { it.trim('\'').lowercase() }
            .filter { it.isNotEmpty() }

    /**
     * True when Claude answered the speaker instead of cleaning up what they said, which happens when the dictation is
     * itself a request ("Rewrite this section. Here's what we have…" → "I can't rewrite it yet…"). A clean-up reuses
     * mostly the speaker's own words; an answer brings in many new ones and usually starts like a chat reply. Not checked
     * for Chinese (no spaces between words, and the cleanup changes the characters). Same rule as Wirl for Windows
     * (`pipeline::is_reply_to_speaker`).
     */
    fun isReplyToSpeaker(heard: String, reply: String, dictionaryTerms: List<String> = emptyList()): Boolean {
        val said = words(heard)
        val back = words(reply)
        if (said.isEmpty() || back.isEmpty() || !mostlyLatin(heard)) return false
        // Dictionary spellings and numbers written as digits are cleanup, not new words.
        val saidSet = said.toSet() + dictionaryTerms.flatMap { words(it) }
        val newShare = back.count { it !in saidSet && !it.all(Char::isDigit) }.toFloat() / back.size
        // A short answer ("What is the abbreviation for Italy?" → "IT"): no longer than what was said, almost none of it said.
        if (said.size >= SHORT_ANSWER_MIN_SAID && back.size <= said.size && newShare >= SHORT_ANSWER_NEW_SHARE) return true
        // A few words heard, and a reply that starts like a chat reply with none of them in it ("Okay" → "I'm not sure.").
        if (said.size < SHORT_ANSWER_MIN_SAID && back.size >= 2 && newShare >= 1f && CHAT_REPLY_START.containsMatchIn(reply.trim())) return true
        if (back.size < 6) return false
        if (talksAboutTheMessage(heard, reply)) return true
        val longer = back.size > said.size * 1.5f + 4f
        return (CHAT_REPLY_START.containsMatchIn(reply.trim()) && newShare > 0.45f) || (longer && newShare > 0.65f)
    }

    /** Phrases only a reply to the speaker uses ("your message", "didn't come through", "could you paste…"). */
    private val ANSWER_PHRASES = Regex(
        "\\b(?:your (?:message|dictation|request|note)|(?:didn't|did not|hasn't|has not) come through|" +
            "once (?:i have|i've got|you (?:paste|share|send|provide))|" +
            "(?:could|can|would) you (?:please )?(?:paste|share|send|provide|include)|please (?:paste|share|send|provide|include)|" +
            "i (?:don't|do not) (?:have|see) (?:the|your|any|access)|i(?:'d| would) be happy to|i(?:'ll| will) (?:deliver|provide|return))",
        RegexOption.IGNORE_CASE,
    )

    /**
     * True when the reply has a phrase only an answer uses and the speaker didn't say it. That marks an answer whatever
     * share of the words is new: a long answer can reuse many of the speaker's words. Same rule as Wirl for Windows.
     */
    private fun talksAboutTheMessage(heard: String, reply: String): Boolean {
        val said = heard.replace('’', '\'').lowercase()
        return ANSWER_PHRASES.findAll(reply.replace('’', '\'')).any { it.value.lowercase() !in said }
    }

    /** Mostly Latin letters: English, maybe with a few other characters. Chinese isn't checked by these word rules. */
    private fun mostlyLatin(text: String): Boolean {
        val latin = text.count { it in 'a'..'z' || it in 'A'..'Z' }
        val letters = text.count { it.isLetter() }
        return letters > 0 && latin * 2 >= letters
    }

    /** A short answer must come back from at least this many words said. */
    const val SHORT_ANSWER_MIN_SAID = 4

    /** ...and at least this share of its words must be new. */
    const val SHORT_ANSWER_NEW_SHARE = 0.8f

    /** Up to this many words, a clean English dictation is typed as heard (see [typesAsHeard]). */
    const val AS_HEARD_MAX_WORDS = 12

    private val FILLERS = setOf("um", "umm", "uh", "uhh", "uhm", "erm", "er", "ah", "hmm", "hmmm", "hm", "mm", "mmm", "mhm")

    /** Digits split by a hyphen or dash, as Whisper formats a spoken run of numbers. */
    private val DIGITS_SPLIT = Regex("\\d\\s?[-–—]\\s?\\d")

    /** Signs of a spoken email or web address: "dot", "slash", "at sign", or a word at a domain ("at gmail.com"). */
    private val SPOKEN_ADDRESS = Regex(
        "\\b(?:dot|slash|at sign|underscore)\\b|\\bat [\\w.]+\\.(?:com|org|net|io|co|ca|uk|edu|gov|il|hk)\\b|\\bw w w\\b",
        RegexOption.IGNORE_CASE,
    )

    /** Self-corrections and spoken commands, which cleanup carries out. */
    private val CLEANUP_CUES = Regex(
        "\\b(?:i mean|no wait|wait|sorry|actually|or rather|scratch that|not that|delete that|undo that|new paragraph|" +
            "new line|make (?:that|this|it) a list|put (?:that|this|it) in|question mark|exclamation (?:mark|point)|full stop|" +
            "period|comma|colon|semicolon|all caps|bullet|in quotes|quote|unquote|dash|hyphen|open bracket|close bracket)\\b",
        RegexOption.IGNORE_CASE,
    )

    /**
     * True when a dictation is short and clean enough to type exactly as heard, without cleanup: English, at most
     * [AS_HEARD_MAX_WORDS] words, no filler, no repeated word, no self-correction or spoken command, and no word a
     * dictionary entry may correct ([dictionaryHit]). Cleanup adds little there and can answer a short question
     * instead of typing it. Callers only use it for on-phone English transcripts, which come punctuated.
     * Same rule as Wirl for Windows.
     */
    fun typesAsHeard(heard: String, dictionaryHit: Boolean): Boolean {
        val said = words(heard)
        if (said.isEmpty() || said.size > AS_HEARD_MAX_WORDS || !mostlyLatin(heard) || dictionaryHit) return false
        if (said.any { it in FILLERS }) return false
        if (said.zipWithNext().any { (a, b) -> a == b }) return false
        // Whisper writes a run of digits like a phone number ("416-555-1234"); cleanup writes it as one string.
        if (DIGITS_SPLIT.containsMatchIn(heard)) return false
        // A spoken email or web address ("john dot smith at gmail dot com") is written as an address by cleanup.
        if (SPOKEN_ADDRESS.containsMatchIn(heard)) return false
        return !CLEANUP_CUES.containsMatchIn(heard)
    }

    /**
     * The text to insert, or null when nothing should be inserted. A cleanup that replied with nothing, or with a remark
     * about the recording, inserts nothing. A cleanup that failed, or cleanup that is off, inserts the spoken words as they were.
     */
    fun textToInsert(spoken: String, aiEnabled: Boolean, cleaned: Result<String>?): String? {
        if (!aiEnabled || cleaned == null) return spoken
        cleaned.onSuccess { reply ->
            return reply.takeIf { it.isNotBlank() && !isRecordingRemark(it) }
        }
        return spoken
    }
}
