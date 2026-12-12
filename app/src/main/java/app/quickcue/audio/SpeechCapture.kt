package app.quickcue.audio

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Continuous captions from Android's speech recognizer. The recognizer is built for single
 * utterances, so this restarts it after every result, pause or recoverable error. Must be used on
 * the main thread.
 *
 * @param onProblem (message, fatal): fatal means listening has stopped and won't restart by itself.
 */
class SpeechCapture(
    private val context: Context,
    private val onPartial: (String) -> Unit,
    private val onFinal: (String) -> Unit,
    private val onLevel: (Float) -> Unit,
    private val onProblem: (String?, Boolean) -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var running = false
    private var onDevice = false
    private var consecutiveErrors = 0

    fun start() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            onProblem("This phone has no speech recognition service. Use desk audio or typed notes.", true)
            return
        }
        running = true
        // Prefer the on-device recognizer: nothing leaves the phone and it works offline.
        onDevice = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        create()
        listen()
    }

    fun stop() {
        running = false
        handler.removeCallbacksAndMessages(null)
        recognizer?.let { runCatching { it.cancel() }; runCatching { it.destroy() } }
        recognizer = null
    }

    private fun create() {
        recognizer?.let { runCatching { it.destroy() } }
        recognizer = (if (onDevice && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        else SpeechRecognizer.createSpeechRecognizer(context)).apply { setRecognitionListener(listener) }
    }

    private fun listen() {
        if (!running) return
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            // Ask for long pauses before the recognizer gives up; meetings have gaps.
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 4000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 4000L)
        }
        runCatching { recognizer?.startListening(intent) }.onFailure { restart(1000) }
    }

    private fun restart(delayMs: Long) {
        if (!running) return
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ listen() }, delayMs)
    }

    private fun text(bundle: Bundle?) =
        bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) { onProblem(null, false) }
        override fun onBeginningOfSpeech() {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        // Reported as roughly -2 to 10 dB.
        override fun onRmsChanged(rmsdB: Float) = onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))

        override fun onPartialResults(partialResults: Bundle?) {
            text(partialResults).takeIf { it.isNotEmpty() }?.let(onPartial)
        }

        override fun onResults(results: Bundle?) {
            consecutiveErrors = 0
            text(results).takeIf { it.isNotEmpty() }?.let(onFinal)
            restart(50)
        }

        override fun onError(error: Int) {
            if (!running) return
            when (error) {
                // Nobody spoke: the normal case in a quiet moment. Just listen again.
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> restart(100)
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_CLIENT -> {
                    create(); restart(600)
                }
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    running = false
                    onProblem("Microphone permission is off.", true)
                }
                SpeechRecognizer.ERROR_AUDIO -> {
                    onProblem("The microphone is in use by another app. Trying again.", false)
                    create(); restart(3000)
                }
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER -> {
                    onProblem("Live captions need a connection on this phone right now. Trying again.", false)
                    restart(3000)
                }
                else -> {
                    // 12/13: the on-device language pack is missing. Fall back to the standard recognizer once.
                    if (onDevice && (error == 12 || error == 13 || error == 14)) {
                        onDevice = false
                        create(); restart(300)
                    } else if (++consecutiveErrors > 8) {
                        running = false
                        onProblem("Live captions stopped (speech service error $error). Tap the mic pill to try again, or use desk audio.", true)
                    } else {
                        create(); restart(1500L * consecutiveErrors)
                    }
                }
            }
        }
    }
}
