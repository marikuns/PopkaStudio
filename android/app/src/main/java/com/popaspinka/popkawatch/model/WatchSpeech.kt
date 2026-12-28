// WatchSpeech.kt — the Agent's answer spoken by the watch's own speaker. The phone synthesizes the answer text with
// Android's TextToSpeech to a WAV, keeps 16 kHz mono PCM16, encodes it as the watch's IMA ADPCM packets and they go
// to the watch over the same text characteristic as messages of kind 'V' (firmware/PopkaWatch/voice.h).
package com.popaspinka.popkawatch.model

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.math.roundToInt

data class WavPcm(val sampleRate: Int, val channels: Int, val samples: ShortArray)

data class WatchSpeechAudio(val packets: List<ByteArray>, val seconds: Double, val locale: Locale)

// Pure parts: WAV parsing, resampling to the watch's 16 kHz, IMA ADPCM packets. Kept separate from TextToSpeech so
// they are unit-tested on the JVM.
object WatchAudio {
    private val step = intArrayOf(
        7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45, 50, 55, 60, 66,
        73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449, 494, 544, 598,
        658, 724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327, 3660,
        4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899, 15289, 16818, 18500,
        20350, 22385, 24623, 27086, 29794, 32767,
    )
    private val idx = intArrayOf(-1, -1, -1, -1, 2, 4, 6, 8)

    // The text as the speaker should say it: no markdown marks, no code blocks, normal spaces.
    fun cleanForSpeech(raw: String): String {
        var s = raw
        s = s.replace(Regex("```[\\s\\S]*?```"), " ")
        s = s.replace(Regex("[*_`]+"), "")
        s = s.replace('#', ' ')
        s = s.replace(Regex("\\s+"), " ").trim()
        return s
    }

    // Watch answers are usually English (OpenCode's session) or Russian (Soniox translation off / a Russian prompt):
    // pick the TTS voice from the text itself, the configured recognition language is the fallback.
    fun localeFor(text: String, fallbackLanguage: String): Locale {
        if (text.any { it in '\u0400'..'\u04FF' }) return Locale.forLanguageTag("ru-RU")
        if (text.any { it in 'A'..'Z' || it in 'a'..'z' }) return Locale.US
        val tag = fallbackLanguage.trim().replace('_', '-')
        return if (tag.isEmpty()) Locale.US else Locale.forLanguageTag(tag)
    }

