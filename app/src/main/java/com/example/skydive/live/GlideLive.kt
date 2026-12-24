package com.example.skydive.live

import android.content.Context
import android.graphics.PointF
import android.os.SystemClock
import com.example.skydive.auth.GlideAccount
import com.example.skydive.auth.GlideException
import com.example.skydive.control.CapturedScreenFrame
import com.example.skydive.control.GlideControlState
import com.example.skydive.control.GlideCursor
import com.example.skydive.control.NavigationFeedback
import com.example.skydive.control.PhoneAction
import com.example.skydive.control.QuickLaunch
import com.example.skydive.control.ScreenCaptureService
import com.example.skydive.control.ScreenFrameProcessor
import com.example.skydive.control.ScreenPacing
import com.example.skydive.control.SkydiveAccessibilityService
import com.example.skydive.control.TouchPhase
import com.example.skydive.data.GlideDiagnostics
import com.example.skydive.data.ReplyInbox
import com.example.skydive.data.SkydivePreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpParameters
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoFrame
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class LiveUiState(
    val offerGemini: Boolean = false,
    val active: Boolean = false,
    val connected: Boolean = false,
    val paused: Boolean = false,
    val audioReady: Boolean = false,
    val quietInput: Boolean = false,
    val message: String = "",
    val note: SessionNote? = null,
    val issue: ControlIssue? = null,
    val inputs: Int = 0,
    val failedInputs: Int = 0,
) {
    val streaming: Boolean get() = connected && !paused
}

private data class IncomingEvent(val text: String, val arrivalMs: Long)
private data class IncomingFeedback(val feedback: FastFeedback, val arrivalMs: Long)

