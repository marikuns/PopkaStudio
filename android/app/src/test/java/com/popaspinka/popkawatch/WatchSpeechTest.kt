package com.popaspinka.popkawatch

import com.popaspinka.popkawatch.model.WatchAudio
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class WatchSpeechTest {
    private fun wav(samples: ShortArray, rate: Int, channels: Int): ByteArray {
        val data = ByteArrayOutputStream()
        val pcmBytes = samples.size * 2
        fun u16(v: Int) {
            data.write(v and 0xFF)
            data.write((v shr 8) and 0xFF)
        }

        fun u32(v: Int) {
            data.write(v and 0xFF)
            data.write((v shr 8) and 0xFF)
            data.write((v shr 16) and 0xFF)
            data.write((v shr 24) and 0xFF)
        }

        fun ascii(s: String) = data.write(s.toByteArray(Charsets.US_ASCII))
        ascii("RIFF"); u32(36 + pcmBytes); ascii("WAVE")
        ascii("fmt "); u32(16); u16(1); u16(channels); u32(rate); u32(rate * channels * 2); u16(channels * 2); u16(16)
        ascii("data"); u32(pcmBytes)
        for (s in samples) {
            data.write(s.toInt() and 0xFF)
            data.write((s.toInt() shr 8) and 0xFF)
        }
        return data.toByteArray()
    }

    // The watch's decoder (firmware/PopkaWatch/voice.h): header predictor/index, then nibbles low first.
    private fun decodePackets(packets: List<ByteArray>): ShortArray {
        val step = intArrayOf(
            7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45, 50, 55, 60, 66,
            73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449, 494, 544, 598,
            658, 724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327, 3660,
            4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899, 15289, 16818, 18500,
            20350, 22385, 24623, 27086, 29794, 32767,
        )
        val idx = intArrayOf(-1, -1, -1, -1, 2, 4, 6, 8)
        val out = ArrayList<Short>()
        for (p in packets) {
            assertEquals('V'.code.toByte(), p[0])
            var pred = ((p[1].toInt() and 0xFF) or ((p[2].toInt() and 0xFF) shl 8)).toShort().toInt()
            var index = (p[3].toInt() and 0xFF).coerceAtMost(88)
            for (k in 4 until p.size) {
                val b = p[k].toInt() and 0xFF
                for (nib in intArrayOf(b and 0x0F, b shr 4)) {
                    val s = step[index]
                    var diff = s shr 3
                    if (nib and 4 != 0) diff += s
                    if (nib and 2 != 0) diff += s shr 1
                    if (nib and 1 != 0) diff += s shr 2
                    pred += if (nib and 8 != 0) -diff else diff
                    pred = pred.coerceIn(-32768, 32767)
                    index = (index + idx[nib and 7]).coerceIn(0, 88)
                    out.add(pred.toShort())
                }
            }
        }
        return out.toShortArray()
    }

    @Test
    fun parseAndResampleWav() {
        val mono = ShortArray(1600) { (sin(2 * PI * 440 * it / 16000.0) * 10000).toInt().toShort() }
        val w = WatchAudio.parseWav(wav(mono, 16000, 1))
        assertNotNull(w)
        assertEquals(16000, w!!.sampleRate)
        assertEquals(1, w.channels)
        val pcm = WatchAudio.toMono16k(w)
        assertEquals(1600, pcm.size)
        assertTrue(abs(pcm[100].toInt() - mono[100].toInt()) <= 1)

        val stereo = ShortArray(6400) { 2000.toShort() } // 3200 frames (stereo) at 32 kHz
        val ws = WatchAudio.parseWav(wav(stereo, 32000, 2))
        assertNotNull(ws)
        val res = WatchAudio.toMono16k(ws!!)
        assertEquals(1600, res.size)
        assertEquals(2000.toShort(), res[0])

        val high = WatchAudio.parseWav(wav(ShortArray(32000) { 1000 }, 44100, 1))
        assertNotNull(high)
        val hl = WatchAudio.toMono16k(high!!)
        assertTrue(hl.size in 11609..11611)

        assertNull(WatchAudio.parseWav("not a wav file at all........................................................".toByteArray()))
    }

    @Test
    fun imaAdpcmPacketsDecodeBack() {
        val n = 16000
        val pcm = ShortArray(n) { (sin(2 * PI * 330 * it / 16000.0) * 9000).toInt().toShort() }
        val packets = WatchAudio.encodePackets(pcm)
        assertEquals(17, packets.size)
        assertTrue(packets.dropLast(1).all { it.size == 484 })
        val decoded = decodePackets(packets)
        assertEquals(n, decoded.size)
        var err = 0L
        var ref = 0L
        for (i in 0 until n) {
            val d = decoded[i].toInt() - pcm[i].toInt()
            err += abs(d)
            ref += abs(pcm[i].toInt())
        }
        assertTrue("mean error ${err / n}", err / n < 1200)
        assertTrue(err < ref * 2)

        val odd = WatchAudio.encodePackets(ShortArray(5) { 100 })
        assertEquals(7, odd[0].size) // 4 header + 3 bytes for 6 (padded) samples
        assertEquals(6, decodePackets(odd).size)
    }

    @Test
    fun textAndLocale() {
        assertEquals("Hello, how are you doing today?", WatchAudio.cleanForSpeech("**Hello,** _how_ are you\n\ndoing `today`?"))
        assertEquals(Locale.forLanguageTag("ru-RU"), WatchAudio.localeFor("Привет, как дела?", "en-US"))
        assertEquals(Locale.US, WatchAudio.localeFor("I'm doing well.", "ru-RU"))
    }
}
