// Proto.kt — the phone and the watch over Bluetooth LE (docs/iphone-app.md, docs/android-app.md). A port of
// ios/PopkaWatch/Model/Proto.swift: the watch is the GATT server, the phone subscribes to its report, the watch
// notifies it, the phone writes the answer. Both go in pieces of [index, count] + bytes.
package com.popaspinka.popkawatch.model

import kotlinx.serialization.Serializable
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID

enum class LinkState {
    UNKNOWN, UNSUPPORTED, UNAUTHORIZED, OFF,
    IDLE, SEARCHING, CONNECTING,
    WAITING, EXCHANGING,
}

object Link {
    val service: UUID = UUID.fromString("8B3C0101-7A1E-4B5D-9C2F-504F504B5354")
    val report: UUID = UUID.fromString("8B3C0102-7A1E-4B5D-9C2F-504F504B5354")
    val answer: UUID = UUID.fromString("8B3C0103-7A1E-4B5D-9C2F-504F504B5354")
    val voice: UUID = UUID.fromString("8B3C0104-7A1E-4B5D-9C2F-504F504B5354")
    val text: UUID = UUID.fromString("8B3C0105-7A1E-4B5D-9C2F-504F504B5354")

    const val VERSION = 1
    const val ahead = 24
    const val days = 7
    const val maxCities = 6
    const val cityBytes = 5 * 2 + 3 + 2 * 4 + ahead * 4 + days * 5 // ST_CITY_BYTES (152)
    const val none = Int.MIN_VALUE.toShort().toInt() // WX_NONE (-32768)

    // The phone's platform in the answer's 'P' block (5th byte; older apps send 4 bytes — an iPhone)
    const val PLATFORM_IPHONE = 0
    const val PLATFORM_ANDROID = 1

    // This phone to the watch: a random number made once (never 0 — "any phone"), kept in SharedPreferences
    var phoneID: Long = 1L
        private set

    fun loadPhoneID(prefs: android.content.SharedPreferences) {
        val saved = prefs.getLong("phoneID", 0L)
        if (saved in 1..0xFFFFFFFFL) {
            phoneID = saved
        } else {
            phoneID = (1..0xFFFFFFFFL).random()
            prefs.edit().putLong("phoneID", phoneID).apply()
        }
    }

    enum class Status(val raw: Int) {
        OK(0), FETCHING(1), NO_WEATHER(2),
    }
}

@Serializable
data class WatchCity(
    val name: String,
    val lat: Double,
    val lon: Double,
) {
    val key: String get() = String.format(Locale.US, "%.3f,%.3f", lat, lon)
}

