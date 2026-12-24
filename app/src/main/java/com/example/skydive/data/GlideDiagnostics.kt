package com.example.skydive.data

import android.content.Context
import android.os.SystemClock
import com.example.skydive.BuildConfig
import com.example.skydive.auth.AccountUsage
import com.example.skydive.auth.GlideAccount
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * Local-only diagnostics storing timings, build numbers, and fixed action
 * categories. Never stores screenshots, audio, transcripts, typed text, or replies.
 */
data class GlideReport(
    val startedAtMs: Long = System.currentTimeMillis(),
    val build: String = BuildConfig.VERSION_CODE.toString(),
    val endReason: String? = null,
    val serviceCode: String? = null,
    val durationMs: Long = 0L,
    val sharingMs: Long = 0L,
    val connectionMs: Long? = null,
    val firstSoundMs: Long? = null,
    val frames: Int = 0,
    val frameAgeTotalMs: Long = 0L,
    val rendered: Int = 0,
    val skipped: Int = 0,
    val renderMs: Long = 0L,
    val movingFrames: Int = 0,
    val batches: Int = 0,
    val frameWaitMs: Long = 0L,
    val audioPackets: Long? = null,
    val videoPackets: Long? = null,
    val accepted: Int = 0,
    val declined: Int = 0,
    val stalls: Int = 0,
    val navigationTimeouts: Int = 0,
    val omitted: Int = 0,
    val usageChange: List<AccountUsage.Change> = emptyList(),
    val actions: List<Action> = emptyList(),
) {
    val fps: Double get() = if (sharingMs > 0L) frames * 1000.0 / sharingMs else 0.0
    val meanFrameAgeMs: Long get() = if (frames > 0) frameAgeTotalMs / frames else 0L

    data class Action(
        val atMs: Long,
        val durationMs: Long,
        val kind: String,
        val result: String,
        val scroll: String? = null,
        val notice: String? = null,
        val screenMs: Long? = null,
        val queueMs: Long? = null,
        val timedOut: Boolean = false,
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("at_ms", atMs)
            put("duration_ms", durationMs)
            put("kind", kind)
            put("result", result)
            if (scroll != null) put("scroll", scroll)
            if (notice != null) put("notice", notice)
            if (screenMs != null) put("screen_ms", screenMs)
            if (queueMs != null) put("queue_ms", queueMs)
            if (timedOut) put("timed_out", true)
        }

        companion object {
            fun fromJson(obj: JSONObject): Action = Action(
                atMs = obj.optLong("at_ms", 0L),
                durationMs = obj.optLong("duration_ms", 0L),
                kind = obj.optString("kind", "unknown"),
                result = obj.optString("result", "processed"),
                scroll = obj.optString("scroll", "").takeIf { it.isNotEmpty() },
                notice = obj.optString("notice", "").takeIf { it.isNotEmpty() },
                screenMs = if (obj.has("screen_ms")) obj.optLong("screen_ms") else null,
                queueMs = if (obj.has("queue_ms")) obj.optLong("queue_ms") else null,
                timedOut = obj.optBoolean("timed_out", false),
            )
        }
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("started_at_ms", startedAtMs)
        put("build", build)
        if (endReason != null) put("end_reason", endReason)
        if (serviceCode != null) put("service_code", serviceCode)
        put("duration_ms", durationMs)
        put("sharing_ms", sharingMs)
        if (connectionMs != null) put("connection_ms", connectionMs)
        if (firstSoundMs != null) put("first_sound_ms", firstSoundMs)
        put("frames", frames)
        put("frame_age_total_ms", frameAgeTotalMs)
        put("rendered", rendered)
        put("skipped", skipped)
        put("render_ms", renderMs)
        put("moving_frames", movingFrames)
        put("batches", batches)
        put("frame_wait_ms", frameWaitMs)
        if (audioPackets != null) put("audio_packets", audioPackets)
        if (videoPackets != null) put("video_packets", videoPackets)
        put("accepted", accepted)
        put("declined", declined)
        put("stalls", stalls)
        put("navigation_timeouts", navigationTimeouts)
        put("omitted", omitted)
        put("usage_change", JSONArray().apply { usageChange.forEach { put(it.toJson()) } })
        put("actions", JSONArray().apply { actions.forEach { put(it.toJson()) } })
    }

    companion object {
        fun fromJson(obj: JSONObject): GlideReport = GlideReport(
            startedAtMs = obj.optLong("started_at_ms", 0L),
            build = obj.optString("build", ""),
            endReason = obj.optString("end_reason", "").takeIf { it.isNotEmpty() },
            serviceCode = obj.optString("service_code", "").takeIf { it.isNotEmpty() },
            durationMs = obj.optLong("duration_ms", 0L),
            sharingMs = obj.optLong("sharing_ms", 0L),
            connectionMs = if (obj.has("connection_ms")) obj.optLong("connection_ms") else null,
            firstSoundMs = if (obj.has("first_sound_ms")) obj.optLong("first_sound_ms") else null,
            frames = obj.optInt("frames", 0),
            frameAgeTotalMs = obj.optLong("frame_age_total_ms", 0L),
            rendered = obj.optInt("rendered", 0),
            skipped = obj.optInt("skipped", 0),
            renderMs = obj.optLong("render_ms", 0L),
            movingFrames = obj.optInt("moving_frames", 0),
            batches = obj.optInt("batches", 0),
            frameWaitMs = obj.optLong("frame_wait_ms", 0L),
            audioPackets = if (obj.has("audio_packets")) obj.optLong("audio_packets") else null,
            videoPackets = if (obj.has("video_packets")) obj.optLong("video_packets") else null,
            accepted = obj.optInt("accepted", 0),
            declined = obj.optInt("declined", 0),
            stalls = obj.optInt("stalls", 0),
            navigationTimeouts = obj.optInt("navigation_timeouts", 0),
            omitted = obj.optInt("omitted", 0),
            usageChange = AccountUsage.Change.listFromJson(obj.optJSONArray("usage_change")),
            actions = buildList {
                val arr = obj.optJSONArray("actions") ?: return@buildList
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { Action.fromJson(it) }?.let(::add)
                }
            },
        )
    }
}

