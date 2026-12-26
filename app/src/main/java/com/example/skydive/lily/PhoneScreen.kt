package com.example.skydive.lily

import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.example.skydive.control.SkydiveAccessibilityService

/** What went wrong with a step, in words Claude can act on. */
class StepProblem(message: String) : Exception(message)

/** Lists what is on screen as numbered lines, and finds those items again when Claude names a number. */
class PhoneScreen(private val service: SkydiveAccessibilityService) {
    class Item(val node: AccessibilityNodeInfo, val label: String)

    private val items = LinkedHashMap<Int, Item>()
    /** Numbers are never reused, so an old one can't point at something new. */
    private var nextId = 1

    /** What the last [read] saw, without the numbers. */
    var lastSeen = ""
        private set
    var lastWasEmpty = true
        private set
    /** When the last [read] began, as SystemClock.uptimeMillis. */
    var lastReadMs = 0L
        private set

    /** The app window in front, never Lily's own. */
    private fun root(): AccessibilityNodeInfo? {
        fun usable(n: AccessibilityNodeInfo?) = n?.takeIf { it.packageName != null && it.packageName != service.packageName }
        val windows = service.windows.filter {
            it.type == AccessibilityWindowInfo.TYPE_APPLICATION || it.type == AccessibilityWindowInfo.TYPE_SYSTEM
        }
        return windows.filter { it.isFocused || it.isActive }.firstNotNullOfOrNull { usable(it.root) }
            ?: usable(service.rootInActiveWindow)
            ?: windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.sortedByDescending { it.layer }
                .firstNotNullOfOrNull { usable(it.root) }
    }

    /** Whether Lily's own panel is still on screen. Her strip and cards are not application windows. */
    fun panelShows() = service.windows.any { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.root?.packageName == service.packageName }

    fun frontPackage(): String? = root()?.packageName?.toString()

