package org.wirl

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit

class CleanupException(message: String) : Exception(message)

/**
 * Talks to the Anthropic Messages API. The endpoint and HTTP client are parameters so tests can point
 * them at a fake server. The default client is shared, so its connections stay open between dictations.
 */
class ClaudeApi(
    private val endpoint: String = ENDPOINT,
    http: OkHttpClient = sharedHttp,
) {
    /** The same connection pool as [http], plus per-request timing. */
    private val client: OkHttpClient = http.newBuilder()
        .eventListenerFactory { call -> call.request().tag(CallTimer::class.java) ?: EventListener.NONE }
        .build()

    /** Returns the cleaned text, or throws [CleanupException] with a short message for the user. [onTiming] gets the timing of the request, success or not. */
    suspend fun clean(
        apiKey: String,
        systemPrompt: String,
        text: String,
        effort: String = EFFORT,
        onTiming: (ClaudeCallTiming) -> Unit = {},
    ): String = send(apiKey, requestBody(systemPrompt, text, effort), client, { onTiming(it.copy(effort = effort)) }) { parseResponse(it) }

    /**
     * Ask Claude: carries out a spoken instruction on the field's text. [userTurn] comes from [EditPrompt.userTurn].
     * Its own longer limits, since a rewrite can be longer than a dictation. Throws [CleanupException] with a short message.
     */
    suspend fun edit(
        apiKey: String,
        systemPrompt: String,
        userTurn: String,
        images: List<AskScreenshot.Image> = emptyList(),
        effort: String = ASK_EFFORT,
        onTiming: (ClaudeCallTiming) -> Unit = {},
    ): String = send(apiKey, editRequestBody(systemPrompt, userTurn, images, effort), editClient, { onTiming(it.copy(effort = effort)) }) { parseEditResponse(it) }

    private val editClient: OkHttpClient by lazy {
        client.newBuilder().callTimeout(EDIT_TIMEOUT_S, TimeUnit.SECONDS).readTimeout(EDIT_TIMEOUT_S, TimeUnit.SECONDS).build()
    }

    private suspend fun send(
        apiKey: String,
        body: String,
        http: OkHttpClient,
        onTiming: (ClaudeCallTiming) -> Unit,
        parse: (String) -> String,
    ): String = withContext(Dispatchers.IO) {
        val timer = CallTimer()
        val request = Request.Builder()
            .url(endpoint)
            .header("x-api-key", apiKey)
            .header("anthropic-version", "2023-06-01")
            .header("content-type", "application/json")
            .post(body.toRequestBody(JSON))
            .tag(CallTimer::class.java, timer)
            .build()

        var outputTokens: Int? = null
        var thinking = false
        try {
            http.newCall(request).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (!response.isSuccessful) throw CleanupException(errorMessage(response.code, raw))
                parseUsage(raw).let { (tokens, usedThinking) ->
                    outputTokens = tokens
                    thinking = usedThinking
                }
                parse(raw)
            }
        } catch (e: CleanupException) {
            throw e
        } catch (e: InterruptedIOException) {
            throw CleanupException("Timed out, try again")
        } catch (e: IOException) {
            throw CleanupException("No connection")
        } catch (e: Exception) {
            throw CleanupException("Unexpected response")
        } finally {
            onTiming(timer.result(outputTokens, thinking))
        }
    }

    /**
     * Opens the connection to the API before the user needs it, so the first real request doesn't pay for the TLS handshake.
     * Any failure is ignored: this is only a warm-up.
     */
    fun warmUp(url: String = ORIGIN) {
        runCatching {
            client.newCall(Request.Builder().url(url).head().build()).execute().use { }
        }
    }

    /** Times one request: from the call starting, to the first byte, to the end. */
    private class CallTimer : EventListener() {
        private var startNs = 0L
        private var connecting = false
        private var firstByteNs = 0L
        private var endNs = 0L

        override fun callStart(call: Call) {
            startNs = System.nanoTime()
        }

        override fun connectStart(call: Call, inetSocketAddress: java.net.InetSocketAddress, proxy: java.net.Proxy) {
            connecting = true
        }

        override fun responseHeadersStart(call: Call) {
            if (firstByteNs == 0L) firstByteNs = System.nanoTime()
        }

        override fun callEnd(call: Call) {
            endNs = System.nanoTime()
        }

        override fun callFailed(call: Call, ioe: IOException) {
            endNs = System.nanoTime()
        }

        fun result(outputTokens: Int?, thinkingUsed: Boolean): ClaudeCallTiming {
            val end = if (endNs == 0L) System.nanoTime() else endNs
            val firstByte = if (firstByteNs == 0L) end else firstByteNs
            return ClaudeCallTiming(
                firstByteMs = (firstByte - startNs) / 1_000_000,
                totalMs = (end - startNs) / 1_000_000,
                connectionReused = !connecting,
                outputTokens = outputTokens,
                thinkingUsed = thinkingUsed,
            )
        }
    }

    companion object {
        const val ORIGIN = "https://api.anthropic.com/"
        const val ENDPOINT = "https://api.anthropic.com/v1/messages"
        const val MODEL = "claude-haiku-5-5"
        const val MAX_TOKENS = 1024

        /** Ask Claude's limits: a rewrite or translation can be several times longer than a dictation. */
        const val EDIT_MAX_TOKENS = 4096
        const val EDIT_TIMEOUT_S = 45L
        private val JSON = "application/json".toMediaType()

        /** One client for the whole app, so its connections are kept and reused. */
        val sharedHttp: OkHttpClient by lazy { defaultHttp() }

        fun defaultHttp(): OkHttpClient = OkHttpClient.Builder()
            .callTimeout(15, TimeUnit.SECONDS)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()

        /** Cleanup's usual effort. */
        const val EFFORT = "low"

        /**
         * Ask's effort. Its instructions are harder than cleanup (spoken, often misheard, about text or a photo), so it
         * thinks more than cleanup does (the owner's call).
         */
        const val ASK_EFFORT = "medium"

        /** When Ask's first try comes back unclear, it asks once more at this effort before giving up. */
        const val ASK_RETRY_EFFORT = "high"

        /** A noisy recording (a car, a street) makes more mistakes to untangle: cleanup thinks harder. */
        const val NOISY_EFFORT = "medium"

        fun requestBody(systemPrompt: String, text: String, effort: String = EFFORT): String = JSONObject()
            .put("model", MODEL)
            .put("max_tokens", MAX_TOKENS)
            // Cleanup uses adaptive thinking at low effort (medium when noisy). Thinking off scored 82% on the cleanup eval, below the 90% bar.
            .put("thinking", JSONObject().put("type", "adaptive"))
            .put("output_config", JSONObject().put("effort", effort))
            .put("system", systemPrompt)
            // The text goes in as a dictation to clean up, never as a message to answer.
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", CleanupPrompt.userTurn(text))))
            .toString()

        /** An Ask Claude request: the same model and thinking as cleanup, more room for the reply. */
        fun editRequestBody(systemPrompt: String, userTurn: String, images: List<AskScreenshot.Image> = emptyList(), effort: String = ASK_EFFORT): String {
            // With clipboard pictures, they go first, newest first, and the instruction after them, in one user turn.
            val content: Any = if (images.isEmpty()) {
                userTurn
            } else {
                JSONArray().apply {
                    images.forEach { image ->
                        put(
                            JSONObject().put("type", "image").put(
                                "source",
                                JSONObject().put("type", "base64").put("media_type", image.mediaType).put("data", image.base64),
                            ),
                        )
                    }
                    put(JSONObject().put("type", "text").put("text", userTurn))
                }
            }
            return JSONObject()
                .put("model", MODEL)
                .put("max_tokens", EDIT_MAX_TOKENS)
                .put("thinking", JSONObject().put("type", "adaptive"))
                .put("output_config", JSONObject().put("effort", effort))
                .put("system", systemPrompt)
                .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
                .toString()
        }

        /** An Ask Claude reply's text, without echoed tags. A cut-off reply is refused, never half-applied. */
        fun parseEditResponse(raw: String): String {
            val json = JSONObject(raw)
            if (json.optString("stop_reason") == "max_tokens") throw CleanupException("Too long for Claude to finish")
            val content = json.getJSONArray("content")
            val out = StringBuilder()
            for (i in 0 until content.length()) {
                val block = content.getJSONObject(i)
                if (block.optString("type") == "text") out.append(block.optString("text"))
            }
            return EditPrompt.clean(out.toString())
        }

        /** The output token count and whether the reply used thinking, from a reply body. */
        fun parseUsage(raw: String): Pair<Int?, Boolean> {
            val json = runCatching { JSONObject(raw) }.getOrNull() ?: return null to false
            val tokens = json.optJSONObject("usage")?.takeIf { it.has("output_tokens") }?.optInt("output_tokens")
            val content = json.optJSONArray("content") ?: return tokens to false
            val thinking = (0 until content.length()).any { content.optJSONObject(it)?.optString("type") == "thinking" }
            return tokens to thinking
        }

        fun parseResponse(raw: String): String {
            val json = JSONObject(raw)
            if (json.optString("stop_reason") == "max_tokens") {
                // A truncated reply would silently drop part of the message.
                throw CleanupException("Text too long to clean up")
            }
            val content = json.getJSONArray("content")
            val out = StringBuilder()
            for (i in 0 until content.length()) {
                val block = content.getJSONObject(i)
                if (block.optString("type") == "text") out.append(block.optString("text"))
            }
            // An empty reply means there were no words to clean. The caller inserts nothing for it.
            // Claude sometimes echoes the <dictation> tags from the request; they're never part of the text.
            return out.toString().replace("<dictation>", "").replace("</dictation>", "").trim()
        }

        fun errorMessage(code: Int, raw: String): String {
            val apiMessage = runCatching { JSONObject(raw).getJSONObject("error").getString("message") }.getOrNull()
            return when (code) {
                401 -> "Invalid API key"
                403 -> "API key not allowed"
                429 -> "Rate limited, try again"
                in 500..599 -> "Claude is unavailable, try again"
                else -> apiMessage?.take(80) ?: "Error $code"
            }
        }
    }
}
