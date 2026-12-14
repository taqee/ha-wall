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
 * Push-to-talk voice command straight into Home Assistant's Assist pipeline, no Google services:
 * mic (16 kHz mono PCM) → websocket assist_pipeline/run (stt → intent → tts) → plays HA's TTS reply.
 * HA's own server-side VAD decides when you stopped talking. Nothing runs between sessions,
 * so it costs no RAM/CPU until the button is pressed.
 *
 * Callbacks arrive on the main thread.
 */
class Assist(
    private val context: Context,
    private val onState: (state: State, text: String?) -> Unit,
) : WebSocketListener() {

    enum class State { CONNECTING, LISTENING, THINKING, SPEAKING, DONE, ERROR }

    private val main = Handler(Looper.getMainLooper())
    private var ws: WebSocket? = null
    private var recorder: AudioRecord? = null
    @Volatile private var recording = false
    @Volatile private var handlerId = -1
    private var player: MediaPlayer? = null
    @Volatile private var awaitingAudio = false
    private var runId = 0
    @Volatile var active = false
        private set

    fun start() {
        if (active) { stop(); return }      // second press cancels
        val p = Prefs(context)
        if (!p.isConfigured || p.token.isEmpty()) {
            post(State.ERROR, "Set the access token in settings first")
            return
        }
        active = true
        awaitingAudio = false
        post(State.CONNECTING, null)
        val url = p.haUrl.replaceFirst("http", "ws") + "/api/websocket"
        ws = client.newWebSocket(Request.Builder().url(url).build(), this)
        // Safety net: never keep the mic open for more than 30 s.
        main.postDelayed({ if (active) finish(State.ERROR, "Timed out") }, 30_000)
    }

    fun stop() = finish(State.DONE, null)

    // ------------------------------------------------------------------ websocket

    override fun onMessage(webSocket: WebSocket, text: String) {
        val msg = runCatching { JSONObject(text) }.getOrNull() ?: return
        val p = Prefs(context)
        when (msg.optString("type")) {
            "auth_required" -> webSocket.send(JSONObject().put("type", "auth").put("access_token", p.token).toString())
            "auth_ok" -> {
                runId = 1
                val run = JSONObject()
                    .put("id", runId)
                    .put("type", "assist_pipeline/run")
                    .put("start_stage", "stt")
                    .put("end_stage", "tts")
                    .put("input", JSONObject().put("sample_rate", SAMPLE_RATE))
                p.assistPipeline.takeIf { it.isNotBlank() }?.let { run.put("pipeline", it) }
                conversationId?.let { run.put("conversation_id", it) }
                webSocket.send(run.toString())
            }
            "auth_invalid" -> finish(State.ERROR, "Token rejected by Home Assistant")
            "result" -> if (!msg.optBoolean("success", true)) {
                finish(State.ERROR, msg.optJSONObject("error")?.optString("message") ?: "Assist failed")
            }
            "event" -> onEvent(msg.optJSONObject("event") ?: return)
        }
    }

    private fun onEvent(ev: JSONObject) {
        val data = ev.optJSONObject("data")
        when (ev.optString("type")) {
            "run-start" -> {
                handlerId = data?.optJSONObject("runner_data")?.optInt("stt_binary_handler_id", -1) ?: -1
                if (handlerId < 0) { finish(State.ERROR, "No audio handler from HA"); return }
                startMic()
            }
            "stt-vad-end" -> stopMic()
            "stt-end" -> {
                stopMic()
                val heard = data?.optJSONObject("stt_output")?.optString("text").orEmpty()
                post(State.THINKING, heard.ifBlank { null })
            }
            "intent-end" -> {
                val out = data?.optJSONObject("intent_output")
                out?.optString("conversation_id")?.takeIf { it.isNotBlank() }?.let { conversationId = it }
                val speech = out?.optJSONObject("response")?.optJSONObject("speech")
                    ?.optJSONObject("plain")?.optString("speech").orEmpty()
                if (speech.isNotBlank()) post(State.THINKING, speech)
            }
            "tts-end" -> {
                val url = data?.optJSONObject("tts_output")?.optString("url").orEmpty()
                if (url.isNotBlank()) awaitingAudio = true
                if (url.isNotBlank()) play(if (url.startsWith("http")) url else Prefs(context).haUrl + url)
            }
            "run-end" -> if (!awaitingAudio) finish(State.DONE, null)
            "error" -> finish(State.ERROR, data?.optString("message") ?: "Assist error")
        }
    }

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: okhttp3.Response?) {
        if (active) finish(State.ERROR, "Connection failed: ${t.message}")
    }

    // ------------------------------------------------------------------ audio

    @SuppressLint("MissingPermission")   // checked by the caller (KioskActivity asks for RECORD_AUDIO)
    private fun startMic() {
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, CHUNK * 4))
        } catch (e: Exception) {
            finish(State.ERROR, "Microphone unavailable"); return
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); finish(State.ERROR, "Microphone unavailable"); return }
        recorder = rec
        recording = true
        rec.startRecording()
        post(State.LISTENING, null)
        Thread({
            val buf = ByteArray(CHUNK)
            val prefix = byteArrayOf(handlerId.toByte())
            while (recording) {
                val n = rec.read(buf, 0, buf.size)
                if (n > 0) ws?.send((prefix + buf.copyOf(n)).toByteString())
            }
            // An empty message (just the handler id) tells HA the audio stream ended.
            ws?.send(ByteString.of(handlerId.toByte()))
        }, "assist-mic").start()
    }

    private fun stopMic() {
        if (!recording) return
        recording = false
        recorder?.let { r -> runCatching { r.stop() }; r.release() }
        recorder = null
    }

    private fun play(url: String) {
        main.post {
            post(State.SPEAKING, null)
            runCatching {
                player = MediaPlayer().apply {
                    setAudioAttributes(AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    setDataSource(url)
                    setOnPreparedListener { it.start() }
                    setOnCompletionListener { finish(State.DONE, null) }
                    setOnErrorListener { _, _, _ -> finish(State.DONE, null); true }
                    prepareAsync()
                }
            }.onFailure { finish(State.DONE, null) }
        }
    }

    private fun finish(state: State, text: String?) {
        main.post {
            if (!active) return@post
            active = false
            awaitingAudio = false
            if (state == State.ERROR) Log.w(TAG, "Assist: $text")
            main.removeCallbacksAndMessages(null)
            stopMic()
            player?.let { runCatching { it.stop() }; it.release() }
            player = null
            ws?.close(1000, null)
            ws = null
            onState(state, text)
        }
    }

    private fun post(state: State, text: String?) = main.post { if (active || state == State.ERROR) onState(state, text) }

    companion object {
        private const val TAG = "Assist"
        private const val SAMPLE_RATE = 16_000
        private const val CHUNK = 2_048        // 64 ms of 16-bit mono audio

        /** Kept for follow-up questions within the same app run. */
        @Volatile private var conversationId: String? = null

        private val client by lazy {
            OkHttpClient.Builder().readTimeout(0, TimeUnit.MILLISECONDS).build()
        }
    }
}
