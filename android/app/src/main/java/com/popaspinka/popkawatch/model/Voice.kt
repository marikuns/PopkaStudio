// Voice.kt — the Agent's question by voice (the watch's side: firmware/PopkaWatch/voice.h). A hold on the watch face
// turns its microphones on and the watch makes a visit with two more characteristics: Link.voice (it notifies the
// voice) and Link.text (the phone writes the words back).
//
// Two speech engines (VoiceConfig.stt):
//   - Soniox (cloud WebSocket, stt-rt-v6, one-way translation to English) — the iOS app's flow;
//   - Android speech recognition (SpeechRecognizer with EXTRA_AUDIO_SOURCE pipe, Android 13+), no key.
// Two answer providers (VoiceConfig.llm):
//   - Ollama on the user's computer (agent.json fallback);
//   - any OpenAI-compatible /v1/chat/completions API with a Bearer key (OpenAI, OpenRouter, local servers,
//     OpenClaw — enable gateway.http.endpoints.chatCompletions; model openclaw/default; key = gateway token).
//
// Every session is logged: to voice.txt (the iOS-compatible file) and to VoiceJournal (shown in the app).
package com.popaspinka.popkawatch.model

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.audio.AudioSource
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerResponse
import com.google.mlkit.genai.speechrecognition.speechRecognizerRequest
import com.google.mlkit.genai.speechrecognition.SpeechRecognizer as MlSpeechRecognizer
import com.popaspinka.popkawatch.ble.WatchLinkService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

private val json = Json { ignoreUnknownKeys = true; isLenient = true }
private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

// OkHttp clients kept once: the WebSocket has no read timeout (a session may wait for the hold); the API calls have
// generous timeouts (a cloud model or an OpenClaw agent run may think for a while).
private object VoiceHttp {
    val ws: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()
    val api: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(120, TimeUnit.SECONDS)
        .build()
    val llm: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .build()
    val sse: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .build()
    val draft: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .build()
}

object VoicePrompts {
    const val SYSTEM = "You are a voice assistant on a small watch. Always answer in English, whatever the language " +
        "of the question, in one or two short sentences, no longer than 100 characters. No lists, markdown, emoji or " +
        "preamble. If you don't know, say so briefly."
    const val DRAFTER = "Translate the user's Russian speech fragment into English. It may be cut mid-sentence: " +
        "translate only what is there, do not finish it. Output only the English."
    const val WATCH_MAX = 160 // characters: the watch shows ~5 lines of the answer
}

interface VoiceSession {
    val closed: Boolean
    val began: Boolean
    fun packet(p: ByteArray)
    fun prepare()
    fun cancel(why: String = "the watch went away")
    fun note(s: String)
}

interface LlmProvider {
    val label: String
    val supportsDraft: Boolean
    val completesRun: Boolean // an agent (OpenClaw): let its run finish rather than drop the connection at 160 chars
    val configError: String?
    suspend fun draft(text: String): String
    suspend fun stream(q: String, onPiece: suspend (String) -> Boolean)
    fun cancel()
}

private fun parseJsonError(o: JsonObject): String? {
    val e = o["error"] ?: return null
    if (e is JsonNull) return null
    return when (e) {
        is JsonObject -> (e["message"] as? JsonPrimitive)?.contentOrNull ?: e.toString()
        is JsonPrimitive -> e.contentOrNull ?: e.toString()
        else -> e.toString()
    }
}

private fun httpError(code: Int, body: String?): String {
    if (!body.isNullOrBlank()) {
        try {
            val o = json.parseToJsonElement(body).jsonObject
            parseJsonError(o)?.let { return "HTTP $code: $it" }
        } catch (_: Exception) {
        }
        return "HTTP $code: ${body.trim().take(200)}"
    }
    return "HTTP $code"
}

private fun messages(system: String, user: String): JsonArray = buildJsonArray {
    addJsonObject {
        put("role", "system")
        put("content", system)
    }
    addJsonObject {
        put("role", "user")
        put("content", user)
    }
}

// ---------- Ollama (/api/chat, the iOS app's agent.json way) ----------

private class OllamaProvider(private val base: String, private val modelName: String) : LlmProvider {
    private val endpoint = base.trim().trimEnd('/')
    override val label: String = "Ollama $modelName"
    override val supportsDraft: Boolean = true
    override val completesRun: Boolean = false
    override val configError: String? = when {
        endpoint.isBlank() -> "Ollama URL is not set (Settings → Agent)"
        endpoint.toHttpUrlOrNull() == null -> "Invalid Ollama URL"
        modelName.isBlank() -> "Ollama model is not set (Settings → Agent)"
        else -> null
    }
    @Volatile private var streamCall: Call? = null
    @Volatile private var draftCall: Call? = null

    override fun cancel() {
        try { streamCall?.cancel() } catch (_: Exception) { }
        try { draftCall?.cancel() } catch (_: Exception) { }
    }

