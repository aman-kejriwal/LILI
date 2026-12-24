package com.example.skydive.live

import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal fun shouldOfferGemini(end: String) = when (end) {
    "connectionFailed", "channelClosed", "serviceError", "replyFailed" -> true
    else -> false
}

internal fun geminiText(response: JSONObject): String {
    if (response.optString("status", "completed") != "completed") return ""
    fun texts(parts: JSONArray) = buildList {
        for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i) ?: continue
            if (part.optString("type") == "text") add(part.optString("text"))
        }
    }.joinToString("\n").trim()

    val steps = response.optJSONArray("steps")
    if (steps != null) {
        for (i in steps.length() - 1 downTo 0) {
            val step = steps.optJSONObject(i) ?: continue
            if (step.optString("type") == "model_output") {
                return step.optJSONArray("content")?.let(::texts).orEmpty()
            }
        }
    }
    return response.optJSONArray("outputs")?.let(::texts).orEmpty()
}

internal suspend fun askGemini(key: String, question: String, model: String): String = withContext(Dispatchers.IO) {
    val connection = URL("https://generativelanguage.googleapis.com/v1beta/interactions")
        .openConnection() as HttpURLConnection
    try {
        connection.apply {
            instanceFollowRedirects = false
            connectTimeout = 10000
            readTimeout = 45000
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("x-goog-api-key", key)
        }
        val body = JSONObject().put("model", model)
            .put("input", question).put("store", false)
        connection.outputStream.bufferedWriter().use { it.write(body.toString()) }
        when (val code = connection.responseCode) {
            in 200..299 -> connection.inputStream.bufferedReader().use {
                geminiText(JSONObject(it.readText())).ifBlank { "Gemini returned no text." }
            }
            400, 401, 403, 404 -> "Check your API key and access to the selected model (HTTP $code)."
            429 -> "Gemini quota or rate limit reached. Try again later."
            else -> "Gemini unavailable (HTTP $code)."
        }
    } finally {
        connection.disconnect()
    }
}