class GlideDiagnostics(context: Context) {
    private val dir = File(context.noBackupFilesDir, "diagnostics")
    private val latestFile = File(dir, "last-run.json")
    private val io = Executors.newSingleThreadExecutor()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var report = GlideReport()
    private var actions = mutableListOf<GlideReport.Action>()
    private var originMs = 0L
    private var sharingSinceMs: Long? = null
    private var stalled = false
    private var lastWriteMs = 0L
    private var baselineUsage: AccountUsage? = null
    private var usageJob: Job? = null

    private fun elapsed(): Long = (SystemClock.uptimeMillis() - originMs).coerceAtLeast(0L)

    fun start(atUptimeMs: Long, account: GlideAccount) {
        usageJob?.cancel()
        archiveLatest()
        originMs = atUptimeMs
        actions = mutableListOf()
        report = GlideReport(startedAtMs = System.currentTimeMillis())
        sharingSinceMs = null
        stalled = false
        lastWriteMs = SystemClock.uptimeMillis()
        persistAsync(snapshot())
        usageJob = scope.launch {
            baselineUsage = account.usage()
        }
    }

    fun connected() {
        report = report.copy(connectionMs = elapsed())
    }

    fun firstSound() {
        if (report.firstSoundMs == null) {
            report = report.copy(firstSoundMs = elapsed())
        }
    }

    fun sharing(on: Boolean) {
        if (on) {
            sharingSinceMs = elapsed()
        } else {
            val start = sharingSinceMs
            if (start != null) {
                report = report.copy(sharingMs = report.sharingMs + (elapsed() - start))
                sharingSinceMs = null
                persistAsync(snapshot())
            }
        }
    }

    fun tick(unavailable: Boolean) {
        if (unavailable && !stalled && sharingSinceMs != null) {
            report = report.copy(stalls = report.stalls + 1)
        }
        stalled = unavailable
        val now = SystemClock.uptimeMillis()
        if (now - lastWriteMs >= 5000L) {
            lastWriteMs = now
            persistAsync(snapshot())
        }
    }

    fun media(audioPackets: Long, videoPackets: Long) {
        report = report.copy(audioPackets = audioPackets, videoPackets = videoPackets)
    }

    fun batch() {
        report = report.copy(batches = report.batches + 1)
    }

    fun frameWait(sinceMs: Long) {
        report = report.copy(frameWaitMs = report.frameWaitMs + (SystemClock.uptimeMillis() - sinceMs).coerceAtLeast(0L))
    }

    fun render(sinceMs: Long, skipped: Boolean, moving: Boolean = false) {
        val dt = (SystemClock.uptimeMillis() - sinceMs).coerceAtLeast(0L)
        report = report.copy(
            rendered = report.rendered + 1,
            renderMs = report.renderMs + dt,
            skipped = report.skipped + if (skipped && !moving) 1 else 0,
            movingFrames = report.movingFrames + if (moving) 1 else 0,
        )
    }

    fun frame(ageMs: Long) {
        report = report.copy(
            frames = report.frames + 1,
            frameAgeTotalMs = report.frameAgeTotalMs + ageMs.coerceAtLeast(0L),
        )
    }

    fun navigationTimeout() {
        markLastAccepted(screenMs = null, timedOut = true)
        report = report.copy(navigationTimeouts = report.navigationTimeouts + 1)
    }

