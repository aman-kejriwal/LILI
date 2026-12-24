package com.example.skydive.control

import android.graphics.PointF
import com.example.skydive.auth.GlideException
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

sealed interface PhoneAction {
    data class Tap(val x: Float, val y: Float) : PhoneAction
    data class Swipe(
        val fromX: Float,
        val fromY: Float,
        val toX: Float,
        val toY: Float,
        val durationMs: Long,
    ) : PhoneAction
    data class TypeText(val text: String) : PhoneAction
    data object Home : PhoneAction
    data object Back : PhoneAction
    data object AppDrawer : PhoneAction
}

enum class TouchPhase { BEGAN, MOVED, ENDED }

data class PhoneInputEvent(
    val x: Float,
    val y: Float,
    val phase: TouchPhase,
)

/**
 * Decodes Skydive/Freefall macOS-style computer.* commands into normalized Android
 * coordinates, gestures, text input, and navigation actions.
 */
class GlideCursor(val width: Int, val height: Int) {
    var x: Double? = null
        private set
    var y: Double? = null
        private set
    var dragStart: PointF? = null
        private set

    val isVerticalDrag: Boolean
        get() {
            val start = dragStart ?: return false
            val curX = x ?: return false
            val curY = y ?: return false
            return abs(curY - start.y) > abs(curX - start.x)
        }

    fun copyReset(): GlideCursor = GlideCursor(width, height)

