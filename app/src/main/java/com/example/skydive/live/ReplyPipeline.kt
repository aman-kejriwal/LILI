package com.example.skydive.live

import org.json.JSONArray
import org.json.JSONObject

data class InkCommand(
    val id: String,
    val isClear: Boolean,
    val note: SessionNote?,
)

sealed interface FastFeedback {
    data class Label(val note: SessionNote) : FastFeedback
    data object Ignore : FastFeedback
    data class InkBatch(val commands: List<InkCommand>) : FastFeedback
}

object ReplyPipeline {
    fun extractFastFeedback(raw: String): FastFeedback? {
        val event = try {
            JSONObject(raw)
        } catch (_: Exception) {
            return null
        }
        val type = event.optString("type", "")
        if (type == "computer.label.updated") {
            return SessionNote.fromLabel(event)?.let { FastFeedback.Label(it) } ?: FastFeedback.Ignore
        }
        if (type != "computer.commands") return null
        val updates = event.optJSONArray("updates") ?: return null
        val ready = buildList {
            for (i in 0 until updates.length()) {
                val obj = updates.optJSONObject(i) ?: continue
                if (obj.optString("op") == "ready") add(obj)
            }
        }
        if (ready.isEmpty()) return null
        val commands = ArrayList<InkCommand>(ready.size)
        for (item in ready) {
            val id = item.optString("command_id", "").takeIf { it.isNotEmpty() } ?: return null
            val body = item.optJSONObject("command") ?: return null
            when (body.optString("type", "")) {
                "computer.ink" -> commands.add(InkCommand(id, isClear = false, note = SessionNote.fromInk(body)))
                "computer.annotations.clear" -> commands.add(InkCommand(id, isClear = true, note = null))
                else -> return null
            }
        }
        return FastFeedback.InkBatch(commands)
    }

    fun nextInkCoalesces(
        updates: List<JSONObject>,
        afterIndex: Int,
        receipts: Map<String, JSONObject>,
        allowed: Boolean,
    ): Boolean {
        if (!allowed) return false
        var nextIndex = afterIndex + 1
        while (nextIndex < updates.size) {
            val next = updates[nextIndex]
            val id = next.optString("command_id", "").takeIf { it.isNotEmpty() } ?: return false
            val body = next.optJSONObject("command") ?: return false
            if (receipts.containsKey(id)) {
                nextIndex++
                continue
            }
            if (body.optString("type") != "computer.ink") return false
            val reply = SessionNote.fromInk(body) ?: return false
            return reply.kind == SessionNote.Kind.REPLY
        }
        return false
    }

    fun nextInkCommandCoalesces(
        commands: List<InkCommand>,
        afterIndex: Int,
        receipts: Map<String, JSONObject>,
        allowed: Boolean,
    ): Boolean {
        if (!allowed) return false
        var nextIndex = afterIndex + 1
        while (nextIndex < commands.size) {
            val next = commands[nextIndex]
            if (receipts.containsKey(next.id)) {
                nextIndex++
                continue
            }
            if (next.isClear) return false
            val reply = next.note ?: return false
            return reply.kind == SessionNote.Kind.REPLY
        }
        return false
    }

    fun shouldClearNote(current: SessionNote?): Boolean {
        if (current == null) return false
        return !current.needsAlert
    }

    fun shouldIgnoreDisplay(
        incoming: SessionNote?,
        current: SessionNote?,
        isLocal: Boolean,
        sinceLastServerReplyMs: Long,
    ): Boolean {
        if (incoming?.kind == SessionNote.Kind.DONE) return true
        if (incoming?.kind == SessionNote.Kind.PROGRESS && current?.needsAlert == true) return true
        if (isLocal && incoming?.kind == SessionNote.Kind.HELP &&
            current?.needsAlert == true && current.kind != SessionNote.Kind.HELP &&
            sinceLastServerReplyMs < 6000L
        ) {
            return true
        }
        return false
    }
}
