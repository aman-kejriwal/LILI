package com.example.skydive.lily

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LilyLogicTest {
    private val apps = mapOf("youtube" to "YouTube", "clock" to "Clock", "whatsapp" to "WhatsApp")
    private fun parse(t: String) = LilyInstant.parse(t) { apps[it] }
    private fun press(label: String, id: String = "", pkg: String = "com.app") = LilyPolicy.press(Target(label, id, pkg))

    @Test fun simpleCommandsSkipClaude() {
        assertEquals("open_app", parse("Hey Lily, open YouTube please.")!!.steps.single().tool)
        assertEquals("Opened Clock, then Went home.", parse("open the clock app and then go home")!!.reply)
        assertEquals("30", parse("set the volume to 30%")!!.steps.single().input["level"])
        assertEquals(300, parse("set a timer for 5 minutes")!!.steps.single().input["seconds"])
        assertEquals(600, parse("10 minute timer")!!.steps.single().input["seconds"])
        assertEquals(true, parse("turn on the flashlight")!!.steps.single().input["on"])
        assertTrue((parse("google weather in pune")!!.steps.single().input["url"] as String).endsWith("weather+in+pune"))
    }

    @Test fun anythingUnclearGoesToClaude() {
        listOf(
            "open whatsapp and message mum", "open the pod bay doors", "google cats and book a hotel", "volume 300",
            "set a timer for 0 minutes", "delete my photos", "open youtube and play lofi", "",
        ).forEach { assertNull(it, parse(it)) }
    }

    @Test fun plainSumsSkipClaude() {
        fun answer(t: String) = parse(t)?.reply
        assertEquals("18% of 2450 is 441.", answer("what is 18% of 2450"))
        assertEquals("18 percent of 2,450 is 441.", answer("Hey Lily, what's 18 percent of 2,450?"))
        assertEquals("12 times 8 is 96.", answer("12 times 8"))
        assertEquals("12x8 is 96.", answer("calculate 12x8"))
        assertEquals("1.5 + 2 is 3.5.", answer("1.5 + 2"))
        assertEquals("5 minus 8 is -3.", answer("what is 5 minus 8"))
        assertEquals("10 divided by 4 is 2.5.", answer("10 divided by 4"))
        assertEquals("10 / 3 is about 3.3333.", answer("10 / 3"))
        assertEquals("250 times 4 is 1000.", answer("250 times 4"))
        listOf("what is 9/11", "10-5", "100 + 10%", "5 + 3 times 2", "5 / 0", "what is 5g", "1 / 1000000").forEach { assertNull(it, parse(it)) }
    }

    @Test fun ordinaryButtonsRunAtOnce() {
        listOf("Search", "Settings", "Chats", "Play", "Next", "Battery", "Address", "Postcode", "Cabin").forEach {
            assertEquals(it, Risk.SAFE, press(it))
        }
        assertEquals(Risk.SAFE, press("Mum, can you send me the address of the place we went to last week? I forgot, 10:42"))
    }

    @Test fun committingAsks() {
        listOf("Send", "Buy now", "Pay ₹450", "Place order", "Post", "Confirm", "Allow", "Install", "SEND").forEach {
            assertEquals(it, Risk.ASK, press(it))
        }
        assertEquals(Risk.ASK, press("", "com.whatsapp:id/send"))
        assertEquals(Risk.ASK, press("", "com.app:id/sendButton"))
        assertEquals(Risk.ASK, press("While using the app", pkg = "com.google.android.permissioncontroller"))
    }

    @Test fun deletingAndUnknownAlwaysAsk() {
        listOf("Delete", "Remove from list", "Move to trash", "Clear all", "Uninstall", "Factory reset").forEach {
            assertEquals(it, Risk.ALWAYS_ASK, press(it))
        }
        assertEquals(Risk.ALWAYS_ASK, press("", "com.app:id/btn_delete"))
        assertEquals(Risk.ALWAYS_ASK, press(""))
        assertEquals(Risk.ALWAYS_ASK, press("Delete", pkg = "com.google.android.permissioncontroller"))
    }

    @Test fun theButtonAroundTheTextCounts() {
        assertEquals(Risk.ALWAYS_ASK, LilyPolicy.press(Target("3 photos", outerLabel = "Delete")))
        assertEquals(Risk.ASK, LilyPolicy.press(Target("₹450", outerLabel = "Pay")))
        assertEquals(Risk.SAFE, LilyPolicy.press(Target("Mum", outerLabel = "Mum, see you at six, 10:42")))
    }

    @Test fun enterOnlySkipsTheQuestionInSearchBoxes() {
        assertEquals(Risk.SAFE, LilyPolicy.submit(Target("Search or type URL", "com.android.chrome:id/url_bar")))
        assertEquals(Risk.ASK, LilyPolicy.submit(Target("Message", "com.whatsapp:id/entry")))
        assertEquals(Risk.ASK, LilyPolicy.submit(Target("")))
    }

    @Test fun onlySearchButtonsAreOpenedForTyping() {
        assertTrue(LilyPolicy.opensSearch(Target("Search settings")))
        listOf("Send", "Messages", "Clear search", "").forEach { assertFalse(it, LilyPolicy.opensSearch(Target(it))) }
    }

    @Test fun onlyKnownLinksOpen() {
        assertTrue(LilyPolicy.canOpen("https://example.com"))
        assertTrue(LilyPolicy.canOpen("tel:123"))
        listOf("intent://x#Intent;end", "file:///sdcard/a", "javascript:alert(1)", "content://sms", "http://example.com").forEach {
            assertFalse(it, LilyPolicy.canOpen(it))
        }
    }

    @Test fun phoneLinksNeedARealNumber() {
        listOf("tel:+91 98765-43210", "smsto:5550100?body=call *me* #now", "smsto:", "https://example.com/#top", "tel:%2B15550100").forEach {
            assertNull(it, LilyPolicy.numberProblem(it))
        }
        listOf("tel:*#*#4636#*#*", "tel:%2A%2306%23", "TEL:**21*123%23", "smsto:Rahul Mehta").forEach { assertTrue(it, LilyPolicy.numberProblem(it) != null) }
    }

    @Test fun sendingShowsWhoItGoesTo() {
        listOf(Target("Send"), Target("Send SMS"), Target("", viewId = "com.app:id/send_btn"), Target("Rahul", outerLabel = "Call")).forEach {
            assertTrue("$it", LilyPolicy.reachesSomeone(it))
        }
        listOf("Force stop", "Install", "OK").forEach { assertFalse(it, LilyPolicy.reachesSomeone(Target(it))) }
    }

    @Test fun keysGoToTheRightModel() {
        assertTrue(LilyBrain.isClaudeKey("sk-ant-api03-abc"))
        assertFalse(LilyBrain.isClaudeKey("AIza" + "x".repeat(35)))
        assertTrue(LilyBrain.looksLikeKey("AIza" + "x".repeat(35)))
        assertTrue(LilyBrain.looksLikeKey("AQ." + "x".repeat(40)))
        listOf("", "hello", "sk-proj-" + "x".repeat(40), "open settings and find the battery level").forEach { assertFalse(it, LilyBrain.looksLikeKey(it)) }
    }

    @Test fun sums() {
        assertEquals("549.5", LilySum.evaluate("450 + 99.50"))
        assertEquals("0.3", LilySum.evaluate("0.1+0.2"))
        assertEquals("66", LilySum.evaluate("(12.5+3)*4 + 4"))
        assertEquals("-6", LilySum.evaluate("2*-3"))
        assertEquals("1200", LilySum.evaluate("1,000 × 1.2"))
        assertEquals("90", LilySum.evaluate("450*20%"))
        assertEquals("1", LilySum.evaluate("1/3*3"))
        listOf("1/0", "2+", "(1", "abc", "").forEach { s ->
            assertThrows(s, IllegalArgumentException::class.java) { LilySum.evaluate(s) }
        }
    }

    @Test fun dates() {
        val today = java.time.LocalDate.of(2026, 12, 26)
        fun date(from: String = "", days: Int = 0, weekday: String = "", nth: Int = 1) = LilyDates.work(from, days, weekday, nth, today)
        assertTrue(date(days = 45, weekday = "friday", nth = 2).endsWith("is Friday 19 February 2027."))
        assertTrue(date(days = 45).endsWith("is Tuesday 9 February 2027."))
        assertTrue(date(from = "2028-02-28", days = 1).endsWith("is Tuesday 29 February 2028."))
        // "The Friday after" a Friday is a week later.
        assertTrue(date(from = "2027-01-01", weekday = "Friday").endsWith("is Friday 8 January 2027."))
        listOf({ date(from = "tomorrow") }, { date(weekday = "someday") }, { date(weekday = "friday", nth = 0) }).forEach {
            assertThrows(IllegalArgumentException::class.java) { it() }
        }
    }

    @Test fun findsTheRightPartOfAPage() {
        val page = (1..50).map { "Line $it" } + listOf("Population", "(2011)", "3,046,163", "Rank 10th") + (51..90).map { "Line $it" }
        assertTrue("3,046,163" in LilyFind.around(page, "population", 9000)!!)
        assertTrue("3,046,163" in LilyFind.around(page, "2011 population", 9000)!!)
        assertFalse("Line 20\n" in LilyFind.around(page, "population", 9000)!!)
        assertNull(LilyFind.around(page, "refund", 9000))
        assertTrue(LilyFind.around(page, "line", 200)!!.length < 300)
    }

    /** Looks every 100 ms at what [screen] shows and returns when the look ended. */
    private fun settles(before: String?, quietSince: (Long) -> Long?, newWindow: Boolean = false, empty: (Long) -> Boolean = { false }, screen: (Long) -> String): Long {
        val settle = LilySettle(before, start = 0)
        return (0L..10_000L step 100).first { settle.done(screen(it), empty(it), it, quietSince(it), newWindow) }
    }

    @Test fun endsEarlyOnlyAfterAChangeThatHasGoneQuiet() {
        val pressed = { t: Long -> if (t < 100) "old" else "new" }
        assertEquals(300L, settles("old", { t -> 100L.takeIf { t >= 100 } }, screen = pressed))
        // Without word from Android, in a new window, or while changes keep coming, it takes the full time.
        assertEquals(500L, settles("old", { null }, screen = pressed))
        assertEquals(500L, settles("old", { 100L }, newWindow = true, screen = pressed))
        assertEquals(500L, settles("old", { it }, screen = pressed))
    }

    @Test fun waitsForTheRealChange() {
        // Focus moving alone doesn't end it early.
        assertEquals(500L, settles("Name", { 0L }) { "Name (focused)" })
        assertEquals(2100L, settles("old", { null }) { "old" })
        // Never settles, or stays blank.
        assertEquals(4100L, settles("old", { it }) { "frame $it" })
        assertEquals(8100L, settles("old", { null }, empty = { true }) { "" })
        assertEquals(1200L, settles(null, { null }, empty = { it < 1000 }) { t -> if (t < 1000) "" else "page" })
    }

    @Test fun onlyLaterStepsNeedTheScreen() {
        assertFalse(parse("open youtube")!!.screenMattersAfter(0))
        assertFalse(parse("open youtube and volume 30")!!.screenMattersAfter(0))
        val both = parse("open youtube and scroll down")!!
        assertTrue(both.screenMattersAfter(0))
        assertFalse(both.screenMattersAfter(1))
        assertFalse(parse("volume 30")!!.usesScreen)
        assertTrue(parse("open youtube")!!.usesScreen)
    }
}
