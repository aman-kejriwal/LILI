package com.example.skydive.lily

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/** Works out dates on the calendar, so the model never counts days in its head. */
object LilyDates {
    /** [days] after [from], then the [nth] [weekday] strictly after that day, if one is named. */
    fun work(from: String, days: Int, weekday: String, nth: Int, today: LocalDate = LocalDate.now()): String {
        val start = if (from.isEmpty()) today else try { LocalDate.parse(from) } catch (_: DateTimeParseException) {
            throw IllegalArgumentException("from must look like 2027-01-31.")
        }
        require(days in -40_000..40_000) { "That is too many days." }
        val moved = start.plusDays(days.toLong())
        val counted = "${say(start)} plus $days days is ${say(moved)}."
        if (weekday.isEmpty()) return counted
        val day = DayOfWeek.entries.firstOrNull { it.name.equals(weekday, ignoreCase = true) }
            ?: throw IllegalArgumentException("weekday must be a day such as friday.")
        require(nth in 1..500) { "nth must be 1 to 500." }
        val found = moved.with(TemporalAdjusters.next(day)).plusWeeks(nth - 1L)
        return "$counted ${day.name.lowercase().replaceFirstChar { it.uppercase() }} number $nth after that is ${say(found)}."
    }

    private fun say(d: LocalDate) = d.format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.ENGLISH))
}

/** Picks out the parts of a long page that mention something. */
object LilyFind {
    /** Lines around each mention of [find], or null if it isn't there. Falls back to lines holding all of its words. */
    fun around(lines: List<String>, find: String, limit: Int): String? {
        val want = find.lowercase().trim()
        val words = want.split(Regex("\\s+"))
        val hits = lines.indices.filter { want in lines[it].lowercase() }.ifEmpty {
            // The words may be spread over neighbouring pieces, as in a table row.
            lines.indices.filter { i -> lines.subList(i, minOf(i + 4, lines.size)).joinToString(" ").lowercase().let { near -> words.all { it in near } } }
        }
        if (hits.isEmpty()) return null
        val out = StringBuilder()
        var last = -1
        for (hit in hits) {
            for (i in maxOf(hit - 2, last + 1)..minOf(hit + 6, lines.lastIndex)) {
                if (last >= 0 && i > last + 1) out.append("…\n")
                out.append(lines[i]).append('\n')
                last = i
            }
            if (out.length > limit) return out.take(limit).toString() + "\n(more mentions not shown; search for something more exact)"
        }
        return out.toString()
    }
}