    override suspend fun draft(ru: String): String = withContext(Dispatchers.IO) {
        if (configError != null) throw IOException(configError)
        val body = buildJsonObject {
            put("model", modelName)
            put("stream", false)
            put("keep_alive", "24h")
            put("messages", messages(VoicePrompts.DRAFTER, ru))
            putJsonObject("options") {
                put("num_predict", 60)
                put("temperature", 0)
            }
        }.toString()
        val req = Request.Builder()
            .url("$endpoint/api/chat")
            .post(body.toRequestBody(JSON_MEDIA))
            .build()
        val call = VoiceHttp.draft.newCall(req)
        draftCall = call
        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) throw IOException(httpError(resp.code, resp.body?.string()))
                val text = resp.body?.string() ?: return@use ""
                val o = try { json.parseToJsonElement(text).jsonObject } catch (_: Exception) { return@use "" }
                val c = ((o["message"] as? JsonObject)?.get("content") as? JsonPrimitive)?.contentOrNull ?: ""
                c.trim { it.isWhitespace() || it in "\"«»" }
            }
        } finally {
            draftCall = null
        }
    }

    override suspend fun stream(q: String, onPiece: suspend (String) -> Boolean) = withContext(Dispatchers.IO) {
        if (configError != null) throw IOException(configError)
        val body = buildJsonObject {
            put("model", modelName)
            put("stream", true)
            put("keep_alive", "24h")
            put("messages", messages(VoicePrompts.SYSTEM, q))
            putJsonObject("options") {
                put("num_predict", 80)
                put("temperature", 0.3)
            }
        }.toString()
        val req = Request.Builder()
            .url("$endpoint/api/chat")
            .post(body.toRequestBody(JSON_MEDIA))
            .build()
        val call = VoiceHttp.api.newCall(req)
        streamCall = call
        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) throw IOException(httpError(resp.code, resp.body?.string()))
                val source = resp.body?.source() ?: throw IOException("Ollama: empty answer")
                while (true) {
                    val line = source.readUtf8Line() ?: break
                    if (line.isBlank()) continue
                    val o = try { json.parseToJsonElement(line).jsonObject } catch (_: Exception) { continue }
                    (o["error"] as? JsonPrimitive)?.contentOrNull?.let { throw IOException("Ollama: $it") }
                    val c = ((o["message"] as? JsonObject)?.get("content") as? JsonPrimitive)?.contentOrNull
                    if (!c.isNullOrEmpty()) {
                        if (!onPiece(c)) {
                            call.cancel()
                            break
                        }
                    }
                    if ((o["done"] as? JsonPrimitive)?.booleanOrNull == true) break
                }
            }
        } finally {
            streamCall = null
        }
    }
}

// ---------- OpenAI-compatible /v1/chat/completions (OpenAI, OpenRouter, OpenClaw, local servers) ----------

private class OpenAiCompatProvider(cfg: VoiceConfig) : LlmProvider {
    private val base = cfg.baseUrl.trim().trimEnd('/')
    private val modelName = cfg.model.trim()
    private val key = cfg.apiKey.trim()
    private val conv = cfg.conversationId.trim()
    private val openClaw = modelName.lowercase().startsWith("openclaw") || base.contains(":18789")
    override val label: String = "OpenAI $modelName @ ${cfg.openAiHost}"
    override val supportsDraft: Boolean = !openClaw
    override val completesRun: Boolean = openClaw
    override val configError: String? = when {
        base.isBlank() -> "API base URL is not set (Settings → Agent)"
        "$base/chat/completions".toHttpUrlOrNull() == null -> "Invalid API base URL"
        modelName.isBlank() -> "Model is not set (Settings → Agent)"
        base.contains("api.openai.com") && key.isBlank() -> "OpenAI API key is not set (Settings → Agent)"
        else -> null
    }
    @Volatile private var streamCall: Call? = null
    @Volatile private var draftCall: Call? = null

    override fun cancel() {
        try { streamCall?.cancel() } catch (_: Exception) { }
        try { draftCall?.cancel() } catch (_: Exception) { }
    }

    private fun request(stream: Boolean, system: String, user: String, maxTokens: Int?, temperature: Double?): Request {
        val body = buildJsonObject {
            put("model", modelName)
            put("stream", stream)
            put("messages", messages(system, user))
            if (conv.isNotBlank()) put("user", "conv:$conv")
            if (maxTokens != null) put("max_completion_tokens", maxTokens)
            if (temperature != null) put("temperature", temperature)
        }.toString()
        val b = Request.Builder()
            .url("$base/chat/completions")
            .post(body.toRequestBody(JSON_MEDIA))
            .header("Content-Type", "application/json")
        if (key.isNotBlank()) b.header("Authorization", "Bearer $key")
        if (stream) b.header("Accept", "text/event-stream")
        return b.build()
    }

    override suspend fun draft(ru: String): String = withContext(Dispatchers.IO) {
        if (configError != null) throw IOException(configError)
        val req = request(false, VoicePrompts.DRAFTER, ru, maxTokens = 60, temperature = 0.0)
        val call = VoiceHttp.draft.newCall(req)
        draftCall = call
        try {
            call.execute().use { resp ->
                val text = resp.body?.string()
                if (!resp.isSuccessful) throw IOException(httpError(resp.code, text))
                val root = try { json.parseToJsonElement(text ?: "").jsonObject } catch (_: Exception) { return@use "" }
                parseJsonError(root)?.let { throw IOException(it) }
                val choice = (root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return@use ""
                val msg = choice["message"] as? JsonObject
                val c = (msg?.get("content") as? JsonPrimitive)?.contentOrNull ?: ""
                c.trim { it.isWhitespace() || it in "\"«»" }
            }
        } finally {
            draftCall = null
        }
    }

    override suspend fun stream(q: String, onPiece: suspend (String) -> Boolean) = withContext(Dispatchers.IO) {
        if (configError != null) throw IOException(configError)
        val req = request(true, VoicePrompts.SYSTEM, q, maxTokens = null, temperature = null)
        val call = VoiceHttp.llm.newCall(req)
        streamCall = call
        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) throw IOException(httpError(resp.code, resp.body?.string()))
                val source = resp.body?.source() ?: throw IOException("Empty answer")
                while (true) {
                    val line = source.readUtf8Line() ?: break
                    val trimmed = line.trim()
                    if (trimmed.isEmpty() || trimmed.startsWith(":")) continue
                    val data = when {
                        trimmed.startsWith("data:") -> trimmed.removePrefix("data:").trim()
                        trimmed.startsWith("{") -> trimmed // a proxy sending raw JSON lines
                        else -> continue
                    }
                    if (data == "[DONE]") break
                    val o = try { json.parseToJsonElement(data).jsonObject } catch (_: Exception) { continue }
                    parseJsonError(o)?.let { throw IOException(it) }
                    val choice = (o["choices"] as? JsonArray)?.firstOrNull() as? JsonObject ?: continue
                    val content = (choice["delta"] as? JsonObject)?.get("content")
                        ?.let { (it as? JsonPrimitive)?.contentOrNull }
                        ?: (choice["message"] as? JsonObject)?.get("content")
                            ?.let { (it as? JsonPrimitive)?.contentOrNull }
                    if (!content.isNullOrEmpty()) {
                        if (!onPiece(content)) {
                            call.cancel()
                            break
                        }
                    }
                    val finish = (choice["finish_reason"] as? JsonPrimitive)?.contentOrNull
                    if (finish != null) break
                }
            }
        } finally {
            streamCall = null
        }
    }
}