    fun contact(command: JSONObject): List<PhoneInputEvent>? {
        val kind = command.optString("type", "")
        val invalid = GlideException("Invalid touch sequence.")

        fun point(px: Double?, py: Double?): PointF {
            if (px == null || py == null) throw invalid
            val nx = px / width.toDouble()
            val ny = py / height.toDouble()
            if (nx !in 0.0..1.0 || ny !in 0.02..0.98) throw invalid
            return PointF(nx.toFloat(), ny.toFloat())
        }

        if (dragStart == null) {
            if (kind == "computer.release") throw invalid
            val noCoords = command.isNull("to") && command.isNull("x") && command.isNull("y")
            if ((kind != "computer.drag" && kind != "computer.hold") || !noCoords) return null
            decode(command)
            val p = point(x, y)
            return listOf(PhoneInputEvent(p.x, p.y, TouchPhase.BEGAN))
        }

        return when (kind) {
            "computer.move" -> {
                val a = point(x, y)
                decode(command)
                val b = point(x, y)
                val count = min(12, max(1, ceil(hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble()) * 22.0).toInt()))
                val slowFinish = isVerticalDrag
                (1..count).map { i ->
                    val t = i.toFloat() / count.toFloat()
                    val f = if (slowFinish) t * (2f - t) else t
                    PhoneInputEvent(a.x + (b.x - a.x) * f, a.y + (b.y - a.y) * f, TouchPhase.MOVED)
                }
            }
            "computer.release" -> {
                val p = point(x, y)
                dragStart = null
                listOf(PhoneInputEvent(p.x, p.y, TouchPhase.ENDED))
            }
            "computer.wait", "computer.sleep", "computer.inspect" -> null
            else -> throw invalid
        }
    }

    fun decode(command: JSONObject): PhoneAction? {
        val invalid = GlideException("Unsupported control request.")
        if (QuickLaunch.hasModifiers(command)) throw invalid

        fun axis(key: String, container: JSONObject, previous: Double?, limit: Int): Double? {
            if (!container.has(key) || container.isNull(key)) return previous
            val raw = container.opt(key)
            var n: Double? = when (raw) {
                is Number -> raw.toDouble()
                is JSONObject -> {
                    when {
                        raw.has("absolute") && !raw.isNull("absolute") -> raw.optDouble("absolute", Double.NaN)
                        raw.has("relative") && !raw.isNull("relative") && previous != null ->
                            previous + raw.optDouble("relative", Double.NaN)
                        else -> null
                    }
                }
                else -> null
            }
            if (n == null || !n.isFinite() || n < 0.0 || n >= limit.toDouble()) throw invalid
            return n
        }

        return when (command.optString("type", "")) {
            "computer.move", "computer.click" -> {
                val a = axis("x", command, x, width)
                val b = axis("y", command, y, height)
                x = a
                y = b
                if (command.optString("type") == "computer.move") return null
                val button = command.optString("button", "left").ifEmpty { "left" }
                val count = when {
                    command.has("count") -> command.optInt("count", 1)
                    command.has("clicks") -> command.optInt("clicks", 1)
                    else -> 1
                }
                if (a == null || b == null || button != "left" || count != 1) throw invalid
                val ny = b / height.toDouble()
                if (ny !in 0.02..0.98) throw invalid
                PhoneAction.Tap((a / width.toDouble()).toFloat(), ny.toFloat())
            }
            "computer.drag", "computer.hold" -> {
                val type = command.optString("type")
                val button = when {
                    command.has("button") && !command.isNull("button") -> command.optString("button")
                    command.has("key") && !command.isNull("key") -> command.optString("key")
                    else -> null
                }
                if (button != "left" && !(button == null && type == "computer.drag")) throw invalid
                val from = command.optJSONObject("from")
                val a = if (from != null) axis("x", from, x, width) else x
                val b = if (from != null) axis("y", from, y, height) else y
                if (a == null || b == null) throw invalid
                val start = PointF(a.toFloat(), b.toFloat())
                val end = command.optJSONObject("to") ?: command
                val noEndX = !end.has("x") || end.isNull("x")
                val noEndY = !end.has("y") || end.isNull("y")
                if (noEndX && noEndY) {
                    dragStart = start
                    x = a
                    y = b
                    return null
                }
                dragStart = null
                val c = axis("x", end, a, width) ?: throw invalid
                val d = axis("y", end, b, height) ?: throw invalid
                x = c
                y = d
                swipe(start.x.toDouble(), start.y.toDouble(), c, d)
            }
            "computer.scroll" -> {
                val dx = if (command.has("dx")) command.optDouble("dx", 0.0)
                else command.optDouble("delta_x", 0.0)
                val dy = when {
                    command.has("dy") -> command.optDouble("dy", 0.0)
                    command.has("delta_y") -> command.optDouble("delta_y", 0.0)
                    command.has("y") -> command.optDouble("y", 0.0)
                    else -> 0.0
                }
                if (!dx.isFinite() || !dy.isFinite()) throw invalid
                if (abs(dx) > abs(dy)) {
                    val startX = if (dx < 0) 0.8f else 0.2f
                    PhoneAction.Swipe(startX, 0.5f, 1f - startX, 0.5f, 350L)
                } else {
                    if (dy == 0.0) throw invalid
                    val distance = when {
                        abs(dy) <= 3.0 -> 0.08f
                        abs(dy) <= 12.0 -> 0.25f
                        else -> 0.64f
                    }
                    val startY = 0.5f + (if (dy < 0) distance else -distance) / 2f
                    val dur = if (distance < 0.4f) 230L else 300L
                    PhoneAction.Swipe(0.5f, startY, 0.5f, 1f - startY, dur)
                }
            }
            "computer.hotkey" -> {
                when (command.optString("name", "").lowercase()) {
                    "spotlight" -> PhoneAction.AppDrawer
                    "home", "show_desktop" -> PhoneAction.Home
                    else -> throw invalid
                }
            }
            "computer.press" -> {
                val key = command.optString("key", "").lowercase()
                if (key == "home") return PhoneAction.Home
                if (key == "back" || key == "escape") return PhoneAction.Back
                val ch = command.optString("character", "")
                if (ch.length == 1 && isSafeText(ch)) PhoneAction.TypeText(ch) else throw invalid
            }
            "computer.text" -> {
                if (QuickLaunch.isReserved(command)) throw invalid
                val text = command.optString("text", "")
                if (text.isEmpty() || !isSafeText(text)) throw invalid
                PhoneAction.TypeText(text)
            }
            "computer.release" -> {
                val start = dragStart
                dragStart = null
                val curX = x
                val curY = y
                if (start == null || curX == null || curY == null) return null
                swipe(start.x.toDouble(), start.y.toDouble(), curX, curY)
            }
            else -> throw invalid
        }
    }

    private fun swipe(x1: Double, y1: Double, x2: Double, y2: Double): PhoneAction.Swipe {
        val minY = min(y1, y2)
        val maxY = max(y1, y2)
        if (minY < height * 0.02 || maxY > height * 0.98) {
            throw GlideException("Swipe outside app area.")
        }
        return PhoneAction.Swipe(
            fromX = (x1 / width.toDouble()).toFloat(),
            fromY = (y1 / height.toDouble()).toFloat(),
            toX = (x2 / width.toDouble()).toFloat(),
            toY = (y2 / height.toDouble()).toFloat(),
            durationMs = 350L,
        )
    }

    private fun isSafeText(text: String): Boolean {
        if (text.length > 128) return false
        return text.all { it.code in 0x20..0x7E || it == '\n' }
    }

    companion object {
        fun permitsCommand(command: JSONObject, outsideApp: Boolean): Boolean {
            if (outsideApp || requestsHome(command) || requestsBack(command)) return true
            return when (command.optString("type", "")) {
                "computer.inspect", "computer.wait", "computer.sleep" -> true
                else -> false
            }
        }

        fun requestsHome(command: JSONObject): Boolean {
            if (QuickLaunch.hasModifiers(command)) return false
            return when (command.optString("type", "")) {
                "computer.press" -> command.optString("key", "").equals("home", ignoreCase = true)
                "computer.hotkey" -> {
                    val keys = command.optJSONArray("keys")
                    if (keys != null && keys.length() != 1) return false
                    val name = command.optString("name", "").ifEmpty {
                        keys?.optString(0, "") ?: ""
                    }.lowercase()
                    name == "home" || name == "show_desktop"
                }
                else -> false
            }
        }

        fun requestsBack(command: JSONObject): Boolean {
            if (QuickLaunch.hasModifiers(command)) return false
            return command.optString("type") == "computer.press" &&
                (command.optString("key").equals("back", ignoreCase = true) ||
                    command.optString("key").equals("escape", ignoreCase = true))
        }
    }
}