class GlideLive(
    private val context: Context,
    private val account: GlideAccount,
    private val prefs: SkydivePreferences,
    private val inbox: ReplyInbox,
    val diagnostics: GlideDiagnostics,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(LiveUiState())
    val state: StateFlow<LiveUiState> = _state.asStateFlow()

    private var eglBase: EglBase? = null
    private var factory: PeerConnectionFactory? = null
    private var peer: PeerConnection? = null
    private var channel: DataChannel? = null
    private var audioSource: AudioSource? = null
    private var audioTrack: AudioTrack? = null
    private var videoSource: VideoSource? = null
    private var videoTrack: VideoTrack? = null
    private var processor: ScreenFrameProcessor? = null

    private var runJob: Job? = null
    private var pumpJob: Job? = null
    private var feedbackJob: Job? = null
    private var audioMonitorJob: Job? = null
    private var noteExpiryJob: Job? = null
    private var contactTimeoutJob: Job? = null

    private val frameSignal = Channel<Unit>(Channel.CONFLATED)
    private var eventChannel = Channel<IncomingEvent>(128)
    private var feedbackChannel = Channel<IncomingFeedback>(256)

    private val receipts = ConcurrentHashMap<String, JSONObject>()
    private val failedLaunches = mutableSetOf<QuickLaunch>()
    private val feedback = NavigationFeedback()

    @Volatile private var originMs = 0L
    @Volatile private var frameTimeMs = 0L
    @Volatile private var lastActionMs = 0L
    @Volatile private var shareAfterMs = Long.MAX_VALUE
    @Volatile private var acceptingNotesSinceMs = Long.MAX_VALUE
    @Volatile private var checking = false
    @Volatile private var touching = false
    @Volatile private var scrollInFlight = false
    @Volatile private var leftApp = false
    @Volatile private var generation = UUID.randomUUID()
    @Volatile private var transition = UUID.randomUUID()
    @Volatile private var targetWidth = 720
    @Volatile private var targetHeight = 1594

    private var cursor = GlideCursor(720, 1594)
    private var lastHelp: Pair<String, Long>? = null
    private var lastServerReplyAtMs = -100_000L
    private var contactStartMs = 0L
    private var lastMovementMs = 0L
    private var endReason = "connectionFailed"

    private val frameWaitNotify = AtomicLong(0L)

    init {
        ScreenCaptureService.onFrameAvailable = {
            frameSignal.trySend(Unit)
        }
        ScreenCaptureService.onProjectionStopped = {
            scope.launch {
                if (_state.value.active) {
                    stop("Screen sharing stopped.", "phoneDisconnected")
                }
            }
        }
        ScreenCaptureService.onControlAction = { action ->
            scope.launch {
                when (action) {
                    ScreenCaptureService.ACTION_PAUSE -> pause()
                    ScreenCaptureService.ACTION_RESUME -> resume()
                    ScreenCaptureService.ACTION_STOP -> stop("Session ended.", "stopped")
                }
            }
        }
    }

    fun setBackgrounded(isBackgrounded: Boolean) {
        if (!_state.value.active || leftApp == isBackgrounded) return
        cancelContact()
        leftApp = isBackgrounded
        if (!_state.value.connected) return
        transition = UUID.randomUUID()
        frameTimeMs = 0L
        cursor = cursor.copyReset()
        if (_state.value.streaming) {
            shareAfterMs = SystemClock.uptimeMillis() + 250L
        }
        frameSignal.trySend(Unit)
    }

    fun start(screenWidth: Int, screenHeight: Int) {
        if (_state.value.active) return
        val w = screenWidth.coerceAtLeast(360)
        val h = screenHeight.coerceAtLeast(640)
        targetWidth = 720
        targetHeight = (2 * Math.round(360.0 * h.toDouble() / w.toDouble()).toInt()).coerceAtLeast(640)
        cursor = GlideCursor(targetWidth, targetHeight)

        originMs = SystemClock.uptimeMillis()
        frameTimeMs = 0L
        lastActionMs = 0L
        shareAfterMs = Long.MAX_VALUE
        acceptingNotesSinceMs = Long.MAX_VALUE
        checking = false
        touching = false
        scrollInFlight = false
        leftApp = false
        endReason = "connectionFailed"
        receipts.clear()
        failedLaunches.clear()
        feedback.reset()
        lastHelp = null
        lastServerReplyAtMs = -100_000L
        generation = UUID.randomUUID()
        transition = UUID.randomUUID()
        eventChannel = Channel(128)
        feedbackChannel = Channel(256)

        _state.value = LiveUiState(active = true, message = "Connecting…")
        diagnostics.start(originMs, account)

        val currentGen = generation
        runJob = scope.launch {
            try {
                connect(currentGen)
            } catch (_: CancellationException) {
                if (generation == currentGen) stop("Session ended.", "stopped")
            } catch (e: Exception) {
                if (generation == currentGen) {
                    stop(e.message ?: "Connection failed.", endReason)
                }
            }
        }
    }

    fun pause() {
        val st = _state.value
        if (!st.streaming) return
        transition = UUID.randomUUID()
        cancelContact()
        shareAfterMs = Long.MAX_VALUE
        frameTimeMs = 0L
        audioMonitorJob?.cancel()
        audioMonitorJob = null
        audioTrack?.setEnabled(false)
        diagnostics.sharing(false)
        clearNotes()
        _state.update {
            it.copy(
                paused = true,
                audioReady = false,
                quietInput = false,
                issue = null,
                message = "Your screen and microphone are off.",
            )
        }
        ScreenCaptureService.instance?.updateNotification("Paused · screen and mic off", paused = true)
    }

    fun resume() {
        val st = _state.value
        if (!st.connected || !st.paused) return
        transition = UUID.randomUUID()
        shareAfterMs = SystemClock.uptimeMillis()
        frameTimeMs = 0L
        audioTrack?.setEnabled(true)
        acceptingNotesSinceMs = SystemClock.uptimeMillis()
        diagnostics.sharing(true)
        _state.update {
            it.copy(
                paused = false,
                issue = null,
                audioReady = false,
                quietInput = false,
                message = "Starting the microphone…",
            )
        }
        ScreenCaptureService.instance?.updateNotification("Sharing screen and microphone", paused = false)
        monitorAudio()
        frameSignal.trySend(Unit)
    }

    fun stop(reason: String = "Session ended.", end: String = "stopped") {
        if (!_state.value.active) return
        cancelContact()
        clearNotes()
        diagnostics.finish(end, account)

        generation = UUID.randomUUID()
        transition = UUID.randomUUID()
        runJob?.cancel(); runJob = null
        pumpJob?.cancel(); pumpJob = null
        feedbackJob?.cancel(); feedbackJob = null
        audioMonitorJob?.cancel(); audioMonitorJob = null

        eventChannel.close()
        feedbackChannel.close()

        runCatching { channel?.close() }
        channel = null
        runCatching { peer?.close() }
        peer = null
        runCatching { audioTrack?.dispose() }
        audioTrack = null
        runCatching { audioSource?.dispose() }
        audioSource = null
        runCatching { videoTrack?.dispose() }
        videoTrack = null
        runCatching { videoSource?.dispose() }
        videoSource = null
        runCatching { factory?.dispose() }
        factory = null
        runCatching { eglBase?.release() }
        eglBase = null
        runCatching { processor?.release() }
        processor = null

        ScreenCaptureService.stop(context)

        val message = if (end == "stopped" || end == "hangup") "" else reason
        _state.value = LiveUiState(message = message, offerGemini = shouldOfferGemini(end))
    }

    private suspend fun connect(currentGen: UUID) {
        ensureWebRtcInitialized(context)

        // Wait briefly for MediaProjection to emit capturing=true
        var waited = 0
        while (!ScreenCaptureService.capturing.value && waited < 40) {
            delay(100L)
            waited++
        }
        if (!ScreenCaptureService.capturing.value) {
            throw GlideException("Screen capture did not start. Try again.")
        }

        val egl = EglBase.create()
        eglBase = egl
        val encoderFactory = DefaultVideoEncoderFactory(egl.eglBaseContext, true, true)
        val decoderFactory = DefaultVideoDecoderFactory(egl.eglBaseContext)
        val adm = JavaAudioDeviceModule.builder(context)
            .setUseHardwareAcousticEchoCanceler(true)
            .setUseHardwareNoiseSuppressor(true)
            .createAudioDeviceModule()

        val pcFactory = PeerConnectionFactory.builder()
            .setAudioDeviceModule(adm)
            .setVideoEncoderFactory(encoderFactory)
            .setVideoDecoderFactory(decoderFactory)
            .createPeerConnectionFactory()
        adm.release()
        factory = pcFactory

        val rtcConfig = PeerConnection.RTCConfiguration(emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        }

        val pc = pcFactory.createPeerConnection(
            rtcConfig,
            object : PeerConnection.Observer {
                override fun onSignalingChange(s: PeerConnection.SignalingState?) {}
                override fun onIceConnectionChange(s: PeerConnection.IceConnectionState?) {}
                override fun onIceConnectionReceivingChange(b: Boolean) {}
                override fun onIceGatheringChange(s: PeerConnection.IceGatheringState?) {}
                override fun onIceCandidate(c: IceCandidate?) {}
                override fun onIceCandidatesRemoved(c: Array<out IceCandidate>?) {}
                override fun onAddStream(s: MediaStream?) {}
                override fun onRemoveStream(s: MediaStream?) {}
                override fun onDataChannel(dc: DataChannel?) {}
                override fun onRenegotiationNeeded() {}
                override fun onAddTrack(r: RtpReceiver?, s: Array<out MediaStream>?) {}
                override fun onTrack(t: RtpTransceiver?) {}
            },
        ) ?: throw GlideException("WebRTC could not start.")
        peer = pc

        val aSource = pcFactory.createAudioSource(MediaConstraints())
        val mic = pcFactory.createAudioTrack("mic", aSource).apply { setEnabled(false) }
        audioSource = aSource
        audioTrack = mic

        val vSource = pcFactory.createVideoSource(true)
        val screen = pcFactory.createVideoTrack("screen", vSource)
        videoSource = vSource
        videoTrack = screen

        pc.addTrack(mic, listOf("glide"))
        val sendInit = RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY)
        val screenTransceiver = pc.addTransceiver(screen, sendInit)
            ?: throw GlideException("Screen track unavailable.")

        val dcInit = DataChannel.Init().apply {
            negotiated = true
            id = 0
            ordered = true
        }
        val dc = pc.createDataChannel("", dcInit) ?: throw GlideException("No command channel.")
        channel = dc
        dc.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {}
            override fun onStateChange() {
                if (dc.state() == DataChannel.State.CLOSED) {
                    eventChannel.close()
                    feedbackChannel.close()
                }
            }
            override fun onMessage(buffer: DataChannel.Buffer) {
                val arrival = SystemClock.uptimeMillis()
                val bytes = ByteArray(buffer.data.remaining())
                buffer.data.get(bytes)
                val text = bytes.decodeToString()
                val fast = ReplyPipeline.extractFastFeedback(text)
                if (fast != null) {
                    if (fast is FastFeedback.Ignore) return
                    val sent = feedbackChannel.trySend(IncomingFeedback(fast, arrival)).isSuccess
                    if (!sent && fast is FastFeedback.InkBatch) {
                        eventChannel.trySend(IncomingEvent(text, arrival))
                    }
                    return
                }
                eventChannel.trySend(IncomingEvent(text, arrival))
            }
        })

        val offer = createOfferAwait(pc)
        setLocalDescriptionAwait(pc, offer)

        var iceWait = 0
        while (pc.iceGatheringState() != PeerConnection.IceGatheringState.COMPLETE && iceWait < 150) {
            delay(20L)
            iceWait++
        }

        val answerSdp = account.answer(
            sdp = pc.localDescription?.description ?: offer.description,
            width = targetWidth,
            height = targetHeight,
            quickLaunchEnabled = prefs.state.value.quickLaunchEnabled,
        )
        setRemoteDescriptionAwait(pc, SessionDescription(SessionDescription.Type.ANSWER, answerSdp))

        var dcWait = 0
        while (dc.state() != DataChannel.State.OPEN && dcWait < 750) {
            delay(20L)
            dcWait++
        }
        if (dc.state() != DataChannel.State.OPEN) {
            throw GlideException("Could not open Skydive's command channel.")
        }

        runCatching {
            val params = screenTransceiver.sender.parameters
            params.degradationPreference = RtpParameters.DegradationPreference.MAINTAIN_RESOLUTION
            screenTransceiver.sender.parameters = params
        }

        processor = ScreenFrameProcessor(targetWidth, targetHeight)
        diagnostics.connected()
        _state.update { it.copy(connected = true, paused = true) }
        resume()

        startFramePump(currentGen, pc, dc, vSource)
        startFeedbackLoop(currentGen, dc)

        for (item in eventChannel) {
            if (generation != currentGen) break
            receiveEvent(item.text, item.arrivalMs, dc)
        }
        if (generation == currentGen) {
            stop("Channel closed.", "channelClosed")
        }
    }

    private fun startFramePump(
        currentGen: UUID,
        pc: PeerConnection,
        dc: DataChannel,
        vSource: VideoSource,
    ) {
        pumpJob = scope.launch(Dispatchers.Default) {
            var processedMs = 0L
            val pacing = ScreenPacing()
            val wait = ControlWait()
            val capturer = vSource.capturerObserver
            val proc = processor ?: return@launch

            while (isActive && generation == currentGen) {
                val frame = ScreenCaptureService.latestFrame.value
                val now = SystemClock.uptimeMillis()
                val st = _state.value
                val inputReady = SkydiveAccessibilityService.instance != null
                val fresh = frame != null && isValidFrame(frame, now) && frame.receivedAtMs > shareAfterMs

                val controlState = GlideControlState.evaluate(
                    channelOpen = dc.state() == DataChannel.State.OPEN,
                    active = st.streaming,
                    inputReady = inputReady,
                    freshFrame = fresh,
                )

                if (st.streaming && now > shareAfterMs) {
                    val reason = when {
                        st.quietInput -> ControlIssue.SILENT
                        checking -> ControlIssue.SAFETY
                        frame != null && !frame.isPortrait -> ControlIssue.ORIENTATION
                        !inputReady -> ControlIssue.TOUCH
                        controlState == GlideControlState.PAUSED -> ControlIssue.SCREEN
                        else -> null
                    }
                    val currentIssue = wait.update(reason, now)
                    if (currentIssue != st.issue) {
                        _state.update { it.copy(issue = currentIssue) }
                    }
                }

                diagnostics.tick(unavailable = controlState == GlideControlState.PAUSED && st.streaming && now > shareAfterMs)

                when (controlState) {
                    GlideControlState.DISCONNECTED -> {
                        withContext(Dispatchers.Main) {
                            if (generation == currentGen) {
                                stop("Live channel closed.", "channelClosed")
                            }
                        }
                        return@launch
                    }
                    GlideControlState.PAUSED -> {
                        if (!inputReady || (frame != null && !frame.isPortrait)) {
                            cancelContact()
                            frameTimeMs = 0L
                        }
                    }
                    GlideControlState.READY -> {
                        val f = frame ?: continue
                        if (f.receivedAtMs > processedMs) {
                            val priorMs = ScreenCaptureService.previousFrameTimeMs.value
                            if (!scrollInFlight && feedback.canSample(priorMs, f.receivedAtMs)) {
                                val urgent = feedback.pendingMs != null || touching ||
                                    frameTimeMs <= maxOf(lastActionMs, shareAfterMs)
                                if (pacing.shouldRender(f.receivedAtMs, urgent)) {
                                    val started = SystemClock.uptimeMillis()
                                    val before = transition
                                    val compare = feedback.pendingMs == null && !touching &&
                                        frameTimeMs > maxOf(lastActionMs, shareAfterMs) &&
                                        (f.receivedAtMs - frameTimeMs) < 1000L
                                    val pending = feedback.pendingMs
                                    val scrollEnded = if (feedback.vertical) pending else null

                                    val prepared = try {
                                        proc.prepare(
                                            source = f.bitmap,
                                            timeMs = f.receivedAtMs,
                                            compareWithMs = if (compare) frameTimeMs else null,
                                            scrollEndedMs = scrollEnded,
                                            tapTarget = feedback.target,
                                            referenceMs = frameTimeMs,
                                        )
                                    } catch (_: Exception) {
                                        null
                                    }

                                    if (prepared != null && before == transition && _state.value.streaming &&
                                        dc.state() == DataChannel.State.OPEN &&
                                        !scrollInFlight && pending == feedback.pendingMs &&
                                        feedback.ready(priorMs, f.receivedAtMs, prepared.switchChanged)
                                    ) {
                                        pacing.rendered(prepared.duplicate)
                                        if (prepared.moving) {
                                            processedMs = f.receivedAtMs
                                            prepared.i420.release()
                                            diagnostics.render(started, skipped = true, moving = true)
                                        } else if (prepared.duplicate && frameTimeMs > lastActionMs && !touching) {
                                            processedMs = f.receivedAtMs
                                            prepared.i420.release()
                                            diagnostics.render(started, skipped = true)
                                        } else {
                                            processedMs = f.receivedAtMs
                                            diagnostics.render(started, skipped = false)
                                            val rtcFrame = VideoFrame(
                                                prepared.i420,
                                                0,
                                                SystemClock.elapsedRealtimeNanos(),
                                            )
                                            capturer.onFrameCaptured(rtcFrame)
                                            rtcFrame.release()
                                            if (pending != null) {
                                                diagnostics.screenUpdatedAfterInput(SystemClock.uptimeMillis() - pending)
                                                feedback.published(SystemClock.uptimeMillis())
                                            }
                                            frameTimeMs = f.receivedAtMs
                                            frameWaitNotify.incrementAndGet()
                                            diagnostics.frame(SystemClock.uptimeMillis() - f.receivedAtMs)
                                        }
                                    } else {
                                        prepared?.i420?.release()
                                    }
                                }
                            }
                        }
                    }
                }

                val fastWait = feedback.pendingMs != null || SystemClock.uptimeMillis() <= shareAfterMs
                val timeoutMs = if (fastWait) 50L else 150L
                kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
                    frameSignal.receive()
                }
            }
        }
    }

    private fun startFeedbackLoop(currentGen: UUID, dc: DataChannel) {
        feedbackJob = scope.launch {
            for (item in feedbackChannel) {
                if (generation != currentGen) break
                handleFastFeedback(item.feedback, item.arrivalMs, dc)
            }
        }
    }

    private fun handleFastFeedback(fb: FastFeedback, arrivalMs: Long, dc: DataChannel) {
        if (!_state.value.active) return
        when (fb) {
            FastFeedback.Ignore -> Unit
            is FastFeedback.Label -> {
                if (!checking && arrivalMs >= acceptingNotesSinceMs) {
                    display(fb.note, arrivalMs)
                }
            }
            is FastFeedback.InkBatch -> {
                diagnostics.batch()
                val results = JSONArray()
                var batchReply: SessionNote? = null

                fun flushReply() {
                    val reply = batchReply ?: return
                    batchReply = null
                    display(reply, arrivalMs)
                    inbox.receive(SavedReply(note = reply))
                }

                val allowed = _state.value.streaming && arrivalMs >= acceptingNotesSinceMs
                fb.commands.forEachIndexed { index, cmd ->
                    val cached = receipts[cmd.id]
                    if (cached != null) {
                        results.put(cached)
                        return@forEachIndexed
                    }
                    val began = SystemClock.uptimeMillis()
                    val handled = allowed && (cmd.note != null || cmd.isClear)
                    if (handled) {
                        val reply = cmd.note
                        if (reply != null) {
                            if (reply.kind != SessionNote.Kind.DONE) {
                                if (batchReply != null && reply.kind == SessionNote.Kind.REPLY) {
                                    batchReply = batchReply!!.appending(reply)
                                } else {
                                    flushReply()
                                    batchReply = reply
                                }
                                if (!ReplyPipeline.nextInkCommandCoalesces(fb.commands, index, receipts, allowed)) {
                                    flushReply()
                                }
                            }
                        } else if (ReplyPipeline.shouldClearNote(_state.value.note)) {
                            display(null, null)
                        }
                    } else {
                        diagnostics.record("feedback", if (allowed) "unsupported" else "paused", began, arrivalMs)
                    }
                    val res = JSONObject()
                        .put("command_id", cmd.id)
                        .put("status", if (handled) "succeeded" else "failed")
                        .put("timestamp", (SystemClock.uptimeMillis() - originMs) * 1000L)
                    if (!handled) res.put("code", "execution_failed")
                    receipts[cmd.id] = res
                    results.put(res)
                }
                flushReply()
                if (results.length() > 0) {
                    sendResults(dc, results)
                }
            }
        }
    }

    private suspend fun receiveEvent(raw: String, arrivalMs: Long, dc: DataChannel) {
        endReason = "invalidEvent"
        val event = try {
            JSONObject(raw)
        } catch (_: Exception) {
            return
        }
        SessionNote.fromLabel(event)?.let { progress ->
            if (!checking && arrivalMs >= acceptingNotesSinceMs) display(progress, arrivalMs)
            return
        }
        when (event.optString("type", "")) {
            "computer.safety.started" -> {
                cancelContact()
                checking = true
                return
            }
            "computer.safety.finished" -> {
                if (event.optString("outcome") == "blocked") {
                    endReason = "safetyBlocked"
                    throw GlideException("OpenAI blocked the action.")
                }
                checking = false
                return
            }
            "error" -> {
                endReason = "serviceError"
                throw GlideException(diagnostics.serviceError(event))
            }
            "session.closed" -> {
                endReason = "serviceEnded"
                throw GlideException("Skydive ended the session.")
            }
            "computer.commands" -> diagnostics.batch()
            else -> return
        }

        val updatesArr = event.optJSONArray("updates") ?: return
        val updates = buildList {
            for (i in 0 until updatesArr.length()) {
                val obj = updatesArr.optJSONObject(i) ?: continue
                if (obj.optString("op") == "ready") add(obj)
            }
        }
        val results = JSONArray()
        var batchReply: SessionNote? = null

        fun flushReply() {
            val reply = batchReply ?: return
            batchReply = null
            display(reply, arrivalMs)
            inbox.receive(SavedReply(note = reply))
        }

        try {
            updates.forEachIndexed { index, item ->
                val id = item.optString("command_id", "").takeIf { it.isNotEmpty() }
                    ?: throw GlideException("Invalid command.")
                val body = item.optJSONObject("command")
                    ?: throw GlideException("Invalid command.")
                val cached = receipts[id]
                if (cached != null) {
                    results.put(cached)
                    return@forEachIndexed
                }
                val kind = body.optString("type", "")
                if (kind != "computer.ink") flushReply()
                val began = SystemClock.uptimeMillis()
                val launch = QuickLaunch.parse(body)
                val actionKind = when {
                    launch != null -> "launch"
                    GlideCursor.requestsHome(body) -> "home"
                    GlideCursor.requestsBack(body) -> "back"
                    else -> kind.removePrefix("computer.").ifEmpty { "unknown" }
                }

                if (kind == "computer.ink" || kind == "computer.annotations.clear") {
                    val reply = SessionNote.fromInk(body)
                    val allowed = _state.value.streaming && arrivalMs >= acceptingNotesSinceMs
                    val handled = allowed && (reply != null || kind == "computer.annotations.clear")
                    if (handled) {
                        if (reply != null) {
                            if (reply.kind != SessionNote.Kind.DONE) {
                                if (batchReply != null && reply.kind == SessionNote.Kind.REPLY) {
                                    batchReply = batchReply!!.appending(reply)
                                } else {
                                    flushReply()
                                    batchReply = reply
                                }
                                if (!ReplyPipeline.nextInkCoalesces(updates, index, receipts, allowed)) {
                                    flushReply()
                                }
                            }
                        } else if (ReplyPipeline.shouldClearNote(_state.value.note)) {
                            display(null, null)
                        }
                    } else {
                        diagnostics.record("feedback", if (allowed) "unsupported" else "paused", began, arrivalMs)
                    }
                    val res = JSONObject()
                        .put("command_id", id)
                        .put("status", if (handled) "succeeded" else "failed")
                        .put("timestamp", (SystemClock.uptimeMillis() - originMs) * 1000L)
                    if (!handled) res.put("code", "execution_failed")
                    receipts[id] = res
                    results.put(res)
                    return@forEachIndexed
                }

                if (kind == "computer.confirm") {
                    diagnostics.record(actionKind, "ended", began)
                    endReason = "confirmation"
                    throw GlideException("Stopped for a request requiring confirmation.")
                }
                if (kind == "computer.hangup") {
                    diagnostics.record(actionKind, "ended", began)
                    stop("Voice assistant ended the call.", "hangup")
                    return
                }

                var scrollStep: String? = null
                var tapPoint: PointF? = null
                var tapped = false
                var navigated = false
                var verticalScroll = false
                var issue = "paused"
                val beforeInputs = _state.value.inputs
                val receipt = JSONObject().put("command_id", id).put("status", "succeeded")

                try {
                    val currentTransition = transition
                    val st = _state.value
                    val outside = leftApp || SkydiveAccessibilityService.foregroundPackage.value != context.packageName
                    if (!st.streaming || (launch == null && !GlideCursor.permitsCommand(body, outside))) {
                        throw GlideException("Screen control paused.")
                    }
                    if (!feedback.accepts(arrivalMs, kind)) {
                        issue = "oldView"
                        throw GlideException("Waiting for a command based on the new screen.")
                    }

                    waitForFreshFrame(1200L) {
                        frameTimeMs <= maxOf(lastActionMs, shareAfterMs) && transition == currentTransition
                    }
                    diagnostics.frameWait(began)

                    val a11y = SkydiveAccessibilityService.instance
                    issue = when {
                        transition != currentTransition -> "screenChanged"
                        a11y == null -> "inputUnavailable"
                        else -> "frameTimeout"
                    }
                    if (transition != currentTransition || !_state.value.streaming ||
                        frameTimeMs <= maxOf(lastActionMs, shareAfterMs)
                    ) {
                        throw GlideException("Screen changed.")
                    }

                    issue = "invalidAction"
                    val verticalDrag = cursor.isVerticalDrag
                    when {
                        kind == "computer.wait" || kind == "computer.sleep" -> {
                            val sec = when {
                                body.has("duration") -> body.optDouble("duration", 0.25)
                                body.has("seconds") -> body.optDouble("seconds", 0.25)
                                else -> body.optDouble("ms", 250.0) / 1000.0
                            }.coerceIn(0.0, 2.0)
                            delay((sec * 1000.0).toLong())
                        }
                        kind == "computer.inspect" -> Unit
                        else -> {
                            val touchEvents = cursor.contact(body)
                            if (touchEvents != null) {
                                issue = if (checking) "safetyCheck" else "inputUnavailable"
                                if (checking || a11y == null) throw GlideException("Touch unavailable.")
                                issue = "deliveryFailed"
                                if (!touching) {
                                    contactStartMs = began
                                    lastMovementMs = 0L
                                }
                                val longPress = (began - contactStartMs) >= 500L
                                if (kind == "computer.release" && lastMovementMs > 0L && (longPress || verticalDrag)) {
                                    val targetHold = if (longPress) 160L else 120L
                                    val rem = targetHold - (began - lastMovementMs)
                                    if (rem > 0) delay(rem)
                                }
                                touching = true
                                resetTouchTimeout()
                                for ((i, ev) in touchEvents.withIndex()) {
                                    if (i > 0) delay(20L)
                                    if (transition != currentTransition || !_state.value.streaming) {
                                        throw GlideException("Touch interrupted.")
                                    }
                                    val ok = a11y.dispatchTouchEvent(ev)
                                    if (!ok) throw GlideException("Touch failed.")
                                }
                                _state.update { it.copy(inputs = it.inputs + 1) }
                                if (kind == "computer.move") lastMovementMs = SystemClock.uptimeMillis()
                                if (kind == "computer.release") {
                                    navigated = true
                                    verticalScroll = verticalDrag
                                    touching = false
                                    contactTimeoutJob?.cancel()
                                    lastActionMs = SystemClock.uptimeMillis()
                                }
                            } else if (launch != null) {
                                issue = if (checking) "safetyCheck" else "inputUnavailable"
                                if (checking || touching || cursor.dragStart != null ||
                                    !prefs.state.value.quickLaunchEnabled || failedLaunches.contains(launch)
                                ) {
                                    throw GlideException("Launch unavailable.")
                                }
                                issue = "deliveryFailed"
                                val opened = launch.launch(context)
                                if (!opened) {
                                    failedLaunches.add(launch)
                                    throw GlideException("Use visual navigation.")
                                }
                                _state.update { it.copy(inputs = it.inputs + 1) }
                                navigated = true
                                lastActionMs = SystemClock.uptimeMillis()
                                shareAfterMs = lastActionMs + 350L
                                frameTimeMs = 0L
                            } else if (GlideCursor.requestsHome(body)) {
                                issue = if (checking) "safetyCheck" else "inputUnavailable"
                                if (checking || a11y == null) throw GlideException("Home unavailable.")
                                issue = "deliveryFailed"
                                if (!a11y.performAction(PhoneAction.Home)) throw GlideException("Home failed.")
                                _state.update { it.copy(inputs = it.inputs + 1) }
                                lastActionMs = SystemClock.uptimeMillis()
                                navigated = true
                                shareAfterMs = lastActionMs + 350L
                                frameTimeMs = 0L
                                cursor = cursor.copyReset()
                            } else if (GlideCursor.requestsBack(body)) {
                                issue = if (checking) "safetyCheck" else "inputUnavailable"
                                if (checking || a11y == null) throw GlideException("Back unavailable.")
                                issue = "deliveryFailed"
                                if (!a11y.performAction(PhoneAction.Back)) throw GlideException("Back failed.")
                                _state.update { it.copy(inputs = it.inputs + 1) }
                                lastActionMs = SystemClock.uptimeMillis()
                                navigated = true
                                shareAfterMs = lastActionMs + 250L
                                frameTimeMs = 0L
                                cursor = cursor.copyReset()
                            } else {
                                val action = cursor.decode(body)
                                if (action != null) {
                                    issue = if (checking) "safetyCheck" else "inputUnavailable"
                                    if (checking || a11y == null) throw GlideException("Input unavailable.")
                                    issue = "deliveryFailed"
                                    when (action) {
                                        is PhoneAction.Tap -> {
                                            tapped = true
                                            tapPoint = PointF(action.x, action.y)
                                        }
                                        is PhoneAction.Swipe -> {
                                            navigated = true
                                            if (kind == "computer.scroll") {
                                                val dist = kotlin.math.abs(action.toY - action.fromY)
                                                scrollStep = when {
                                                    kotlin.math.abs(action.toX - action.fromX) > dist -> "horizontal"
                                                    dist < 0.15f -> if (action.toY < action.fromY) "fineDown" else "fineUp"
                                                    dist < 0.40f -> if (action.toY < action.fromY) "normalDown" else "normalUp"
                                                    else -> if (action.toY < action.fromY) "largeDown" else "largeUp"
                                                }
                                            }
                                            verticalScroll = kind != "computer.hotkey" &&
                                                kotlin.math.abs(action.toY - action.fromY) >
                                                kotlin.math.abs(action.toX - action.fromX)
                                        }
                                        PhoneAction.Home, PhoneAction.Back, PhoneAction.AppDrawer -> {
                                            navigated = true
                                        }
                                        is PhoneAction.TypeText -> Unit
                                    }
                                    scrollInFlight = kind == "computer.scroll"
                                    val delivered = try {
                                        a11y.performAction(action)
                                    } finally {
                                        scrollInFlight = false
                                    }
                                    if (!delivered) throw GlideException("Action could not be delivered.")
                                    _state.update { it.copy(inputs = it.inputs + 1) }
                                    lastActionMs = SystemClock.uptimeMillis()
                                }
                            }
                        }
                    }

                    val outcome = if (_state.value.inputs > beforeInputs) "accepted" else "processed"
                    diagnostics.record(actionKind, outcome, began, arrivalMs, scroll = scrollStep)
                    if (_state.value.inputs > beforeInputs && _state.value.streaming) {
                        lastHelp = null
                        val curNote = _state.value.note
                        if (curNote?.kind == SessionNote.Kind.HELP || curNote?.kind == SessionNote.Kind.DONE) {
                            display(null, null)
                        }
                    }
                    if ((navigated || tapped) && _state.value.streaming) {
                        if (_state.value.note == null) {
                            display(
                                SessionNote.create(
                                    SessionNote.Kind.PROGRESS,
                                    if (verticalScroll) "Scrolling…" else "Checking the screen…",
                                ),
                                null,
                            )
                        }
                        feedback.began(lastActionMs, vertical = verticalScroll, tap = tapped, target = tapPoint)
                        if (navigated) cursor = cursor.copyReset()
                        frameSignal.trySend(Unit)
                        waitForFreshFrame(2600L) {
                            feedback.pendingMs != null && _state.value.streaming
                        }
                        if (feedback.pendingMs != null && _state.value.streaming) {
                            diagnostics.navigationTimeout()
                            display(
                                SessionNote.create(SessionNote.Kind.HELP, "Waiting for the screen to settle."),
                                null,
                            )
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    cancelContact()
                    diagnostics.record(actionKind, issue, began, arrivalMs, scroll = scrollStep)
                    if (launch == null && _state.value.streaming && arrivalMs >= acceptingNotesSinceMs && !checking) {
                        val helpText = when (issue) {
                            "unsupported", "invalidAction" -> "I can't perform that action on this phone."
                            "deliveryFailed", "inputUnavailable" -> "I couldn't control this screen. Check Accessibility and try again."
                            "frameTimeout" -> "I couldn't see an updated screen."
                            else -> null
                        }
                        if (helpText != null) display(SessionNote.create(SessionNote.Kind.HELP, helpText), null)
                    }
                    if (issue != "oldView") {
                        _state.update { it.copy(failedInputs = it.failedInputs + 1) }
                    }
                    receipt.put("status", "failed").put("code", "execution_failed")
                }

                receipt.put("timestamp", (SystemClock.uptimeMillis() - originMs) * 1000L)
                receipts[id] = receipt
                results.put(receipt)
            }
        } finally {
            flushReply()
        }

        if (results.length() > 0) {
            endReason = "replyFailed"
            if (!sendResults(dc, results)) {
                throw GlideException("Could not acknowledge command.")
            }
        }
    }

    private suspend fun waitForFreshFrame(maxMs: Long, whileCond: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + maxMs
        while (whileCond() && SystemClock.uptimeMillis() < deadline) {
            delay(40L)
        }
    }

    private fun sendResults(dc: DataChannel, results: JSONArray): Boolean {
        return try {
            val payload = JSONObject()
                .put("type", "computer.command.results")
                .put("event_id", UUID.randomUUID().toString())
                .put("results", results)
                .put("held_modifiers", JSONArray())
                .toString()
            val bytes = payload.encodeToByteArray()
            val buf = DataChannel.Buffer(ByteBuffer.wrap(bytes), false)
            dc.send(buf)
        } catch (_: Exception) {
            false
        }
    }

    private fun monitorAudio() {
        audioMonitorJob?.cancel()
        val pc = peer ?: return
        audioMonitorJob = scope.launch {
            val health = AudioHealth(SystemClock.uptimeMillis())
            while (isActive && _state.value.streaming) {
                val interval = if (_state.value.audioReady) 500L else 250L
                delay(interval)
                if (!_state.value.streaming || peer !== pc) return@launch
                val counters = readStats(pc)
                diagnostics.media(counters.audioPackets, counters.videoPackets)
                when (health.update(counters, SystemClock.uptimeMillis())) {
                    AudioHealthStatus.PENDING -> Unit
                    AudioHealthStatus.FLOWING -> {
                        if (!_state.value.audioReady) {
                            diagnostics.firstSound()
                            _state.update {
                                it.copy(
                                    audioReady = true,
                                    quietInput = false,
                                    message = "What would you like to do?",
                                )
                            }
                            ScreenCaptureService.instance?.updateNotification(
                                "Listening · sharing screen and mic",
                                paused = false,
                            )
                        }
                    }
                    AudioHealthStatus.QUIET -> {
                        if (!_state.value.quietInput) {
                            _state.update {
                                it.copy(
                                    audioReady = false,
                                    quietInput = true,
                                    message = "No microphone audio detected. Check mic permission.",
                                )
                            }
                        }
                    }
                    AudioHealthStatus.NO_VIDEO -> {
                        stop("Your screen wasn't sending. Start a new session to retry.", "connectionFailed")
                        return@launch
                    }
                }
            }
        }
    }

    private suspend fun readStats(pc: PeerConnection): MediaCounters {
        return suspendCancellableCoroutine { cont ->
            pc.getStats { report ->
                val sample = MediaCounters()
                for (stat in report.statsMap.values) {
                    if (stat.type == "outbound-rtp") {
                        val kind = stat.members["kind"]?.toString() ?: stat.members["mediaType"]?.toString()
                        val packets = (stat.members["packetsSent"] as? Number)?.toLong() ?: 0L
                        if (kind == "audio") sample.audioPackets += packets
                        if (kind == "video") sample.videoPackets += packets
                    } else if (stat.type == "media-source") {
                        val energy = (stat.members["totalAudioEnergy"] as? Number)?.toDouble()
                        if (energy != null) sample.energy = energy
                    }
                }
                if (cont.isActive) cont.resume(sample)
            }
        }
    }

    private fun display(next: SessionNote?, arrivalMs: Long?) {
        if (!_state.value.streaming) return
        val now = SystemClock.uptimeMillis()
        val current = _state.value.note
        if (ReplyPipeline.shouldIgnoreDisplay(next, current, arrivalMs == null, now - lastServerReplyAtMs)) {
            return
        }
        if (next != null && next.kind == SessionNote.Kind.HELP && arrivalMs == null) {
            val prev = lastHelp
            if (prev != null && prev.first == next.text && (now - prev.second) < 15_000L) return
            lastHelp = next.text to now
        }
        if (current == next && arrivalMs == null) return

        noteExpiryJob?.cancel()
        _state.update { it.copy(note = next) }
        if (next != null && next.needsAlert && arrivalMs != null) {
            lastServerReplyAtMs = now
        }
        if (next != null) {
            val hidden = prefs.state.value.hideReplyPreviews
            val preview = next.notificationPreview(hidden)
            if (next.needsAlert) {
                val title = when {
                    hidden -> "Skydive reply"
                    next.kind == SessionNote.Kind.HELP -> "Skydive needs help"
                    else -> "Skydive"
                }
                val body = if (hidden) "Open Skydive to read the reply." else preview.text
                ScreenCaptureService.instance?.postReplyNotification(title, body)
            } else {
                ScreenCaptureService.instance?.updateNotification(preview.text, paused = false)
            }
            val lifetimeMs = when (next.kind) {
                SessionNote.Kind.REPLY -> 24_000L
                SessionNote.Kind.DONE, SessionNote.Kind.HELP -> 18_000L
                SessionNote.Kind.PROGRESS -> 5_000L
            }
            noteExpiryJob = scope.launch {
                delay(lifetimeMs)
                display(null, null)
            }
        } else {
            val label = if (_state.value.audioReady) "Listening · sharing screen and mic" else "Starting…"
            ScreenCaptureService.instance?.updateNotification(label, paused = false)
        }
        val noticeLabel = next?.kind?.raw ?: "cleared"
        diagnostics.record("feedback", "processed", now, arrivalMs, notice = noticeLabel)
    }

    private fun clearNotes() {
        lastHelp = null
        lastServerReplyAtMs = -100_000L
        acceptingNotesSinceMs = Long.MAX_VALUE
        noteExpiryJob?.cancel()
        noteExpiryJob = null
        _state.update { it.copy(note = null) }
    }

    private fun cancelContact() {
        contactTimeoutJob?.cancel()
        contactTimeoutJob = null
        if (touching || cursor.dragStart != null) {
            cursor = cursor.copyReset()
            transition = UUID.randomUUID()
            if (touching) {
                SkydiveAccessibilityService.instance?.releaseAllInput()
            }
            touching = false
        }
    }

    private fun resetTouchTimeout() {
        contactTimeoutJob?.cancel()
        contactTimeoutJob = scope.launch {
            delay(6000L)
            cancelContact()
        }
    }

    private fun isValidFrame(frame: CapturedScreenFrame, nowMs: Long): Boolean {
        return frame.isPortrait && (nowMs - frame.receivedAtMs) in 0L..2500L
    }

    private suspend fun createOfferAwait(pc: PeerConnection): SessionDescription {
        return suspendCancellableCoroutine { cont ->
            pc.createOffer(
                object : SdpObserver {
                    override fun onCreateSuccess(sdp: SessionDescription) {
                        if (cont.isActive) cont.resume(sdp)
                    }
                    override fun onSetSuccess() {}
                    override fun onCreateFailure(error: String?) {
                        if (cont.isActive) cont.resumeWithException(GlideException(error ?: "Offer failed."))
                    }
                    override fun onSetFailure(error: String?) {}
                },
                MediaConstraints(),
            )
        }
    }

    private suspend fun setLocalDescriptionAwait(pc: PeerConnection, sdp: SessionDescription) {
        return suspendCancellableCoroutine { cont ->
            pc.setLocalDescription(
                object : SdpObserver {
                    override fun onCreateSuccess(sdp: SessionDescription?) {}
                    override fun onSetSuccess() {
                        if (cont.isActive) cont.resume(Unit)
                    }
                    override fun onCreateFailure(error: String?) {}
                    override fun onSetFailure(error: String?) {
                        if (cont.isActive) cont.resumeWithException(GlideException(error ?: "Local SDP failed."))
                    }
                },
                sdp,
            )
        }
    }

    private suspend fun setRemoteDescriptionAwait(pc: PeerConnection, sdp: SessionDescription) {
        return suspendCancellableCoroutine { cont ->
            pc.setRemoteDescription(
                object : SdpObserver {
                    override fun onCreateSuccess(sdp: SessionDescription?) {}
                    override fun onSetSuccess() {
                        if (cont.isActive) cont.resume(Unit)
                    }
                    override fun onCreateFailure(error: String?) {}
                    override fun onSetFailure(error: String?) {
                        if (cont.isActive) cont.resumeWithException(GlideException(error ?: "Remote SDP failed."))
                    }
                },
                sdp,
            )
        }
    }

    companion object {
        @Volatile
        private var webRtcInitialized = false

        private fun ensureWebRtcInitialized(context: Context) {
            if (webRtcInitialized) return
            synchronized(this) {
                if (webRtcInitialized) return
                val options = PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                    .setEnableInternalTracer(false)
                    .createInitializationOptions()
                PeerConnectionFactory.initialize(options)
                webRtcInitialized = true
            }
        }
    }
}
