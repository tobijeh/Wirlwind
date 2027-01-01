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
 * Runs the cleanup quality set in evals/cleanup_cases.json against the real Claude API, with the same prompt the app
 * sends. Claude Haiku then judges each output against the expected meaning. Skipped unless ANTHROPIC_API_KEY is set,
 * so normal test runs never call the API. The workflow in .github/workflows/cleanup-eval.yml sets the key.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CleanupEvalTest {
    private data class Case(
        val id: String,
        val input: String,
        val expected: String,
        val dictionary: List<DictionaryEntry>,
        val alternatives: List<String>,
    )

    private data class Result(val id: String, val pass: Boolean, val reason: String, val output: String, val timing: ClaudeCallTiming? = null)

    @Test fun cleanupMeetsTheQualityBar() {
        val key = System.getenv("ANTHROPIC_API_KEY")
        Assume.assumeTrue("ANTHROPIC_API_KEY is not set, so the cleanup eval is skipped", !key.isNullOrBlank())

        val cases = loadCases(File("../evals/cleanup_cases.json"))
        val api = ClaudeApi()
        val results = cases.map { evaluate(api, key!!, it) }
        writeResults(results)

        val passed = results.count { it.pass }
        val rate = passed.toDouble() / results.size
        println("cleanup eval: $passed of ${results.size} passed (${"%.0f".format(rate * 100)}%)")
        results.filterNot { it.pass }.forEach { println("FAIL ${it.id}: ${it.reason}\n  output: ${it.output}") }
        printSpeed(results.mapNotNull { it.timing })
        assertTrue("cleanup pass rate ${"%.0f".format(rate * 100)}% is below the 90% bar", rate >= 0.9)
    }

    private fun evaluate(api: ClaudeApi, key: String, case: Case): Result {
        val system = CleanupPrompt.build("", case.dictionary, case.input, case.alternatives)
        var timing: ClaudeCallTiming? = null
        val output = try {
            runBlocking { api.clean(key, system, case.input) { timing = it } }
        } catch (e: CleanupException) {
            return Result(case.id, false, "cleanup failed: ${e.message}", "", timing)
        }
        val (pass, reason) = judge(key, case, output)
        return Result(case.id, pass, reason, output, timing)
    }

    /** How long cleanup took on this run, so a speed change can be judged beside the pass rate. Build machines differ from phones. */
    private fun printSpeed(timings: List<ClaudeCallTiming>) {
        if (timings.isEmpty()) return
        fun pct(values: List<Long>, p: Double) = values.sorted()[((values.size - 1) * p).toInt()]
        val totals = timings.map { it.totalMs }
        val firsts = timings.map { it.firstByteMs }
        val tokens = timings.mapNotNull { it.outputTokens?.toLong() }
        println(
            "cleanup speed: total median ${pct(totals, 0.5)} ms, slowest 1 in 10 ${pct(totals, 0.9)} ms; " +
                "first byte median ${pct(firsts, 0.5)} ms; output tokens median ${if (tokens.isEmpty()) "?" else pct(tokens, 0.5)}; " +
                "thinking used in ${timings.count { it.thinkingUsed }} of ${timings.size}",
        )
    }

    /** Asks the judge, and asks once more if its reply can't be read or the request fails, so one bad reply isn't a failed case. */
    private fun judge(key: String, case: Case, output: String): Pair<Boolean, String> {
        val first = judgeOnce(key, case, output)
        return if (first.second.startsWith(JUDGE_PROBLEM)) judgeOnce(key, case, output) else first
    }

    private fun judgeOnce(key: String, case: Case, output: String): Pair<Boolean, String> {
        val user = "Spoken input:\n${case.input}\n\nExpected meaning:\n${case.expected}\n\nActual output:\n$output"
        val body = JSONObject()
            .put("model", ClaudeApi.MODEL)
            .put("max_tokens", 600)
            // The verdict is one short JSON object. Default thinking used the token budget first and left no verdict to read.
            .put("thinking", JSONObject().put("type", "disabled"))
            .put("system", JUDGE_SYSTEM)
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
            if (!response.isSuccessful) return false to "$JUDGE_PROBLEM request failed: HTTP ${response.code}"
            val text = JSONObject(raw).optJSONArray("content")?.let { content ->
                (0 until content.length()).joinToString("") { content.getJSONObject(it).optString("text") }
            }.orEmpty()
            val verdict = runCatching {
                JSONObject(text.substring(text.indexOf('{'), text.lastIndexOf('}') + 1))
            }.getOrNull() ?: return false to "$JUDGE_PROBLEM reply unreadable"
            return verdict.optString("verdict").equals("PASS", ignoreCase = true) to verdict.optString("reason")
        }
    }

    private fun loadCases(file: File): List<Case> {
        val array = JSONArray(file.readText())
        return (0 until array.length()).map { i ->
            val c = array.getJSONObject(i)
            val dictionary = c.optJSONArray("dictionary")?.let { entries ->
                (0 until entries.length()).map { j ->
                    val e = entries.getJSONObject(j)
                    DictionaryEntry(
                        term = e.getString("term"),
                        soundsLike = e.optJSONArray("soundsLike")?.let { s -> (0 until s.length()).map { s.getString(it) } }.orEmpty(),
                        note = e.optString("note"),
                    )
                }
            }.orEmpty()
            val alternatives = c.optJSONArray("alternatives")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
            Case(c.getString("id"), c.getString("input"), c.getString("expected"), dictionary, alternatives)
        }
    }

    private fun writeResults(results: List<Result>) {
        val out = File("build/cleanup-eval/results.json")
        out.parentFile?.mkdirs()
        val array = JSONArray()
        results.forEach {
            val entry = JSONObject().put("id", it.id).put("pass", it.pass).put("reason", it.reason).put("output", it.output)
            it.timing?.let { t ->
                entry.put("totalMs", t.totalMs).put("firstByteMs", t.firstByteMs).put("outputTokens", t.outputTokens ?: JSONObject.NULL)
                    .put("thinking", t.thinkingUsed)
            }
            array.put(entry)
        }
        out.writeText(array.toString(2))
    }

    private companion object {
        const val JUDGE_PROBLEM = "judge"

        const val JUDGE_SYSTEM = """You grade a dictation cleanup. You get the spoken input, the expected meaning, and the actual output.

PASS only if the output carries the expected meaning and does what the expected meaning says: self-corrections resolved, false starts and repeats removed, spoken commands carried out and their words removed, content that is part of the message kept, dictionary terms used, sound-alike errors fixed, casual tone kept.

Judge the meaning and those behaviours, not the exact wording. Ignore small differences in punctuation and capitalization, and harmless layout choices that do what was asked (a numbered list or plain lines for spoken steps, for example). Fail for anything that changes the meaning, leaves a discarded part or a command's words in, or breaks the text (an unclosed quotation mark, for example).

Decide only after you have written your reason, and make the verdict agree with it. Reply with only a JSON object, reason first: {"reason": "one short sentence", "verdict": "PASS" or "FAIL"}."""
    }
}
