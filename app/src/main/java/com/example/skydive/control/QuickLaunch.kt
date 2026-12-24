package com.example.skydive.control

import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import org.json.JSONArray
import org.json.JSONObject

enum class QuickLaunch(val key: String) {
    CLOCK("f1"),
    SPOTIFY("f2"),
    MAPS("f3");

    fun launch(context: Context): Boolean {
        val pm = context.packageManager
        val intent = when (this) {
            CLOCK -> {
                pm.getLaunchIntentForPackage("com.google.android.deskclock")
                    ?: pm.getLaunchIntentForPackage("com.android.deskclock")
                    ?: pm.getLaunchIntentForPackage("com.nothing.clock")
                    ?: Intent(AlarmClock.ACTION_SHOW_ALARMS).takeIf {
                        it.resolveActivity(pm) != null
                    }
            }
            SPOTIFY -> pm.getLaunchIntentForPackage("com.spotify.music")
            MAPS -> pm.getLaunchIntentForPackage("com.google.android.apps.maps")
        } ?: return false

        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        fun isReserved(command: JSONObject): Boolean {
            if (command.optString("type") != "computer.text") return false
            val text = command.optString("text", "")
            return text.lowercase().startsWith("[[skydive:")
        }

        fun parse(command: JSONObject): QuickLaunch? {
            if (isReserved(command)) {
                val mods = command.optJSONArray("modifiers")
                if (mods != null && mods.length() > 0) return null
                return when (command.optString("text", "")) {
                    "[[skydive:clock]]" -> CLOCK
                    "[[skydive:spotify]]" -> SPOTIFY
                    "[[skydive:maps]]" -> MAPS
                    else -> null
                }
            }
            if (command.optString("type") != "computer.press") return null
            val mods = command.optJSONArray("modifiers")
            if (mods != null && mods.length() > 0) return null
            if (!command.isNull("character") && command.has("character")) return null
            if (!command.isNull("keys") && command.has("keys")) return null
            if (command.optInt("count", 1) != 1) return null
            val key = command.optString("key", "").lowercase()
            return entries.firstOrNull { it.key == key }
        }

        fun hasModifiers(command: JSONObject): Boolean {
            val arr: JSONArray? = command.optJSONArray("modifiers")
            return arr != null && arr.length() > 0
        }
    }
}