    fun read(): String {
        val began = SystemClock.uptimeMillis()
        val root = root() ?: throw StepProblem("Can't see any app on screen. Try again after a wait, or open the app.")
        // A text field keeps its number, so a form can be filled in one go. Other items can be reused for something else.
        val fields = items.entries.filter { it.value.node.isEditable }.associate { it.value.node to it.key }
        items.clear()
        val lines = StringBuilder("App: ${appName(root.packageName.toString())}\n")
        var count = 0
        fun visit(node: AccessibilityNodeInfo, depth: Int, insidePressable: Boolean) {
            if (count >= MAX_ITEMS || lines.length > MAX_CHARS || depth > 60) return
            val pressable = node.isClickable || node.isCheckable || node.isEditable
            if (node.isVisibleToUser) {
                val label = label(node)
                // Plain text inside a button is already part of the button's line.
                if (pressable || node.isScrollable || label.isNotEmpty() && !insidePressable) {
                    if (label.isNotEmpty() || pressable) {
                        val id = fields[node]?.takeIf { node.isEditable && it !in items } ?: nextId++
                        items[id] = Item(node, label)
                        lines.append(line(id, node, label, pressable)).append('\n')
                        count++
                    }
                }
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { visit(it, depth + 1, insidePressable || pressable) }
        }
        visit(root, 0, false)
        if (count == 0) lines.append("(nothing readable here; use screenshot)\n")
        else if (webPage()?.let(::hasTextBelow) == true) {
            lines.append("(This page continues further down. Before answering from it, use read_page: something there may change the answer.)\n")
        } else if (canScrollDown()) {
            lines.append("(There is more further down; scroll to see it.)\n")
        }
        if (count >= MAX_ITEMS || lines.length > MAX_CHARS) lines.append("(more not shown; scroll to see it)\n")
        lastSeen = lines.replace(Regex("(?m)^\\[\\d+]"), "")
        lastWasEmpty = count == 0
        lastReadMs = began
        return lines.toString()
    }

    private fun line(id: Int, node: AccessibilityNodeInfo, label: String, pressable: Boolean): String {
        // Many buttons are just layouts that react to a press.
        val kind = node.className?.toString()?.substringAfterLast('.')
            ?.takeIf { k -> listOf("Button", "Switch", "CheckBox", "Tab", "SeekBar", "Spinner").any { it in k } } ?: "Button"
        val notes = buildList {
            if (node.isPassword) add("password field")
            else if (node.isEditable) add("text field")
            if (node.isCheckable) add(@Suppress("DEPRECATION") if (node.isChecked) "on" else "off")
            if (node.isSelected) add("selected")
            if (node.isFocused) add("focused")
            if (!node.isEnabled) add("disabled")
            if (node.isScrollable) add("scrolls")
        }
        val name = label.ifEmpty { "no label" + (node.viewIdResourceName?.let { ", id ${it.substringAfter(":id/")}" } ?: "") }
        val shownKind = if (pressable && !node.isEditable) "$kind " else ""
        return "[$id] $shownKind$name" + if (notes.isEmpty()) "" else " (${notes.joinToString()})"
    }

    private fun canScrollDown(): Boolean {
        val can = scrollable()?.actionList.orEmpty().map { it.id }
        val a = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id
        val sideways = listOf(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id, AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id)
        // Some lists only offer "forward", which means down unless they also move sideways.
        return a in can || AccessibilityNodeInfo.ACTION_SCROLL_FORWARD in can && can.none { it in sideways }
    }

    private fun isWebPage(n: AccessibilityNodeInfo) = n.className?.toString() == "android.webkit.WebView"

    /** The web page in front, in a browser or inside an app. */
    private fun webPage(): AccessibilityNodeInfo? {
        fun find(n: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
            if (isWebPage(n)) return n.takeIf { it.isVisibleToUser }
            if (depth > 40) return null
            for (i in 0 until n.childCount) n.getChild(i)?.let { c -> find(c, depth + 1)?.let { return it } }
            return null
        }
        return root()?.let { find(it, 0) }
    }

    fun isInWebPage(node: AccessibilityNodeInfo): Boolean {
        var n: AccessibilityNodeInfo? = node
        repeat(60) {
            if (n == null) return false
            if (isWebPage(n!!)) return true
            n = n!!.parent
        }
        return false
    }

    /** Browsers list text beyond the bottom edge as invisible and squashed flat against that edge. */
    private fun hasTextBelow(page: AccessibilityNodeInfo): Boolean {
        val edge = Rect().also { page.getBoundsInScreen(it) }.bottom
        val box = Rect()
        // The end of a page is the quickest place to find what lies below.
        fun below(n: AccessibilityNodeInfo, depth: Int): Boolean {
            if (depth > 60) return false
            for (i in n.childCount - 1 downTo 0) n.getChild(i)?.let { if (below(it, depth + 1)) return true }
            if (n.isVisibleToUser || n.text.isNullOrBlank()) return false
            n.getBoundsInScreen(box)
            return box.top >= edge - 1
        }
        return (page.childCount - 1 downTo maxOf(0, page.childCount - 3)).any { i -> page.getChild(i)?.let { below(it, 0) } == true }
    }

    /** All the text of the web page in front, including what is off screen, or null if there is no page. */
    fun wholePage(): List<String>? {
        val page = webPage() ?: return null
        val lines = mutableListOf<String>()
        val start = System.currentTimeMillis()
        fun visit(n: AccessibilityNodeInfo, depth: Int, pressable: Boolean) {
            if (depth > 80 || System.currentTimeMillis() - start > 8000) return
            if (n.isPassword) return
            val own = tidy((n.text ?: n.contentDescription)?.toString()?.trim().orEmpty(), 1500)
            val press = pressable || n.isClickable
            // Without this, a page of links reads like plain text that leads nowhere.
            val line = if (press && own.isNotEmpty()) "$own $PRESSABLE" else own
            if (line.isNotEmpty() && lines.lastOrNull() != line) lines += line
            for (i in 0 until n.childCount) n.getChild(i)?.let { visit(it, depth + 1, press) }
        }
        visit(page, 0, false)
        if (System.currentTimeMillis() - start > 8000) lines += "(the page is too long to read to the end; scroll or search in it for the rest)"
        return lines
    }

    /** Finds a numbered item again and makes sure it is still the same thing. */
    fun item(id: Int): Item {
        val item = items[id] ?: throw StepProblem("There is no item $id on the latest screen. Use read_screen for current numbers.")
        if (!item.node.refresh() || label(item.node) != item.label && !item.node.isEditable) {
            throw StepProblem("Item $id changed since the screen was read. Use read_screen, then try again.")
        }
        return item
    }

    /** The node that reacts when [node] is pressed. */
    fun pressable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var n: AccessibilityNodeInfo? = node
        repeat(8) {
            if (n?.isClickable == true) return n
            n = n?.parent
        }
        return null
    }

