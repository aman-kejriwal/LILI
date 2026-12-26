package com.example.skydive.lily

import java.math.RoundingMode
import java.net.URLEncoder

/**
 * Simple commands ("open YouTube", "volume 30") that run without asking Claude.
 * Only accepts a request it understands completely; everything else returns null and goes to Claude.
 */
data class LilyInstant(val steps: List<Step>) {
    data class Step(val tool: String, val input: Map<String, Any>, val done: String)

    val reply: String get() = steps.joinToString(", then ") { it.done } + "."

    val usesScreen get() = steps.any { it.tool !in LilyTools.worksLocked }

    /** Whether a later step works on the screen that step [i] leads to, and so has to wait for it. */
    fun screenMattersAfter(i: Int) = steps.drop(i + 1).any { it.tool !in LilyTools.worksLocked }

    companion object {
        /** [findApp] turns a spoken name into the name of an installed app. */
        fun parse(text: String, findApp: (String) -> String?): LilyInstant? {
            val t = tidy(text)
            step(t, findApp)?.let { return LilyInstant(listOf(it)) }
            val parts = t.split(Regex(",? and then |,? then |,? and |, "))
            if (parts.size !in 2..4) return null
            val steps = parts.map { step(it, findApp) ?: return null }
            // After a search, "and …" may be more search words, so Claude decides.
            if (steps.dropLast(1).any { it.done.startsWith("Searched") }) return null
            return LilyInstant(steps)
        }

        private fun tidy(text: String) = text.lowercase().trim().replace(Regex("\\s+"), " ")
            .replace(Regex("[.!?]+$"), "")
            .replace(Regex("^((hey|hi|ok|okay) )?lily,? "), "")
            .replace(Regex("^((can|could|would) you )?(please )?"), "")
            .replace(Regex(",? please$"), "")

        private fun match(t: String, pattern: String) = Regex(pattern).matchEntire(t)?.groupValues?.drop(1)

        private fun step(t: String, findApp: (String) -> String?): Step? {
            if (match(t, "(?:go )?(?:to )?(?:the )?home(?: ?screen)?") != null) return Step("key", mapOf("name" to "home"), "Went home")
            if (match(t, "(?:go |press )?back") != null) return Step("key", mapOf("name" to "back"), "Went back")
            match(t, "(?:open|launch|start|go to|switch to)(?: up)? (?:the |my )?(.+?)(?: app)?")?.let { (name) ->
                val app = findApp(name) ?: return null
                return Step("open_app", mapOf("name" to app), "Opened $app")
            }
            match(t, "(?:(?:set|turn|change|put) )?(?:the )?volume(?: up| down)?(?: to| at)? (\\d{1,3})(?: ?%| percent)?")?.let { (n) ->
                if (n.toInt() <= 100) return Step("volume", mapOf("level" to n), "Volume is at $n")
            }
            if (match(t, "(?:turn )?(?:the )?(?:volume|sound) up|turn up (?:the )?(?:volume|sound)|louder") != null) {
                return Step("volume", mapOf("level" to "up"), "Turned it up")
            }
            if (match(t, "(?:turn )?(?:the )?(?:volume|sound) down|turn down (?:the )?(?:volume|sound)|quieter") != null) {
                return Step("volume", mapOf("level" to "down"), "Turned it down")
            }
            if (match(t, "mute(?: (?:the )?(?:volume|sound|phone))?") != null) return Step("volume", mapOf("level" to "0"), "Muted")
            if (match(t, "(?:next|skip)(?: (?:the |this )?(?:song|track))?") != null) return Step("media", mapOf("action" to "next"), "Skipped")
            if (match(t, "(?:play )?(?:the )?previous (?:song|track)") != null) return Step("media", mapOf("action" to "previous"), "Went back a track")
            if (match(t, "(?:pause|stop)(?: the)? (?:music|song|playback)|pause") != null) return Step("media", mapOf("action" to "pause"), "Paused")
            match(t, "scroll (up|down)")?.let { (way) -> return Step("scroll", mapOf("direction" to way), "Scrolled $way") }
            (match(t, "(?:turn |switch )?(on|off) (?:the )?(?:flashlight|torch)")
                ?: match(t, "(?:turn |switch )?(?:the )?(?:flashlight|torch) (on|off)"))?.let { (way) ->
                return Step("flashlight", mapOf("on" to (way == "on")), "Flashlight is $way")
            }
            match(t, "(?:set |start )?(?:a |an )?(?:timer for )(\\d{1,3}) (second|minute|hour)s?")?.let { (n, unit) -> return timer(n.toInt(), unit) }
            match(t, "(?:set |start )?(?:a |an )?(\\d{1,3})[ -](second|minute|hour) timer")?.let { (n, unit) -> return timer(n.toInt(), unit) }
            match(t, "(?:google|search google for|search the web for) (.+)")?.let { (q) -> return search("https://www.google.com/search?q=", q, "Google") }
            sum(t)?.let { return it }
            match(t, "search youtube for (.+)")?.let { (q) -> return search("https://www.youtube.com/results?search_query=", q, "YouTube") }
            return null
        }

        /** One plain sum. Longer ones, "100 + 10%", dates like 9/11 and ranges like 10-5 can be meant in several ways, so Claude decides. */
        private fun sum(t: String): Step? {
            val number = "(\\d+(?:,\\d{2,3})*(?:\\.\\d+)?)"
            val asked = t.replace(Regex("^(?:what is|what's|whats|calculate|work out|how much is) "), "")
            val expression = match(asked, "$number ?(?:%|percent) of $number")?.let { (a, b) -> "$a%*$b" }
                ?: match(asked, "$number(?: ?(\\+|\\*|×|x) ?| (-|/|÷|plus|minus|times|multiplied by|divided by) )$number")?.let { (a, tight, spaced, b) ->
                    val sign = when (tight + spaced) {
                        "+", "plus" -> "+"
                        "-", "minus" -> "-"
                        "/", "÷", "divided by" -> "/"
                        else -> "*"
                    }
                    "$a$sign$b"
                } ?: return null
            val exact = try { LilySum.evaluate(expression).toBigDecimal() } catch (_: IllegalArgumentException) { return null }
            val short = exact.setScale(minOf(exact.scale(), 4), RoundingMode.HALF_UP)
            // Too small to show in four places.
            if (short.signum() == 0 && exact.signum() != 0) return null
            val about = if (short.compareTo(exact) == 0) "" else "about "
            return Step("calculate", mapOf("expression" to expression), "$asked is $about${short.toPlainString()}")
        }

        private fun timer(n: Int, unit: String): Step? {
            val seconds = n * when (unit) { "second" -> 1; "minute" -> 60; else -> 3600 }
            if (seconds !in 1..86_400) return null
            return Step("set_timer", mapOf("seconds" to seconds), "Set a timer for $n $unit${if (n == 1) "" else "s"}")
        }

        private fun search(base: String, words: String, site: String): Step? {
            // "Google cats and find me a hotel" may be two requests, so Claude decides.
            if (Regex(",|\\b(?:and|then)\\b").containsMatchIn(words)) return null
            return Step("open_link", mapOf("url" to base + URLEncoder.encode(words, "UTF-8")), "Searched $site for $words")
        }
    }
}
