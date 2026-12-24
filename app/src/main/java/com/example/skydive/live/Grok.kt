package com.example.skydive.live

import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal const val DEFAULT_GROK_MODEL = "grok-4.7"

/** Extracts the assistant text from an xAI chat-completions response. */
internal fun grokText(response: JSONObject): String {
    val choice = response.optJSONArray("choices")?.optJSONObject(0) ?: return ""
    if (choice.optString("finish_reason") == "content_filter") return ""
    val content = choice.optJSONObject("message")?.opt("content") ?: return ""
    return when (content) {
        is String -> content.trim()
        is JSONArray -> buildList {
            for (i in 0 until content.length()) {
                val part = content.optJSONObject(i) ?: continue
                if (part.optString("type") == "text") add(part.optString("text"))
            }
        }.joinToString("\n").trim()
        else -> ""
    }
}

internal suspend fun askGrok(key: String, question: String, model: String): String = withContext(Dispatchers.IO) {
    val connection = URL("https://api.x.ai/v1/chat/completions")
        .openConnection() as HttpURLConnection
    try {
        connection.apply {
            instanceFollowRedirects = false
            connectTimeout = 10000
            readTimeout = 60000
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Authorization", "Bearer $key")
        }
        val body = JSONObject()
            .put("model", model)
            .put("stream", false)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", question)))
        connection.outputStream.bufferedWriter().use { it.write(body.toString()) }
        when (val code = connection.responseCode) {
            in 200..299 -> connection.inputStream.bufferedReader().use {
                grokText(JSONObject(it.readText())).ifBlank { "Grok returned no text." }
            }
            else -> {
                val detail = connection.errorStream?.bufferedReader()?.use { grokError(it.readText()) }.orEmpty()
                val summary = when (code) {
                    400, 401, 403, 404 -> "Check your API key and access to the selected model (HTTP $code)."
                    429 -> "Grok quota or rate limit reached. Try again later."
                    else -> "Grok unavailable (HTTP $code)."
                }
                val models = if (code in 400..404) grokModels(key) else emptyList()
                buildString {
                    append(summary)
                    if (detail.isNotEmpty()) append("\n\nxAI says: ").append(detail)
                    if (models.isNotEmpty()) append("\n\nModels your key can use: ").append(models.joinToString(", "))
                }
            }
        }
    } finally {
        connection.disconnect()
    }
}

/** Pulls a readable message out of an xAI error body, never echoing more than a short line. */
internal fun grokError(body: String): String {
    val json = runCatching { JSONObject(body) }.getOrNull() ?: return ""
    val error = json.opt("error")
    val message = when (error) {
        is String -> error
        is JSONObject -> error.optString("message")
        else -> json.optString("message")
    }
    return message.trim().take(300)
}

private fun grokModels(key: String): List<String> = runCatching {
    val connection = URL("https://api.x.ai/v1/models").openConnection() as HttpURLConnection
    try {
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 10000
        connection.readTimeout = 15000
        connection.setRequestProperty("Authorization", "Bearer $key")
        if (connection.responseCode !in 200..299) return@runCatching emptyList()
        val data = connection.inputStream.bufferedReader().use { JSONObject(it.readText()) }.optJSONArray("data")
            ?: return@runCatching emptyList()
        (0 until data.length()).mapNotNull { data.optJSONObject(it)?.optString("id")?.takeIf(String::isNotBlank) }
            .filter { it.startsWith("grok") && "image" !in it && "video" !in it && "voice" !in it }
    } finally {
        connection.disconnect()
    }
}.getOrDefault(emptyList())
