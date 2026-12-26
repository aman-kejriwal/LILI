package com.example.skydive.lily

import android.content.Context
import com.example.skydive.auth.KeystoreFile
import com.example.skydive.control.SkydiveAccessibilityService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

data class LilyState(
    val phase: Phase = Phase.IDLE,
    val heard: String = "",
    val reply: String = "",
    val step: String = "",
    val problem: String = "",
    val approval: Approval? = null,
    val hasKey: Boolean = false,
    val speaks: Boolean = true,
    /** Skips Allow cards until the app is restarted, except for anything that might delete. Deliberately not saved. */
    val finishesWithoutAsking: Boolean = false,
) {
    enum class Phase { IDLE, LISTENING, WORKING }
}

/** Lily on this phone: hears a request, runs it herself if it is simple, and otherwise has Claude carry it out. */
class LilyAgent(
    private val context: Context,
    private val skydiveIsLive: () -> Boolean,
    private val connect: (String) -> LilyBrain = LilyBrain.Companion::connect,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val keyFile = KeystoreFile(File(context.noBackupFilesDir, "lily_key.enc"), "lily_api_key_v1")
    private val prefs = context.getSharedPreferences("lily_prefs", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(LilyState(speaks = prefs.getBoolean("speaks", true)))
    val state: StateFlow<LilyState> = _state.asStateFlow()

    private val voice = LilyVoice(context)
    private val tools = LilyTools(context, { tap -> overlay.aside(tap) }, ::askOwner)
    private val overlay: LilyOverlay = LilyOverlay(this)
    private var brain: LilyBrain? = null
    private var task: Job? = null
    private var answer: CompletableDeferred<Boolean>? = null
    private var allowTask = false
    /** Things Claude hasn't heard about, so "now close it" still makes sense to it. */
    private val untold = mutableListOf<String>()

    init {
        voice.onPartial = { text -> _state.update { it.copy(heard = text, problem = "") } }
        voice.onFinal = { text ->
            _state.update { it.copy(phase = LilyState.Phase.IDLE, problem = "") }
            if (text.isNotBlank()) run(text)
        }
        voice.onMissed = { _state.update { it.copy(heard = "", problem = "Didn't catch that. Say it again.") } }
        voice.onProblem = { why -> _state.update { it.copy(phase = LilyState.Phase.IDLE, problem = why) } }
        scope.launch {
            val saved = withContext(Dispatchers.IO) { keyFile.read() != null }
            _state.update { it.copy(hasKey = saved) }
        }
        scope.launch { state.collect { overlay.show(it) } }
    }

    fun listen() {
        if (_state.value.phase != LilyState.Phase.IDLE) return
        if (skydiveIsLive()) { say(problem = "Stop the Skydive session first; it is using the microphone."); return }
        _state.update { it.copy(phase = LilyState.Phase.LISTENING, heard = "", reply = "", problem = "", step = "") }
        voice.listen()
    }

    fun finishListening() = voice.finish()

    fun stopListening() {
        if (_state.value.phase != LilyState.Phase.LISTENING) return
        voice.cancel()
        _state.update { it.copy(phase = LilyState.Phase.IDLE) }
    }

    fun run(text: String) {
        if (_state.value.phase == LilyState.Phase.WORKING) return
        voice.cancel()
        voice.stopSpeaking()
        if (skydiveIsLive()) { say(problem = "Stop the Skydive session first, so two assistants don't fight over the screen."); return }
        if (SkydiveAccessibilityService.instance == null) { say(problem = "Turn on phone control so Lily can use your apps."); return }
        allowTask = false
        _state.update { it.copy(phase = LilyState.Phase.WORKING, heard = text, reply = "", problem = "", step = "Starting", approval = null) }
        task = scope.launch {
            try {
                val reply = withContext(Dispatchers.Default) { carryOut(text) }
                say(reply = reply)
                if (_state.value.speaks) voice.speak(reply)
            } catch (e: CancellationException) {
                throw e
            } catch (e: LilyProblem) {
                failed(text, e.message.orEmpty())
            } catch (e: Exception) {
                android.util.Log.e("Lily", "Request failed", e)
                failed(text, "Something went wrong. Try again.")
            }
        }
    }

    private fun failed(request: String, why: String) {
        untold += "“$request” failed partway"
        say(problem = why)
    }

    private suspend fun carryOut(text: String): String {
        var note: String? = null
        val instant = LilyInstant.parse(text, tools::findApp)
        if (instant?.usesScreen != false) tools.panelGone()
        instant?.let { command ->
            try {
                command.steps.forEachIndexed { i, step ->
                    tools.run(step.tool, step.input, showScreen = command.screenMattersAfter(i))
                    untold += step.done
                }
                return command.reply
            } catch (e: StepProblem) {
                note = "Lily tried this itself; a step failed: ${e.message}"
            }
        }
        val brain = brain ?: connect(keyFile.read() ?: throw LilyProblem("Add an API key first.")).also { brain = it }
        val lines = buildList {
            val now = LocalDateTime.now().format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy, HH:mm", Locale.ENGLISH))
            add("[Now: $now. Region: ${Locale.getDefault().displayCountry}. Front app: ${tools.frontApp() ?: "none"}]")
            if (untold.isNotEmpty()) add("[Before this, don't repeat: ${untold.takeLast(10).joinToString("; ")}]")
            note?.let { add("[$it]") }
            add(text)
        }
        untold.clear()
        return brain.carryOut(lines.joinToString("\n"), onStep = { s -> _state.update { it.copy(step = s) } }, runTool = tools::run)
    }

    private fun say(reply: String = "", problem: String = "") =
        _state.update { it.copy(phase = LilyState.Phase.IDLE, reply = reply, problem = problem, step = "", approval = null) }

    fun stop() {
        voice.cancel()
        voice.stopSpeaking()
        val running = task?.takeIf { it.isActive }
        task = null
        if (running != null) {
            running.cancel()
            untold += "“${_state.value.heard}” was stopped partway by the owner"
            say(reply = "Stopped.")
        } else {
            _state.update { it.copy(phase = LilyState.Phase.IDLE) }
        }
    }

    // Allow cards

    private suspend fun askOwner(approval: Approval): Boolean {
        if (approval.risk == Risk.ASK && (allowTask || _state.value.finishesWithoutAsking)) return true
        val waiting = CompletableDeferred<Boolean>()
        answer = waiting
        _state.update { it.copy(approval = approval) }
        try {
            return waiting.await()
        } finally {
            _state.update { if (it.approval === approval) it.copy(approval = null) else it }
        }
    }

    fun decide(approval: Approval, allow: Boolean, restOfTask: Boolean = false) {
        // An answer only counts for the card it was given on.
        if (_state.value.approval !== approval) return
        if (allow && restOfTask) allowTask = true
        answer?.complete(allow)
    }

    // Settings

    suspend fun saveKey(key: String) {
        withContext(Dispatchers.IO) { keyFile.write(key.trim()) }
        brain = null
        _state.update { it.copy(hasKey = true, problem = "") }
    }

    fun removeKey() {
        stop()
        brain = null
        val gone = keyFile.clear()
        _state.update { it.copy(hasKey = !gone, reply = "", problem = if (gone) "" else "Couldn't remove the key.") }
    }

    fun setSpeaks(on: Boolean) {
        prefs.edit().putBoolean("speaks", on).apply()
        if (!on) voice.stopSpeaking()
        _state.update { it.copy(speaks = on) }
    }

    fun setFinishesWithoutAsking(on: Boolean) = _state.update { it.copy(finishesWithoutAsking = on) }

    /** True while Lily's own panel is open, which already shows everything the overlay would. */
    var panelOpen = false
        set(value) {
            field = value
            overlay.show(_state.value)
        }
}
