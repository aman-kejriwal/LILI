package com.example.skydive.lily

import android.app.Activity
import android.os.Bundle
import android.os.SystemClock
import android.util.Log

/**
 * Listens once with Lily's own ears and logs what was heard, without acting on it. Debug builds only, over adb:
 * adb shell am start -n com.example.skydive/.lily.LilyEarActivity
 */
class LilyEarActivity : Activity() {
    private lateinit var voice: LilyVoice

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        voice = LilyVoice(this)
        val start = SystemClock.elapsedRealtime()
        fun end(line: String) { Log.i("LilyTest", "$line after ${SystemClock.elapsedRealtime() - start}ms"); finish() }
        var partly = ""
        voice.onPartial = { partly = it }
        voice.onMissed = { Log.i("LilyTest", "MISSED, listening again") }
        voice.onFinal = { end("HEARD [$it]") }
        voice.onProblem = { end("HEARD NOTHING ($it) partly <$partly>") }
    }

    override fun onResume() {
        super.onResume()
        voice.listen()
        Log.i("LilyTest", "LISTENING")
    }

    override fun onPause() {
        voice.cancel()
        super.onPause()
    }
}
