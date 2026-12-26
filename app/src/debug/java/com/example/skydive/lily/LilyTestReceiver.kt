package com.example.skydive.lily

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import com.example.skydive.SkydiveApp
import com.example.skydive.auth.KeystoreFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Gives Lily typed requests over adb and logs how long each step takes. Never logs what was on screen.
 * adb shell am broadcast -n com.example.skydive/.lily.LilyTestReceiver --es op run --es text "'open YouTube'"
 */
class LilyTestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val lily = (context.applicationContext as SkydiveApp).lily
        when (intent.getStringExtra("op")) {
            "run" -> run(lily, intent.getStringExtra("text").orEmpty(), keep = intent.getBooleanExtra("keep", false))
            "allow", "deny" -> lily.state.value.approval?.let { lily.decide(it, intent.getStringExtra("op") == "allow") }
            // Names only, never the text typed in it.
            "field" -> {
                var n = com.example.skydive.control.SkydiveAccessibilityService.instance?.rootInActiveWindow
                    ?.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT)
                repeat(4) { log("FIELD id=${n?.viewIdResourceName} class=${n?.className} clickable=${n?.isClickable} hint=${n?.hintText}"); n = n?.parent }
            }
            "stop" -> lily.stop()
            "speaks" -> { log("SPEAKS was ${lily.state.value.speaks}"); lily.setSpeaks(intent.getBooleanExtra("on", true)) }
        }
    }

    private fun run(lily: LilyAgent, text: String, keep: Boolean) {
        val start = SystemClock.elapsedRealtime()
        // A fresh conversation each time, so tasks can't help each other, unless a follow-up is being tested.
        if (!keep) {
            val key = (field("keyFile").get(lily) as KeystoreFile).read()
            field("brain").set(lily, key?.let { Timed(LilyBrain.connect(it)) })
        }
        watching?.cancel()
        log("START $text")
        lily.run(text)
        var card: Approval? = null
        watching = CoroutineScope(Dispatchers.Main.immediate).launch {
            lily.state.collect { s ->
                if (s.approval != null && s.approval !== card) log("CARD ${s.approval.risk} ${s.approval.question}")
                card = s.approval
                if (s.phase == LilyState.Phase.IDLE) {
                    log("END ${SystemClock.elapsedRealtime() - start}ms reply=[${s.reply}] problem=[${s.problem}]")
                    watching?.cancel()
                }
            }
        }
    }

    private class Timed(private val inner: LilyBrain) : LilyBrain {
        override suspend fun carryOut(
            request: String,
            onStep: (String) -> Unit,
            runTool: suspend (String, Map<*, *>) -> StepResult,
        ): String {
            var mark = SystemClock.elapsedRealtime()
            fun lap() = SystemClock.elapsedRealtime().let { now -> (now - mark).also { mark = now } }
            val reply = inner.carryOut(request, onStep) { name, input ->
                val thought = lap()
                try {
                    runTool(name, input).also { log("STEP think=$thought act=${lap()} $name $input -> ${it.text.length} chars") }
                } catch (e: StepProblem) {
                    log("STEP think=$thought act=${lap()} $name $input -> FAILED ${e.message}")
                    throw e
                }
            }
            log("ANSWER think=${lap()}")
            return reply
        }
    }

    private companion object {
        var watching: Job? = null
        fun field(name: String) = LilyAgent::class.java.getDeclaredField(name).apply { isAccessible = true }
        fun log(line: String) { Log.i("LilyTest", line.replace('\n', ' ').take(3500)) }
    }
}