// ---------- Remote OpenCode server (V2 HTTP API), a specific session picked in the app ----------

// POST /api/session/{id}/prompt queues the message; the answer comes over the /api/event SSE stream
// (session.text.delta for this session, session.execution.succeeded / session.idle at the end). If no text came over
// the stream (an older/different event shape), the last assistant message is read with GET .../message.
// Basic auth: username "opencode", password = OPENCODE_PASSWORD or a pairing token (GET /auth/connect/<code>).
private class OpenCodeProvider(cfg: VoiceConfig) : LlmProvider {
    private val base = cfg.openCodeBase.trim().trimEnd('/')
    private val password = cfg.openCodeKey.trim()
    private val session = cfg.openCodeSession.trim()
    private val sessionLabel = cfg.openCodeSessionTitle.trim().ifBlank { session.take(8).ifBlank { "session" } }
    override val label: String = "OpenCode $sessionLabel @ ${cfg.openCodeHost}"
    override val supportsDraft: Boolean = false // a whole agent run per draft is too much
    override val completesRun: Boolean = true

    override val configError: String? = when {
        base.isBlank() -> "OpenCode server URL is not set (Settings → Agent)"
        "$base/api/info".toHttpUrlOrNull() == null -> "Invalid OpenCode server URL"
        password.isBlank() -> "OpenCode password or pairing token is not set (Settings → Agent)"
        session.isBlank() -> "OpenCode session is not selected (Settings → Agent)"
        else -> null
    }

    @Volatile private var eventCall: Call? = null
    @Volatile private var promptCall: Call? = null
    @Volatile private var helperCall: Call? = null
    @Volatile private var promptSent = false
    @Volatile private var completed = false

    override fun cancel() {
        val wasRunning = promptSent && !completed
        try { eventCall?.cancel() } catch (_: Exception) { }
        try { promptCall?.cancel() } catch (_: Exception) { }
        try { helperCall?.cancel() } catch (_: Exception) { }
        if (wasRunning) {
            // best effort: a cancelled voice question must not leave the session busy for the next one
            Thread {
                try {
                    val req = Request.Builder()
                        .url("$base/api/session/$session/interrupt")
                        .header("Authorization", OpenCodeApi.basicAuth(password))
                        .header("Accept", "application/json")
                        .post("{}".toRequestBody(JSON_MEDIA))
                        .build()
                    VoiceHttp.draft.newCall(req).execute().close()
                } catch (_: Exception) {
                }
            }.start()
        }
    }

    override suspend fun draft(text: String): String = throw IOException("OpenCode drafts are not supported")

    private fun auth(): String = OpenCodeApi.basicAuth(password)

    private fun sessionUrl(suffix: String): String = "$base/api/session/$session/$suffix"

