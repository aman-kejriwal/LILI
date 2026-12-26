package com.example.skydive.control

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Android AccessibilityService enabling Skydive to perform taps, swipes,
 * multi-segment drags/holds, text input, and global navigation actions
 * without requiring a VPN tunnel or pairing code.
 */
class SkydiveAccessibilityService : AccessibilityService() {

    private var activeStroke: GestureDescription.StrokeDescription? = null
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var screenWidth = 1080
    private var screenHeight = 2392

    /** When an app last changed something on screen, and last opened a window or dialog. SystemClock.uptimeMillis times. */
    @Volatile var lastChangeMs = 0L
        private set
    @Volatile var lastWindowMs = 0L
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _connected.value = true
        updateScreenBounds()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        // Lily's own strip and the status bar change all the time and say nothing about the app in front.
        if (pkg != packageName && pkg != "com.android.systemui") {
            lastChangeMs = event.eventTime
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) lastWindowMs = event.eventTime
        }
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            _foregroundPackage.value = pkg
        }
    }

    override fun onInterrupt() {
        releaseAllInput()
    }

    override fun onDestroy() {
        releaseAllInput()
        if (instance === this) instance = null
        _connected.value = false
        super.onDestroy()
    }

    private fun updateScreenBounds() {
        val dm = resources.displayMetrics
        screenWidth = dm.widthPixels
        screenHeight = dm.heightPixels
    }

    fun updateScreenSize(width: Int, height: Int) {
        if (width > 0 && height > 0) {
            screenWidth = width
            screenHeight = height
        }
    }

    suspend fun performAction(action: PhoneAction): Boolean {
        return when (action) {
            is PhoneAction.Tap -> dispatchTap(action.x, action.y)
            is PhoneAction.Swipe -> dispatchSwipe(action.fromX, action.fromY, action.toX, action.toY, action.durationMs)
            is PhoneAction.TypeText -> typeText(action.text)
            PhoneAction.Home -> performGlobalAction(GLOBAL_ACTION_HOME)
            PhoneAction.Back -> performGlobalAction(GLOBAL_ACTION_BACK)
            PhoneAction.AppDrawer -> dispatchSwipe(0.5f, 0.80f, 0.5f, 0.25f, 280L)
        }
    }

    suspend fun dispatchTap(normX: Float, normY: Float): Boolean {
        val px = (normX.coerceIn(0.005f, 0.995f) * screenWidth)
        val py = (normY.coerceIn(0.005f, 0.995f) * screenHeight)
        val path = Path().apply { moveTo(px, py) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 65L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGestureAwait(gesture)
    }

    /** Taps a point given in screen pixels. */
    suspend fun tapAt(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x.coerceAtLeast(0f), y.coerceAtLeast(0f)) }
        return dispatchGestureAwait(
            GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0L, 65L)).build(),
        )
    }

    /** The whole screen, or null if the app in front blocks it or Android is older than 11. */
    suspend fun screenshot(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return suspendCancellableCoroutine { cont ->
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(result: ScreenshotResult) {
                        val copy = result.hardwareBuffer.use { buffer ->
                            Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)
                        }
                        if (cont.isActive) cont.resume(copy)
                    }

                    override fun onFailure(errorCode: Int) {
                        if (cont.isActive) cont.resume(null)
                    }
                },
            )
        }
    }

    suspend fun dispatchSwipe(
        fromX: Float,
        fromY: Float,
        toX: Float,
        toY: Float,
        durationMs: Long,
    ): Boolean {
        val x1 = (fromX.coerceIn(0.005f, 0.995f) * screenWidth)
        val y1 = (fromY.coerceIn(0.005f, 0.995f) * screenHeight)
        val x2 = (toX.coerceIn(0.005f, 0.995f) * screenWidth)
        val y2 = (toY.coerceIn(0.005f, 0.995f) * screenHeight)
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(80L, 1200L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGestureAwait(gesture)
    }

    suspend fun dispatchTouchEvent(event: PhoneInputEvent): Boolean {
        val px = (event.x.coerceIn(0.005f, 0.995f) * screenWidth)
        val py = (event.y.coerceIn(0.005f, 0.995f) * screenHeight)
        return when (event.phase) {
            TouchPhase.BEGAN -> {
                val path = Path().apply { moveTo(px, py) }
                val stroke = GestureDescription.StrokeDescription(path, 0L, 50L, true)
                activeStroke = stroke
                lastTouchX = px
                lastTouchY = py
                dispatchGestureAwait(GestureDescription.Builder().addStroke(stroke).build())
            }
            TouchPhase.MOVED -> {
                val prev = activeStroke ?: return false
                val path = Path().apply {
                    moveTo(lastTouchX, lastTouchY)
                    lineTo(px, py)
                }
                val next = prev.continueStroke(path, 0L, 35L, true)
                activeStroke = next
                lastTouchX = px
                lastTouchY = py
                dispatchGestureAwait(GestureDescription.Builder().addStroke(next).build())
            }
            TouchPhase.ENDED -> {
                val prev = activeStroke ?: return false
                val path = Path().apply {
                    moveTo(lastTouchX, lastTouchY)
                    lineTo(px, py)
                }
                val end = prev.continueStroke(path, 0L, 35L, false)
                activeStroke = null
                dispatchGestureAwait(GestureDescription.Builder().addStroke(end).build())
            }
        }
    }

    fun releaseAllInput() {
        val prev = activeStroke ?: return
        activeStroke = null
        val path = Path().apply { moveTo(lastTouchX, lastTouchY) }
        runCatching {
            val end = prev.continueStroke(path, 0L, 10L, false)
            dispatchGesture(GestureDescription.Builder().addStroke(end).build(), null, null)
        }
    }

    private fun typeText(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: findFirstEditable(root)
            ?: return false

        val existing = focused.text?.toString() ?: ""
        val isHint = focused.isShowingHintText
        val newText = if (isHint || existing.isEmpty()) text else "$existing$text"

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, newText)
        }
        if (focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            return true
        }

        // Clipboard paste fallback for custom text editors (e.g. WebViews, Compose fields)
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        cm.setPrimaryClip(ClipData.newPlainText("Skydive", text))
        return focused.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    private fun findFirstEditable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable && node.isFocusable) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findFirstEditable(child)
            if (found != null) return found
        }
        return null
    }

    private suspend fun dispatchGestureAwait(gesture: GestureDescription): Boolean {
        return suspendCancellableCoroutine { cont ->
            val dispatched = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null,
            )
            if (!dispatched && cont.isActive) cont.resume(false)
        }
    }

    companion object {
        @Volatile
        var instance: SkydiveAccessibilityService? = null
            private set

        private val _connected = MutableStateFlow(false)
        val connected: StateFlow<Boolean> = _connected.asStateFlow()

        private val _foregroundPackage = MutableStateFlow<String?>(null)
        val foregroundPackage: StateFlow<String?> = _foregroundPackage.asStateFlow()

        fun isEnabledInSettings(context: Context): Boolean {
            val expected = ComponentName(context, SkydiveAccessibilityService::class.java).flattenToString()
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ) ?: return false
            val splitter = TextUtils.SimpleStringSplitter(':').apply { setString(enabled) }
            while (splitter.hasNext()) {
                if (splitter.next().equals(expected, ignoreCase = true)) return true
            }
            return false
        }
    }
}