    // A WAV from TextToSpeech: RIFF/WAVE, PCM 16-bit (mono or stereo), any sample rate. Null when it is not one.
    fun parseWav(bytes: ByteArray): WavPcm? {
        if (bytes.size < 44) return null
        if (String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF") return null
        if (String(bytes, 8, 4, Charsets.US_ASCII) != "WAVE") return null
        var pos = 12
        var channels = 0
        var rate = 0
        var bits = 0
        var format = 0
        var dataAt = -1
        var dataLen = 0
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.US_ASCII)
            val size = le32(bytes, pos + 4)
            val at = pos + 8
            val avail = (bytes.size - at).coerceAtLeast(0)
            when (id) {
                "fmt " -> {
                    if (size < 16 || at + 16 > bytes.size) return null
                    format = le16(bytes, at)
                    channels = le16(bytes, at + 2)
                    rate = le32(bytes, at + 4)
                    bits = le16(bytes, at + 14)
                }
                "data" -> {
                    dataAt = at
                    dataLen = if (size < 0 || size == -1 || size > avail) avail else size
                    break
                }
            }
            val next = at.toLong() + size + (size and 1)
            if (size <= 0 || next > bytes.size) break
            pos = next.toInt()
        }
        if (format != 1 && format != 0xFFFE) return null
        if (channels !in 1..2 || rate < 8000 || bits != 16 || dataAt < 0) return null
        val n = (dataLen / 2).coerceAtLeast(0)
        val pcm = ShortArray(n)
        for (i in 0 until n) pcm[i] = le16(bytes, dataAt + i * 2).toShort()
        return WavPcm(rate, channels, pcm)
    }

    // Mono, 16 kHz PCM16 (the watch's IMA ADPCM rate).
    fun toMono16k(wav: WavPcm): ShortArray {
        var src: ShortArray
        if (wav.channels == 1) {
            src = wav.samples.copyOf()
        } else {
            src = ShortArray(wav.samples.size / 2)
            for (i in src.indices) {
                val l = wav.samples[i * 2].toInt()
                val r = wav.samples[i * 2 + 1].toInt()
                src[i] = ((l + r) / 2).toShort()
            }
        }
        var rate = wav.sampleRate
        // A 44.1/48 kHz voice: average pairs first (a cheap anti-alias) and resample from half the rate.
        if (rate > 32000) {
            val n = src.size / 2
            val half = ShortArray(n)
            for (i in 0 until n) {
                half[i] = ((src[2 * i].toInt() + src[2 * i + 1].toInt()) / 2).toShort()
            }
            src = half
            rate /= 2
        }
        if (rate == 16000) return src
        val count = ((src.size.toLong() * 16000L) / rate).toInt().coerceAtLeast(1)
        val out = ShortArray(count)
        val ratio = rate.toDouble() / 16000.0
        for (i in 0 until count) {
            val pos = i * ratio
            val i0 = pos.toInt()
            if (i0 >= src.size) break
            val frac = pos - i0
            val a = src[i0].toInt()
            val b = if (i0 + 1 < src.size) src[i0 + 1].toInt() else a
            val v = (a + (b - a) * frac).roundToInt()
            out[i] = v.coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    // IMA ADPCM, the same coder as voice.h: a packet is 'V' + predictor i16 + step index u8 + nibbles (low first,
    // 2 samples a byte). Each packet's header is the state before its first sample, so a lost packet costs only that
    // packet. 960 samples (60 ms) a packet: 484 bytes = exactly two MTU-247 pieces (242 bytes each).
    fun encodePackets(pcm: ShortArray, chunkSamples: Int = 960): List<ByteArray> {
        if (pcm.isEmpty()) return emptyList()
        val data = if (pcm.size % 2 == 0) pcm else pcm.copyOf(pcm.size + 1)
        val out = ArrayList<ByteArray>()
        val state = AdpcmState()
        var at = 0
        while (at < data.size) {
            val ns = minOf(chunkSamples, data.size - at)
            val nibbles = (ns + 1) / 2
            val p = ByteArray(4 + nibbles)
            p[0] = 'V'.code.toByte()
            p[1] = (state.pred and 0xFF).toByte()
            p[2] = ((state.pred shr 8) and 0xFF).toByte()
            p[3] = state.index.toByte()
            var b = 0
            for (i in 0 until ns step 2) {
                val lo = state.encode(data[at + i])
                val hi = if (i + 1 < ns) state.encode(data[at + i + 1]) else 0
                p[4 + b] = (lo or (hi shl 4)).toByte()
                b++
            }
            out.add(p)
            at += ns
        }
        return out
    }

    private class AdpcmState {
        var pred = 0
        var index = 0

        // One sample: returns the 4-bit code and advances pred/index.
        fun encode(sample: Short): Int {
            val s = step[index]
            var d = sample.toInt() - pred
            var code = 0
            if (d < 0) {
                code = 8
                d = -d
            }
            var diff = s shr 3
            if (d >= s) {
                code = code or 4
                d -= s
                diff += s
            }
            if (d >= (s shr 1)) {
                code = code or 2
                d -= s shr 1
                diff += s shr 1
            }
            if (d >= (s shr 2)) {
                code = code or 1
                d -= s shr 2
                diff += s shr 2
            }
            pred = (if (code and 8 != 0) pred - diff else pred + diff).coerceIn(-32768, 32767)
            index = (index + idx[code and 7]).coerceIn(0, 88)
            return code
        }
    }

    private fun le16(b: ByteArray, at: Int): Int =
        (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)

    private fun le32(b: ByteArray, at: Int): Int =
        (b[at].toInt() and 0xFF) or
            ((b[at + 1].toInt() and 0xFF) shl 8) or
            ((b[at + 2].toInt() and 0xFF) shl 16) or
            ((b[at + 3].toInt() and 0xFF) shl 24)
}

// Android TextToSpeech, one engine for the whole process. It is created and bound to the TTS service while the app
// is visible (warm()), so an answer synthesized after the app was sent to the background does not need a fresh
// bindService() from the background (which this phone refuses), and the engine stays ready between answers.
object WatchSpeechEngine {
    private val mutex = Mutex()
    @Volatile private var tts: TextToSpeech? = null
    @Volatile private var initWait: CompletableDeferred<Int>? = null
    @Volatile private var doneWait: CompletableDeferred<Boolean>? = null
    @Volatile private var activeToken: Any? = null
    @Volatile private var cancelRequested = false

    fun cancel(token: Any) {
        if (activeToken === token) {
            cancelRequested = true
            try {
                initWait?.complete(TextToSpeech.ERROR)
            } catch (_: Exception) {
            }
            try {
                doneWait?.complete(false)
            } catch (_: Exception) {
            }
            try {
                tts?.stop()
            } catch (_: Exception) {
            }
        }
    }

    private suspend fun ensure(context: Context): TextToSpeech = withContext(Dispatchers.Main.immediate) {
        if (cancelRequested) throw java.util.concurrent.CancellationException("cancelled")
        tts?.let { return@withContext it }
        val init = CompletableDeferred<Int>()
        initWait = init
        val engine = TextToSpeech(context.applicationContext) { status -> init.complete(status) }
        val status = try {
            withTimeout(8_000) { init.await() }
        } catch (e: TimeoutCancellationException) {
            initWait = null
            try {
                engine.shutdown()
            } catch (_: Exception) {
            }
            throw IOException("TTS did not start")
        }
        initWait = null
        if (cancelRequested) {
            try {
                engine.shutdown()
            } catch (_: Exception) {
            }
            throw java.util.concurrent.CancellationException("cancelled")
        }
        if (status != TextToSpeech.SUCCESS) {
            try {
                engine.shutdown()
            } catch (_: Exception) {
            }
            throw IOException("TTS unavailable")
        }
        tts = engine
        engine
    }

    // Called while the app is visible: bind the engine and select the language once; it stays bound afterwards.
    suspend fun warm(context: Context, language: String): String {
        return mutex.withLock {
            try {
                val engine = ensure(context)
                val loc = Locale.forLanguageTag(language.trim().replace('_', '-').ifBlank { "ru-RU" })
                val res = withContext(Dispatchers.Main.immediate) {
                    var r = engine.setLanguage(loc)
                    if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                        r = engine.setLanguage(Locale.US)
                    }
                    r
                }
                if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) "bound, language missing"
                else "ready"
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (e: Exception) {
                "error: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    suspend fun synthesize(
        context: Context,
        token: Any,
        isCancelled: () -> Boolean,
        text: String,
        fallbackLanguage: String,
    ): WatchSpeechAudio {
        val clean = WatchAudio.cleanForSpeech(text)
        if (clean.isBlank()) throw IOException("empty answer")
        val locale = WatchAudio.localeFor(clean, fallbackLanguage)
        val file = File(context.cacheDir, "watch-speech-${System.nanoTime()}.wav")
        return mutex.withLock {
            if (isCancelled()) throw java.util.concurrent.CancellationException("cancelled")
            activeToken = token
            cancelRequested = false
            val done = CompletableDeferred<Boolean>()
            doneWait = done
            try {
                val engine = ensure(context)
                val id = "watch-${System.nanoTime()}"
                withContext(Dispatchers.Main.immediate) {
                    if (cancelRequested || isCancelled()) throw java.util.concurrent.CancellationException("cancelled")
                    var lang = engine.setLanguage(locale)
                    if (lang == TextToSpeech.LANG_MISSING_DATA || lang == TextToSpeech.LANG_NOT_SUPPORTED) {
                        val fb = Locale.forLanguageTag(fallbackLanguage.trim().replace('_', '-').ifBlank { "en-US" })
                        if (fb != locale) lang = engine.setLanguage(fb)
                    }
                    if (lang == TextToSpeech.LANG_MISSING_DATA || lang == TextToSpeech.LANG_NOT_SUPPORTED) {
                        throw IOException("TTS language ${locale.toLanguageTag()} is not installed")
                    }
                    engine.setSpeechRate(1.0f)
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {}

                        override fun onDone(utteranceId: String?) {
                            if (utteranceId == id) done.complete(true)
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            if (utteranceId == id) done.complete(false)
                        }

                        override fun onError(utteranceId: String?, errorCode: Int) {
                            if (utteranceId == id) done.complete(false)
                        }
                    })
                    val r = engine.synthesizeToFile(clean, null, file, id)
                    if (r != TextToSpeech.SUCCESS) throw IOException("TTS synthesize failed ($r)")
                }
                val ok = try {
                    withTimeout(15_000) { done.await() }
                } catch (e: TimeoutCancellationException) {
                    throw IOException("TTS timed out")
                }
                if (cancelRequested || isCancelled()) throw java.util.concurrent.CancellationException("cancelled")
                if (!ok) throw IOException("TTS synthesis failed")
                val bytes = withContext(Dispatchers.IO) { file.readBytes() }
                val wav = WatchAudio.parseWav(bytes) ?: throw IOException("TTS wrote no PCM WAV")
                val pcm = WatchAudio.toMono16k(wav)
                if (pcm.size < 1600) throw IOException("TTS audio is too short")
                WatchSpeechAudio(WatchAudio.encodePackets(pcm), pcm.size / 16000.0, locale)
            } finally {
                doneWait = null
                if (activeToken === token) activeToken = null
                cancelRequested = false
                try {
                    file.delete()
                } catch (_: Exception) {
                }
            }
        }
    }
}

// One answer's handle on the shared engine: cancel() stops this answer's synthesis if it is the active one.
class WatchSpeech(private val context: Context) {
    private val token = Any()
    @Volatile private var cancelled = false

    fun cancel() {
        cancelled = true
        WatchSpeechEngine.cancel(token)
    }

    suspend fun synthesize(text: String, fallbackLanguage: String): WatchSpeechAudio =
        WatchSpeechEngine.synthesize(context, token, { cancelled }, text, fallbackLanguage)

    companion object {
        suspend fun warm(context: Context, language: String): String =
            WatchSpeechEngine.warm(context, language)
    }
}