    private fun lastAssistantId(): String? {
        val req = Request.Builder()
            .url("$base/api/session/$session/message?order=desc&limit=1&type=assistant")
            .header("Authorization", auth())
            .header("Accept", "application/json")
            .get()
            .build()
        val call = VoiceHttp.draft.newCall(req)
        helperCall = call
        return try {
            call.execute().use { r ->
                if (!r.isSuccessful) return null
                val root = json.parseToJsonElement(r.body?.string() ?: "").jsonObject
                val first = (root["data"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
                (first["id"] as? JsonPrimitive)?.contentOrNull
            }
        } catch (_: Exception) {
            null
        } finally {
            helperCall = null
        }
    }

    private fun lastAssistantText(skipId: String?): String {
        val req = Request.Builder()
            .url("$base/api/session/$session/message?order=desc&limit=5&type=assistant")
            .header("Authorization", auth())
            .header("Accept", "application/json")
            .get()
            .build()
        val call = VoiceHttp.draft.newCall(req)
        helperCall = call
        return try {
            call.execute().use { r ->
                if (!r.isSuccessful) return ""
                val root = json.parseToJsonElement(r.body?.string() ?: "").jsonObject
                val data = root["data"] as? JsonArray ?: return ""
                val first = data.firstOrNull() as? JsonObject ?: return ""
                val id = (first["id"] as? JsonPrimitive)?.contentOrNull
                if (skipId != null && id == skipId) return "" // our run produced no new assistant message
                val content = first["content"] as? JsonArray ?: return ""
                OpenCodeApi.extractAssistantText(content).trim()
            }
        } catch (_: Exception) {
            ""
        } finally {
            helperCall = null
        }
    }

    private fun structuredError(el: kotlinx.serialization.json.JsonElement?): String {
        if (el is JsonObject) {
            val msg = (el["message"] as? JsonPrimitive)?.contentOrNull
            val name = (el["name"] as? JsonPrimitive)?.contentOrNull
            if (!msg.isNullOrBlank()) return msg
            if (!name.isNullOrBlank()) return name
        }
        return el?.toString()?.take(200) ?: "run failed"
    }

    override suspend fun stream(q: String, onPiece: suspend (String) -> Boolean) = withContext(Dispatchers.IO) {
        if (configError != null) throw IOException(configError)
        completed = false
        promptSent = false
        val auth = auth()
        val baselineId = lastAssistantId()
        // open the event stream first (live events only: the prompt is sent after the subscription is open)
        val eventReq = Request.Builder()
            .url("$base/api/event")
            .header("Authorization", auth)
            .header("Accept", "text/event-stream")
            .get()
            .build()
        val evCall = VoiceHttp.sse.newCall(eventReq)
        eventCall = evCall
        try {
            evCall.execute().use { evResp ->
                if (!evResp.isSuccessful) {
                    val body = try { evResp.body?.string() } catch (_: Exception) { null }
                    throw IOException(OpenCodeApi.errorMessage(evResp.code, body))
                }
                val source = evResp.body?.source() ?: throw IOException("OpenCode: empty event stream")
                // queue the question in the chosen session (OpenCode runs its agent asynchronously)
                // the recognized question as it is: the chosen OpenCode session keeps its own instructions/agent
                val payload = buildJsonObject { put("text", q) }.toString()
                val promptReq = Request.Builder()
                    .url(sessionUrl("prompt"))
                    .header("Authorization", auth)
                    .header("Accept", "application/json")
                    .post(payload.toRequestBody(JSON_MEDIA))
                    .build()
                val pCall = VoiceHttp.llm.newCall(promptReq)
                promptCall = pCall
                promptSent = true
                try {
                    pCall.execute().use { pr ->
                        if (!pr.isSuccessful) throw IOException(OpenCodeApi.errorMessage(pr.code, pr.body?.string()))
                        pr.body?.string()
                    }
                } finally {
                    promptCall = null
                }
                // read SSE events for this session
                var eventName: String? = null
                val dataLines = StringBuilder()
                var emitted = false
                var streamText = ""
                var done = false
                while (!done) {
                    val line = source.readUtf8Line() ?: break
                    when {
                        line.startsWith("event:") -> eventName = line.removePrefix("event:").trim()
                        line.startsWith("data:") -> {
                            val d = line.removePrefix("data:").trimStart()
                            if (dataLines.isNotEmpty()) dataLines.append('\n')
                            dataLines.append(d)
                        }
                        line.isBlank() -> {
                            if (dataLines.isEmpty()) {
                                eventName = null
                                continue
                            }
                            val payloadStr = dataLines.toString()
                            dataLines.clear()
                            val evType = eventName
                            eventName = null
                            val obj = try { json.parseToJsonElement(payloadStr).jsonObject } catch (_: Exception) { null }
                                ?: continue
                            val type = evType ?: (obj["type"] as? JsonPrimitive)?.contentOrNull ?: continue
                            val data = obj["data"] as? JsonObject ?: continue
                            val sid = (data["sessionID"] as? JsonPrimitive)?.contentOrNull ?: continue
                            if (sid != session) continue
                            when (type) {
                                "session.text.delta" -> {
                                    val delta = (data["delta"] as? JsonPrimitive)?.contentOrNull ?: continue
                                    if (delta.isNotEmpty()) {
                                        emitted = true
                                        streamText += delta
                                        if (!onPiece(delta)) done = true
                                    }
                                }
                                "session.text.ended" -> {
                                    val text = (data["text"] as? JsonPrimitive)?.contentOrNull
                                    if (!emitted && !text.isNullOrEmpty()) {
                                        emitted = true
                                        streamText = text
                                        onPiece(text)
                                    }
                                }
                                "session.execution.succeeded", "session.idle" -> done = true
                                "session.execution.failed" -> throw IOException(
                                    "OpenCode: " + structuredError(data["error"]),
                                )
                                "session.execution.interrupted" -> throw IOException("OpenCode: run interrupted")
                            }
                        }
                    }
                }
                if (!emitted) {
                    val text = lastAssistantText(baselineId)
                    if (text.isNotEmpty()) onPiece(text)
                } else if (streamText.isNotEmpty()) {
                    val last = lastAssistantText(baselineId)
                    if (last.length > streamText.length && last.startsWith(streamText)) {
                        onPiece(last.substring(streamText.length))
                    }
                }
            }
        } finally {
            eventCall = null
            promptCall = null
            completed = true
        }
    }
}

object VoiceSessionFactory {
    fun provider(context: Context, cfg: VoiceConfig): LlmProvider {
        return when (cfg.llm) {
            LlmEngine.OLLAMA -> {
                val a = VoiceFiles.agentJson()
                val base = cfg.baseUrl.trim().ifBlank { a?.url ?: "" }
                val model = cfg.model.trim().ifBlank { a?.model?.takeIf { it.isNotBlank() } ?: "gemma3:4b" }
                OllamaProvider(base, model)
            }
            LlmEngine.OPENAI -> OpenAiCompatProvider(cfg)
            LlmEngine.OPENCODE -> OpenCodeProvider(cfg)
        }
    }

    fun create(context: Context, cfg: VoiceConfig, send: (ByteArray) -> Unit): VoiceSession = when (cfg.stt) {
        SttEngine.ANDROID -> AndroidSpeechSession(context, cfg, send)
        SttEngine.SONIOX -> SonioxSession(context, cfg, send)
    }
}

// The shared part of both speech engines: the messages to the watch, asking the provider, logging to the journal
// and to voice.txt (the iOS-compatible file).
abstract class BaseVoiceSession(
    protected val context: Context,
    protected val cfg: VoiceConfig,
    protected val send: (ByteArray) -> Unit,
) : VoiceSession {
    protected val provider: LlmProvider = VoiceSessionFactory.provider(context, cfg)
    protected val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    protected val t0 = System.currentTimeMillis()
    protected val sessionLog = mutableListOf<String>()
    protected var drafting: Job? = null
    private var speech: WatchSpeech? = null

    final override var closed = false
        private set
    final override var began = false
        protected set

    protected val canDraft: Boolean get() = cfg.liveDrafts && provider.supportsDraft
    protected val ms: Int get() = (System.currentTimeMillis() - t0).toInt()
    protected var firstWords: Double? = null

    protected fun logLine(s: String) {
        sessionLog.add("$ms ms  $s")
    }

    protected fun journal(kind: String, text: String) {
        sessionLog.add("$ms ms  [$kind] $text")
        VoiceJournal.add(kind, text)
    }

    override fun note(s: String) {
        journal("press", if (s == "pressed") "Watch face pressed" else s)
    }

    protected fun sendQuestion(text: String, finalBytes: Int) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val n = minOf(bytes.size, 640)
        val b = ByteArray(3 + n)
        b[0] = 'Q'.code.toByte()
        b[1] = (finalBytes and 0xFF).toByte()
        b[2] = ((finalBytes shr 8) and 0xFF).toByte()
        System.arraycopy(bytes, 0, b, 3, n)
        send(b)
    }

    protected fun sendFinal() {
        send(byteArrayOf('F'.code.toByte()))
    }

    protected fun answer(text: String) {
        send(byteArrayOf('A'.code.toByte()) + text.toByteArray(Charsets.UTF_8))
        send(byteArrayOf('Z'.code.toByte()))
        journal("answer", text)
        close()
    }

    // The answer in the watch's speaker: TextToSpeech on the phone -> 16 kHz IMA ADPCM 'V' packets before 'Z' (so
    // the voice visit stays up while the packets arrive). A TTS failure never loses the text answer: only logged.
    private suspend fun speakOnWatch(text: String) {
        if (closed || text.isBlank()) return
        val synth = WatchSpeech(context)
        speech = synth
        val audio = try {
            synth.synthesize(text, cfg.language)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!closed) journal("info", "Watch speech skipped: ${e.message ?: e.javaClass.simpleName}")
            return
        } finally {
            if (speech === synth) speech = null
        }
        if (closed) return
        journal("voice", "Watch speech: ${audio.locale.toLanguageTag()}, " +
            String.format(Locale.US, "%.1f", audio.seconds) + " s, ${audio.packets.size} packets")
        for (p in audio.packets) {
            if (closed) return
            send(p)
        }
    }