    fun target(node: AccessibilityNodeInfo): Target {
        val reacts = pressable(node)
        val own = label(node)
        val outer = reacts?.takeIf { it != node }?.let { label(it) }.orEmpty()
        return Target(
            label = own.ifEmpty { outer },
            outerLabel = if (own.isEmpty()) "" else outer,
            viewId = (reacts?.viewIdResourceName ?: node.viewIdResourceName).orEmpty(),
            packageName = node.packageName?.toString().orEmpty(),
            isPassword = node.isPassword,
        )
    }

    /** A text field judged by its own name and id; what surrounds it doesn't matter for Enter. */
    fun field(node: AccessibilityNodeInfo) = target(node).let { it.copy(viewId = node.viewIdResourceName ?: it.viewId) }

    /** Visits everything visible. Goes inside invisible parents too: some apps mark a parent invisible while its contents show. */
    private fun eachVisible(action: (AccessibilityNodeInfo) -> Unit) {
        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 60) return
            if (node.isVisibleToUser) action(node)
            for (i in 0 until node.childCount) node.getChild(i)?.let { visit(it, depth + 1) }
        }
        root()?.let { visit(it, 0) }
    }

    /** The smallest pressable thing at a point, or null if Android can't tell. */
    fun at(x: Int, y: Int): AccessibilityNodeInfo? {
        var best: AccessibilityNodeInfo? = null
        var bestArea = Long.MAX_VALUE
        val box = Rect()
        eachVisible { node ->
            node.getBoundsInScreen(box)
            val area = box.width().toLong() * box.height()
            if (node.isClickable && box.contains(x, y) && area <= bestArea) { best = node; bestArea = area }
        }
        return best
    }

    fun focusedField(): AccessibilityNodeInfo? =
        root()?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }

    /** What is written in the text fields on screen, such as a message about to be sent. */
    fun filledIn(): List<String> {
        val found = mutableListOf<String>()
        eachVisible { node ->
            // Some apps wrongly say their real text is only the hint, so compare the two.
            if (node.isEditable && !node.isPassword) {
                node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() && it != node.hintText?.toString()?.trim() }?.let { found += it }
            }
        }
        return found
    }

    /** The words at the top of the app, such as the name of the chat. */
    fun heading(): String {
        val whole = Rect().also { root()?.getBoundsInScreen(it) }
        val limit = whole.top + whole.height() * 15 / 100
        val found = mutableListOf<String>()
        val box = Rect()
        eachVisible { node ->
            node.getBoundsInScreen(box)
            if (node.isEditable || node.isPassword || box.centerY() > limit) return@eachVisible
            node.text?.toString()?.let { tidy(it.trim(), 80) }?.takeIf { it.isNotEmpty() }?.let { found += it }
        }
        return found.distinct().take(3).joinToString(", ")
    }

    fun scrollable(): AccessibilityNodeInfo? {
        var best: AccessibilityNodeInfo? = null
        var bestArea = 0L
        val box = Rect()
        eachVisible { node ->
            node.getBoundsInScreen(box)
            val area = box.width().toLong() * box.height()
            if (node.isScrollable && area > bestArea) { best = node; bestArea = area }
        }
        return best
    }

    private fun label(node: AccessibilityNodeInfo): String {
        if (node.isPassword) return node.hintText?.toString().orEmpty().ifEmpty { node.contentDescription?.toString().orEmpty() }
        val own = listOfNotNull(node.text, node.contentDescription, if (node.isEditable) node.hintText else null)
            .map { it.toString().trim() }.filter { it.isNotEmpty() }.distinct().joinToString(", ")
        if (own.isNotEmpty() || !node.isClickable && !node.isCheckable) return tidy(own)
        // Buttons are often an empty box around their text.
        val inside = mutableListOf<String>()
        fun gather(n: AccessibilityNodeInfo, depth: Int) {
            if (depth > 8 || inside.size >= 8) return
            for (i in 0 until n.childCount) {
                val c = n.getChild(i) ?: continue
                if (c.isClickable || c.isPassword) continue
                (c.text ?: c.contentDescription)?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { inside += it }
                gather(c, depth + 1)
            }
        }
        gather(node, 0)
        return tidy(inside.distinct().joinToString(", "))
    }

    private fun tidy(s: String, longest: Int = 300) = s.replace(Regex("\\s+"), " ").let { if (it.length > longest) it.take(longest) + "…" else it }

    fun appName(pkg: String): String = runCatching {
        service.packageManager.run { getApplicationLabel(getApplicationInfo(pkg, 0)).toString() }
    }.getOrDefault(pkg)

    companion object {
        const val PRESSABLE = "[link]"
        private const val MAX_ITEMS = 140
        private const val MAX_CHARS = 7000
    }
}
