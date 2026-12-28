// Fmt.kt — words for numbers, the watch's way: 6,233 · 7 h 32 m · 3 min ago. The text itself is in strings.xml
// (localisation-ready; English for now, as in the iOS app).
package com.popaspinka.popkawatch.ui

import android.content.Context
import com.popaspinka.popkawatch.R
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

object Fmt {
    private val en = Locale.US
    private val zone: ZoneId get() = ZoneId.systemDefault()

    fun steps(n: Int): String = String.format(en, "%,d", n)

    fun ago(ctx: Context, d: Long, nowMs: Long = System.currentTimeMillis()): String {
        val s = maxOf(0L, nowMs - d) / 1000
        return when {
            s < 60 -> ctx.getString(R.string.time_just_now)
            s < 3600 -> ctx.getString(R.string.time_min_ago, (s / 60).toInt())
            s < 86400 -> ctx.getString(R.string.time_h_ago, (s / 3600).toInt())
            else -> ctx.getString(R.string.time_d_ago, (s / 86400).toInt())
        }
    }

    // milliseconds in, "7 h 32 m" out
    fun span(ctx: Context, ms: Long): String {
        val m = (maxOf(0L, ms) / 60000).toInt()
        return when {
            m < 60 -> ctx.getString(R.string.span_m, m)
            m < 1440 -> ctx.getString(R.string.span_hm, m / 60, m % 60)
            else -> ctx.getString(R.string.span_dh, m / 1440, (m % 1440) / 60)
        }
    }

    fun temp(c: Double?, fahrenheit: Boolean): String {
        if (c == null) return "--"
        val v = (if (fahrenheit) c * 9 / 5 + 32 else c).roundToInt()
        return (if (v < 0) "\u2212" else "") + abs(v) + "°"
    }

    // "12:41" today, "Mon 12:41" on another day
    fun time(ctx: Context, d: Long, nowMs: Long): String {
        val today = isSameDay(d, nowMs)
        val f = DateTimeFormatter.ofPattern(if (today) "HH:mm" else "EEE HH:mm", en).withZone(zone)
        return f.format(Instant.ofEpochMilli(d))
    }

    fun hm(d: Long): String =
        DateTimeFormatter.ofPattern("HH:mm", en).withZone(zone).format(Instant.ofEpochMilli(d))

    fun hms(d: Long): String =
        DateTimeFormatter.ofPattern("HH:mm:ss", en).withZone(zone).format(Instant.ofEpochMilli(d))

    fun dayShort(d: Long): String =
        DateTimeFormatter.ofPattern("EEE d MMM", en).withZone(zone).format(Instant.ofEpochMilli(d))

    fun dayLong(d: Long): String =
        DateTimeFormatter.ofPattern("EEE d MMM", en).withZone(zone).format(Instant.ofEpochMilli(d))

    fun isSameDay(a: Long, b: Long): Boolean {
        val da = Instant.ofEpochMilli(a).atZone(zone).toLocalDate()
        val db = Instant.ofEpochMilli(b).atZone(zone).toLocalDate()
        return da == db
    }

    fun yesterday(d: Long, nowMs: Long): Boolean =
        Instant.ofEpochMilli(d).atZone(zone).toLocalDate() ==
            Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate().minusDays(1)
}
