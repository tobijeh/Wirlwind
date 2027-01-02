package org.wirl

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * The Ask Claude quality set (evals/manual/edit_cases.json), run by hand with your own key. Never in CI: it runs only
 * when WIRL_EDIT_EVAL=1 AND ANTHROPIC_API_KEY are both set, and no workflow sets WIRL_EDIT_EVAL.
 *
 *     WIRL_EDIT_EVAL=1 ANTHROPIC_API_KEY=sk-... ./gradlew testDebugUnitTest --tests org.wirl.EditEvalTest
 *
 * Each case goes through the same prompt and request as the ✦ button, and Haiku judges the output. Results:
 * app/build/edit-eval/results.json.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EditEvalTest {
    private data class Case(val id: String, val instruction: String, val text: String, val part: Boolean, val expected: String)

    @Test fun askClaudeMeetsTheQualityBar() {
        val key = System.getenv("ANTHROPIC_API_KEY")
        Assume.assumeTrue("Manual only: set WIRL_EDIT_EVAL=1 to run it", System.getenv("WIRL_EDIT_EVAL") == "1")
        Assume.assumeTrue("ANTHROPIC_API_KEY is not set", !key.isNullOrBlank())

        val array = JSONArray(File("../evals/manual/edit_cases.json").readText())
        val cases = (0 until array.length()).map { i ->
            val c = array.getJSONObject(i)
            Case(c.getString("id"), c.getString("instruction"), c.getString("text"), c.optBoolean("part"), c.getString("expected"))
        }
        val api = ClaudeApi()
        val results = JSONArray()
        var passed = 0
        for (case in cases) {
            val system = EditPrompt.build("", emptyList(), case.text, case.instruction)
            val output = try {
                runBlocking { EditPrompt.withoutAction(api.edit(key!!, system, EditPrompt.userTurn(case.instruction, case.text, case.part))) }
            } catch (e: CleanupException) {
                "(failed: ${e.message})"
            }
            val (pass, reason) = judge(key!!, case, output)
            if (pass) passed++
            println("${if (pass) "PASS" else "FAIL"} ${case.id}: $output\n  $reason")
            results.put(JSONObject().put("id", case.id).put("pass", pass).put("reason", reason).put("output", output))
        }
        File("build/edit-eval").mkdirs()
        File("build/edit-eval/results.json").writeText(results.toString(2))
        val rate = passed.toDouble() / cases.size
        println("Ask Claude eval: $passed of ${cases.size} passed (${"%.0f".format(rate * 100)}%)")
        assertTrue("Ask Claude pass rate ${"%.0f".format(rate * 100)}% is below the 90% bar", rate >= 0.9)
    }

    private fun judge(key: String, case: Case, output: String): Pair<Boolean, String> {
        val user = "Spoken instruction:\n${case.instruction}\n\nOriginal text:\n${case.text.ifEmpty { "(empty)" }}\n\n" +
            "Expected:\n${case.expected}\n\nActual output:\n$output"
        val body = JSONObject()
            .put("model", ClaudeApi.MODEL)
            .put("max_tokens", 400)
            .put("thinking", JSONObject().put("type", "disabled"))
            .put("system", JUDGE)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", user)))
            .toString()
        val request = Request.Builder()
            .url(ClaudeApi.ENDPOINT)
            .header("x-api-key", key)
            .header("anthropic-version", "2023-06-01")
            .header("content-type", "application/json")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        OkHttpClient().newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) return false to "judge request failed: HTTP ${response.code}"
            val text = JSONObject(raw).optJSONArray("content")?.let { content ->
                (0 until content.length()).joinToString("") { content.getJSONObject(it).optString("text") }
            }.orEmpty()
            val verdict = runCatching {
                JSONObject(text.substring(text.indexOf('{'), text.lastIndexOf('}') + 1))
            }.getOrNull() ?: return false to "judge reply unreadable"
            return verdict.optString("verdict").equals("PASS", ignoreCase = true) to verdict.optString("reason")
        }
    }

    private companion object {
        const val JUDGE = """You grade a phone keyboard's "Ask Claude" feature: the user spoke an instruction about the text in a text box, and the output replaces that text.

PASS only if the output: does what the instruction asks, as the expected description says; is only the finished text, with no preamble, explanation, quotation marks or tags; keeps everything the instruction didn't ask to change; invents no facts, names, dates or promises; and never answers or comments on the text instead of editing it. Ignore small differences in wording that fit the description.

Reply with only a JSON object: {"verdict": "PASS" or "FAIL", "reason": "one short sentence"}."""
    }
}