// What the watch tells about itself
@Serializable
data class WatchReport(
    val percent: Int? = null,
    val millivolts: Int = 0,
    val charging: Boolean = false,
    val onUSB: Boolean = false,
    val fahrenheit: Boolean = false,
    val cities: List<WatchCity> = emptyList(),
    val unplugged: Long? = null,     // epoch ms
    val plugged: Long? = null,       // epoch ms
    val unpluggedPercent: Int? = null,
    val steps: Steps? = null,
    val firmware: String? = null,
    val dev: String? = null,
    val round: Boolean? = null,
    val board: String? = null,
    val linkState: Int? = null,      // 'L': 0 open, 1 paired, 2 pairing, 3 goodbye
    val linkPhone: Long? = null,
    val vacuum: Vacuum? = null,
    val lying: Boolean? = null,
) {
    val othersWatch: Boolean
        get() = linkState == 1 && (linkPhone ?: 0L) != 0L && linkPhone != Link.phoneID

    @Serializable
    data class Steps(
        val today: Int,
        val goal: Int,
        val hours: List<Int>,
        val days: List<Int>,
    )

    @Serializable
    data class Vacuum(
        val state: Int,
        val mode: Int,
        val seq: Int,
        val battery: Int,
        val area: Int,
        val minutes: Int,
        val since: Long, // epoch ms
    )

    class Malformed : Exception()

    companion object {
        fun parse(b: ByteArray): WatchReport {
            val r = ByteReader(b)
            if (r.u8() != 'P'.code || r.u8() != 'W'.code || r.u8() != Link.VERSION) throw Malformed()
            val pct = r.u8().toByte().toInt()
            val mv = r.u16()
            val flags = r.u8()
            val n = minOf(r.u8(), Link.maxCities)
            val cities = ArrayList<WatchCity>(n)
            for (i in 0 until n) {
                val lat = r.f32().toDouble()
                val lon = r.f32().toDouble()
                val raw = r.bytes(24)
                val end = raw.indexOf(0.toByte()).let { if (it < 0) raw.size else it }
                val name = String(raw, 0, end, StandardCharsets.UTF_8)
                cities.add(WatchCity(name, lat, lon))
            }
            var rep = WatchReport(
                percent = if (pct >= 0) pct else null,
                millivolts = mv,
                charging = flags and 1 != 0,
                onUSB = flags and 2 != 0,
                fahrenheit = flags and 4 != 0,
                cities = cities,
            )
            var dev: ByteArray? = null
            while (r.left > 0) {
                val tag = r.u8()
                if (tag == 'U'.code) { // the station's block: no length
                    val u = r.u32()
                    val e = r.u32()
                    val p = r.u8().toByte().toInt()
                    rep = rep.copy(
                        unplugged = if (u > 0) u * 1000 else null,
                        plugged = if (e > 0) e * 1000 else null,
                        unpluggedPercent = if (p >= 0) p else null,
                    )
                    continue
                }
                val len = r.u8()
                val block = ByteReader(r.bytes(len))
                when (tag) {
                    'S'.code -> if (len >= 8 + 24 * 2 + 7 * 4) {
                        val today = block.u32().toInt()
                        val goal = block.u32().toInt()
                        val hours = (0 until 24).map { block.u16() }
                        val days = (0 until 7).map { block.u32().toInt() }
                        rep = rep.copy(steps = Steps(today, if (goal > 0) goal else 10000, hours, days))
                    }
                    'V'.code -> rep = rep.copy(firmware = String(block.bytes(len), StandardCharsets.UTF_8))
                    'B'.code -> if (len >= 1) {
                        val round = block.u8() == 1
                        val board = String(block.bytes(len - 1), StandardCharsets.UTF_8)
                        rep = rep.copy(round = round, board = board)
                    }
                    'L'.code -> if (len >= 5) {
                        val st = block.u8()
                        val phone = block.u32()
                        rep = rep.copy(linkState = st, linkPhone = phone)
                    }
                    'M'.code -> if (len >= 1) rep = rep.copy(lying = block.u8() == 2)
                    'X'.code -> if (len >= 9) {
                        val st = block.u8()
                        val mode = block.u8()
                        val seq = block.u16()
                        val bat = block.u8()
                        val area = block.u8()
                        val mins = block.u8()
                        val age = block.u16()
                        rep = rep.copy(
                            vacuum = Vacuum(
                                state = st, mode = mode, seq = seq, battery = bat, area = area, minutes = mins,
                                since = System.currentTimeMillis() - age * 1000L,
                            ),
                        )
                    }
                    'D'.code -> dev = (dev ?: ByteArray(0)) + block.bytes(len)
                    else -> Unit // a block of a newer watch
                }
            }
            if (dev != null) rep = rep.copy(dev = String(dev, StandardCharsets.UTF_8))
            return rep
        }
    }
}

// The developer's settings: they go to the watch in every answer — the head's flag bit 1 and the 'C' block
@Serializable
data class DevSettings(
    val reports: Boolean = false,
    val every: Int = 0,
    val whileDark: Boolean = false,
) {
    companion object {
        val choices = listOf(0, 30, 15, 5, 2)
    }
}

