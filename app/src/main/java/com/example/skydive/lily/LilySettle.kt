package com.example.skydive.lily

/**
 * Decides when the screen a step led to has finished changing. Times are in milliseconds on one clock.
 * It ends early only when Android reported a change after the step and has been quiet since; otherwise it waits the full time.
 * [before] is what the screen said before the step, or null when no change is expected.
 */
class LilySettle(private val before: String?, private val start: Long) {
    private var last: String? = null
    private var sameSince = 0L

    /**
     * Takes one look at the screen and says whether it can be used.
     * [quietSince] is when the app last reported a change after the step, or null if it hasn't or that can't be relied on.
     * [newWindow] is whether the step opened a window: those often fill in after a pause, so they get the full time.
     */
    fun done(seen: String, empty: Boolean, now: Long, quietSince: Long?, newWindow: Boolean): Boolean {
        val again = seen == last
        if (!again) { last = seen; sameSince = now }
        val waited = now - start
        // A blank screen is almost always still loading, so it gets longer.
        if (waited > if (empty) EMPTY_MS else LONGEST_MS) return true
        if (!again || empty) return false
        val same = now - sameSince
        if (before == null) return same >= SAME_MS
        val early = quietSince != null && !newWindow && now - quietSince >= QUIET_MS && same >= EARLY_SAME_MS &&
            withoutFocus(seen) != withoutFocus(before)
        if (early) return true
        return same >= SAME_MS && waited >= FULL_MS && (seen != before || waited > UNCHANGED_MS)
    }

    companion object {
        const val EMPTY_MS = 8000L
        private const val LONGEST_MS = 4000L
        private const val UNCHANGED_MS = 2000L
        private const val FULL_MS = 450L
        private const val SAME_MS = 200L
        private const val QUIET_MS = 200L
        private const val EARLY_SAME_MS = 90L

        fun withoutFocus(seen: String) = seen.replace(Regex(" \\(focused\\)|focused, |, focused"), "")
    }
}
