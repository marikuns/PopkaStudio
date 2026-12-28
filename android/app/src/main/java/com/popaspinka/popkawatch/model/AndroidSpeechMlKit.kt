// AndroidSpeechMlKit.kt — checks / downloads the on-device ML Kit speech recognition model (Basic mode) ahead of
// voice use, so the first finger hold on the watch does not wait for a download. Called when Android speech
// recognition is chosen in Settings → Agent.
package com.popaspinka.popkawatch.model

import android.os.Build
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.speechrecognition.SpeechRecognition
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerOptions
import com.google.mlkit.genai.speechrecognition.speechRecognizerOptions
import kotlinx.coroutines.flow.collect
import java.io.IOException
import java.util.Locale

object AndroidSpeechMlKit {
    suspend fun prepare(language: String): String {
        if (Build.VERSION.SDK_INT < 31) return "needs Android 12+"
        val lang = language.ifBlank { "ru-RU" }
        val loc = Locale.forLanguageTag(lang.replace('_', '-'))
        val options = speechRecognizerOptions {
            locale = loc
            preferredMode = SpeechRecognizerOptions.Mode.MODE_BASIC
        }
        val client = SpeechRecognition.getClient(options)
        try {
            return when (client.checkStatus()) {
                FeatureStatus.AVAILABLE -> "ready ($lang)"
                FeatureStatus.DOWNLOADABLE -> {
                    var ok = false
                    client.download().collect { st ->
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
        } finally {
            try { client.close() } catch (_: Exception) { }
        }
    }
}
