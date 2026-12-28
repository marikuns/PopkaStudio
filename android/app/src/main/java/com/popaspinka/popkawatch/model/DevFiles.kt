// DevFiles.kt — the developer's look at the watch's battery and its link (Settings → Developer): the visits the phone
// saw, and files in the app's external files folder (Android/data/com.popaspinka.popkawatch/files):
//   dev-reports.txt — each developer text the watch sent ('D' blocks), under "=== time · 78% 3980 mV ==="
//   visits.csv      — a row a visit: time, percent, mV, charging, usb, the exchange's seconds, RSSI
//   soniox.key, agent.json — the Agent's settings (put there with adb push, see docs/android-app.md)
//   voice.txt       — each voice session's log
package com.popaspinka.popkawatch.model

import kotlinx.serialization.Serializable
import java.io.File
import java.io.FileOutputStream
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

// One visit of the watch: its battery then, how long the exchange took, the signal
@Serializable
data class Visit(
    val t: Long, // epoch ms
    val pct: Int? = null,
    val mv: Int = 0,
    val charging: Boolean = false,
    val usb: Boolean = false,
    val seconds: Double? = null, // the exchange: connected → disconnected
    val rssi: Int? = null,
) {
    val id: Long get() = t
}

object DevFiles {
    const val reports = "dev-reports.txt"
    const val visits = "visits.csv"
    const val voiceLog = "voice.txt"

    @Volatile
    var folder: File = File(System.getProperty("java.io.tmpdir") ?: ".") // set by PopkaApp at launch

    fun url(name: String): File = File(folder, name)

    // bytes; nil — no file yet
    fun size(name: String): Long? = url(name).takeIf { it.exists() }?.length()

    fun addReport(text: String, at: Long, pct: Int?, mv: Int, prefix: String = "") {
        append("=== ${stamp(at)} · ${pct?.toString() ?: "?"}% $mv mV ===\n$text\n\n", prefix + reports)
    }

    fun addVisit(v: Visit, prefix: String = "") {
        val row = listOf(
            stamp(v.t), v.pct?.toString() ?: "", v.mv.toString(),
            if (v.charging) "1" else "0", if (v.usb) "1" else "0",
            v.seconds?.let { String.format(Locale.US, "%.2f", it) } ?: "",
            v.rssi?.toString() ?: "",
        ).joinToString(",")
        append(row + "\n", prefix + visits, header = "time,percent,mv,charging,usb,exchange_s,rssi\n")
    }

    fun addText(s: String, to: String) = append(s, to)

    // ISO 8601, local time with its offset: 2026-12-01T12:41:05-05:00
    fun stamp(t: Long): String =
        OffsetDateTime.ofInstant(java.time.Instant.ofEpochMilli(t), java.time.ZoneId.systemDefault())
            .withNano(0)
            .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)

    private fun append(s: String, to: String, header: String = "") {
        try {
            val u = url(to)
            if (u.exists()) {
                FileOutputStream(u, true).use { it.write(s.toByteArray(Charsets.UTF_8)) }
            } else {
                u.parentFile?.mkdirs()
                u.writeText(header + s, Charsets.UTF_8)
            }
        } catch (_: Exception) {
            // (a file that cannot be written must not take the link down)
        }
    }
}