    fun screenUpdatedAfterInput(delayMs: Long) {
        markLastAccepted(screenMs = delayMs.coerceAtLeast(0L), timedOut = false)
    }

    private fun markLastAccepted(screenMs: Long?, timedOut: Boolean) {
        val idx = actions.indexOfLast { it.result == "accepted" }
        if (idx >= 0) {
            actions[idx] = actions[idx].copy(screenMs = screenMs, timedOut = timedOut)
        }
    }

    fun serviceError(event: JSONObject): String {
        val detail = event.optJSONObject("error")
        val candidate = serviceCode(
            detail?.optString("code"),
            event.optString("code"),
            detail?.optString("type"),
            event.optString("error"),
        )
        report = report.copy(serviceCode = candidate)
        val retrySeconds = detail?.optLong("retry_after_seconds", 0L)?.takeIf { it > 0 }
            ?: event.optLong("retry_after_seconds", 0L)
        return serviceMessage(candidate, report.batches > 0, retrySeconds)
    }

    @Synchronized
    fun record(
        kind: String,
        result: String,
        sinceMs: Long,
        arrivalMs: Long? = null,
        scroll: String? = null,
        notice: String? = null,
    ) {
        val at = (sinceMs - originMs).coerceAtLeast(0L)
        val dur = (elapsed() - at).coerceAtLeast(0L)
        val queueMs = arrivalMs?.let { (sinceMs - it).coerceAtLeast(0L) }
        report = when (result) {
            "accepted" -> report.copy(accepted = report.accepted + 1)
            "processed", "ended" -> report
            else -> report.copy(declined = report.declined + 1)
        }
        if (actions.size >= 512) {
            actions.removeAt(0)
            report = report.copy(omitted = report.omitted + 1)
        }
        actions.add(
            GlideReport.Action(
                atMs = at,
                durationMs = dur,
                kind = kind,
                result = result,
                scroll = scroll,
                notice = notice,
                queueMs = queueMs,
            )
        )
    }

    fun finish(endReason: String, account: GlideAccount) {
        val dur = elapsed()
        val extraSharing = sharingSinceMs?.let { (dur - it).coerceAtLeast(0L) } ?: 0L
        sharingSinceMs = null
        report = report.copy(
            endReason = endReason,
            durationMs = dur,
            sharingMs = report.sharingMs + extraSharing,
        )
        val snap = snapshot()
        persistAsync(snap)
        val baseline = baselineUsage
        if (baseline != null && !isRateLimit(snap.serviceCode)) {
            usageJob?.cancel()
            usageJob = scope.launch {
                delay(2000L)
                val after = account.usage() ?: return@launch
                report = report.copy(usageChange = after.changesSince(baseline))
                persistAsync(snapshot())
            }
        }
    }

    @Synchronized
    private fun snapshot(): GlideReport = report.copy(actions = actions.toList())

    fun history(): List<GlideReport> {
        val list = mutableListOf<GlideReport>()
        if (latestFile.exists()) {
            runCatching { GlideReport.fromJson(JSONObject(latestFile.readText())) }.getOrNull()?.let(list::add)
        }
        val archives = dir.listFiles { f -> f.name.startsWith("session-") && f.extension == "json" }
            ?.sortedByDescending { it.name }
            .orEmpty()
        for (file in archives) {
            if (list.size >= 20) break
            runCatching { GlideReport.fromJson(JSONObject(file.readText())) }.getOrNull()?.let(list::add)
        }
        return list
    }

    fun deleteAll() {
        usageJob?.cancel()
        io.execute {
            runCatching {
                dir.listFiles()?.forEach { it.delete() }
            }
        }
    }

    private fun archiveLatest() {
        io.execute {
            if (!latestFile.exists()) return@execute
            runCatching {
                dir.mkdirs()
                val archives = dir.listFiles { f -> f.name.startsWith("session-") && f.extension == "json" }
                    ?.sortedByDescending { it.name }
                    .orEmpty()
                val lastNum = archives.firstOrNull()?.nameWithoutExtension?.removePrefix("session-")?.toLongOrNull() ?: 0L
                val target = File(dir, "session-${(lastNum + 1).toString().padStart(12, '0')}.json")
                latestFile.copyTo(target, overwrite = true)
                archives.drop(19).forEach { it.delete() }
            }
        }
    }

    private fun persistAsync(snapshot: GlideReport) {
        io.execute {
            runCatching {
                dir.mkdirs()
                val tmp = File(dir, "last-run.json.tmp")
                tmp.writeText(snapshot.toJson().toString())
                if (!tmp.renameTo(latestFile)) {
                    tmp.copyTo(latestFile, overwrite = true)
                    tmp.delete()
                }
            }
        }
    }
}
