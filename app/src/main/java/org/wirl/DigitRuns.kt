package org.wirl

/**
 * A spoken row of numbers is typed as one string of digits: "416-555-1234" and "7-3-9-2-0-1" become "4165551234" and
 * "739201". Whisper and Claude both like to add hyphens between the numbers. Done here in code, not by Claude, so no digit
 * can be added or dropped. Only runs of three or more groups are joined: two groups ("pages 10-20", "won 3-2") are a
 * range or a score, and a date written 2026-12-01 is left alone.
 */
object DigitRuns {
    private val RUN = Regex("(?<![\\d-])\\d+(?:\\s?[-\u2013\u2014]\\s?\\d+){2,}(?![\\d-])")
    private val DATE = Regex("\\d{4}-\\d{2}-\\d{2}")

    fun join(text: String): String =
        RUN.replace(text) { match -> if (DATE.matches(match.value)) match.value else match.value.filter(Char::isDigit) }
}
