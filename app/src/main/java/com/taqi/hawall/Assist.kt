package com.taqi.hawall

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Voice commands straight into Home Assistant's Assist pipeline, no Google services, one per process.
 *
 *  - Push-to-talk (mic button / command_assist): mic → assist_pipeline/run stt→tts → plays HA's reply.
 *  - Wake word (optional, off by default): the mic streams to HA continuously and HA's own wake word
 *    engine (openWakeWord add-on) listens, so the tablet runs no model and uses ~no RAM. When HA hears
 *    the wake word the same run continues into stt → intent → tts.
 *
 * Audio: 16 kHz mono 16-bit PCM, binary frames prefixed with the run's stt_binary_handler_id.
 * HA's VAD decides when you stopped talking. All callbacks to [ui] arrive on the main thread.
 */
object Assist : WebSocketListener() {

    enum class State { IDLE, CONNECTING, LISTENING, THINKING, SPEAKING, DONE, ERROR }

    private const val TAG = "Assist"
    private const val SAMPLE_RATE = 16_000
    private const val CHUNK = 2_048                 // 64 ms
    private const val WAKE_TIMEOUT_S = 3_600        // one wake run per hour max, then a fresh one

    /** Set by KioskActivity while it's alive. */
    @Volatile var ui: ((State, String?) -> Unit)? = null
    /** Called (main thread) when the wake word fires, so the screen can be woken. */
    @Volatile var onWake: (() -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private val client by lazy { OkHttpClient.Builder().readTimeout(0, TimeUnit.MILLISECONDS).build() }
    private lateinit var app: Context

    private var ws: WebSocket? = null
    private var recorder: AudioRecord? = null
    @Volatile private var micRunning = false
    @Volatile private var handlerId = -1          // -1 = don't send audio
    private var player: MediaPlayer? = null
    @Volatile private var awaitingAudio = false
    @Volatile private var conversationId: String? = null
    @Volatile private var wakeEnabled = false
    @Volatile private var stage = State.IDLE      // what the current run is doing
    @Volatile private var wakeRun = false         // current run started at wake_word
    private var retryMs = 2_000L

    fun init(context: Context) { app = context.applicationContext }

    /** Mic button. During a voice command it cancels; otherwise starts listening right away. */
    fun pushToTalk() = main.post {
        val busy = stage != State.IDLE && !waitingForWake
        if (busy) {
            endRun(State.DONE, null)
            return@post
        }
        closeRun()
        beginRun(wake = false)
    }

    /** Turns the always-listening wake word on/off (SensorService). */
    fun setWake(enabled: Boolean) = main.post {
        wakeEnabled = enabled
        if (enabled && stage == State.IDLE) beginRun(wake = true)
        if (!enabled && wakeRun) { closeRun(); stopMic(); stage = State.IDLE }
    }

    @Volatile private var waitingForWake = false

    private fun beginRun(wake: Boolean) {
        val p = Prefs(app)
        if (!p.isConfigured || p.token.isEmpty()) {
            emit(State.ERROR, "Set the access token in settings first"); return
        }
        wakeRun = wake
        waitingForWake = wake
        awaitingAudio = false
        stage = State.CONNECTING
        if (!wake) emit(State.CONNECTING, null)
        val url = p.haUrl.replaceFirst("http", "ws") + "/api/websocket"
        ws = client.newWebSocket(Request.Builder().url(url).build(), this)
        if (!wake) main.postDelayed(pttTimeout, 30_000)   // never keep a push-to-talk open > 30 s
    }

    private val pttTimeout = Runnable { if (!waitingForWake && stage != State.IDLE) endRun(State.ERROR, "Timed out") }

    // ------------------------------------------------------------------ websocket (OkHttp thread)

    override fun onMessage(webSocket: WebSocket, text: String) {
        if (webSocket !== ws) return
        val msg = runCatching { JSONObject(text) }.getOrNull() ?: return
        val p = Prefs(app)
        when (msg.optString("type")) {
            "auth_required" -> webSocket.send(JSONObject().put("type", "auth").put("access_token", p.token).toString())
            "auth_ok" -> {
                val input = JSONObject().put("sample_rate", SAMPLE_RATE)
                if (wakeRun) input.put("timeout", WAKE_TIMEOUT_S)
                val run = JSONObject()
                    .put("id", 1)
                    .put("type", "assist_pipeline/run")
                    .put("start_stage", if (wakeRun) "wake_word" else "stt")
                    .put("end_stage", "tts")
                    .put("input", input)
                if (wakeRun) run.put("timeout", WAKE_TIMEOUT_S + 120)   // whole-run limit (HA default 300 s)
                p.assistPipeline.takeIf { it.isNotBlank() }?.let { run.put("pipeline", it) }
                conversationId?.let { run.put("conversation_id", it) }
                webSocket.send(run.toString())
            }
            "auth_invalid" -> endRun(State.ERROR, "Token rejected by Home Assistant")
            "result" -> if (!msg.optBoolean("success", true)) {
                endRun(State.ERROR, msg.optJSONObject("error")?.optString("message") ?: "Assist failed")
            }
            "event" -> onEvent(msg.optJSONObject("event") ?: return)
        }
    }

    private fun onEvent(ev: JSONObject) {
        val data = ev.optJSONObject("data")
        when (ev.optString("type")) {
            "run-start" -> {
                handlerId = data?.optJSONObject("runner_data")?.optInt("stt_binary_handler_id", -1) ?: -1
                if (handlerId < 0) { endRun(State.ERROR, "No audio handler from HA"); return }
                main.post {
                    retryMs = 2_000L
                    if (!startMic()) return@post
                    if (!wakeRun) { stage = State.LISTENING; emit(State.LISTENING, null) }
                }
            }
            "wake_word-end" -> main.post {
                waitingForWake = false
                stage = State.LISTENING
                onWake?.invoke()
                emit(State.LISTENING, null)
                main.postDelayed(pttTimeout, 30_000)
            }
            "stt-vad-end", "stt-end" -> {
                handlerId = -1     // stop sending; mic stays open only in wake mode
                if (ev.optString("type") == "stt-end") {
                    val heard = data?.optJSONObject("stt_output")?.optString("text").orEmpty()
                    main.post { stage = State.THINKING; emit(State.THINKING, heard.ifBlank { null }) }
                    if (!wakeEnabled) main.post { stopMic() }
                    endAudioStream()
                }
            }
            "intent-end" -> {
                val out = data?.optJSONObject("intent_output")
                out?.optString("conversation_id")?.takeIf { it.isNotBlank() }?.let { conversationId = it }
                val speech = out?.optJSONObject("response")?.optJSONObject("speech")
                    ?.optJSONObject("plain")?.optString("speech").orEmpty()
                if (speech.isNotBlank()) main.post { emit(State.THINKING, speech) }
            }
            "tts-end" -> {
                val url = data?.optJSONObject("tts_output")?.optString("url").orEmpty()
                if (url.isNotBlank()) {
                    awaitingAudio = true
                    play(if (url.startsWith("http")) url else Prefs(app).haUrl + url)
                }
            }
            "run-end" -> if (!awaitingAudio) endRun(State.DONE, null)
            "error" -> {
                val code = data?.optString("code").orEmpty()
                // A wake run that simply timed out (or HA restarted) just starts again quietly.
                if (waitingForWake) endRun(State.IDLE, null)
                else endRun(State.ERROR, data?.optString("message") ?: code.ifBlank { "Assist error" })
                if (code == "wake-engine-missing" || code == "wake-provider-missing") {
                    Log.w(TAG, "No wake word engine in the pipeline; wake word disabled until restart")
                    wakeEnabled = false
                }
            }
        }
    }

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: okhttp3.Response?) {
        if (webSocket !== ws) return
        if (waitingForWake) endRun(State.IDLE, null) else endRun(State.ERROR, "Connection failed: ${t.message}")
    }

    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
        if (webSocket === ws && waitingForWake) endRun(State.IDLE, null)
    }

    // ------------------------------------------------------------------ audio

    private fun endAudioStream() {
        // A frame holding only the handler id tells HA the audio stream ended.
        lastHandler.takeIf { it >= 0 }?.let { ws?.send(ByteString.of(it.toByte())) }
    }

    @Volatile private var lastHandler = -1

    @SuppressLint("MissingPermission")   // KioskActivity / SettingsActivity ask for RECORD_AUDIO
    private fun startMic(): Boolean {
        lastHandler = handlerId
        if (micRunning) return true
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, CHUNK * 4))
        } catch (e: Exception) { null }
        if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
            rec?.release()
            wakeEnabled = false
            endRun(State.ERROR, "Microphone unavailable (permission?)")
            return false
        }
        recorder = rec
        micRunning = true
        rec.startRecording()
        Thread({
            val buf = ByteArray(CHUNK)
            while (micRunning) {
                val n = rec.read(buf, 0, buf.size)
                val id = handlerId
                if (n > 0 && id >= 0) {
                    lastHandler = id
                    ws?.send((byteArrayOf(id.toByte()) + buf.copyOf(n)).toByteString())
                }
            }
            runCatching { rec.stop() }
            rec.release()
        }, "assist-mic").start()
        return true
    }

    private fun stopMic() {
        micRunning = false
        recorder = null
    }

    private fun play(url: String) = main.post {
        stage = State.SPEAKING
        emit(State.SPEAKING, null)
        runCatching {
            player = MediaPlayer().apply {
                setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                setDataSource(url)
                setOnPreparedListener { it.start() }
                setOnCompletionListener { endRun(State.DONE, null) }
                setOnErrorListener { _, _, _ -> endRun(State.DONE, null); true }
                prepareAsync()
            }
        }.onFailure { endRun(State.DONE, null) }
    }

    // ------------------------------------------------------------------ lifecycle

    private fun closeRun() {
        handlerId = -1
        main.removeCallbacks(pttTimeout)
        player?.let { runCatching { it.stop() }; it.release() }
        player = null
        awaitingAudio = false
        ws?.let { runCatching { it.close(1000, null) } }
        ws = null
    }

    /** Ends the current run, tells the UI, and re-arms the wake word if it's on. */
    private fun endRun(state: State, text: String?) = main.post {
        if (stage == State.IDLE && state != State.ERROR) return@post
        val wasWaiting = waitingForWake
        closeRun()
        stage = State.IDLE
        waitingForWake = false
        if (state == State.ERROR) Log.w(TAG, "Assist: $text")
        if (!wasWaiting && state != State.IDLE) emit(state, text)
        if (wakeEnabled) {
            // Quick re-arm after a command; back off on repeated failures (HA down etc.).
            val delay = if (state == State.IDLE || state == State.ERROR) retryMs.also { retryMs = (retryMs * 2).coerceAtMost(60_000) } else 500L
            main.postDelayed({ if (wakeEnabled && stage == State.IDLE) beginRun(wake = true) }, delay)
        } else {
            stopMic()
        }
    }

    private fun emit(state: State, text: String?) { ui?.invoke(state, text) }
}
