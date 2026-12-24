package com.example.skydive.control

import android.graphics.PointF

enum class GlideControlState {
    DISCONNECTED, PAUSED, READY;

    companion object {
        fun evaluate(
            channelOpen: Boolean,
            active: Boolean,
            inputReady: Boolean,
            freshFrame: Boolean,
        ): GlideControlState {
            if (!channelOpen) return DISCONNECTED
            return if (active && inputReady && freshFrame) READY else PAUSED
        }
    }
}

/**
 * Ensures screenshots after a tap or scroll have settled before acknowledging
 * and prevents queued stale commands from executing against an outdated screen.
 */
class NavigationFeedback {
    var pendingMs: Long? = null
        private set
    private var publishedAtMs: Long = Long.MIN_VALUE
    var vertical: Boolean = false
        private set
    var tap: Boolean = false
        private set
    var target: PointF? = null
        private set

    fun began(
        liftUptimeMs: Long,
        vertical: Boolean = false,
        tap: Boolean = false,
        target: PointF? = null,
    ) {
        this.pendingMs = liftUptimeMs
        this.vertical = vertical
        this.tap = tap
        this.target = target
    }

    fun canSample(previousFrameMs: Long, frameMs: Long): Boolean {
        val pending = pendingMs ?: return true
        if (vertical || (tap && target != null)) {
            return frameMs > previousFrameMs && (frameMs - pending) >= 120L
        }
        return ready(previousFrameMs, frameMs)
    }

    fun ready(previousFrameMs: Long, frameMs: Long, switchChanged: Boolean = false): Boolean {
        val pending = pendingMs ?: return true
        if (tap && target != null && switchChanged && frameMs > previousFrameMs && (frameMs - pending) >= 120L) {
            return true
        }
        val minimum = when {
            tap -> 120L
            vertical -> 240L
            else -> 320L
        }
        return previousFrameMs > pending && frameMs > previousFrameMs && (frameMs - pending) >= minimum
    }

    fun published(atUptimeMs: Long) {
        if (pendingMs == null) return
        pendingMs = null
        vertical = false
        tap = false
        target = null
        publishedAtMs = atUptimeMs
    }

    fun accepts(arrivalUptimeMs: Long, kind: String?): Boolean {
        return when (kind) {
            "computer.inspect", "computer.sleep", "computer.wait" -> true
            else -> pendingMs == null && arrivalUptimeMs >= publishedAtMs
        }
    }

    fun reset() {
        pendingMs = null
        vertical = false
        tap = false
        target = null
        publishedAtMs = Long.MIN_VALUE
    }
}

class ScreenPacing {
    private var lastAttemptMs = Long.MIN_VALUE
    private var unchanged = 0

    fun shouldRender(stampMs: Long, urgent: Boolean): Boolean {
        val interval = when {
            urgent -> 50L
            unchanged >= 3 -> 320L
            else -> 125L
        }
        if (lastAttemptMs != Long.MIN_VALUE && (stampMs - lastAttemptMs) < interval) return false
        lastAttemptMs = stampMs
        return true
    }

    fun rendered(duplicate: Boolean) {
        unchanged = if (duplicate) minOf(3, unchanged + 1) else 0
    }
}