// The phone's answer: the time and the weather of the watch's cities, in the watch's units
object Answer {
    fun make(
        status: Link.Status,
        now: Long?,            // epoch seconds
        weatherAt: Long?,      // epoch seconds
        cities: List<Pair<WatchCity, CityWeather>>,
        fahrenheit: Boolean,
        dev: DevSettings,
    ): ByteArray {
        val w = ByteWriter()
        w.u8('P'.code); w.u8('S'.code); w.u8(Link.VERSION)
        w.u8(status.raw)
        w.u32(now ?: 0)
        w.u32(weatherAt ?: 0)
        val list = if (status == Link.Status.OK) cities.take(Link.maxCities) else emptyList()
        w.u8(list.size); w.u8(Link.ahead); w.u8(Link.days)
        w.u8((if (fahrenheit) 1 else 0) or (if (dev.reports) 2 else 0))
        for ((_, wx) in list) put(wx, fahrenheit, w)
        if (list.isNotEmpty()) { // 'N': where each city is and its name (32 bytes, name ends with 0)
            w.u8('N'.code); w.u8(list.size * 32)
            for ((c, _) in list) {
                w.f32(c.lat.toFloat()); w.f32(c.lon.toFloat())
                val name = wholeUtf8(c.name, 23)
                w.bytes(name + ByteArray(24 - name.size))
            }
        }
        // 'P': whose answer this is — the phone's id (4 bytes) and its platform (0 iPhone, 1 Android)
        w.u8('P'.code); w.u8(5); w.u32(Link.phoneID); w.u8(Link.PLATFORM_ANDROID)
        // 'C' (always, last): minutes between visits (u16, 0 — the watch's own), flags (bit 0 — also while dark), 0
        val every = dev.every.coerceIn(0, 0xFFFF)
        w.u8('C'.code); w.u8(4)
        w.u8(every and 0xFF); w.u8(every shr 8); w.u8(if (dev.whileDark) 1 else 0); w.u8(0)
        return w.toByteArray()
    }

    // One city (st_put_city): now, feels, high, low, pressure; sky, snow now, snow by day; first hour, snow by hour;
    // 24 hours (sky, temperature, pressure − 900); 7 days (sky, high, low)
    private fun put(x: CityWeather, f: Boolean, w: ByteWriter) {
        fun t(c: Double?): Int {
            if (c == null) return Link.none
            return Math.round(if (f) c * 9 / 5 + 32 else c).toInt()
        }
        w.i16(t(x.now)); w.i16(t(x.feels)); w.i16(t(x.dayMax.firstOrNull())); w.i16(t(x.dayMin.firstOrNull()))
        w.i16(x.pressure?.let { Math.round(it).toInt() } ?: Link.none)
        var dsnow = 0
        for (j in 0 until Link.days) {
            val code = x.dayCodes.getOrNull(j) ?: 3
            if (Sky.snow(code)) dsnow = dsnow or (1 shl j)
        }
        w.u8(Sky.kind(x.code)); w.u8(if (Sky.snow(x.code)) 1 else 0); w.u8(dsnow)
        var hsnow = 0L
        for (j in 0 until Link.ahead) {
            val code = x.hourCodes.getOrNull(j) ?: 3
            if (Sky.snow(code)) hsnow = hsnow or (1L shl j)
        }
        w.u32(x.t0); w.u32(hsnow)
        for (j in 0 until Link.ahead) {
            w.u8(Sky.kind(x.hourCodes.getOrNull(j) ?: 3))
            w.i16(t(x.hourTemps.getOrNull(j)))
            val p = x.hourPressure.getOrNull(j)
            w.u8(p?.let { minOf(255, maxOf(1, Math.round(it).toInt() - 900)) } ?: 0)
        }
        for (j in 0 until Link.days) {
            w.u8(Sky.kind(x.dayCodes.getOrNull(j) ?: 3))
            w.i16(t(x.dayMax.getOrNull(j))); w.i16(t(x.dayMin.getOrNull(j)))
        }
    }

