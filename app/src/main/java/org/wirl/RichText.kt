package org.wirl

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan

/**
 * Bold, italics and underline for Ask. Claude sees and writes them as <b>, <i> and <u> tags; the keyboard turns them into
 * real formatting when it types the result. Apps with rich text boxes (Gmail, many note apps) keep it; a plain text box
 * just gets the words. Pure logic on Android text types, so it's tested with Robolectric.
 */
object RichText {
    private val TAG = Regex("</?(b|strong|i|em|u)>", RegexOption.IGNORE_CASE)

    /** True when [text] carries bold, italics or underline. */
    fun hasStyle(text: CharSequence): Boolean =
        text is Spanned && (text.getSpans(0, text.length, StyleSpan::class.java).any { it.style != Typeface.NORMAL } ||
            text.getSpans(0, text.length, UnderlineSpan::class.java).isNotEmpty())

    /** True when [tagged] has any formatting tag. */
    fun hasTags(tagged: String): Boolean = TAG.containsMatchIn(tagged)

    /** [text] with its bold, italics and underline written as tags, for Claude. Plain text comes back as it is. */
    fun toTags(text: CharSequence): String {
        if (!hasStyle(text)) return text.toString()
        val s = text as Spanned
        val opens = Array(s.length + 1) { StringBuilder() }
        val closes = Array(s.length + 1) { StringBuilder() }
        fun mark(start: Int, end: Int, tag: String) {
            if (end <= start) return
            opens[start].append("<$tag>")
            closes[end].insert(0, "</$tag>")
        }
        s.getSpans(0, s.length, StyleSpan::class.java).forEach { span ->
            val a = s.getSpanStart(span)
            val b = s.getSpanEnd(span)
            if (span.style == Typeface.BOLD || span.style == Typeface.BOLD_ITALIC) mark(a, b, "b")
            if (span.style == Typeface.ITALIC || span.style == Typeface.BOLD_ITALIC) mark(a, b, "i")
        }
        s.getSpans(0, s.length, UnderlineSpan::class.java).forEach { mark(s.getSpanStart(it), s.getSpanEnd(it), "u") }
        val out = StringBuilder()
        for (i in 0..s.length) {
            out.append(closes[i]).append(opens[i])
            if (i < s.length) out.append(s[i])
        }
        return out.toString()
    }

    /**
     * [tagged] with its tags turned into real bold, italics and underline. Unmatched tags are dropped. Without tags it
     * comes back as a plain string.
     */
    fun parse(tagged: String): CharSequence {
        if (!hasTags(tagged)) return tagged
        val out = SpannableStringBuilder()
        val open = mutableMapOf<String, ArrayDeque<Int>>()
        var last = 0
        for (m in TAG.findAll(tagged)) {
            out.append(tagged, last, m.range.first)
            last = m.range.last + 1
            val name = when (m.groupValues[1].lowercase()) { "strong" -> "b"; "em" -> "i"; else -> m.groupValues[1].lowercase() }
            if (!m.value.startsWith("</")) {
                open.getOrPut(name) { ArrayDeque() }.addLast(out.length)
            } else {
                val start = open[name]?.removeLastOrNull() ?: continue
                if (out.length > start) {
                    val span: Any = when (name) {
                        "b" -> StyleSpan(Typeface.BOLD)
                        "i" -> StyleSpan(Typeface.ITALIC)
                        else -> UnderlineSpan()
                    }
                    out.setSpan(span, start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        }
        out.append(tagged, last, tagged.length)
        return out
    }

    /** [tagged] without its tags: the words a plain text box would show. */
    fun plain(tagged: String): String = TAG.replace(tagged, "")
}
