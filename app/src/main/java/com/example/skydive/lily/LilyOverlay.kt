package com.example.skydive.lily

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.example.skydive.control.SkydiveAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Lily's strip and Allow cards, drawn over whichever app is open. */
class LilyOverlay(private val agent: LilyAgent) {
    private val main = Handler(Looper.getMainLooper())
    private var shown: View? = null
    private var owner: SkydiveAccessibilityService? = null
    private var showing: Any? = null

    private val hide = Runnable { clear() }

    fun show(state: LilyState) {
        val working = state.phase == LilyState.Phase.WORKING
        val approval = state.approval
        val ending = state.reply.ifEmpty { state.problem }
        val want: Any? = when {
            approval != null -> approval
            working -> "step:${state.step}"
            agent.panelOpen || state.phase != LilyState.Phase.IDLE || ending.isEmpty() -> null
            else -> "end:${state.heard}:$ending"
        }
        if (want == showing) return
        main.removeCallbacks(hide)
        clear()
        showing = want
        val service = SkydiveAccessibilityService.instance ?: return
        when {
            want == null -> Unit
            approval != null -> put(service, card(service, approval), Gravity.BOTTOM)
            working -> put(service, strip(service, state.step, "Stop") { agent.stop() }, Gravity.TOP)
            else -> {
                put(service, strip(service, ending, "Talk") {
                    service.startActivity(Intent(service, LilyActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }, Gravity.TOP)
                main.postDelayed(hide, 5000L + ending.length * 40L)
            }
        }
    }

    private fun clear() {
        val view = shown ?: return
        shown = null
        // Fails only if the service has gone, which removes its windows anyway.
        runCatching { owner?.getSystemService(WindowManager::class.java)?.removeView(view) }
        owner = null
    }

    /** Lets touches through to the app underneath while [tap] runs, so Lily can't press her own Stop button. */
    suspend fun aside(tap: suspend () -> Boolean): Boolean {
        suspend fun touchable(on: Boolean) = withContext(Dispatchers.Main.immediate) {
            val view = shown ?: return@withContext
            val params = view.layoutParams as? WindowManager.LayoutParams ?: return@withContext
            val flag = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            params.flags = if (on) params.flags and flag.inv() else params.flags or flag
            runCatching { owner?.getSystemService(WindowManager::class.java)?.updateViewLayout(view, params) }
        }
        try {
            touchable(false)
            // The change, or a card that was just answered, takes a moment to leave the screen.
            delay(120)
            return tap()
        } finally {
            withContext(NonCancellable) { touchable(true) }
        }
    }

    private fun put(service: SkydiveAccessibilityService, view: View, edge: Int) {
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            // The app underneath keeps the keyboard and stays the active window.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = edge }
        runCatching { service.getSystemService(WindowManager::class.java).addView(view, params) }
            .onSuccess { shown = view; owner = service }
    }

    private fun strip(c: Context, text: String, action: String, onAction: () -> Unit): View = box(c).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(label(c, text, 15f).apply { maxLines = 6 }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(button(c, action, BLUE, onAction))
    }.let { framed(c, it) }

    private fun card(c: Context, a: Approval): View = box(c).apply {
        orientation = LinearLayout.VERTICAL
        addView(label(c, a.question, 18f).apply { typeface = Typeface.DEFAULT_BOLD })
        if (a.detail.isNotEmpty()) addView(label(c, a.detail, 14f).apply { maxLines = 8; setPadding(0, dp(c, 6), 0, 0) })
        val always = a.risk == Risk.ALWAYS_ASK
        addView(button(c, "Allow", if (always) RED else BLUE) { agent.decide(a, allow = true) })
        if (!always) addView(button(c, "Allow for this whole task", BLUE) { agent.decide(a, allow = true, restOfTask = true) })
        addView(button(c, "Don't allow", INK) { agent.decide(a, allow = false) })
    }.let { framed(c, it) }

    private fun framed(c: Context, inner: View): View = LinearLayout(c).apply {
        val gap = dp(c, 12)
        setPadding(gap, gap, gap, gap)
        addView(inner, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    private fun box(c: Context) = LinearLayout(c).apply {
        setPadding(dp(c, 18), dp(c, 12), dp(c, 12), dp(c, 12))
        background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(c, 22).toFloat(); setStroke(dp(c, 1), LINE) }
    }

    private fun label(c: Context, text: String, size: Float) = TextView(c).apply {
        this.text = text
        setTextColor(INK)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
    }

    private fun button(c: Context, text: String, color: Int, onClick: () -> Unit) = label(c, text, 16f).apply {
        setTextColor(color)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        minHeight = dp(c, 48)
        minWidth = dp(c, 64)
        defaultFocusHighlightEnabled = false
        setOnClickListener { onClick() }
    }

    private fun dp(c: Context, n: Int) = (n * c.resources.displayMetrics.density).toInt()

    private companion object {
        val INK = Color.rgb(0x17, 0x29, 0x42)
        val BLUE = Color.rgb(0x24, 0x59, 0xE0)
        val RED = Color.rgb(0xC6, 0x28, 0x28)
        val LINE = Color.rgb(0xD6, 0xE2, 0xF2)
    }
}