    private fun wholeUtf8(s: String, max: Int): ByteArray {
        val all = s.toByteArray(StandardCharsets.UTF_8)
        if (all.size <= max) return all
        val dec = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        for (n in max downTo 0) {
            try {
                dec.reset()
                dec.decode(ByteBuffer.wrap(all, 0, n))
                return all.copyOf(n)
            } catch (_: Exception) {
                // cut in the middle of a letter: try the byte before
            }
        }
        return ByteArray(0)
    }
}

// Open-Meteo's sky (a WMO code) as the watch's four kinds (weather.h)
object Sky {
    const val partly = 0
    const val sun = 1
    const val cloud = 2
    const val rain = 3

    fun kind(wmo: Int): Int = when {
        wmo <= 1 -> sun
        wmo == 2 -> partly
        wmo == 3 || wmo == 45 || wmo == 48 || snow(wmo) -> cloud
        else -> rain
    }

    fun snow(wmo: Int): Boolean = wmo in 71..77 || wmo == 85 || wmo == 86

    fun words(wmo: Int): String = when (wmo) {
        0 -> "Clear"
        1 -> "Mostly clear"
        2 -> "Partly cloudy"
        3 -> "Cloudy"
        45, 48 -> "Fog"
        in 51..57 -> "Drizzle"
        in 61..67 -> "Rain"
        in 71..77 -> "Snow"
        in 80..82 -> "Showers"
        85, 86 -> "Snow showers"
        in 95..99 -> "Thunderstorm"
        else -> "Cloudy"
    }
}

// Pieces: [index, count] + up to size − 2 bytes
object Pieces {
    fun split(data: ByteArray, size: Int): List<ByteArray> {
        val body = maxOf(1, size - 2)
        val count = maxOf(1, (data.size + body - 1) / body)
        return (0 until count).map { i ->
            val from = minOf(data.size, i * body)
            val to = minOf(data.size, (i + 1) * body)
            val out = ByteArray(2 + (to - from))
            out[0] = i.toByte()
            out[1] = count.toByte()
            System.arraycopy(data, from, out, 2, to - from)
            out
        }
    }
}

class Assembler {
    private val buf = ByteArrayOutputStream()

    // A whole message when its last piece came, else null
    fun add(piece: ByteArray): ByteArray? {
        if (piece.size < 2) return null
        val index = piece[0].toInt() and 0xFF
        val count = piece[1].toInt() and 0xFF
        if (index == 0) buf.reset()
        buf.write(piece, 2, piece.size - 2)
        if (index + 1 < count) return null
        val out = buf.toByteArray()
        buf.reset()
        return out
    }
}

class ByteWriter {
    private val out = ByteArrayOutputStream()

    fun u8(v: Int) { out.write(v and 0xFF) }
    fun u16(v: Int) { u8(v and 0xFF); u8((v shr 8) and 0xFF) }
    fun i16(v: Int) {
        val x = v.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        u8(x and 0xFF); u8((x shr 8) and 0xFF)
    }
    fun u32(v: Long) {
        for (i in 0 until 4) u8(((v ushr (8 * i)) and 0xFF).toInt())
    }
    fun u32(v: Int) = u32(v.toLong())
    fun f32(v: Float) { u32(v.toRawBits().toLong() and 0xFFFFFFFFL) }
    fun bytes(b: ByteArray) { out.write(b) }
    fun toByteArray(): ByteArray = out.toByteArray()
}

class ByteReader(private val b: ByteArray) {
    class Short : Exception()
    private var i = 0
    val left: Int get() = b.size - i

    fun u8(): Int {
        if (i >= b.size) throw Short()
        return b[i++].toInt() and 0xFF
    }
    fun u16(): Int = u8() or (u8() shl 8)
    fun u32(): Long {
        var v = 0L
        for (k in 0 until 4) v = v or ((u8().toLong()) shl (8 * k))
        return v
    }
    fun f32(): Float = Float.fromBits(u32().toInt())
    fun bytes(n: Int): ByteArray {
        if (n < 0 || left < n) throw Short()
        val out = b.copyOfRange(i, i + n)
        i += n
        return out
    }
}
