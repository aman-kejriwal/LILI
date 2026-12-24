package com.example.skydive.auth

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class AccountUsage(
    val windows: List<Window>,
) {
    data class Window(
        val usedPercent: Double,
        val limitWindowSeconds: Int,
        val resetAt: Long,
    ) {
        val label: String
            get() = when {
                limitWindowSeconds == 604800 -> "Weekly"
                limitWindowSeconds % 3600 == 0 -> "${limitWindowSeconds / 3600} hour"
                else -> "${limitWindowSeconds / 60} min"
            }

        val remaining: String
            get() {
                val left = (100.0 - usedPercent).coerceIn(0.0, 100.0)
                val formatted = if (left % 1.0 == 0.0) {
                    left.toInt().toString()
                } else {
                    String.format(Locale.US, "%.2f", left).trimEnd('0').trimEnd('.')
                }
                return "$formatted%"
            }
    }

    data class Change(
        val seconds: Int,
        val points: Double,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("seconds", seconds)
            .put("points", points)

        companion object {
            fun fromJson(obj: JSONObject): Change? {
                if (!obj.has("seconds") || !obj.has("points")) return null
                return Change(
                    seconds = obj.optInt("seconds", 0),
                    points = obj.optDouble("points", 0.0),
                )
            }

            fun listFromJson(arr: JSONArray?): List<Change> {
                if (arr == null) return emptyList()
                return buildList {
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { fromJson(it) }?.let(::add)
                    }
                }
            }
        }
    }

    fun changesSince(before: AccountUsage): List<Change> {
        return windows.mapNotNull { current ->
            val start = before.windows.firstOrNull {
                it.limitWindowSeconds == current.limitWindowSeconds && it.resetAt == current.resetAt
            } ?: return@mapNotNull null
            if (current.usedPercent < start.usedPercent) return@mapNotNull null
            Change(
                seconds = current.limitWindowSeconds,
                points = current.usedPercent - start.usedPercent,
            )
        }
    }

    companion object {
        fun fromJson(json: JSONObject): AccountUsage? {
            val limits = json.optJSONObject("rate_limit") ?: return null
            val list = listOfNotNull(
                limits.optJSONObject("primary_window"),
                limits.optJSONObject("secondary_window"),
            ).mapNotNull { w ->
                val used = w.optDouble("used_percent", Double.NaN)
                val secs = w.optInt("limit_window_seconds", 0)
                val reset = w.optLong("reset_at", 0L)
                if (!used.isFinite() || used !in 0.0..100.0 || secs <= 0 || reset <= 0L) null
                else Window(used, secs, reset)
            }
            return if (list.isEmpty()) null else AccountUsage(list)
        }
    }
}
