package com.example.skydive.lily

import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.Telephony
import android.util.Base64
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import com.example.skydive.control.SkydiveAccessibilityService
import kotlinx.coroutines.delay
import java.io.ByteArrayOutputStream

/** A question for the owner before Lily does something. */
class Approval(val question: String, val detail: String, val risk: Risk)

class StepResult(val text: String, val jpeg: String? = null)

/** Everything Lily can do on the phone. [ask] shows the owner an Allow card and returns the answer. */
class LilyTools(
    private val context: Context,
    /** Runs a tap while Lily's own overlay lets touches through. */
    private val aside: suspend (suspend () -> Boolean) -> Boolean = { it() },
    private val ask: suspend (Approval) -> Boolean,
) {
    private var screen: PhoneScreen? = null
    private var screenOwner: SkydiveAccessibilityService? = null
    /** Screen pixels per screenshot pixel. */
    private var shotScale = 1f
    /** The app where the last thing Lily did was open a search. Its text field may have no name to tell what it is for. */
    private var searchOpenedIn: String? = null
    private var actedMs = 0L
    private var lookIsFresh = false
    /** False while running a step whose resulting screen nobody will read. */
    private var showsScreen = true

    private val service: SkydiveAccessibilityService
        get() = SkydiveAccessibilityService.instance ?: throw StepProblem("Phone control is off. The owner must turn it on in Accessibility settings.")

    private fun screen(): PhoneScreen {
        val s = service
        if (screenOwner !== s) { screen = PhoneScreen(s); screenOwner = s }
        return screen!!
    }

    /** Waits until Lily's own panel has closed, so the owner's app is in front again. */
    suspend fun panelGone() {
        val start = System.currentTimeMillis()
        while (waited(start) < 350 && runCatching { screen().panelShows() || screen().frontPackage() == null }.getOrDefault(true)) delay(30)
    }

    fun frontApp(): String? = runCatching { screen().run { frontPackage()?.let(::appName) } }.getOrNull()

    suspend fun run(name: String, input: Map<*, *>): StepResult = run(name, input, showScreen = true)

    /** With [showScreen] off, returns as soon as the step is carried out instead of waiting for the screen it leads to. */
    suspend fun run(name: String, input: Map<*, *>, showScreen: Boolean): StepResult {
        showsScreen = showScreen
        fun text(key: String) = input[key]?.toString()?.trim().orEmpty()
        fun number(key: String) = (input[key] as? Number)?.toInt() ?: text(key).toDoubleOrNull()?.toInt()
        fun yes(key: String) = input[key] == true || text(key) == "true"
        fun needed(key: String) = text(key).ifEmpty { throw StepProblem("$name needs '$key'.") }

        if (name !in worksLocked && context.getSystemService(KeyguardManager::class.java).isKeyguardLocked) {
            throw StepProblem("The phone is locked. Ask the owner to unlock it.")
        }
        if (name !in keepsSearchOpen) searchOpenedIn = null
        if (name !in worksLocked) acting()
        return when (name) {
            "open_app" -> openApp(needed("name"))
            "open_settings" -> openSettings(needed("page"), text("app"))
            "open_link" -> openLink(needed("url"))
            "read_screen" -> StepResult(look())
            "read_page" -> readPage(text("find"))
            "press" -> press(number("item") ?: throw StepProblem("press needs 'item'."), yes("hold"))
            "type_text" -> type(input["text"]?.toString() ?: throw StepProblem("type_text needs 'text'."), number("item"), yes("enter"))
            "scroll" -> scroll(needed("direction"))
            "key" -> key(needed("name"))
            "screenshot" -> screenshot()
            "tap" -> tap(number("x") ?: throw StepProblem("tap needs 'x'."), number("y") ?: throw StepProblem("tap needs 'y'."))
            "wait" -> { delay((number("seconds") ?: 1).coerceIn(1, 15) * 1000L); StepResult(look()) }
            "volume" -> volume(needed("level"))
            "media" -> media(needed("action"))
            "flashlight" -> flashlight(yes("on"))
            "set_timer" -> timer(number("seconds") ?: throw StepProblem("set_timer needs 'seconds'."), text("label"))
            "set_alarm" -> alarm(
                number("hour") ?: throw StepProblem("set_alarm needs 'hour'."),
                number("minute") ?: 0, text("label"),
            )
            "date" -> try {
                StepResult(LilyDates.work(text("from"), number("days") ?: 0, text("weekday"), number("nth") ?: 1))
            } catch (e: IllegalArgumentException) {
                throw StepProblem(e.message ?: "Can't work that date out.")
            }
            "calculate" -> try {
                StepResult(LilySum.evaluate(needed("expression")))
            } catch (e: IllegalArgumentException) {
                throw StepProblem(e.message ?: "Can't work that out.")
            }
            else -> throw StepProblem("There is no tool called $name.")
        }
    }

    private suspend fun confirm(risk: Risk, question: String, detail: String = "") {
        if (risk != Risk.SAFE && !ask(Approval(question, detail, risk))) {
            throw StepProblem("The owner declined this. Don't try another way; say what you left undone.")
        }
        // The owner may have taken a while to answer.
        acting()
    }

    /** Notes the moment just before Lily acts, so changes from then on can be told from earlier ones. */
    private fun acting() {
        actedMs = SystemClock.uptimeMillis()
        // If something changed since the last look, that look can't show what this step does.
        lookIsFresh = SkydiveAccessibilityService.instance?.let { it.lastChangeMs <= screen().lastReadMs } == true
    }

    /**
     * Reads the screen once looks in a row match, so a page that is still loading isn't taken for the finished one.
     * With [before], also waits a little for something to differ from it. Gives up waiting on screens that never settle.
     */
    private suspend fun look(before: String? = null): String {
        val start = SystemClock.uptimeMillis()
        val settle = LilySettle(before, start)
        while (true) {
            val seen = try { screen().read() } catch (e: StepProblem) { if (SystemClock.uptimeMillis() - start > LilySettle.EMPTY_MS) throw e else null }
            if (seen != null) {
                val changed = service.lastChangeMs.takeIf { lookIsFresh && it > actedMs }
                val opened = service.lastWindowMs > actedMs
                if (settle.done(screen().lastSeen, screen().lastWasEmpty, SystemClock.uptimeMillis(), changed, opened)) return seen
            }
            delay(LOOK_AGAIN_MS)
        }
    }

    private fun waited(since: Long) = System.currentTimeMillis() - since

    /** Reports the screen a step led to, so Claude rarely needs a separate look. */
    private suspend fun after(done: String, before: String? = screen().lastSeen): StepResult {
        if (!showsScreen) return StepResult(done)
        val seen = try { look(before) } catch (e: StepProblem) { e.message }
        return StepResult("$done Screen now:\n$seen")
    }

    /** Like [after], but says so when a press seems to have done nothing, so the model doesn't report it as done. */
    private suspend fun afterPress(done: String): StepResult {
        val before = LilySettle.withoutFocus(screen().lastSeen)
        val result = after(done)
        if (LilySettle.withoutFocus(screen().lastSeen) != before) return result
        return StepResult("$done But nothing on the screen changed, so it may not have worked. Check another way before saying it is done.\n" +
            result.text.substringAfter('\n'))
    }

    private suspend fun readPage(find: String): StepResult {
        // Lets a page that is still loading finish.
        look()
        var lines = screen().wholePage()
        // Long pages arrive in pieces, well after the part on screen has settled.
        val start = System.currentTimeMillis()
        while (lines != null && waited(start) < 5000) {
            delay(500)
            val again = screen().wholePage()
            if (again?.size == lines.size) break
            lines = again
        }
        if (lines == null) throw StepProblem("There is no web page in front. Use read_screen and scroll.")
        if (find.isNotEmpty()) {
            return StepResult(LilyFind.around(lines, find, PAGE_CHARS)?.let { "Parts of the page that mention “$find”:\n$it" }
                ?: "The page doesn't mention “$find”. Try other words, or leave out find to read the start of the page.")
        }
        val all = lines.joinToString("\n")
        val links = if (PhoneScreen.PRESSABLE in all) "\nTo open something marked ${PhoneScreen.PRESSABLE}, use read_screen for its item number and press it." else ""
        return StepResult((if (all.length <= PAGE_CHARS) "The whole page:\n$all" else "The page is long. This is only the start; use find for the rest:\n${all.take(PAGE_CHARS)}") + links)
    }

    // Apps and links

    fun findApp(spoken: String): String? = findPackage(spoken)?.second

    private fun findPackage(spoken: String): Pair<String, String>? {
        val pm = context.packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .filter { it.activityInfo.packageName != context.packageName }
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }.distinct()
        fun plain(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
        val want = plain(nicknames[spoken.lowercase().trim()] ?: spoken)
        if (want.isEmpty()) return null
        return apps.firstOrNull { plain(it.second) == want }
            ?: apps.filter { want.length >= 4 && plain(it.second).startsWith(want) }.singleOrNull()
    }

    private suspend fun openApp(name: String): StepResult {
        val (pkg, label) = findPackage(name) ?: throw StepProblem("No app called '$name' is installed.")
        val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: throw StepProblem("$label can't be opened.")
        service.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        if (!showsScreen) return StepResult("Opened $label.")
        // A cold start can take a while to put its window up.
        val start = System.currentTimeMillis()
        while (screen().frontPackage() != pkg && waited(start) < 5000) delay(50)
        delay(250)
        // The app being in front is the change, so there is no other one to wait for.
        return after("Opened $label.", before = null)
    }

    private suspend fun openLink(url: String): StepResult {
        if (!LilyPolicy.canOpen(url)) throw StepProblem("Lily can only open https, geo, tel, mailto, smsto and spotify links.")
        LilyPolicy.numberProblem(url)?.let { throw StepProblem(it) }
        // ACTION_VIEW on tel: opens the dialler; it never places the call.
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url.trim()))
        // Other apps, such as WhatsApp, also answer text message links, and Android would stop to ask which one.
        if (url.trim().startsWith("smsto:", ignoreCase = true)) intent.setPackage(Telephony.Sms.getDefaultSmsPackage(context))
        val front = screen().frontPackage()
        start(intent, "No app can open that link.")
        if (showsScreen) {
            // Pages load over the internet, so they get the full time. The dialler, messages and email are ready once they are in front.
            val local = url.trim().substringBefore(':').lowercase() in setOf("tel", "smsto", "mailto")
            val start = System.currentTimeMillis()
            while (waited(start) < 1000 && !(local && screen().frontPackage().let { it != null && it != front })) delay(50)
        }
        return after("Opened the link.")
    }

    private suspend fun openSettings(page: String, app: String): StepResult {
        val intent = if (page == "app_info") {
            val (pkg, _) = findPackage(app) ?: throw StepProblem("app_info needs 'app', the name of an installed app.")
            Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null))
        } else {
            Intent(settingsPages[page] ?: throw StepProblem("There is no settings page called '$page'."))
        }
        // Clears whatever Settings page was left open, so this one shows.
        start(intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK), "This phone can't open that page directly. Open the Settings app instead.")
        val settings = intent.resolveActivity(context.packageManager)?.packageName
        val start = System.currentTimeMillis()
        while (settings != null && screen().frontPackage() != settings && waited(start) < 5000) delay(50)
        // Until the new page's window is up, Settings can still show the page it had open.
        val inFront = System.currentTimeMillis()
        while (service.lastWindowMs <= actedMs && waited(inFront) < 500) delay(50)
        if (service.lastWindowMs <= actedMs) return after("Opened the $page settings.")
        delay(250)
        return after("Opened the $page settings.", before = null)
    }

    private fun start(intent: Intent, problem: String) {
        try {
            service.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            throw StepProblem(problem)
        } catch (_: SecurityException) {
            throw StepProblem(problem)
        }
    }

    // Touch and typing

    private suspend fun press(id: Int, hold: Boolean): StepResult {
        val target = screen().target(screen().item(id).node)
        if (!hold) {
            confirm(LilyPolicy.press(target), "Press ${name(target)} in ${screen().appName(target.packageName)}?", details(target))
        }
        // Checked again: the screen may have moved on while the owner was deciding.
        val node = screen().item(id).node
        val reacts = screen().pressable(node)
        val done = if (hold) {
            (reacts ?: node).performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
        } else {
            // Chrome says yes to a press on a web page and then ignores it, so pages get a real touch.
            reacts != null && screen().isInWebPage(reacts) && touch(reacts) ||
                reacts?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true || touch(node, checked = false)
        }
        if (!done) throw StepProblem("${name(target)} didn't react.")
        // Pressing the search field itself doesn't leave the search.
        if (!node.isEditable) searchOpenedIn = target.packageName.takeIf { !hold && LilyPolicy.opensSearch(target) }
        return afterPress("${if (hold) "Held" else "Pressed"} ${name(target)}.")
    }

    /** Touches the middle of [node]. When [checked], only if a touch there would land on it and not on something over it. */
    private suspend fun touch(node: AccessibilityNodeInfo, checked: Boolean = true): Boolean {
        val box = Rect().also { node.getBoundsInScreen(it) }
        if (box.isEmpty || checked && screen().at(box.centerX(), box.centerY()) != node) return false
        return aside { service.tapAt(box.exactCenterX(), box.exactCenterY()) }
    }

    private fun name(t: Target) = when {
        t.label.isNotEmpty() -> "“${t.label.take(80)}”"
        t.viewId.isNotEmpty() -> "the unlabelled button “${t.viewId.substringAfter(":id/")}”"
        else -> "an unlabelled button"
    }

    /** The card can cover the text it is about, so it repeats it. */
    private fun filledIn() = screen().filledIn().joinToString("\n") { "“${it.take(400)}”" }

    /** Chats name the other person at the top, which is easy to miss once the card is up. */
    private fun goesTo() = screen().heading().takeIf { it.isNotEmpty() }?.let { "Check who it goes to: $it" }.orEmpty()

    private fun details(target: Target) =
        listOf(if (LilyPolicy.reachesSomeone(target)) goesTo() else "", filledIn()).filter { it.isNotEmpty() }.joinToString("\n")

    private suspend fun tap(x: Int, y: Int): StepResult {
        val px = x * shotScale
        val py = y * shotScale
        val node = screen().at(px.toInt(), py.toInt())
        val target = node?.let { screen().target(it) }
        if (target == null) {
            confirm(Risk.ALWAYS_ASK, "Tap a spot Lily can't identify in ${frontApp() ?: "this app"}?", filledIn())
        } else {
            confirm(LilyPolicy.press(target), "Tap ${name(target)} in ${screen().appName(target.packageName)}?", details(target))
            val now = screen().at(px.toInt(), py.toInt())
            if (now == null || screen().target(now) != target) throw StepProblem("The screen changed. Take a new screenshot.")
        }
        if (!aside { service.tapAt(px, py) }) throw StepProblem("The tap didn't go through.")
        return afterPress("Tapped.")
    }

    private suspend fun type(text: String, id: Int?, enter: Boolean): StepResult {
        val named = if (id != null) screen().item(id).node else screen().focusedField() ?: throw StepProblem("No text field is selected. Name one with 'item'.")
        var node = if (named.isEditable || named.isPassword) named else searchFieldBehind(named) ?: named
        if (node.isPassword) throw StepProblem("That is a password field. Ask the owner to type it.")
        if (!node.isEditable) throw StepProblem("That isn't a text field. Press it first if it opens one.")
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val set = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        val start = System.currentTimeMillis()
        while (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, set)) {
            // A search that is still sliding open swaps its field for a new one.
            if (searchOpenedIn == null || waited(start) > 2000) throw StepProblem("That field didn't accept the text.")
            delay(100)
            screen().focusedField()?.takeIf { !it.isPassword }?.let { node = it }
        }
        // Some fields take a moment to show the text, or tidy it up themselves.
        val typed = System.currentTimeMillis()
        fun shows(): Boolean {
            node.refresh()
            return text.isEmpty() || node.text?.toString().orEmpty().filterNot { it.isWhitespace() } == text.filterNot { it.isWhitespace() }
        }
        delay(if (enter) 200 else 50)
        while (!shows() && waited(typed) < 200) delay(50)
        if (!shows()) {
            return after("Typed it, but the field now shows “${node.text ?: ""}”, so check it.")
        }
        if (!enter) return after("Typed it.")
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return after("Typed it. This phone can't press Enter for you; use a button on screen.")
        val searching = searchOpenedIn != null && searchOpenedIn == node.packageName?.toString()
        searchOpenedIn = null
        confirm(if (searching) Risk.SAFE else LilyPolicy.submit(screen().field(node)), "Press Enter in ${screen().appName(node.packageName.toString())}?", listOf(goesTo(), filledIn()).filter { it.isNotEmpty() }.joinToString("\n"))
        if (!node.performAction(AccessibilityAction.ACTION_IME_ENTER.id)) return after("Typed it, but Enter didn't work; use a button on screen.")
        return after("Typed it and pressed Enter.")
    }

    /** Many apps show a search button that only becomes a text field once pressed. */
    private suspend fun searchFieldBehind(button: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val target = screen().target(button)
        if (!LilyPolicy.opensSearch(target)) return null
        if (screen().pressable(button)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) != true) return null
        val start = System.currentTimeMillis()
        while (waited(start) < 2500) {
            delay(50)
            screen().focusedField()?.let { searchOpenedIn = target.packageName; return it }
        }
        return null
    }

    private suspend fun scroll(direction: String): StepResult {
        val action = when (direction) {
            "up" -> AccessibilityAction.ACTION_SCROLL_UP
            "down" -> AccessibilityAction.ACTION_SCROLL_DOWN
            "left" -> AccessibilityAction.ACTION_SCROLL_LEFT
            "right" -> AccessibilityAction.ACTION_SCROLL_RIGHT
            else -> throw StepProblem("direction must be up, down, left or right.")
        }
        val area = screen().scrollable()
        if (area?.performAction(action.id) == true) return after("Scrolled $direction.")
        // A sideways swipe can archive or delete in some apps, so only up and down fall back to a swipe.
        if (direction == "left" || direction == "right") throw StepProblem("Nothing here scrolls $direction.")
        val (from, to) = if (direction == "down") 0.7f to 0.35f else 0.35f to 0.7f
        if (!service.dispatchSwipe(0.5f, from, 0.5f, to, 350L)) throw StepProblem("The scroll didn't go through.")
        return after("Swiped to scroll $direction.")
    }

    private suspend fun key(name: String): StepResult {
        val action = when (name) {
            "home" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME
            "back" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK
            "recents" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            else -> throw StepProblem("name must be home, back, recents, notifications or quick_settings.")
        }
        if (!service.performGlobalAction(action)) throw StepProblem("Android didn't accept that key.")
        return after("Pressed $name.")
    }

    private suspend fun screenshot(): StepResult {
        val full = service.screenshot() ?: throw StepProblem("This screen can't be captured. The app may block it; use read_screen.")
        val scale = (1500f / maxOf(full.width, full.height)).coerceAtMost(1f)
        val small = Bitmap.createScaledBitmap(full, (full.width * scale).toInt(), (full.height * scale).toInt(), true)
        shotScale = full.width.toFloat() / small.width
        val bytes = ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 75, it) }.toByteArray()
        return StepResult(
            "Screenshot, ${small.width} by ${small.height}. tap uses its pixels.",
            Base64.encodeToString(bytes, Base64.NO_WRAP),
        )
    }

    // Phone controls

    private fun volume(level: String): StepResult {
        val audio = context.getSystemService(AudioManager::class.java)
        val stream = AudioManager.STREAM_MUSIC
        val max = audio.getStreamMaxVolume(stream)
        when (level) {
            "up" -> audio.adjustStreamVolume(stream, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            "down" -> audio.adjustStreamVolume(stream, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            else -> {
                val n = level.removeSuffix("%").toIntOrNull()?.takeIf { it in 0..100 } ?: throw StepProblem("level must be 0-100, up or down.")
                audio.setStreamVolume(stream, Math.round(max * n / 100f), AudioManager.FLAG_SHOW_UI)
            }
        }
        return StepResult("Media volume is at ${audio.getStreamVolume(stream) * 100 / max}%.")
    }

    private fun media(action: String): StepResult {
        val code = when (action) {
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            else -> throw StepProblem("action must be play, pause, next or previous.")
        }
        val audio = context.getSystemService(AudioManager::class.java)
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        return StepResult("Sent $action to the music app.")
    }

    private fun flashlight(on: Boolean): StepResult {
        val cameras = context.getSystemService(CameraManager::class.java)
        val id = cameras.cameraIdList.firstOrNull {
            cameras.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: throw StepProblem("This phone has no flashlight.")
        try { cameras.setTorchMode(id, on) } catch (_: Exception) { throw StepProblem("The camera is in use, so the flashlight can't change.") }
        return StepResult("Flashlight ${if (on) "on" else "off"}.")
    }

    private suspend fun timer(seconds: Int, label: String): StepResult {
        if (seconds !in 1..86_400) throw StepProblem("A timer can be 1 second to 24 hours.")
        start(
            Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                .putExtra(AlarmClock.EXTRA_MESSAGE, label).putExtra(AlarmClock.EXTRA_SKIP_UI, true),
            "The clock app can't set timers for Lily.",
        )
        if (showsScreen) delay(500)
        return StepResult("Asked the clock app for a $seconds second timer.")
    }

    private suspend fun alarm(hour: Int, minute: Int, label: String): StepResult {
        if (hour !in 0..23 || minute !in 0..59) throw StepProblem("hour must be 0-23 and minute 0-59.")
        start(
            Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, hour).putExtra(AlarmClock.EXTRA_MINUTES, minute)
                .putExtra(AlarmClock.EXTRA_MESSAGE, label).putExtra(AlarmClock.EXTRA_SKIP_UI, true),
            "The clock app can't set alarms for Lily.",
        )
        if (showsScreen) delay(500)
        return StepResult("Asked the clock app for an alarm at %02d:%02d.".format(hour, minute))
    }

    /** A tool as described to the model. [fields] are JSON schemas. */
    class Declared(val name: String, val about: String, val required: List<String>, val fields: Map<String, Map<String, Any>>)

    companion object {
        private const val PAGE_CHARS = 9000
        private const val LOOK_AGAIN_MS = 100L

        /** Steps that neither need nor change what is on screen. */
        val worksLocked = setOf("volume", "media", "flashlight", "calculate", "date")

        private val keepsSearchOpen = setOf("press", "type_text", "read_screen", "screenshot", "wait", "calculate", "date", "read_page")

        private val settingsPages = linkedMapOf(
            "main" to android.provider.Settings.ACTION_SETTINGS,
            "about_phone" to android.provider.Settings.ACTION_DEVICE_INFO_SETTINGS,
            "dark_theme" to "android.settings.DARK_THEME_SETTINGS",
            "display" to android.provider.Settings.ACTION_DISPLAY_SETTINGS,
            "battery" to Intent.ACTION_POWER_USAGE_SUMMARY,
            "battery_saver" to android.provider.Settings.ACTION_BATTERY_SAVER_SETTINGS,
            "wifi" to android.provider.Settings.ACTION_WIFI_SETTINGS,
            "bluetooth" to android.provider.Settings.ACTION_BLUETOOTH_SETTINGS,
            "network" to android.provider.Settings.ACTION_WIRELESS_SETTINGS,
            "data_usage" to android.provider.Settings.ACTION_DATA_USAGE_SETTINGS,
            "sound" to android.provider.Settings.ACTION_SOUND_SETTINGS,
            "notifications" to "android.settings.NOTIFICATION_SETTINGS",
            "storage" to android.provider.Settings.ACTION_INTERNAL_STORAGE_SETTINGS,
            "location" to android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS,
            "date_time" to android.provider.Settings.ACTION_DATE_SETTINGS,
            "language" to android.provider.Settings.ACTION_LOCALE_SETTINGS,
            "accessibility" to android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS,
            "security" to android.provider.Settings.ACTION_SECURITY_SETTINGS,
            "apps" to android.provider.Settings.ACTION_APPLICATION_SETTINGS,
        )

        private val nicknames = mapOf(
            "browser" to "Chrome", "google chrome" to "Chrome", "whats app" to "WhatsApp", "you tube" to "YouTube", "google maps" to "Maps",
            "insta" to "Instagram", "play store" to "Google Play Store", "mail" to "Gmail", "dialer" to "Phone", "google photos" to "Photos",
        )

        private fun tool(name: String, about: String, required: List<String> = emptyList(), vararg fields: Pair<String, Map<String, Any>>) =
            Declared(name, about, required, linkedMapOf(*fields))

        private fun string(about: String) = mapOf("type" to "string", "description" to about)
        private fun integer(about: String) = mapOf("type" to "integer", "description" to about)
        private fun choice(vararg options: String) = mapOf("type" to "string", "enum" to options.toList())
        private fun bool(about: String) = mapOf("type" to "boolean", "description" to about)

        /** What the model is told it can do. Fixed order and wording, so prompt caches keep working. */
        val declared: List<Declared> by lazy {
            listOf(
                tool("open_app", "Open an installed app and return its screen.", listOf("name"), "name" to string("App name as shown on the phone")),
                tool("open_settings", "Go straight to a page of this phone's settings and return the screen. app_info shows one app's page, with Force stop, " +
                    "permissions and storage.", listOf("page"),
                    "page" to choice(*settingsPages.keys.toTypedArray(), "app_info"), "app" to string("App name, only for app_info")),
                tool("open_link", "Open a link and return the screen. Prefer a direct search or deep link to pressing through an app. " +
                    "tel: opens the dialler, smsto: and https://wa.me/ fill in a message; none of them call or send.",
                    listOf("url"), "url" to string("https, geo, google.navigation, tel, mailto, smsto or spotify link")),
                tool("read_screen", "List the text and controls on screen, each with an item number."),
                tool("read_page", "Read all the text of the web page in front, including what is further down, without scrolling. Much faster than scrolling. " +
                    "On a long page such as Wikipedia, use find.", emptyList(),
                    "find" to string("Word or short phrase; returns only the parts that mention it")),
                tool("press", "Press an item from the latest screen list and return the new screen.", listOf("item"),
                    "item" to integer("Item number"), "hold" to bool("Long-press instead")),
                tool("type_text", "Replace the text in a field and return the new screen.", listOf("text"),
                    "text" to string("Text to put in the field"), "item" to integer("Field's item number; leave out for the selected field"),
                    "enter" to bool("Press Enter afterwards. Only for searches, or when the owner asked to send or submit it")),
                tool("scroll", "Move through the content on screen and return the new screen. down shows what is further down.", listOf("direction"),
                    "direction" to choice("up", "down", "left", "right")),
                tool("key", "Press a phone button and return the new screen.", listOf("name"),
                    "name" to choice("home", "back", "recents", "notifications", "quick_settings")),
                tool("screenshot", "See the screen as a picture. Slower than read_screen; use it only when that isn't enough."),
                tool("tap", "Tap a point in the latest screenshot. Only for things read_screen doesn't list.", listOf("x", "y"),
                    "x" to integer("Pixels from the left"), "y" to integer("Pixels from the top")),
                tool("wait", "Wait for something to load, then return the screen.", listOf("seconds"), "seconds" to integer("1 to 15")),
                tool("volume", "Set the media volume.", listOf("level"), "level" to string("0-100, up or down")),
                tool("media", "Control the music or video that is playing.", listOf("action"), "action" to choice("play", "pause", "next", "previous")),
                tool("flashlight", "Turn the flashlight on or off.", listOf("on"), "on" to bool("true for on")),
                tool("set_timer", "Start a countdown timer.", listOf("seconds"), "seconds" to integer("Length in seconds"), "label" to string("Optional name")),
                tool("set_alarm", "Set an alarm.", listOf("hour"), "hour" to integer("0-23"), "minute" to integer("0-59"), "label" to string("Optional name")),
                tool("calculate", "Work out a sum exactly.", listOf("expression"), "expression" to string("Numbers with + - * / % and brackets")),
                tool("date", "Work out a date exactly: some days after a date, and then optionally the nth weekday after that.", emptyList(),
                    "from" to string("Start date as YYYY-MM-DD; leave out for today"), "days" to integer("Days to add; can be negative or 0"),
                    "weekday" to choice("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday"),
                    "nth" to integer("Which one after that day, 1 for the first")),
            )
        }

        fun describe(name: String, input: Map<*, *>): String = when (name) {
            "open_app" -> "Opening ${input["name"]}"
            "open_settings" -> "Opening settings"
            "open_link" -> "Opening a link"
            "read_screen", "screenshot" -> "Looking at the screen"
            "read_page" -> "Reading the page"
            "date" -> "Checking the calendar"
            "press", "tap" -> "Pressing a button"
            "type_text" -> "Typing"
            "scroll" -> "Scrolling"
            "wait" -> "Waiting"
            "calculate" -> "Working out a sum"
            "set_timer" -> "Setting a timer"
            "set_alarm" -> "Setting an alarm"
            else -> "Working"
        }
    }
}