    protected fun fail(why: String) {
        if (closed) return
        journal("error", why)
        val bytes = why.toByteArray(Charsets.UTF_8)
        val n = minOf(bytes.size, 90)
        val b = ByteArray(1 + n)
        b[0] = 'X'.code.toByte()
        System.arraycopy(bytes, 0, b, 1, n)
        send(b)
        close()
    }

    // The model's answer, streamed: pieces gathered and sent every ~80 ms, then 'Z'. The watch gets at most
    // WATCH_MAX characters; an agent run (OpenClaw) is read to its end rather than cut off mid-run.
    protected fun ask(q: String) {
        val p = provider
        val err = p.configError
        if (err != null) return fail(err)
        journal("ask", "${p.label}: $q")
        scope.launch {
            var pending = ""
            var display = ""
            var full = ""
            var last = System.currentTimeMillis()
            var first = true
            try {
                p.stream(q) piece@{ piece ->
                    if (closed) return@piece false
                    if (first) {
                        first = false
                        logLine("first answer words")
                    }
                    if (full.length < 4000) full += piece.take(4000 - full.length)
                    if (display.length < VoicePrompts.WATCH_MAX) {
                        val add = piece.take(VoicePrompts.WATCH_MAX - display.length)
                        display += add
                        pending += add
                    }
                    if (!p.completesRun && display.length >= VoicePrompts.WATCH_MAX) return@piece false
                    if (pending.isNotEmpty() && System.currentTimeMillis() - last > 80) {
                        send(byteArrayOf('A'.code.toByte()) + pending.toByteArray(Charsets.UTF_8))
                        pending = ""
                        last = System.currentTimeMillis()
                    }
                    true
                }
                if (closed) return@launch
                if (display.trim().isEmpty()) {
                    fail("The model said nothing.")
                    return@launch
                }
                if (pending.isNotEmpty()) send(byteArrayOf('A'.code.toByte()) + pending.toByteArray(Charsets.UTF_8))
                journal("answer", full.trim().take(2000))
                if (cfg.watchSpeech) speakOnWatch(display.trim())
                if (closed) return@launch
                send(byteArrayOf('Z'.code.toByte()))
                close()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!closed) fail("Agent: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    override fun cancel(why: String) {
        if (!closed) journal("cancel", why)
        close()
    }

    fun close() {
        if (closed) return
        closed = true
        drafting?.cancel()
        speech?.cancel()
        speech = null
        provider.cancel()
        try { onClose() } catch (_: Exception) { }
        if (began) {
            val head = "=== ${DevFiles.stamp(t0)} ===\n"
            DevFiles.addText(head + sessionLog.joinToString("\n") + "\n\n", DevFiles.voiceLog)
        }
    }

    protected open fun onClose() {}
}

// ---------- The Soniox engine (the iOS app's flow) ----------

private class SonioxSession(context: Context, cfg: VoiceConfig, send: (ByteArray) -> Unit) :
    BaseVoiceSession(context, cfg, send) {

    private var ws: WebSocket? = null
    private var rate = 16000
    private var finalText = ""
    private var guess = ""
    private var untranslated = "" // (the final Russian whose English hasn't come yet)
    private var ruNow = ""
    private var enGuess = "" // (the Russian not yet in English; the English still guessed)
    private var draft = ""
    private var draftFor = ""
    private var phrase = 0
    private var packets = 0
    private var lost = 0
    private var nextSeq = 0
    private var samples = 0
    private var finished = false
    private var opened = 0

    private fun key(): String? = cfg.sonioxKey.trim().ifEmpty { VoiceFiles.sonioxKeyFile() }

    override fun packet(p: ByteArray) {
        if (p.isEmpty() || closed) return
        when (p[0].toInt()) {
            'S'.code -> if (p.size >= 4) {
                val r = (p[1].toInt() and 0xFF) or ((p[2].toInt() and 0xFF) shl 8)
                began = true
                val elapsed = if (ws != null) " (Soniox opened ${ms - opened} ms before)" else ""
                logLine("voice begins: $r Hz, codec ${p[3].toInt() and 0xFF}$elapsed")
                journal("voice", "Voice begins: $r Hz (Soniox)")
                if (ws == null || r != rate) { // (opened ahead at another rate: again at this one)
                    ws?.close(1000, null)
                    ws = null
                    rate = r
                    open()
                }
            }
            'a'.code -> if (p.size > 6) {
                val seq = (p[1].toInt() and 0xFF) or ((p[2].toInt() and 0xFF) shl 8)
                if (seq != nextSeq) lost += (seq - nextSeq) and 0xFFFF
                nextSeq = (seq + 1) and 0xFFFF
                packets += 1
                val pcm = Adpcm.decode(p, 3)
                samples += pcm.size / 2
                ws?.send(pcm.toByteString(0, pcm.size))
            }
            'E'.code -> {
                logLine("the finger let go: $packets packets, $lost lost, " +
                    String.format(Locale.US, "%.1f", samples.toDouble() / rate) + " s of voice")
                ws?.send("") // (the end of the voice: Soniox sends the rest, then finished)
                if (ws == null) fail("No Soniox key in the app.")
            }
        }
    }

    // A finger pressed on the watch ('P', 0.12 s): Soniox's stream opened now — its TLS and its start (~0.4 s) no
    // longer wait for the voice, which comes at the hold (0.45 s)
    override fun prepare() {
        if (ws != null || closed) return
        opened = ms
        open()
    }

    private fun open() {
        val k = key() ?: return fail("No Soniox key in the app.")
        val t = VoiceHttp.ws.newWebSocket(
            Request.Builder().url("wss://stt-rt.soniox.com/transcribe-websocket").build(),
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    scope.launch { if (!closed) took(text) }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    scope.launch {
                        if (!closed && !finished) fail("Soniox: ${t.message ?: t.javaClass.simpleName}")
                    }
                }
            },
        )
        ws = t
        val c = buildJsonObject {
            put("api_key", k)
            put("model", "stt-rt-v6")
            put("audio_format", "pcm_s16le")
            put("sample_rate", rate)
            put("num_channels", 1)
            putJsonArray("language_hints") { add("ru"); add("en") }
            putJsonObject("translation") {
                put("type", "one_way")
                put("target_language", "en")
            }
        }
        t.send(c.toString())
        logLine("Soniox opened ($rate Hz)")
    }

