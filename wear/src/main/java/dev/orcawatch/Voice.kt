package dev.orcawatch

import android.app.Activity
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log

/** Hears and speaks inside the app, so the character can do both. Logs outcomes only, never words. */
class Voice(private val activity: Activity, private val onChange: () -> Unit, private val onWord: () -> Unit, private val onLevel: (Float) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val audio = activity.applicationContext.getSystemService(AudioManager::class.java)
    private var focusRequest: AudioFocusRequest? = null
    private var focusMode = 0
    private var hasFocus = false
    @Volatile
    private var closed = false
    private var recognizer: SpeechRecognizer? = null
    private var listenTimeout: Runnable? = null
    private var speakTimeout: Runnable? = null
    private var ttsReady = false
    private var ttsFailed = false
    private var lastTtsFailureMs: Long? = null
    @Volatile
    private var utterance = 0
    private var waiting: String? = null
    private var tts: TextToSpeech? = null
    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        main.post {
            if (closed) return@post
            if (shouldStopForAudioFocusLoss(change)) {
                var changed = false
                if (listening) {
                    stopListening()
                    changed = true
                }
                if (speaking || waiting != null) {
                    hush()
                    changed = true
                }
                if (hasFocus) abandonFocus()
                if (changed) onChange()
            }
        }
    }

    var listening = false
        private set
    var speaking = false
        private set

    /** Words made out so far while listening. */
    var partial = ""
        private set

    val canListen: Boolean get() = SpeechRecognizer.isRecognitionAvailable(activity)

    private fun isTtsBlocked(): Boolean =
        ttsFailed && !canRetryTtsInit(lastTtsFailureMs, SystemClock.elapsedRealtime())

    private fun markTtsFailed() {
        ttsReady = false
        ttsFailed = true
        lastTtsFailureMs = SystemClock.elapsedRealtime()
    }

    private fun ensureTts(): TextToSpeech? {
        if (closed || isTtsBlocked()) return null
        tts?.let { return it }
        ttsFailed = false
        val ref = arrayOfNulls<TextToSpeech>(1)
        val engine = try {
            TextToSpeech(activity.applicationContext) { status ->
                main.post {
                    val created = ref[0]
                    if (closed || created == null || tts !== created) return@post
                    ready(status == TextToSpeech.SUCCESS)
                }
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "tts init failed: ${e.javaClass.simpleName}")
            markTtsFailed()
            waiting = null
            afterSaying = null
            onChange()
            return null
        }
        ref[0] = engine
        tts = engine
        return engine
    }

    private fun clearSpeakTimeout() {
        speakTimeout?.let(main::removeCallbacks)
        speakTimeout = null
    }

    private fun scheduleSpeakTimeout(id: String) {
        clearSpeakTimeout()
        val timeout = Runnable {
            if (!closed && speaking && utterance.toString() == id) {
                Log.i(TAG, "tts watchdog timeout")
                speakTimeout = null
                utterance++
                speaking = false
                afterSaying = null
                try {
                    tts?.stop()
                } catch (e: RuntimeException) {
                    Log.w(TAG, "tts stop failed: ${e.javaClass.simpleName}")
                }
                if (!listening) abandonFocus()
                onChange()
            }
        }
        speakTimeout = timeout
        main.postDelayed(timeout, SPEAK_TIMEOUT_MS)
    }

    private fun ready(works: Boolean) {
        val engine = tts
        if (!works || engine == null) {
            markTtsFailed()
            tts = null
            waiting = null
            afterSaying = null
            clearSpeakTimeout()
            if (engine != null) runCatching { engine.shutdown() }
            onChange()
            return
        }
        try {
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) = ifCurrent(id) { speaking = true }

                override fun onRangeStart(id: String?, start: Int, end: Int, frame: Int) {
                    if (id != null && id == utterance.toString() && !closed) {
                        main.post {
                            if (!closed && speaking && id == utterance.toString()) {
                                scheduleSpeakTimeout(id)
                                onWord()
                            }
                        }
                    }
                }

                override fun onDone(id: String?) = ifCurrent(id, abandonAndClear = true) {
                    clearSpeakTimeout()
                    speaking = false
                    if (!listening) abandonFocus()
                    afterSaying?.let { then ->
                        val doneUtterance = utterance
                        main.post {
                            if (!closed && utterance == doneUtterance && afterSaying === then) {
                                afterSaying = null
                                then()
                            }
                        }
                    }
                }

                override fun onStop(id: String?, interrupted: Boolean) = ifCurrent(id, abandonAndClear = true) {
                    clearSpeakTimeout()
                    speaking = false
                    afterSaying = null
                    if (!listening) abandonFocus()
                }

                override fun onError(utteranceId: String?, errorCode: Int) = ifCurrent(utteranceId, abandonAndClear = true) {
                    clearSpeakTimeout()
                    speaking = false
                    afterSaying = null
                    if (!listening) abandonFocus()
                }

                @Deprecated("Still abstract in the platform class")
                override fun onError(id: String?) = ifCurrent(id, abandonAndClear = true) {
                    clearSpeakTimeout()
                    speaking = false
                    afterSaying = null
                    if (!listening) abandonFocus()
                }
            })
        } catch (e: RuntimeException) {
            Log.w(TAG, "tts listener setup failed: ${e.javaClass.simpleName}")
            markTtsFailed()
            tts = null
            waiting = null
            afterSaying = null
            clearSpeakTimeout()
            runCatching { engine.shutdown() }
            onChange()
            return
        }
        ttsReady = true
        ttsFailed = false
        lastTtsFailureMs = null
        val queued = waiting
        waiting = null
        if (queued != null) speakNow(queued)
    }

    private fun ifCurrent(id: String?, abandonAndClear: Boolean = false, change: () -> Unit) {
        if (id == null) {
            main.post {
                if (!closed) {
                    if (abandonAndClear) {
                        clearSpeakTimeout()
                        speaking = false
                        afterSaying = null
                        if (!listening) abandonFocus()
                    }
                    onChange()
                }
            }
            return
        }
        main.post {
            if (closed) return@post
            if (id == utterance.toString()) {
                change()
                onChange()
            }
        }
    }

    private fun requestFocus(gainType: Int) {
        val manager = audio ?: return
        if (hasFocus && focusMode == gainType) return
        if (hasFocus) abandonFocus()
        val cached = focusRequest
        val request = if (focusMode == gainType && cached != null) {
            cached
        } else {
            AudioFocusRequest.Builder(gainType)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setOnAudioFocusChangeListener(focusListener, main)
                .build()
                .also {
                    focusRequest = it
                    focusMode = gainType
                }
        }
        try {
            hasFocus = manager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } catch (e: RuntimeException) {
            Log.w(TAG, "audio focus request failed: ${e.javaClass.simpleName}")
            hasFocus = false
        }
    }

    private fun abandonFocus() {
        if (!hasFocus) return
        hasFocus = false
        val request = focusRequest ?: return
        val manager = audio ?: return
        try {
            manager.abandonAudioFocusRequest(request)
        } catch (e: RuntimeException) {
            Log.w(TAG, "audio focus abandon failed: ${e.javaClass.simpleName}")
        }
    }

    /** Runs once, after the next thing said has been said to its end. */
    var afterSaying: (() -> Unit)? = null

    fun say(text: String): Boolean {
        if (closed || listening || isTtsBlocked()) return false
        afterSaying = null
        if (!ttsReady) {
            waiting = text
            if (ensureTts() != null) return true
            if (waiting == text) waiting = null
            return false
        }
        return speakNow(text)
    }

    private fun speakNow(text: String): Boolean {
        if (closed || listening || isTtsBlocked()) return false
        val engine = tts ?: return false
        requestFocus(audioFocusGainFor(listening = false))
        val id = (++utterance).toString()
        clearSpeakTimeout()
        val result = try {
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, id)
        } catch (e: RuntimeException) {
            Log.w(TAG, "tts speak failed: ${e.javaClass.simpleName}")
            TextToSpeech.ERROR
        }
        if (result == TextToSpeech.SUCCESS) {
            speaking = true
            scheduleSpeakTimeout(id)
            return true
        }
        speaking = false
        afterSaying = null
        if (!listening) abandonFocus()
        onChange()
        return false
    }

    fun hush() {
        utterance++
        clearSpeakTimeout()
        afterSaying = null
        waiting = null
        try {
            tts?.stop()
        } catch (e: RuntimeException) {
            Log.w(TAG, "tts stop failed: ${e.javaClass.simpleName}")
        }
        speaking = false
        if (!listening) abandonFocus()
    }

    /** Listens once. [onHeard] gets null when nothing was made out; [onBroken] means to try another way. */
    fun listen(onHeard: (String?) -> Unit, onBroken: () -> Unit) {
        if (closed) return
        hush()
        stopListening()
        val ear = try {
            SpeechRecognizer.createSpeechRecognizer(activity)
        } catch (e: RuntimeException) {
            Log.w(TAG, "speech recognizer unavailable: ${e.javaClass.simpleName}")
            return onBroken()
        }
        recognizer = ear
        listening = true
        partial = ""
        fun finish(then: () -> Unit) {
            if (recognizer !== ear) return
            stopListening()
            then()
            if (!closed) onChange()
        }
        ear.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) = finish { onHeard(best(results)) }

            override fun onPartialResults(results: Bundle?) {
                if (recognizer !== ear) return
                partial = best(results) ?: return
                onChange()
            }

            override fun onRmsChanged(decibels: Float) {
                if (recognizer === ear && decibels.isFinite()) onLevel(((decibels + 2) / 12).coerceIn(0f, 1f))
            }

            override fun onError(error: Int) {
                Log.i(TAG, "speech error=$error")
                val silent = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                finish { if (silent) onHeard(null) else onBroken() }
            }

            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(type: Int, params: Bundle?) = Unit
        })
        val timeout = Runnable {
            if (recognizer === ear) {
                Log.i(TAG, "speech watchdog timeout")
                finish { onHeard(null) }
            }
        }
        listenTimeout = timeout
        main.postDelayed(timeout, LISTEN_TIMEOUT_MS)
        requestFocus(audioFocusGainFor(listening = true))
        try {
            ear.startListening(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true),
            )
        } catch (e: RuntimeException) {
            Log.w(TAG, "speech start failed: ${e.javaClass.simpleName}")
            stopListening()
            onBroken()
            if (!closed) onChange()
            return
        }
        onChange()
    }

    private fun best(results: Bundle?): String? =
        results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }

    fun stopListening() {
        listenTimeout?.let(main::removeCallbacks)
        listenTimeout = null
        val ear = recognizer
        recognizer = null
        listening = false
        partial = ""
        try {
            ear?.cancel()
        } catch (e: RuntimeException) {
            Log.w(TAG, "speech cancel failed: ${e.javaClass.simpleName}")
        }
        try {
            ear?.destroy()
        } catch (e: RuntimeException) {
            Log.w(TAG, "speech destroy failed: ${e.javaClass.simpleName}")
        }
        if (!speaking) abandonFocus()
    }

    fun close() {
        closed = true
        clearSpeakTimeout()
        listenTimeout?.let(main::removeCallbacks)
        listenTimeout = null
        main.removeCallbacksAndMessages(null)
        stopListening()
        hush()
        abandonFocus()
        focusRequest = null
        focusMode = 0
        ttsReady = false
        ttsFailed = false
        lastTtsFailureMs = null
        val engine = tts
        tts = null
        try {
            engine?.setOnUtteranceProgressListener(null)
        } catch (e: RuntimeException) {
            Log.w(TAG, "tts listener clear failed: ${e.javaClass.simpleName}")
        }
        try {
            engine?.shutdown()
        } catch (e: RuntimeException) {
            Log.w(TAG, "tts shutdown failed: ${e.javaClass.simpleName}")
        }
    }

    internal companion object {
        const val TAG = "OrcaWatch"
        const val LISTEN_TIMEOUT_MS = 20_000L
        const val SPEAK_TIMEOUT_MS = 30_000L
        const val TTS_RETRY_COOLDOWN_MS = 15_000L

        internal fun canRetryTtsInit(
            lastFailureMs: Long?,
            nowMs: Long,
            cooldownMs: Long = TTS_RETRY_COOLDOWN_MS,
        ): Boolean =
            lastFailureMs == null || nowMs < lastFailureMs || nowMs - lastFailureMs >= cooldownMs

        internal fun audioFocusGainFor(listening: Boolean): Int =
            if (listening) AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
            else AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK

        internal fun shouldStopForAudioFocusLoss(focusChange: Int): Boolean =
            focusChange == AudioManager.AUDIOFOCUS_LOSS ||
                focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
    }
}
