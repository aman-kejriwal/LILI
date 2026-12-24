package com.example.skydive.control

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PointF
import android.graphics.Rect
import org.webrtc.JavaI420Buffer
import kotlin.math.abs
import kotlin.math.max

data class PreparedFrame(
    val i420: JavaI420Buffer,
    val duplicate: Boolean,
    val moving: Boolean = false,
    val settleLimitReached: Boolean = false,
    val switchChanged: Boolean = false,
)

/**
 * Resizes captured screen bitmaps to the target WebRTC dimensions (720 x even height),
 * suppresses duplicate idle frames (ignoring the top status-bar strip), detects scroll
 * motion settling, and converts ARGB frames to WebRTC I420 buffers.
 */
class ScreenFrameProcessor(
    val width: Int,
    val height: Int,
) {
    private val scaledBitmap: Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(scaledBitmap)
    private val dstRect = Rect(0, 0, width, height)
    private var pixels = IntArray(width * height)
    private var previousPixels: IntArray? = null
    private var previousTimeMs = Long.MIN_VALUE

    @Synchronized
    fun prepare(
        source: Bitmap,
        timeMs: Long,
        compareWithMs: Long?,
        scrollEndedMs: Long? = null,
        tapTarget: PointF? = null,
        referenceMs: Long? = null,
    ): PreparedFrame {
        canvas.drawBitmap(source, null, dstRect, null)
        scaledBitmap.getPixels(pixels, 0, width, 0, 0, width, height)

        val prev = previousPixels
        if (scrollEndedMs != null && (timeMs - scrollEndedMs) < 2000L) {
            val spacing = 120L
            if (previousTimeMs > scrollEndedMs && (timeMs - previousTimeMs) < spacing) {
                return PreparedFrame(toI420(pixels), duplicate = false, moving = true)
            }
            var moving = true
            if (previousTimeMs > scrollEndedMs && prev != null) {
                var changed = 0
                var samples = 0
                var firstChanged = height
                var lastChanged = -1
                val inset = height / 6
                val yStep = max(1, height / 160)
                val xStep = max(1, width / 96)
                var y = inset
                while (y < height - inset / 2) {
                    val before = changed
                    var x = width / 32
                    while (x < width - width / 32) {
                        val idx = y * width + x
                        val a = pixels[idx]
                        val b = prev[idx]
                        val dr = abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF))
                        val dg = abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF))
                        val db = abs((a and 0xFF) - (b and 0xFF))
                        if (dr > 24 || dg > 24 || db > 24) changed++
                        samples++
                        x += xStep
                    }
                    if (changed - before >= 2) {
                        firstChanged = minOf(firstChanged, y)
                        lastChanged = y
                    }
                    y += yStep
                }
                val localized = (timeMs - scrollEndedMs) >= 400L &&
                    (lastChanged - firstChanged) < height / 9 &&
                    changed * 100 <= samples * 4
                moving = changed * 100 > samples && !localized
            }
            savePrevious()
            previousTimeMs = timeMs
            return PreparedFrame(toI420(pixels), duplicate = false, moving = moving)
        }

        if (compareWithMs != null && compareWithMs == previousTimeMs && prev != null) {
            // Skip top status-bar clock/notification icons for duplicate comparison only.
            val startIdx = (height / 20) * width
            var same = true
            var i = startIdx
            while (i < pixels.size) {
                if (pixels[i] != prev[i]) {
                    same = false
                    break
                }
                i += 2
            }
            if (same) {
                return PreparedFrame(toI420(pixels), duplicate = true)
            }
        }

        val switchChanged = if (tapTarget != null && referenceMs == previousTimeMs && prev != null) {
            changedSwitch(tapTarget, pixels, prev)
        } else false

        savePrevious()
        previousTimeMs = timeMs
        return PreparedFrame(
            i420 = toI420(pixels),
            duplicate = false,
            settleLimitReached = scrollEndedMs != null,
            switchChanged = switchChanged,
        )
    }

    private fun changedSwitch(point: PointF, cur: IntArray, old: IntArray): Boolean {
        if (point.x <= 0.7f) return false
        val cx = (point.x * width).toInt()
        val cy = (point.y * height).toInt()
        val step = max(1, width / 160)
        var gained = 0
        var lost = 0
        var outside = 0
        var samples = 0
        var y = height / 12
        while (y < height - height / 12) {
            var x = 0
            while (x < width) {
                val idx = y * width + x
                val a = old[idx]
                val b = cur[idx]
                if (abs(x - cx) < width / 8 && abs(y - cy) < width / 18) {
                    val ag = (a shr 8) and 0xFF
                    val ar = (a shr 16) and 0xFF
                    val ab = a and 0xFF
                    val bg = (b shr 8) and 0xFF
                    val br = (b shr 16) and 0xFF
                    val bb = b and 0xFF
                    val aActive = (ag > 120 && ag > ar + 40 && ag > ab + 30) || (ab > 150 && ab > ar + 40)
                    val bActive = (bg > 120 && bg > br + 40 && bg > bb + 30) || (bb > 150 && bb > br + 40)
                    if (aActive && !bActive) lost++
                    if (!aActive && bActive) gained++
                    samples++
                } else if (a != b) {
                    outside++
                    if (outside > 24) return false
                }
                x += step
            }
            y += step
        }
        return samples > 0 && abs(gained - lost) * 10 > samples
    }

    private fun savePrevious() {
        val target = previousPixels ?: IntArray(pixels.size).also { previousPixels = it }
        System.arraycopy(pixels, 0, target, 0, pixels.size)
    }

    private fun toI420(argb: IntArray): JavaI420Buffer {
        val buffer = JavaI420Buffer.allocate(width, height)
        val yBuf = buffer.dataY
        val uBuf = buffer.dataU
        val vBuf = buffer.dataV
        val yStride = buffer.strideY
        val uStride = buffer.strideU
        val vStride = buffer.strideV

        val w = width
        val h = height
        var y = 0
        while (y < h) {
            val rowOffset = y * w
            val yRow = y * yStride
            val uvRow = (y shr 1) * uStride
            val vRow = (y shr 1) * vStride
            var x = 0
            while (x < w) {
                val p = argb[rowOffset + x]
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                val yy = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                yBuf.put(yRow + x, yy.coerceIn(0, 255).toByte())
                if ((y and 1) == 0 && (x and 1) == 0) {
                    val u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                    val v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                    val uvCol = x shr 1
                    uBuf.put(uvRow + uvCol, u.coerceIn(0, 255).toByte())
                    vBuf.put(vRow + uvCol, v.coerceIn(0, 255).toByte())
                }
                x++
            }
            y++
        }
        return buffer
    }

    @Synchronized
    fun release() {
        scaledBitmap.recycle()
        previousPixels = null
    }
}
