package com.example.skydive.lily

import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/** Lily thinking with Gemini, through a key from Google AI Studio. [post] sends a request body and returns status and reply. */
class GeminiBrain(private val post: suspend (String) -> Pair<Int, String>) : LilyBrain {
    /** Gemini's own turns are kept exactly as received: they carry signatures it needs back. */
    private val history = mutableListOf<JSONObject>()
    private var lastUsedMs = 0L
    private var lastPromptTokens = 0L

    override suspend fun carryOut(
        request: String,
        onStep: (String) -> Unit,
        runTool: suspend (name: String, input: Map<*, *>) -> StepResult,
    ): String {
        if (System.currentTimeMillis() - lastUsedMs > LilyBrain.FORGET_AFTER_MS || lastPromptTokens > LilyBrain.FORGET_ABOVE_TOKENS) history.clear()
        val before = history.size
        var finished = false
        try {
            history += content("user", listOf(JSONObject().put("text", request)))
            repeat(LilyBrain.MAX_TURNS) {
                val candidate = send(onStep)
                val reason = candidate.optString("finishReason")
                if (reason == "MAX_TOKENS") throw LilyProblem("That got too long to finish. Try a smaller request.")
                if (reason in blocked) throw LilyProblem("Gemini declined that request.")
                if (reason != "STOP") throw LilyProblem("Gemini stopped unexpectedly. Try again.")
                val turn = candidate.optJSONObject("content") ?: JSONObject()
                val parts = turn.optJSONArray("parts").objects()
                val calls = parts.mapNotNull { it.optJSONObject("functionCall") }
                if (parts.isNotEmpty()) history += turn
                if (calls.isEmpty()) {
                    finished = parts.isNotEmpty()
                    return parts.filterNot { it.optBoolean("thought") }.joinToString("") { it.optString("text") }.trim().ifEmpty { "Done." }
                }
                history += content("user", runAll(calls, onStep, runTool))
            }
            throw LilyProblem("Stopped after ${LilyBrain.MAX_TURNS} steps without finishing. Try a smaller request.")
        } finally {
            lastUsedMs = System.currentTimeMillis()
            // Half a request can't stay: calls without results are rejected.
            if (!finished) while (history.size > before) history.removeAt(history.lastIndex)
        }
    }

    private suspend fun runAll(
        calls: List<JSONObject>,
        onStep: (String) -> Unit,
        runTool: suspend (String, Map<*, *>) -> StepResult,
    ): List<JSONObject> {
        var failed = false
        return calls.map { call ->
            val name = call.optString("name")
            val args = call.optJSONObject("args") ?: JSONObject()
            val input = args.keys().asSequence().associateWith { args.get(it) }
            var picture: String? = null
            val response = if (failed) {
                // Later steps were planned on the earlier ones working.
                JSONObject().put("error", "Not done, because the step before it failed.")
            } else try {
                onStep(LilyTools.describe(name, input))
                val result = runTool(name, input)
                picture = result.jpeg
                JSONObject().put("output", result.text)
            } catch (e: StepProblem) {
                failed = true
                JSONObject().put("error", e.message.orEmpty())
            }
            JSONObject().put("functionResponse", JSONObject().put("name", name).put("response", response).apply {
                call.optString("id").takeIf { it.isNotEmpty() }?.let { put("id", it) }
                picture?.let {
                    put("parts", JSONArray().put(JSONObject().put("inlineData", JSONObject().put("mimeType", "image/jpeg").put("data", it))))
                }
            })
        }
    }

    private fun content(role: String, parts: List<JSONObject>) = JSONObject().put("role", role).put("parts", JSONArray(parts))

    private suspend fun send(onStep: (String) -> Unit): JSONObject {
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", LilyBrain.instructions(SEARCH)))))
            .put("contents", JSONArray(history))
            .put("tools", JSONArray().put(JSONObject().put("functionDeclarations", declarations)))
            .put("generationConfig", JSONObject().put("maxOutputTokens", 16_000)
                .put("thinkingConfig", JSONObject().put("thinkingLevel", "LOW")))
            .put("store", false)
            .toString()
        var tries = 0
        while (true) {
            val (code, text) = try { post(body) } catch (_: IOException) {
                throw LilyProblem("Can't reach Gemini. Check the internet connection.")
            }
            if (code == 200) return candidate(text)
            // The free tier allows only so many requests a minute, and says how long to wait.
            val pause = if (code == 429) retryAfter(text) else if (code >= 500) 2L else null
            if (pause == null || pause > 61 || ++tries > 2) throw problem(code, text)
            android.util.Log.w("Lily", "Gemini answered $code; trying again in $pause s")
            onStep(if (code == 429) "Waiting $pause seconds for Gemini's free limit" else "Gemini is busy, trying again")
            delay(pause * 1000)
            onStep("Thinking")
        }
    }

