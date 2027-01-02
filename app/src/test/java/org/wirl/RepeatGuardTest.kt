package org.wirl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RepeatGuardTest {
    @Test fun cutsALoopingSentenceToOneCopy() {
        val r = RepeatGuard.collapse(
            "On the keyboard there are spaces that don't trigger a button, so it's almost like you need really good accuracy, " +
                "so it's almost like you need really good accuracy, so it's almost like you need really good accuracy.",
        )
        assertEquals("On the keyboard there are spaces that don't trigger a button, so it's almost like you need really good accuracy.", r.text)
        assertEquals(2, r.removed)
    }

    @Test fun cutsAShortPhraseRepeatedThreeOrMoreTimes() {
        assertEquals("I went to the store.", RepeatGuard.collapse("I went to the the the the store.").text)
        // Said three times on purpose: kept for cleanup, not cut to a lone "no" (too short, so it was dropped).
        assertEquals("No no no, not that one.", RepeatGuard.collapse("No no no, not that one.").text)
        assertEquals("no no no", RepeatGuard.collapse("no no no").text)
        assertEquals("Thank you.", RepeatGuard.collapse("Thank you. Thank you. Thank you.").text)
    }

    @Test fun leavesWhatPeopleReallySay() {
        for (text in listOf(
            "It was very very good.",
            "No, no, I mean Tuesday.",
            "I think I think it works.",
            "That that is the question.",
            "We had had enough.",
            "",
        )) {
            assertEquals(text, RepeatGuard.collapse(text).text)
            assertFalse(text, RepeatGuard.loops(text))
        }
    }

    @Test fun catchesALongLoopOfSeveralSentences() {
        val loop = "and then we went home. " .repeat(12).trim()
        val r = RepeatGuard.collapse("We had dinner $loop")
        assertEquals("We had dinner and then we went home.", r.text)
        assertTrue(r.looped)
    }

    @Test fun checksChineseByCharacter() {
        assertEquals("我们去吃饭吧", RepeatGuard.collapse("我们去吃饭吧吃饭吧吃饭吧吃饭吧").text)
        assertEquals("谢谢谢谢", RepeatGuard.collapse("谢谢谢谢").text)
    }

    @Test fun dropsTheSentenceInventedAtEveryChunkEnd() {
        val chunks = listOf(
            "I also want you to go through all the settings pages for the app. That would weird them out.",
            "And do some polishing. That will wear them out.",
            "I think we need to divide these more clearly. That would weird them out.",
            "Take the lead.",
        )
        assertEquals(
            listOf(
                "I also want you to go through all the settings pages for the app.",
                "And do some polishing.",
                "I think we need to divide these more clearly.",
                "Take the lead.",
            ),
            RepeatGuard.dropEchoes(chunks),
        )
    }

    @Test fun keepsDifferentSentenceEndings() {
        val chunks = listOf("We went to the park. It was sunny.", "Then we had lunch at home.", "Later we went back to the park.")
        assertEquals(chunks, RepeatGuard.dropEchoes(chunks))
    }

    @Test fun keepsRealSentencesThatAreOnlyAlike() {
        val chunks = listOf("We should start. I want to do it.", "Then the rest. I need to do it.", "And that's all.")
        assertEquals(chunks, RepeatGuard.dropEchoes(chunks))
    }

    @Test fun capsTextForTheChunkLength() {
        assertEquals(32, WhisperAudioContext.maxTokensFor(16_000))
        assertEquals(136, WhisperAudioContext.maxTokensFor(16_000 * 10))
    }

    @Test fun trimsTheQuietAtBothEnds() {
        val rate = PauseDetector.SAMPLE_RATE
        val chunk = FloatArray(rate * 2)
        for (i in rate / 2 until rate) chunk[i] = if (i % 2 == 0) 0.2f else -0.2f
        val trimmed = SilenceTrim.trim(chunk, chunk.size)
        val expected = rate / 2 + (SilenceTrim.KEEP_BEFORE_MS + SilenceTrim.KEEP_AFTER_MS) * rate / 1000
        assertTrue("${trimmed.size} vs $expected", kotlin.math.abs(trimmed.size - expected) <= 2 * PauseDetector.SAMPLES_PER_FRAME)
        assertEquals("all quiet: left as it is", 100, SilenceTrim.trim(FloatArray(100), 100).size)
    }
}
