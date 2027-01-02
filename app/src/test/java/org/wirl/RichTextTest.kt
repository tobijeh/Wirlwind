package org.wirl

import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RichTextTest {
    @Test fun tagsBecomeRealBoldItalicsAndUnderline() {
        val out = RichText.parse("Meet on <b>Thursday</b> at <i>3</i>, <u>room 2</u>.") as Spanned
        assertEquals("Meet on Thursday at 3, room 2.", out.toString())
        val bold = out.getSpans(0, out.length, StyleSpan::class.java).first { it.style == Typeface.BOLD }
        assertEquals("Thursday", out.subSequence(out.getSpanStart(bold), out.getSpanEnd(bold)).toString())
        val italic = out.getSpans(0, out.length, StyleSpan::class.java).first { it.style == Typeface.ITALIC }
        assertEquals("3", out.subSequence(out.getSpanStart(italic), out.getSpanEnd(italic)).toString())
        val under = out.getSpans(0, out.length, UnderlineSpan::class.java).single()
        assertEquals("room 2", out.subSequence(out.getSpanStart(under), out.getSpanEnd(under)).toString())
    }

    @Test fun plainTextStaysPlainAndStrayTagsAreDropped() {
        assertEquals("just words", RichText.parse("just words"))
        assertFalse(RichText.hasTags("a < b and c > d"))
        assertEquals("half open", RichText.parse("<b>half open").toString())
        assertEquals("strong and em", RichText.parse("<strong>strong</strong> and <em>em</em>").toString())
        assertEquals("Meet Thursday", RichText.plain("Meet <b>Thursday</b>"))
    }

    @Test fun existingFormattingIsWrittenAsTagsForClaudeAndComesBack() {
        val styled = SpannableString("Bold and underlined")
        styled.setSpan(StyleSpan(Typeface.BOLD), 0, 4, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        styled.setSpan(UnderlineSpan(), 9, 19, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val tagged = RichText.toTags(styled)
        assertEquals("<b>Bold</b> and <u>underlined</u>", tagged)
        assertTrue(RichText.hasStyle(RichText.parse(tagged)))
        assertEquals("plain", RichText.toTags("plain"))
    }
}