    private fun candidate(text: String): JSONObject {
        val reply = try { JSONObject(text) } catch (_: JSONException) { throw LilyProblem("Gemini sent an unreadable reply. Try again.") }
        lastPromptTokens = reply.optJSONObject("usageMetadata")?.optLong("promptTokenCount") ?: 0L
        if (reply.optJSONObject("promptFeedback")?.optString("blockReason").orEmpty().isNotEmpty()) throw LilyProblem("Gemini declined that request.")
        return reply.optJSONArray("candidates")?.optJSONObject(0) ?: throw LilyProblem("Gemini sent no answer. Try again.")
    }

    private fun problem(code: Int, text: String): LilyProblem {
        android.util.Log.w("Lily", "Gemini error $code: ${text.take(600)}")
        return LilyProblem(when {
            "API_KEY_INVALID" in text || code == 401 -> "That Gemini API key isn't accepted. Check it in Lily's settings."
            code == 403 -> "That Gemini key isn't allowed to use the Gemini API."
            code == 404 -> "Gemini no longer offers the model Lily uses. The app needs an update."
            code == 429 && "PerDay" in text -> "Today's free Gemini limit is used up. Simple commands still work."
            code == 429 -> "Gemini's usage limit was reached. Wait a minute and try again."
            code >= 500 -> "Gemini is busy. Try again in a moment."
            else -> "Gemini couldn't answer (error $code). Try again."
        })
    }

    private fun retryAfter(text: String): Long? =
        if ("PerDay" in text) null
        else Regex("\"retryDelay\"\\s*:\\s*\"(\\d+)").find(text)?.groupValues?.get(1)?.toLongOrNull()?.plus(1)

    companion object {
        /** Fast, and has a free tier. */
        const val MODEL = "gemini-3.5-flash-lite"
        // Google's own search tool isn't in the free tier, so Lily searches in the browser.
        private const val SEARCH = "open https://www.google.com/search?q=… with open_link and read the results, even if you feel sure"
        private val blocked = setOf("SAFETY", "RECITATION", "LANGUAGE", "BLOCKLIST", "PROHIBITED_CONTENT", "SPII", "ESCALATION")

        private val declarations: JSONArray by lazy {
            JSONArray(LilyTools.declared.map { t ->
                JSONObject().put("name", t.name).put("description", t.about).apply {
                    if (t.fields.isNotEmpty()) put("parametersJsonSchema", JSONObject()
                        .put("type", "object").put("properties", JSONObject(t.fields)).put("required", JSONArray(t.required)))
                }
            })
        }

        private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

        fun connect(apiKey: String) = GeminiBrain { body -> send(apiKey, body) }

        private suspend fun send(apiKey: String, body: String): Pair<Int, String> {
            val connection = URL("https://generativelanguage.googleapis.com/v1beta/models/$MODEL:generateContent").openConnection() as HttpURLConnection
            return suspendCancellableCoroutine { waiting ->
                // Closing the connection is what makes Stop immediate.
                waiting.invokeOnCancellation { thread { connection.disconnect() } }
                thread(name = "lily-gemini") {
                    val outcome = runCatching {
                        connection.instanceFollowRedirects = false
                        connection.connectTimeout = 10_000
                        connection.readTimeout = 60_000
                        connection.requestMethod = "POST"
                        connection.doOutput = true
                        connection.setRequestProperty("Content-Type", "application/json")
                        connection.setRequestProperty("x-goog-api-key", apiKey)
                        connection.outputStream.use { it.write(body.toByteArray()) }
                        val code = connection.responseCode
                        val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                        code to stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    }
                    connection.disconnect()
                    if (waiting.isActive) waiting.resumeWith(outcome)
                }
            }
        }
    }
}
