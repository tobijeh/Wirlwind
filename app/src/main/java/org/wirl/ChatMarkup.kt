package org.wirl

/**
 * Chat apps that format with symbols rather than real styles: WhatsApp writes bold as *word* and italics as _word_,
 * Discord as **word**, *word* and __word__ (underline). In these apps Ask reads those symbols as <b>, <i>, <u> tags for
 * Claude and writes its tags back as the app's own symbols, so "make this bold" works there too. Formatting the app
 * doesn't have (underline in WhatsApp) is left as plain words. Everywhere else, [RichText] makes real styles.
 */
object ChatMarkup {
    /** One app's symbols for bold, italics and underline; null where the app has none. */
    data class Style(val bold: String?, val italic: String?, val underline: String?)

    private val WHATSAPP = Style(bold = "*", italic = "_", underline = null)
    private val TELEGRAM = Style(bold = "**", italic = "__", underline = null)
    private val DISCORD = Style(bold = "**", italic = "*", underline = "__")

    private val APPS = mapOf(
        "com.whatsapp" to WHATSAPP,
        "com.whatsapp.w4b" to WHATSAPP,
        "com.Slack" to WHATSAPP,
        "com.google.android.apps.dynamite" to WHATSAPP, // Google Chat
        "org.telegram.messenger" to TELEGRAM,
        "org.thunderdog.challegram" to TELEGRAM,
        "com.discord" to DISCORD,
    )

    /** The symbol style for the app with [packageName], or null when it uses real styles or none. */
    fun forApp(packageName: String?): Style? = packageName?.let { APPS[it] }

    /** [text] with the app's symbols turned into <b>, <i>, <u> tags for Claude. */
    fun toTags(text: String, style: Style): String {
        var out = text
        // Longest symbols first, so Discord's ** is read as bold before its * is read as italics.
        pairs(style).sortedByDescending { it.first.length }.forEach { (symbol, tag) -> out = pattern(symbol).replace(out) { "<$tag>${it.groupValues[1]}</$tag>" } }
        return out
    }

    /** [tagged] with its tags written as the app's symbols; formatting the app doesn't have becomes plain words. */
    fun fromTags(tagged: String, style: Style): String {
        var out = tagged
        for ((tag, symbol) in listOf("b" to style.bold, "i" to style.italic, "u" to style.underline)) {
            val names = when (tag) { "b" -> "b|strong"; "i" -> "i|em"; else -> "u" }
            out = Regex("<($names)>(.*?)</($names)>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).replace(out) {
                val words = it.groupValues[2]
                if (symbol == null || words.isBlank()) words else symbol + words + symbol
            }
        }
        return RichText.plain(out)
    }

    private fun pairs(style: Style) = listOfNotNull(style.bold?.to("b"), style.italic?.to("i"), style.underline?.to("u"))

    /** The symbol around words: not inside a word (so snake_case and 2*3*4 stay), not around spaces, on one line. */
    private fun pattern(symbol: String): Regex {
        val s = Regex.escape(symbol)
        val c = Regex.escape(symbol.take(1))
        return Regex("(?<![\\p{L}\\p{N}$c])$s(?![\\s$c])([^\\n]*?[^\\s$c])$s(?![\\p{L}\\p{N}$c])")
    }
}