    private fun took(s: String) {
        val o = try { json.parseToJsonElement(s).jsonObject } catch (_: Exception) { return }
        val errCode = (o["error_code"] as? JsonPrimitive)?.intOrNull
        if (errCode != null) {
            val msg = (o["error_message"] as? JsonPrimitive)?.contentOrNull ?: "error"
            return fail("Soniox $errCode: $msg")
        }
        val tokens = (o["tokens"] as? JsonArray) ?: JsonArray(emptyList())
        var ru = ""
        var en = ""
        for (el in tokens) {
            val t = el as? JsonObject ?: continue
            val text = (t["text"] as? JsonPrimitive)?.contentOrNull ?: continue
            if (text.startsWith("<")) continue // (<end>, <fin>: its marks)
            val final = (t["is_final"] as? JsonPrimitive)?.booleanOrNull == true
            when ((t["translation_status"] as? JsonPrimitive)?.contentOrNull) {
                "original" -> if (final) untranslated += text else ru += text
                "translation" -> {
                    if (untranslated.isNotEmpty()) {
                        untranslated = ""
                        phrase += 1
                        draft = ""
                        draftFor = ""
                    }
                    if (final) finalText += text else en += text
                }
                else -> if (final) finalText += text else en += text
            }
        }
        ruNow = untranslated + ru
        enGuess = en
        if (ruNow.isEmpty()) {
            draft = ""
            draftFor = ""
        }
        show(force = tokens.isNotEmpty())
        if (!finished) redraft()
        if ((o["finished"] as? JsonPrimitive)?.booleanOrNull == true) {
            finished = true
            drafting?.cancel()
            finalText += untranslated // (a phrase whose English never came: better Russian than lost)
            untranslated = ""
            val q = finalText.trim()
            journal("question", q)
            sendQuestion(q, q.toByteArray(Charsets.UTF_8).size)
            sendFinal()
            if (q.isEmpty()) {
                fail("Didn't catch that.")
            } else {
                val err = provider.configError
                if (err != null) {
                    journal("error", "Agent not set up: $err")
                    answer("Heard you, but the agent isn't set up yet — open Agent settings on the phone.")
                } else {
                    ws?.close(1000, null)
                    ws = null
                    ask(q)
                }
            }
        }
    }

    // The question so far to the watch: the English that is final + the guessed tail (the draft for the Russian)
    private fun show(force: Boolean) {
        val tail = if (!canDraft) ruNow else if (draft.isEmpty()) "" else " $draft"
        val g = tail + enGuess
        if (g == guess && !force) return
        guess = g
        val whole = (finalText + guess).trim()
        if (whole.isNotEmpty() && firstWords == null) {
            firstWords = ms.toDouble()
            logLine("first words")
        }
        sendQuestion(whole, finalBytes = finalText.trim().toByteArray(Charsets.UTF_8).size)
    }

    // One draft at a time for the Russian not yet in English; its answer counts only within the same phrase
    private fun redraft() {
        if (!canDraft || drafting != null || closed || finished) return
        val ru = ruNow.trim()
        if (ru.isEmpty() || ru == draftFor) return
        val p = phrase
        drafting = scope.launch {
            val en = try {
                provider.draft(ru)
            } catch (e: CancellationException) {
                drafting = null
                throw e
            } catch (_: Exception) {
                null
            }
            drafting = null
            if (closed || finished) return@launch
            if (!en.isNullOrEmpty() && p == phrase && ruNow.isNotEmpty()) {
                draft = en
                draftFor = ru
                show(force = false)
            }
            redraft()
        }
    }

    override fun onClose() {
        ws?.close(1000, null)
        ws = null
    }
}

// ---------- The Android speech recognition engine ----------
// Primary: ML Kit GenAI Speech Recognition, Basic mode (on-device, API 31+, accepts the watch's PCM through
// AudioSource.fromPfd; no system SpeechRecognizer binding / background microphone proxy check).
// Fallback (when "Use ML Kit" is turned off): the platform SpeechRecognizer with EXTRA_AUDIO_SOURCE (API 33+),
// which only some devices' recognizers honor.

