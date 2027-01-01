package org.wirl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AutocorrectTest {
    private val words = WordList.english(RuntimeEnvironment.getApplication())
    private val speller = Speller(words)

    @Test fun theBundledListIsBigAndRanked() {
        assertTrue(words.size > 35_000)
        assertTrue(words.rankOf("the")!! < 10)
        assertTrue(words.rankOf("thursday")!! > words.rankOf("the")!!)
        assertTrue("don't" in words)
        assertFalse("dont" in words)
    }

    @Test fun fixesObviousTypos() {
        val cases = mapOf(
            "teh" to "the", "recieve" to "receive", "thier" to "their", "becuase" to "because", "wierd" to "weird",
            "definately" to "definitely", "tomorow" to "tomorrow", "untill" to "until", "adress" to "address",
            "helo" to "hello", "thnaks" to "thanks", "somethign" to "something", "beautifull" to "beautiful",
            "tonigth" to "tonight", "waht" to "what", "hte" to "the", "knwo" to "know", "yuo" to "you",
        )
        val wrong = cases.filter { (typed, want) -> speller.correctionFor(typed) != want }
            .map { (typed, want) -> "$typed → ${speller.correctionFor(typed)} (wanted $want)" }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test fun addsApostrophesAndCapitalI() {
        assertEquals("don't", speller.correctionFor("dont"))
        assertEquals("I'm", speller.correctionFor("im"))
        assertEquals("I", speller.correctionFor("i"))
        assertEquals("I'll", speller.correctionFor("i'll"))
        assertEquals("Didn't", speller.correctionFor("Didnt"))
        assertNull("can't/cant: cant is a word, so leave it", speller.correctionFor("cant"))
    }

    @Test fun leavesRealWordsNamesAndOddTextAlone() {
        for (w in listOf("the", "form", "from", "abort", "Thursday", "hello", "iPhone", "NASA", "abc123", "co-op", "x", "ok", "Wirl's"))
            assertNull(w, speller.correctionFor(w).takeIf { it != w && w.lowercase() != "ok" })
        assertNull(speller.correctionFor("qzxv"))
    }

    @Test fun keepsTheCapitalAtTheStart() {
        assertEquals("The", speller.correctionFor("Teh"))
    }

    @Test fun dictionaryWordsAreNeverCorrected() {
        val withSela = Speller(words, extra = setOf("sela", "biblepoetry"))
        assertNull(withSela.correctionFor("Sela"))
        assertNull(withSela.correctionFor("biblepoetry"))
        assertTrue(withSela.suggest("bible").words.contains("biblepoetry"))
    }

    @Test fun learnsWordsAndUndoneCorrections() {
        var learned = LearnedWords()
        assertEquals("the", Speller(words, learned).correctionFor("teh"))
        learned = learned.undid("teh", "the")
        assertNull("an undone correction isn't made again", Speller(words, learned).correctionFor("teh"))
        assertTrue(learned.isKnown("teh"))

        learned = LearnedWords().kept("shalom")
        assertFalse(learned.isKnown("shalom"))
        learned = learned.kept("Shalom")
        assertTrue("known after typing it twice", learned.isKnown("shalom"))
        assertEquals(learned, LearnedWords.fromJson(learned.toJson()))
        assertEquals(LearnedWords(), LearnedWords.fromJson("nonsense"))
    }

    @Test fun suggestionsPutTheCorrectionFirstElseCompletions() {
        val typo = speller.suggest("teh")
        assertEquals("the", typo.correction)
        assertEquals("the", typo.words.first())
        val partial = speller.suggest("tomor")
        assertNull(partial.correction.takeIf { it != "tomorrow" })
        assertTrue(partial.words.toString(), "tomorrow" in partial.words)
        assertFalse(partial.words.toString(), "tumor" in partial.words)
        assertFalse(typo.words.toString(), typo.words.any { it.length > 4 })
        val known = speller.suggest("thank")
        assertEquals("thank", known.words.first())
        assertTrue(known.words.size <= 3)
        assertTrue(speller.suggest("").words.isEmpty())
        assertTrue(speller.suggest("12").words.isEmpty())
    }

    @Test fun neverSuggestsSwearWords() {
        assertFalse(speller.suggest("fuc").words.any { it in Speller.BLOCKED })
        assertFalse(speller.suggest("shi").words.any { it in Speller.BLOCKED })
    }

    @Test fun quickEnoughToRunOnEveryKey() {
        // Shared build machines are slow and noisy, so: warm up first, take the best of several rounds, and only catch a
        // speller that has become many times slower (the usual time is a few milliseconds a word).
        val words = listOf("definately", "somethign", "beautifull", "tomor", "hello", "qwertyuiop")
        repeat(3) { words.forEach { speller.suggest(it) } }
        val best = (1..5).minOf {
            val start = System.nanoTime()
            words.forEach { speller.suggest(it) }
            (System.nanoTime() - start) / 1e6 / words.size
        }
        println("autocorrect: best $best ms a word")
        assertTrue("took $best ms a word", best < 100)
    }

    @Test fun findsTheWordBeforeTheCursor() {
        assertEquals("teh", TypedWord.before("I went to teh"))
        assertEquals("don't", TypedWord.before("I don't"))
        assertNull(TypedWord.before("hello "))
        assertNull(TypedWord.before(""))
        assertNull("an address", TypedWord.before("me@teh"))
        assertNull("a link", TypedWord.before("site.com/teh"))
        assertNull("a number", TypedWord.before("4teh"))
        assertTrue(TypedWord.midWord("llo"))
        assertFalse(TypedWord.midWord(" there"))
        assertFalse(TypedWord.midWord(null))
    }

    @Test fun aCorrectionCanBeTakenBackOnlyWhileItIsStillThere() {
        val fix = LastCorrection("teh", "the", " ")
        assertTrue(fix.stillThere("I saw the "))
        assertFalse(fix.stillThere("I saw the c"))
        assertFalse(fix.stillThere(null))
    }

    @Test fun aWordKeptFromTheStripIsKnownAtOnce() {
        val learned = LearnedWords().added("Wirlwind")
        assertTrue(learned.isKnown("wirlwind"))
        assertNull(Speller(words, learned).correctionFor("wirlwind"))
    }

    @Test fun neighbouringKeys() {
        assertTrue(Speller.adjacent('h', 'n'))
        assertTrue(Speller.adjacent('e', 'r'))
        assertFalse(Speller.adjacent('q', 'p'))
    }
}
