package com.example.skydive.live

import org.json.JSONObject
import java.util.UUID

data class SessionNote(
    val kind: Kind,
    val text: String,
) {
    enum class Kind(val raw: String) {
        PROGRESS("progress"),
        REPLY("reply"),
        HELP("help"),
        DONE("done");

        companion object {
            fun fromRaw(raw: String?): Kind? = entries.firstOrNull { it.raw == raw }
        }
    }

    val needsAlert: Boolean
        get() = kind == Kind.REPLY || kind == Kind.HELP

    fun notificationPreview(hidden: Boolean): SessionNote {
        if (hidden && needsAlert) {
            return create(kind, "Message") ?: preview
        }
        return preview
    }

    val preview: SessionNote
        get() {
            val compact = text.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
            return create(kind, clipUtf8(compact, 240)) ?: this
        }

    fun appending(fragment: SessionNote): SessionNote {
        if (fragment.text == text) return this
        return create(kind, "$text\n${fragment.text}") ?: this
    }

    fun toJson(): JSONObject = JSONObject()
        .put("kind", kind.raw)
        .put("text", text)

    companion object {
        fun create(kind: Kind, raw: String?): SessionNote? {
            if (raw == null) return null
            val clean = buildString(raw.length) {
                for (ch in raw) {
                    val isControl = Character.isISOControl(ch)
                    if (!isControl || ch.isWhitespace()) append(ch)
                }
            }.trim()
            if (clean.isEmpty()) return null
            return SessionNote(
                kind = kind,
                text = if (kind == Kind.PROGRESS) clipUtf8(clean, 240) else clean,
            )
        }

        private fun clipUtf8(value: String, maxBytes: Int): String {
            if (value.toByteArray(Charsets.UTF_8).size <= maxBytes) return value
            val sb = StringBuilder()
            var used = 0
            for (ch in value) {
                val len = ch.toString().toByteArray(Charsets.UTF_8).size
                if (used + len > maxBytes - 3) break
                sb.append(ch)
                used += len
            }
            return "$sb…"
        }

        fun fromInk(body: JSONObject): SessionNote? {
            if (body.optString("type") != "computer.ink") return null
            val ink = body.optJSONObject("ink") ?: body
            val tool = ink.optString("tool", body.optString("tool", ""))
            if (!tool.equals("text1", ignoreCase = true) && !tool.equals("text", ignoreCase = true)) {
                return null
            }
            val rawText = if (ink.has("text") && !ink.isNull("text")) ink.optString("text", "")
            else body.optString("text", "")
            val reply = create(Kind.REPLY, rawText) ?: return null
            val lower = reply.text.lowercase()
            return when {
                lower.startsWith("[done]") -> create(Kind.DONE, reply.text.substring(6))
                lower.startsWith("[help]") -> create(Kind.HELP, reply.text.substring(6))
                else -> reply
            }
        }

        fun fromLabel(event: JSONObject): SessionNote? {
            if (event.optString("type") != "computer.label.updated") return null
            return create(Kind.PROGRESS, event.optString("title", "").takeIf { it.isNotEmpty() })
        }

        fun fromJson(obj: JSONObject): SessionNote? {
            val kind = Kind.fromRaw(obj.optString("kind")) ?: return null
            return create(kind, obj.optString("text", ""))
        }
    }
}

data class SavedReply(
    val id: String = UUID.randomUUID().toString(),
    val timestampMs: Long = System.currentTimeMillis(),
    val note: SessionNote,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("timestamp_ms", timestampMs)
        .put("note", note.toJson())

    companion object {
        fun fromJson(obj: JSONObject): SavedReply? {
            val id = obj.optString("id", "").takeIf { it.isNotEmpty() } ?: return null
            val ts = obj.optLong("timestamp_ms", System.currentTimeMillis())
            val note = obj.optJSONObject("note")?.let { SessionNote.fromJson(it) } ?: return null
            return SavedReply(id, ts, note)
        }
    }
}

enum class ControlIssue(val title: String, val hint: String) {
    SCREEN("Waiting for the screen", "Unlock your phone and keep the screen on."),
    TOUCH("Waiting for touch control", "Enable Skydive in Accessibility settings."),
    ORIENTATION("Rotate your phone", "Hold your phone upright to continue."),
    SAFETY("Checking this action", "Wait for the check to finish."),
    SILENT("No sound detected", "Check your microphone and audio input."),
    MUTED("Paused · Mic muted", "Unmute your microphone to resume."),
    INTERRUPTED("Paused · Audio interrupted", "Resume when your audio is available."),
    DISCONNECTED("Phone disconnected", "Re-enable screen sharing to continue."),
    SERVICE("Connection lost", "Check your network and start another session."),
    CONFIRMATION("Confirmation needed", "Review the action on your phone before continuing."),
}

class ControlWait {
    private var candidate: ControlIssue? = null
    private var sinceMs = 0L

    fun update(reason: ControlIssue?, nowMs: Long): ControlIssue? {
        if (reason != candidate) {
            candidate = reason
            sinceMs = nowMs
        }
        return if (nowMs - sinceMs >= 1500L) reason else null
    }
}