private class AndroidSpeechSession(context: Context, cfg: VoiceConfig, send: (ByteArray) -> Unit) :
    BaseVoiceSession(context, cfg, send) {

    // platform SpeechRecognizer fallback
    private var recognizer: SpeechRecognizer? = null
    private var readFd: ParcelFileDescriptor? = null
    private var gotResults = false
    private var onDevice = false
    // ML Kit primary
    private var mlClient: MlSpeechRecognizer? = null
    private var mlJob: Job? = null
    private var audioSource: AudioSource? = null
    private var mlDone = false
    private var finalText = ""
    private var lastFinal = ""
    private var mlStarted = false
    // shared audio pipe
    private var output: ParcelFileDescriptor.AutoCloseOutputStream? = null
    private var channel: Channel<ByteArray>? = null
    private var writerJob: Job? = null
    private var lastPartial = ""
    private var packets = 0
    private var samples = 0
    private var rate = 16000
    private var ended = false

    private fun started(): Boolean = recognizer != null || mlClient != null || mlJob != null

    private fun openPipe(): ParcelFileDescriptor {
        val (read, write) = ParcelFileDescriptor.createPipe()
        val out = ParcelFileDescriptor.AutoCloseOutputStream(write)
        output = out
        val ch = Channel<ByteArray>(Channel.UNLIMITED)
        channel = ch
        writerJob = scope.launch(Dispatchers.IO) {
            try {
                for (b in ch) out.write(b)
            } catch (_: Exception) {
            } finally {
                try { out.close() } catch (_: Exception) { }
            }
        }
        return read
    }

    override fun prepare() {
        if (started() || closed) return
        if (cfg.androidOnDevice) prepareMlKit() else preparePlatform()
    }

    private fun prepareMlKit() {
        if (Build.VERSION.SDK_INT < 31) {
            fail("ML Kit speech recognition needs Android 12+")
            return
        }
        try {
            val read = openPipe()
            val source = AudioSource.fromPfd(read, AudioSource.Mode.STREAMING)
            audioSource = source
            val lang = cfg.language.ifBlank { "ru-RU" }
            // The shared client was created/warmed in the foreground; keep it bound (never close() it here) so a
            // background question reuses the existing service connection.
            val client = AndroidSpeechMlKit.client(lang)
            if (client == null) {
                fail("Android speech: ML Kit is not available")
                return
            }
            mlClient = client
            logLine("ML Kit speech opened ($lang)")
            journal("info", "Android speech opened (ML Kit basic, $lang)")
            mlJob = scope.launch {
                AndroidSpeechMlKit.sessionLock.withLock {
                    var completed = false
                    try {
                        if (!AndroidSpeechMlKit.isWarmed(lang)) {
                            when (val status = client.checkStatus()) {
                                FeatureStatus.AVAILABLE -> Unit
                                FeatureStatus.DOWNLOADABLE -> {
                                    journal("info", "Android speech: downloading the on-device language model…")
                                    var ok = false
                                    client.download().collect { st ->
                                        when (st) {
                                            is DownloadStatus.DownloadCompleted -> ok = true
                                            is DownloadStatus.DownloadFailed ->
                                                throw IOException("model download failed: ${st.e.message ?: st.e.errorCode}")
                                            else -> Unit
                                        }
                                    }
                                    if (!ok) throw IOException("model download did not complete")
                                }
                                FeatureStatus.DOWNLOADING ->
                                    throw IOException("language model is still downloading — try again in a minute")
                                else ->
                                    throw IOException("on-device speech model unavailable (update Speech Services by Google or turn ML Kit off)")
                            }
                            if (closed) return@withLock
                            runCatching { client.warmup() }
                            AndroidSpeechMlKit.markWarmed(lang)
                        }
                        if (closed) return@withLock
                        mlStarted = true
                        val request = speechRecognizerRequest { this.audioSource = source }
                        client.startRecognition(request).collect { resp ->
                            if (closed) return@collect
                            when (resp) {
                                is SpeechRecognizerResponse.PartialTextResponse -> onMlPartial(resp.text)
                                is SpeechRecognizerResponse.FinalTextResponse -> onMlFinal(resp.text)
                                is SpeechRecognizerResponse.ErrorResponse -> {
                                    val e = resp.e
                                    throw IOException(e.message ?: "error ${e.errorCode}")
                                }
                                is SpeechRecognizerResponse.CompletedResponse -> finalizeMl()
                                else -> Unit
                            }
                        }
                        completed = true
                        if (!closed) finalizeMl()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        AndroidSpeechMlKit.markCold(lang)
                        if (!closed) fail("Android speech: ${e.message ?: e.javaClass.simpleName}")
                    } finally {
                        if (!completed && mlStarted) {
                            withContext(NonCancellable) {
                                try { client.stopRecognition() } catch (_: Exception) { }
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            fail("Android speech: ${e.message ?: "could not start"}")
        }
    }

    private fun preparePlatform() {
        if (Build.VERSION.SDK_INT < 33) {
            fail("System speech recognition needs Android 13+ (turn ML Kit on)")
            return
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED) {
            fail("Android speech: allow Microphone permission (Settings → Apps → PopkaWatch → Permissions)")
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            fail("No speech recognition service")
            return
        }
        try {
            val read = openPipe()
            readFd = read
            onDevice = false
            val r = SpeechRecognizer.createSpeechRecognizer(context)
            recognizer = r
            r.setRecognitionListener(listener)
            val lang = cfg.language.ifBlank { "ru-RU" }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, read)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16000)
                putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
            }
            val micFgs = WatchLinkService.microphoneTypeActive
            logLine("Android speech opened ($lang, system, micFgs=$micFgs)")
            journal("info", "Android speech opened ($lang, system, background microphone ${if (micFgs) "on" else "off"})")
            r.startListening(intent)
        } catch (e: Exception) {
            fail("Android speech: ${e.message ?: "could not start"}")
        }
    }

    private fun onMlPartial(text: String) {
        val t = text.trim()
        if (t.isEmpty() || t == lastPartial) return
        lastPartial = t
        if (firstWords == null) {
            firstWords = ms.toDouble()
            logLine("first words")
        }
        val whole = if (finalText.isNotEmpty() && t.startsWith(finalText)) t
        else (finalText + " " + t).trim()
        sendQuestion(whole, 0)
    }

    private fun onMlFinal(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        if (lastFinal.isNotEmpty() && t.startsWith(lastFinal)) {
            finalText = finalText.removeSuffix(lastFinal) + t
        } else if (lastFinal.isNotEmpty() && lastFinal.startsWith(t)) {
            // a shorter repeat of the same final segment
        } else {
            finalText = (finalText + " " + t).trim()
        }
        lastFinal = t
        lastPartial = ""
        sendQuestion(finalText.trim(), finalText.trim().toByteArray(Charsets.UTF_8).size)
    }

    private fun finalizeMl() {
        if (closed || mlDone) return
        mlDone = true
        val text = finalText.trim().ifEmpty { lastPartial.trim() }
        if (text.isEmpty()) {
            fail("Didn't catch that.")
            return
        }
        scope.launch { finishRecognition(text) }
    }

    override fun packet(p: ByteArray) {
        if (p.isEmpty() || closed) return
        when (p[0].toInt()) {
            'S'.code -> if (p.size >= 4) {
                rate = (p[1].toInt() and 0xFF) or ((p[2].toInt() and 0xFF) shl 8)
                began = true
                journal("voice", "Voice begins: $rate Hz (Android speech)")
                if (!started()) prepare()
                if (rate != 16000) logLine("watch rate $rate Hz; recognizer expects 16000")
            }
            'a'.code -> if (p.size > 6) {
                if (!started()) prepare()
                packets += 1
                val pcm = Adpcm.decode(p, 3)
                samples += pcm.size / 2
                if (!ended) channel?.trySend(pcm)
            }
            'E'.code -> {
                ended = true
                logLine("the finger let go: $packets packets, " +
                    String.format(Locale.US, "%.1f", samples.toDouble() / rate) + " s of voice")
                channel?.close() // the writer drains, closes the pipe: the recognizer finalizes
                if (!started()) fail("Didn't catch that.")
            }
        }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onPartialResults(partialResults: Bundle?) {
            if (closed) return
            val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()?.trim().orEmpty()
            if (text.isEmpty() || text == lastPartial) return
            lastPartial = text
            if (firstWords == null) {
                firstWords = ms.toDouble()
                logLine("first words")
            }
            sendQuestion(text, 0)
        }

        override fun onResults(results: Bundle?) {
            if (closed) return
            gotResults = true
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()?.trim().orEmpty()
            if (text.isEmpty()) {
                fail("Didn't catch that.")
                return
            }
            scope.launch { finishRecognition(text) }
        }

        override fun onError(error: Int) {
            if (closed || gotResults) return
            fail(speechError(error))
        }
    }

    private suspend fun finishRecognition(text: String) {
        if (closed) return
        var q = text
        if (canDraft && !cfg.language.lowercase().startsWith("en")) {
            val en = try {
                provider.draft(text)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (closed) return
            if (!en.isNullOrBlank()) q = en
        }
        journal("question", if (q != text) "$q (from: $text)" else q)
        sendQuestion(q, q.toByteArray(Charsets.UTF_8).size)
        sendFinal()
        if (q.isEmpty()) {
            fail("Didn't catch that.")
            return
        }
        val err = provider.configError
        if (err != null) {
            journal("error", "Agent not set up: $err")
            answer("Heard you, but the agent isn't set up yet — open Agent settings on the phone.")
        } else {
            ask(q)
        }
    }

    private fun speechError(error: Int): String = when (error) {
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Speech: network timeout"
        SpeechRecognizer.ERROR_NETWORK -> "Speech: network error"
        SpeechRecognizer.ERROR_AUDIO -> "Speech: audio error"
        SpeechRecognizer.ERROR_SERVER -> "Speech: server error"
        SpeechRecognizer.ERROR_CLIENT -> "Speech: client error"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Didn't catch that."
        SpeechRecognizer.ERROR_NO_MATCH -> "Didn't catch that."
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech: recognizer busy"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
            "Speech: mic unavailable (${if (onDevice) "on-device" else "system"} recognizer, micFgs=" +
                "${WatchLinkService.microphoneTypeActive}) — allow Microphone and open the app once before speaking"
        SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> "Speech: too many requests"
        SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> "Speech: server disconnected"
        12 /* ERROR_LANGUAGE_NOT_SUPPORTED */ ->
            "Speech: language ${cfg.language} is not supported by ${if (onDevice) "on-device" else "system"} recognition"
        13 /* ERROR_LANGUAGE_UNAVAILABLE */ ->
            "Speech: language ${cfg.language} is not installed for on-device recognition (download it or turn off on-device)"
        else -> "Speech error $error"
    }

    override fun onClose() {
        try { channel?.close() } catch (_: Exception) { }
        try { writerJob?.cancel() } catch (_: Exception) { }
        try { output?.close() } catch (_: Exception) { }
        output = null
        channel = null
        // platform fallback
        try { recognizer?.cancel() } catch (_: Exception) { }
        try { recognizer?.destroy() } catch (_: Exception) { }
        recognizer = null
        try { readFd?.close() } catch (_: Exception) { }
        readFd = null
        // ML Kit: the client is shared and stays bound; only this session's recognition is stopped (the job's
        // finally calls stopRecognition under the session lock)
        try { mlJob?.cancel() } catch (_: Exception) { }
        mlJob = null
        try { audioSource?.close() } catch (_: Exception) { }
        audioSource = null
        mlClient = null
    }
}

// IMA ADPCM (the watch's voice.h coder)
object Adpcm {
    private val step = intArrayOf(
        7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45, 50, 55, 60, 66,
        73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449, 494, 544, 598,
        658, 724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327, 3660,
        4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899, 15289, 16818, 18500,
        20350, 22385, 24623, 27086, 29794, 32767,
    )
    private val idx = intArrayOf(-1, -1, -1, -1, 2, 4, 6, 8)

    // p[at...]: predictor i16, index u8, then the nibbles → 16-bit little-endian PCM
    fun decode(p: ByteArray, at: Int): ByteArray {
        var pred = (p[at].toInt() and 0xFF or ((p[at + 1].toInt() and 0xFF) shl 8)).toShort().toInt()
        var index = minOf(88, p[at + 2].toInt() and 0xFF)
        val out = ByteArrayOutputStream()
        var k = at + 3
        while (k < p.size) {
            val b = p[k].toInt() and 0xFF
            val codes = intArrayOf(b and 0x0F, b shr 4)
            for (code in codes) {
                val s = step[index]
                var diff = s shr 3
                if (code and 4 != 0) diff += s
                if (code and 2 != 0) diff += s shr 1
                if (code and 1 != 0) diff += s shr 2
                pred += if (code and 8 != 0) -diff else diff
                pred = maxOf(-32768, minOf(32767, pred))
                index = maxOf(0, minOf(88, index + idx[code and 7]))
                val v = pred and 0xFFFF
                out.write(v and 0xFF)
                out.write((v shr 8) and 0xFF)
            }
            k += 1
        }
        return out.toByteArray()
    }
}
