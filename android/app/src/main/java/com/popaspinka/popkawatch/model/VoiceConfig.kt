// VoiceConfig.kt — the voice agent's settings: speech recognition (Soniox cloud or Android's speech recognizer) and
// the answer provider (Ollama on the computer, any OpenAI-compatible /v1/chat/completions API — OpenAI, OpenRouter,
// OpenClaw with its gateway token, etc. — or a remote OpenCode server in a session picked in the app). Kept in
// SharedPreferences "voice_config" on the phone; the old files soniox.key / agent.json still work as fallbacks when a
// field is empty.
package com.popaspinka.popkawatch.model

import android.content.Context
import android.content.SharedPreferences
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.util.Locale
import kotlin.random.Random

enum class SttEngine { SONIOX, ANDROID }
enum class LlmEngine { OLLAMA, OPENAI, OPENCODE }

data class AgentFileConfig(val url: String, val model: String?)

object VoiceFiles {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    // agent.json {"url": "...", "model": "..."} from the app's shared folder
    fun agentJson(): AgentFileConfig? {
        return try {
            val f = DevFiles.url("agent.json")
            if (!f.exists()) return null
            val o = json.parseToJsonElement(f.readText(Charsets.UTF_8)).jsonObject
            val url = (o["url"] as? JsonPrimitive)?.contentOrNull ?: return null
            val model = (o["model"] as? JsonPrimitive)?.contentOrNull
            AgentFileConfig(url.trim(), model?.trim())
        } catch (_: Exception) {
            null
        }
    }

    fun sonioxKeyFile(): String? {
        return try {
            val f = DevFiles.url("soniox.key")
            if (!f.exists()) null else f.readText(Charsets.UTF_8).trim().ifEmpty { null }
        } catch (_: Exception) {
            null
        }
    }
}

data class VoiceConfig(
    val stt: SttEngine = SttEngine.SONIOX,
    val sonioxKey: String = "",
    val llm: LlmEngine = LlmEngine.OLLAMA,
    val baseUrl: String = "",
    val apiKey: String = "",
    val model: String = "",
    val language: String = Locale.getDefault().toLanguageTag(),
    val androidOnDevice: Boolean = true,
    val watchSpeech: Boolean = true,
    val liveDrafts: Boolean = true,
    val conversationId: String = "",
    // remote OpenCode server (V2): URL, password/pairing token (Basic auth, user "opencode"), picked session
    val openCodeBase: String = "",
    val openCodeKey: String = "",
    val openCodeSession: String = "",
    val openCodeSessionTitle: String = "",
) {
    val sttLabel: String get() = if (stt == SttEngine.ANDROID) "Android speech" else "Soniox"
    val llmLabel: String get() = when (llm) {
        LlmEngine.OLLAMA -> "Ollama"
        LlmEngine.OPENAI -> "OpenAI API"
        LlmEngine.OPENCODE -> "OpenCode"
    }
    val summary: String get() = "$sttLabel · $llmLabel"

    // Where the OpenAI-compatible body travels: for logging only (never includes the key)
    val openAiHost: String
        get() = baseUrl.trim().substringAfter("://", baseUrl.trim()).substringBefore("/").ifBlank { "?" }

    val openCodeHost: String
        get() = openCodeBase.trim().substringAfter("://", openCodeBase.trim()).substringBefore("/").ifBlank { "?" }

    companion object {
        const val DEFAULT_OPENAI_BASE = "https://api.openai.com/v1"
        const val DEFAULT_OPENAI_MODEL = "gpt-4o-mini"
        const val DEFAULT_OPENCLAW_MODEL = "openclaw/default"

        fun newConversationId(): String =
            (1..4).joinToString("") { "%02x".format(Random.nextInt(256)) }

        fun ollamaDefaults(): Pair<String, String> {
            val a = VoiceFiles.agentJson()
            return (a?.url ?: "") to (a?.model?.takeIf { it.isNotBlank() } ?: "gemma3:4b")
        }

        fun load(context: Context): VoiceConfig {
            val p = context.getSharedPreferences("voice_config", Context.MODE_PRIVATE)
            val llm = try { LlmEngine.valueOf(p.getString("llm", LlmEngine.OLLAMA.name)!!) } catch (_: Exception) {
                LlmEngine.OLLAMA
            }
            val stt = try { SttEngine.valueOf(p.getString("stt", SttEngine.SONIOX.name)!!) } catch (_: Exception) {
                SttEngine.SONIOX
            }
            val (defBase, defModel) = ollamaDefaults()
            val cfg = VoiceConfig(
                stt = stt,
                sonioxKey = p.getString("sonioxKey", "") ?: "",
                llm = llm,
                baseUrl = p.getString("baseUrl", null)
                    ?: if (llm == LlmEngine.OLLAMA) defBase else DEFAULT_OPENAI_BASE,
                apiKey = p.getString("apiKey", "") ?: "",
                model = p.getString("model", null)
                    ?: if (llm == LlmEngine.OLLAMA) defModel else DEFAULT_OPENAI_MODEL,
                language = p.getString("language", null)?.takeIf { it.isNotBlank() }
                    ?: Locale.getDefault().toLanguageTag(),
                // new key: in the earlier build this flag meant "prefer platform on-device recognizer" (now ML Kit
                // is the primary path and the platform recognizer is the fallback, so an old false must not disable it)
                androidOnDevice = p.getBoolean("androidMlKit", true),
                watchSpeech = p.getBoolean("watchSpeech", true),
                liveDrafts = p.getBoolean("liveDrafts", llm == LlmEngine.OLLAMA),
                conversationId = p.getString("conversationId", null)?.takeIf { it.isNotBlank() }
                    ?: newConversationId(),
                openCodeBase = p.getString("openCodeBase", "") ?: "",
                openCodeKey = p.getString("openCodeKey", "") ?: "",
                openCodeSession = p.getString("openCodeSession", "") ?: "",
                openCodeSessionTitle = p.getString("openCodeSessionTitle", "") ?: "",
            )
            save(p, cfg)
            return cfg
        }

        fun save(p: SharedPreferences, cfg: VoiceConfig) {
            p.edit()
                .putString("stt", cfg.stt.name)
                .putString("sonioxKey", cfg.sonioxKey)
                .putString("llm", cfg.llm.name)
                .putString("baseUrl", cfg.baseUrl)
                .putString("apiKey", cfg.apiKey)
                .putString("model", cfg.model)
                .putString("language", cfg.language)
                .putBoolean("androidMlKit", cfg.androidOnDevice)
                .putBoolean("watchSpeech", cfg.watchSpeech)
                .putBoolean("liveDrafts", cfg.liveDrafts)
                .putString("conversationId", cfg.conversationId)
                .putString("openCodeBase", cfg.openCodeBase)
                .putString("openCodeKey", cfg.openCodeKey)
                .putString("openCodeSession", cfg.openCodeSession)
                .putString("openCodeSessionTitle", cfg.openCodeSessionTitle)
                .apply()
        }
    }
}
