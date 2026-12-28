// OpenMeteo.kt — the weather for the watch's cities and the city search, from Open-Meteo (free, no key): the same
// request the watch (firmware/PopkaWatch/wxfetch.h) and the iOS app make, in °C with its decimals.
package com.popaspinka.popkawatch.model

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import java.util.concurrent.TimeUnit

@Serializable
data class CityWeather(
    val fetched: Long, // epoch ms
    val now: Double? = null,
    val feels: Double? = null,
    val code: Int = 3,
    val pressure: Double? = null,
    val t0: Long = 0,
    val hourCodes: List<Int> = emptyList(),
    val hourTemps: List<Double?> = emptyList(),
    val hourPressure: List<Double?> = emptyList(),
    val dayCodes: List<Int> = emptyList(),
    val dayMax: List<Double?> = emptyList(),
    val dayMin: List<Double?> = emptyList(),
)

data class Place(
    val city: WatchCity,
    val area: String, // the country (and the region)
) {
    val id: String get() = city.key
}

object OpenMeteo {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .build()

    private fun JsonObject.str(name: String): String? =
        (this[name] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

    private fun JsonObject.dbl(name: String): Double? =
        (this[name] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.doubleOrNull

    private fun JsonObject.integer(name: String): Int? =
        (this[name] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.intOrNull

    private fun JsonObject.arr(name: String): JsonArray? = this[name] as? JsonArray

    private fun JsonElement?.intOrNullSafe(): Int? = (this as? JsonPrimitive)?.intOrNull
    private fun JsonElement?.doubleOrNullSafe(): Double? = (this as? JsonPrimitive)?.doubleOrNull

    suspend fun forecast(cities: List<WatchCity>): List<CityWeather> = withContext(Dispatchers.IO) {
        if (cities.isEmpty()) return@withContext emptyList()
        val lat = cities.joinToString(",") { String.format(Locale.US, "%.4f", it.lat) }
        val lon = cities.joinToString(",") { String.format(Locale.US, "%.4f", it.lon) }
        val url = "https://api.open-meteo.com/v1/forecast".toHttpUrl().newBuilder()
            .addQueryParameter("latitude", lat)
            .addQueryParameter("longitude", lon)
            .addQueryParameter("current", "temperature_2m,apparent_temperature,weather_code,pressure_msl")
            .addQueryParameter("hourly", "weather_code,temperature_2m,pressure_msl")
            .addQueryParameter("daily", "weather_code,temperature_2m_max,temperature_2m_min")
            .addQueryParameter("timezone", "auto")
            .addQueryParameter("forecast_days", Link.days.toString())
            .addQueryParameter("forecast_hours", Link.ahead.toString())
            .addQueryParameter("timeformat", "unixtime")
            .build()
        val req = Request.Builder().url(url).build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw java.io.IOException("Open-Meteo: HTTP ${resp.code}")
            val body = resp.body?.string() ?: throw java.io.IOException("Open-Meteo: empty body")
            val root = json.parseToJsonElement(body)
            val list: List<JsonElement> = if (cities.size > 1) {
                (root as? JsonArray)?.toList() ?: throw java.io.IOException("Open-Meteo: expected a list")
            } else {
                listOf(root)
            }
            val now = System.currentTimeMillis()
            list.map { a ->
                val o = a.jsonObject
                val cur = o["current"]?.jsonObject ?: JsonObject(emptyMap())
                val hourly = o["hourly"]?.jsonObject ?: JsonObject(emptyMap())
                val daily = o["daily"]?.jsonObject ?: JsonObject(emptyMap())
                val hTime = hourly.arr("time") ?: JsonArray(emptyList())
                val hCode = hourly.arr("weather_code") ?: JsonArray(emptyList())
                val hTemp = hourly.arr("temperature_2m") ?: JsonArray(emptyList())
                val hPress = hourly.arr("pressure_msl") ?: JsonArray(emptyList())
                val dCode = daily.arr("weather_code") ?: JsonArray(emptyList())
                val dMax = daily.arr("temperature_2m_max") ?: JsonArray(emptyList())
                val dMin = daily.arr("temperature_2m_min") ?: JsonArray(emptyList())
                CityWeather(
                    fetched = now,
                    now = cur.dbl("temperature_2m"),
                    feels = cur.dbl("apparent_temperature"),
                    code = cur.integer("weather_code") ?: 3,
                    pressure = cur.dbl("pressure_msl"),
                    t0 = hTime.firstOrNull().intOrNullSafe()?.toLong() ?: 0L,
                    hourCodes = hCode.map { it.intOrNullSafe() ?: 3 },
                    hourTemps = hTemp.map { it.doubleOrNullSafe() },
                    hourPressure = hPress.map { it.doubleOrNullSafe() },
                    dayCodes = dCode.map { it.intOrNullSafe() ?: 3 },
                    dayMax = dMax.map { it.doubleOrNullSafe() },
                    dayMin = dMin.map { it.doubleOrNullSafe() },
                )
            }
        }
    }

    // Open-Meteo indexes local names under language=ru: "Пятигорск" is empty with language=en
    private fun hasCyrillic(s: String): Boolean = s.any { it in '\u0400'..'\u04FF' }

    private val cyrillicLatin = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ё' to "e", 'ж' to "zh",
        'з' to "z", 'и' to "i", 'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o",
        'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u", 'ф' to "f", 'х' to "kh", 'ц' to "ts",
        'ч' to "ch", 'ш' to "sh", 'щ' to "shch", 'ъ' to "", 'ы' to "y", 'ь' to "", 'э' to "e", 'ю' to "yu",
        'я' to "ya", 'і' to "i", 'ї' to "yi", 'є' to "ye", 'ґ' to "g", 'ў' to "u",
    )

    private fun translitLatin(s: String): String {
        val out = StringBuilder()
        for (ch in s) {
            val lat = cyrillicLatin[ch.lowercaseChar()]
            if (lat == null) out.append(ch)
            else if (ch.isUpperCase()) out.append(lat.replaceFirstChar { it.uppercaseChar() })
            else out.append(lat)
        }
        return out.toString()
    }

    private fun latinName(s: String): String {
        val t = if (hasCyrillic(s)) translitLatin(s) else s
        val ascii = t.filter { it in ' '..'~' }.trim()
        return ascii.take(23)
    }

    suspend fun search(q: String): List<Place> = withContext(Dispatchers.IO) {
        val url = "https://geocoding-api.open-meteo.com/v1/search".toHttpUrl().newBuilder()
            .addQueryParameter("name", q)
            .addQueryParameter("count", "8")
            .addQueryParameter("language", if (hasCyrillic(q)) "ru" else "en")
            .addQueryParameter("format", "json")
            .build()
        val req = Request.Builder().url(url).build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw java.io.IOException("Open-Meteo search: HTTP ${resp.code}")
            val body = resp.body?.string() ?: return@use emptyList()
            val root = json.parseToJsonElement(body).jsonObject
            val results = root["results"] as? JsonArray ?: return@use emptyList()
            results.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val rawName = o.str("name") ?: return@mapNotNull null
                val lat = o.dbl("latitude") ?: return@mapNotNull null
                val lon = o.dbl("longitude") ?: return@mapNotNull null
                val name = latinName(rawName).ifEmpty { rawName }
                val area = listOfNotNull(o.str("admin1"), o.str("country"))
                    .filter { it.isNotEmpty() && it != rawName }
                    .joinToString(", ")
                Place(WatchCity(name, lat, lon), area)
            }
        }
    }
}
