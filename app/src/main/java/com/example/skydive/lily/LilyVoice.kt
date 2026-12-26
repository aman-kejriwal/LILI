package com.example.skydive.lily

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech

/** The phone's own speech recognition and voice. Use from the main thread. */
class LilyVoice(private val context: Context) {
    var onPartial: (String) -> Unit = {}
    var onFinal: (String) -> Unit = {}
    var onProblem: (String) -> Unit = {}
    /** Nothing was understood, but Lily is still listening. */
    var onMissed: () -> Unit = {}

    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var waiting: String? = null

    private var firstListenMs = 0L
    private var finishing = false
    private val main = Handler(Looper.getMainLooper())
    private var restarting = false
    private val again = Runnable { start() }

    fun listen() {
        stopSpeaking()
        firstListenMs = SystemClock.elapsedRealtime()
        finishing = false
        start()
    }

    private fun start() {
        cancel()
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            onProblem("This phone has no speech recognition. Type the request instead.")
            return
        }
        val r = SpeechRecognizer.createSpeechRecognizer(context)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            private fun words(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            override fun onPartialResults(partial: Bundle?) {
                if (recognizer === r) words(partial).takeIf { it.isNotEmpty() }?.let(onPartial)
            }
            override fun onResults(results: Bundle?) {
                if (recognizer !== r) return
                cancel()
                onFinal(words(results))
            }
            override fun onError(error: Int) {
                if (recognizer !== r) return
                cancel()
                // A cough or a door is taken for a whole sentence without words, so one miss doesn't end the listening.
                val nothing = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                // The recogniser needs a moment after one listen before it takes the next.
                val notReady = error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_CLIENT || error == SERVER_DISCONNECTED
                android.util.Log.i("Lily", "Speech recognition ended with error $error")
                if ((nothing || notReady) && !finishing && SystemClock.elapsedRealtime() - firstListenMs < LISTEN_AGAIN_MS) {
                    restarting = true
                    main.postDelayed(again, RESTART_MS)
                    if (nothing) onMissed()
                    return
                }
                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> onProblem("Didn't hear anything.")
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> onProblem("Allow the microphone to talk to Lily.")
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> onProblem("Speech recognition needs the internet right now.")
                    else -> onProblem("Speech recognition stopped. Try again.")
                }
            }
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        r.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true),
        )
    }

    /** Ends listening and uses what was heard. */
    fun finish() {
        finishing = true
        recognizer?.stopListening()
        // Between two listens there is nothing to wait for.
        if (restarting) { cancel(); onProblem("Didn't hear anything.") }
    }

    fun cancel() {
        main.removeCallbacks(again)
        restarting = false
        val r = recognizer ?: return
        recognizer = null
        r.destroy()
    }

    fun speak(text: String) {
        if (ttsReady) { tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "lily"); return }
        waiting = text
        if (tts == null) {
            tts = TextToSpeech(context) { status ->
                ttsReady = status == TextToSpeech.SUCCESS
                if (ttsReady) waiting?.let { speak(it) }
                waiting = null
            }
        }
    }

    fun stopSpeaking() {
        waiting = null
        tts?.stop()
    }

    private companion object {
        /** After this long without understanding anything, Lily gives up. */
        const val LISTEN_AGAIN_MS = 10_000L
        const val RESTART_MS = 300L
        /** SpeechRecognizer.ERROR_SERVER_DISCONNECTED, which has a name only from Android 12. */
        const val SERVER_DISCONNECTED = 11
    }
}
