package com.example.skydive.data

// Only fixed codes may enter diagnostics or the UI. Server text can contain user data.
private val guidance = mapOf(
    "authentication_error" to "Sign in again to start a session.",
    "client_upgrade_required" to "The service requires a newer version of Skydive.",
    "rate_limit_exceeded" to "Rate limit reached. Check Usage & history for reset times or try again later.",
    "rate_limit_error" to "Rate limit reached. Check Usage & history for reset times or try again later.",
    "usage_limit_reached" to "Usage limit reached. Check Usage & history for your reset time.",
    "insufficient_quota" to "No quota available. Check your account limits.",
    "session_expired" to "Session expired. Start a new session.",
    "session_timeout" to "Session timed out. Start a new session.",
    "invalid_session" to "The service rejected this session. Start a new session.",
    "invalid_event" to "The service rejected an app event.",
    "invalid_parameter" to "The service rejected a request parameter.",
    "invalid_request_error" to "The service rejected the app’s request.",
    "server_error" to "The service encountered an error. Try again later.",
    "internal_error" to "The service encountered an error. Try again later.",
)

internal fun serviceCode(vararg candidates: String?): String =
    candidates.firstOrNull { it != null && it in guidance } ?: "unclassified"

internal fun isRateLimit(code: String?) = code == "rate_limit_exceeded" || code == "rate_limit_error"

internal fun serviceMessage(code: String, receivedCommands: Boolean, retrySeconds: Long? = null): String {
    val message = if (isRateLimit(code) && retrySeconds != null && retrySeconds > 0) {
        "Rate limit reached. Wait at least $retrySeconds seconds before retrying."
    } else guidance[code]
    val reason = message?.let { "$it ($code)" }
        ?: "The service ended the session without a recognized error code."
    return if (receivedCommands) "Check the last action before restarting. $reason" else reason
}
