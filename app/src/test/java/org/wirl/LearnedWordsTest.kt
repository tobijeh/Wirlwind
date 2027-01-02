package org.wirl

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LearnedWordsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private val sample = LearnedWords().added("tobi").added("wirl").kept("once").undid("teh", "the")

    @Test fun listsWordsAndBlockedFixesAndForgetsOne() {
        assertEquals(listOf("teh", "tobi", "wirl"), sample.knownWords())
        assertEquals(listOf("teh" to "the"), sample.blockedFixes())
        val less = sample.forget("tobi")
        assertEquals(listOf("teh", "wirl"), less.knownWords())
        val allowed = sample.allow("teh", "the")
        assertTrue(allowed.blockedFixes().isEmpty())
        assertTrue("the word itself stays known", allowed.isKnown("teh"))
    }

    private fun texts(v: View): List<String> = when (v) {
        is TextView -> listOf(v.text.toString())
        is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    private fun find(v: View, description: String): View? {
        if (v.contentDescription?.toString() == description) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i), description)?.let { return it }
        return null
    }

    @Test fun theScreenShowsWhatWasLearnedRemovesOneAndAsksBeforeForgettingAll() {
        LearnedWordStore(context).save(sample)
        val activity = Robolectric.buildActivity(LearnedWordsActivity::class.java).setup().get()
        val root = activity.window.decorView
        val shown = texts(root)
        assertTrue(shown.any { it.startsWith("Kept as you type them") })
        assertTrue("tobi" in shown)
        assertTrue(shown.any { it.contains("teh") && it.contains("the") })

        find(root, context.getString(R.string.learned_remove, "tobi"))!!.performClick()
        assertEquals(listOf("teh", "wirl"), LearnedWordStore(context).load().knownWords())

        root.findViewById<View>(R.id.learnedForgetAll).performClick()
        assertTrue("asks first", ShadowDialog.getLatestDialog()?.isShowing == true)
        assertEquals("nothing is forgotten until confirmed", listOf("teh", "wirl"), LearnedWordStore(context).load().knownWords())
    }
}
