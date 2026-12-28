// AndroidSpeechMlKit.kt — one shared ML Kit GenAI Speech Recognition client per language (Basic mode). The client is
// created and warmed while the app is in the foreground, when Android speech recognition is chosen; it stays bound to
// Google's speech service so recognition started from the background survives the background service-binding limits
// (a fresh SpeechRecognition.getClient() in the background fails with "bindService(...) returned false").
package com.popaspinka.popkawatch.model

import android.os.Build
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.speechrecognition.SpeechRecognition
import com.google.mlkit.genai.speechrecognition.SpeechRecognizer as MlSpeechRecognizer
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerOptions
import com.google.mlkit.genai.speechrecognition.speechRecognizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.Locale

object AndroidSpeechMlKit {
    // One recognition session at a time uses the shared client; a new answer waits for the old one to stop.
    val sessionLock = Mutex()
    private val prepareLock = Mutex()

    private class State(val language: String, val client: MlSpeechRecognizer) {
        @Volatile var warmed = false
    }

    private val clients = HashMap<String, State>()

    private fun key(language: String): String =
        language.ifBlank { "ru-RU" }.replace('_', '-')

    @Synchronized
    private fun state(language: String): State? {
        if (Build.VERSION.SDK_INT < 31) return null
        val lang = key(language)
        clients[lang]?.let { return it }
        val loc = Locale.forLanguageTag(lang)
        val options = speechRecognizerOptions {
            locale = loc
            preferredMode = SpeechRecognizerOptions.Mode.MODE_BASIC
        }
        val s = State(lang, SpeechRecognition.getClient(options))
        clients[lang] = s
        return s
    }

    // The persistent client (created on first use, kept bound until the process ends).
    fun client(language: String): MlSpeechRecognizer? = state(language)?.client

    fun isWarmed(language: String): Boolean = state(language)?.warmed == true

    fun markWarmed(language: String) {
        state(language)?.warmed = true
    }

    fun markCold(language: String) {
        state(language)?.warmed = false
    }

    // Called in the foreground at app start / settings change: check or download the model and bind + warm the
    // service; the client is NOT closed, so the background sessions reuse the existing binding.
    suspend fun prepare(language: String): String = prepareLock.withLock {
        val s = state(language) ?: return@withLock "needs Android 12+"
        val lang = s.language
        if (s.warmed) return@withLock "ready ($lang)"
        try {
            val res = when (s.client.checkStatus()) {
                FeatureStatus.AVAILABLE -> "ready ($lang)"
                FeatureStatus.DOWNLOADABLE -> {
                    var ok = false
                    s.client.download().collect { st ->
                        when (st) {
                            is DownloadStatus.DownloadCompleted -> ok = true
                            is DownloadStatus.DownloadFailed ->
                                throw IOException("download failed: ${st.e.message ?: st.e.errorCode}")
                            else -> Unit
                        }
                    }
                    if (ok) "downloaded ($lang)" else "download did not complete ($lang)"
                }
                FeatureStatus.DOWNLOADING -> "still downloading ($lang)"
                else -> "unavailable — update Speech Services by Google or use Soniox"
            }
            if (res.startsWith("ready") || res.startsWith("downloaded")) {
                try {
                    s.client.warmup()
                    s.warmed = true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    return@withLock "$res, warmup failed: ${e.message ?: e.javaClass.simpleName}"
                }
            }
            res
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "error: ${e.message ?: e.javaClass.simpleName}"
        }
    }
}
