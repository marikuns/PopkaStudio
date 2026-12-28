// AppModel.kt — everything the screens show and the app keeps between launches: the watch (its last report, when it
// was seen), the cities and their weather, the settings. A port of ios/PopkaWatch/Model/AppModel.swift. The Bluetooth
// side (PhoneLink) hands it the watch's reports and sends the answers it makes.
package com.popaspinka.popkawatch.model

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

@Serializable
data class BatteryPoint(
    val t: Long, // epoch ms
    val pct: Int,
    val charging: Boolean,
) {
    val id: Long get() = t
}

// The battery as the main screen tells it: the percent, the run on battery, how fast it goes, what is left
data class BatteryNow(
    val pct: Int? = null,
    val charging: Boolean = false,
    val onUSB: Boolean = false,
    val since: Long? = null,   // epoch ms: on battery since (unplugged at)
    val run: Long? = null,     // ms: on battery so far, or the last run's length while charging
    val rate: Double? = null,  // %/h
    val left: Double? = null,  // hours left at that rate
    val full: Double? = null,  // hours a full charge lasts at that rate
)

data class Nearby(
    val id: String, // Bluetooth address
    val name: String,
    val rssi: Int,
)

@Serializable
data class SavedState(
    val onboarded: Boolean = false,
    val demo: Boolean = false,
    val cities: List<WatchCity> = emptyList(),
    val useLocation: Boolean = false,
    val here: WatchCity? = null,
    val fahrenheit: Boolean = false, // what the app shows; the watch gets its own units
    val setTime: Boolean = true,
    val report: WatchReport? = null,
    val lastSeen: Long? = null,
    val lastExchange: Double? = null,
    val weatherSent: Long? = null,
    val pairedID: String? = null,
    val watchName: String = "PopkaWatch",
    val weather: Map<String, CityWeather> = emptyMap(),
    val batteryLog: List<BatteryPoint> = emptyList(), // the last 4 days of visits
    val dev: DevSettings = DevSettings(),             // Settings → Developer: goes to the watch in every answer
    val devText: String? = null,                      // the watch's last developer text ('D' blocks) and when it came
    val devAt: Long? = null,
    val visits: List<Visit> = emptyList(),            // the last 200 visits (Developer; visits.csv keeps all)
    val lowTold: List<Int> = emptyList(),             // low-battery thresholds already notified
)

class AppModel(private val context: Context) {
    private val prefs = context.getSharedPreferences("PopkaWatch.state.v1", Context.MODE_PRIVATE)
    private val voicePrefs = context.getSharedPreferences("voice_config", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val alerts = Alerts(context)

    var state by mutableStateOf(SavedState())
        private set

    // the voice agent's settings (Settings → Agent): recognition engine, answer provider, keys
    var voiceConfig by mutableStateOf(VoiceConfig.load(context))
        private set

    // live (not kept between launches)
    var now by mutableStateOf(System.currentTimeMillis())
    var link by mutableStateOf(LinkState.UNKNOWN)
    var pairNote by mutableStateOf<String?>(null)
    var nearby by mutableStateOf(listOf<Nearby>())
    var pairingWith by mutableStateOf<String?>(null)
    var rssi by mutableStateOf<Int?>(null)
    var refreshing by mutableStateOf(false)
    var syncing by mutableStateOf(false)
    var weatherFailed by mutableStateOf(false)
    var hint by mutableStateOf<String?>(null) // a short note at the bottom, gone in 3 s (HintToast)
    var foreground by mutableStateOf(false)   // the app is in front (the notification permission is asked only then)

    var heard: ((WatchReport) -> Unit)? = null // each report as it comes

    private var loading = true
    private var hintJob: Job? = null
    private var fetching: Deferred<Unit>? = null // the forecast on its way

    val alertsPermissionRequest get() = alerts.permissionRequest

    init {
        load()
        if (state.demo) demoVisit(System.currentTimeMillis() - 120_000)
        loading = false
    }

    // ---- the kept state ----

    private fun load() {
        val raw = prefs.getString("state", null)
        state = if (raw != null) {
            try { json.decodeFromString<SavedState>(raw) } catch (_: Exception) { SavedState() }
        } else {
            SavedState()
        }
        loading = false
    }

    private fun persist() {
        if (loading) return
        prefs.edit().putString("state", json.encodeToString(state)).apply()
    }

    private fun update(f: (SavedState) -> SavedState) {
        state = f(state)
        persist()
    }

    fun updateDev(f: (DevSettings) -> DevSettings) = update { it.copy(dev = f(it.dev)) }

    // ---- voice agent settings ----

    fun updateVoiceConfig(f: (VoiceConfig) -> VoiceConfig) {
        val next = f(voiceConfig)
        if (next == voiceConfig) return
        voiceConfig = next
        VoiceConfig.save(voicePrefs, next)
    }

    fun setVoiceLlm(llm: LlmEngine) {
        if (voiceConfig.llm == llm) return
        val (ob, om) = VoiceConfig.ollamaDefaults()
        updateVoiceConfig { c ->
            when (llm) {
                LlmEngine.OLLAMA -> {
                    val base = if (c.baseUrl.startsWith("https://api.openai.com") || c.baseUrl.contains(":18789")) ob else c.baseUrl
                    val model = if (c.model.equals(VoiceConfig.DEFAULT_OPENAI_MODEL, true) || c.model.startsWith("openclaw")) om else c.model
                    c.copy(llm = llm, baseUrl = base, model = model, liveDrafts = true)
                }
                LlmEngine.OPENAI -> {
                    val base = if (c.baseUrl.isBlank() || c.baseUrl == ob || c.baseUrl.startsWith("http://127.0.0.1:11434")) {
                        VoiceConfig.DEFAULT_OPENAI_BASE
                    } else c.baseUrl
                    val model = if (c.model.isBlank() || c.model == om) VoiceConfig.DEFAULT_OPENAI_MODEL else c.model
                    c.copy(llm = llm, baseUrl = base, model = model, liveDrafts = false)
                }
                LlmEngine.OPENCODE -> c.copy(llm = llm, liveDrafts = false)
            }
        }
    }

    fun resetVoiceConversation() =
        updateVoiceConfig { it.copy(conversationId = VoiceConfig.newConversationId()) }

    fun setOnboarded(v: Boolean) = update { it.copy(onboarded = v) }
    fun setUseLocation(v: Boolean) = update { it.copy(useLocation = v) }
    fun setHere(v: WatchCity?) = update { it.copy(here = v) }
    fun setCities(v: List<WatchCity>) = update { it.copy(cities = v) }
    fun setFahrenheit(v: Boolean) = update { it.copy(fahrenheit = v) }

    val report: WatchReport? get() = state.report
    val cities: List<WatchCity> get() = state.cities
    val batteryLog: List<BatteryPoint> get() = state.batteryLog
    val visits: List<Visit> get() = state.visits
    val dev: DevSettings get() = state.dev
    val devText: String? get() = state.devText
    val devAt: Long? get() = state.devAt
    val pairedID: String? get() = state.pairedID
    val lastSeen: Long? get() = state.lastSeen
    val lastExchange: Double? get() = state.lastExchange
    val demo: Boolean get() = state.demo
    val onboarded: Boolean get() = state.onboarded
    val watchName: String get() = state.watchName
    val visitWorn: Long get() = if (state.dev.every > 0) state.dev.every * 60L else WORN
    val visitStill: Long get() = if (state.dev.whileDark) visitWorn else STILL
    val useLocation: Boolean get() = state.useLocation
    val here: WatchCity? get() = state.here
    val fahrenheit: Boolean get() = state.fahrenheit

    // The name shown: the watch's own with its model from the report's 'B' block
    val shownName: String
        get() {
            val n = state.watchName
            val b = state.report?.board
            if (!n.startsWith("PopkaWatch") || b == null) return n
            val model = mapOf("amoled206" to "2.06", "amoled175" to "1.75", "amoled175g" to "1.75 G")[b]
            return if (model != null) "PopkaWatch $model" else n
        }

    // The watch keeps visiting: seen within its longest interval (and a little)
    fun recent(nowMs: Long = System.currentTimeMillis()): Boolean =
        state.lastSeen?.let { nowMs - it < (visitStill + 10 * 60) * 1000L } ?: false

    // The cities the watch gets, in its order (the watch's report; the studio owns them)
    val watchCities: List<WatchCity> get() = state.cities.take(Link.maxCities)
    val roomForCities: Int get() = Link.maxCities - watchCities.size
    fun weatherOf(c: WatchCity): CityWeather? = state.weather[c.key]

    // ---- the weather ----

    // One fetch at a time: who asks meanwhile waits for it
    suspend fun refresh() {
        val t = fetching
        if (t != null) {
            t.await()
            return
        }
        val d = scope.async { fetch() }
        fetching = d
        try {
            d.await()
        } finally {
            if (fetching === d) fetching = null
        }
    }

    private suspend fun fetch() {
        val list = watchCities
        if (list.isEmpty()) return
        refreshing = true
        try {
            val got = OpenMeteo.forecast(list)
            val w = state.weather.toMutableMap()
            for (i in list.indices) got.getOrNull(i)?.let { w[list[i].key] = it }
            update { it.copy(weather = w) }
            weatherFailed = false
        } catch (_: Exception) {
            weatherFailed = true
        } finally {
            refreshing = false
        }
    }

    suspend fun refreshIfOld() {
        if (!weatherIsFresh()) refresh()
    }

    private fun weatherIsFresh(): Boolean {
        val n = System.currentTimeMillis()
        return watchCities.all { c ->
            state.weather[c.key]?.let { n - it.fetched < FRESH_MS } ?: false
        }
    }

    // ---- the exchange (PhoneLink) ----

    // The watch's report: the answer now, and whether a second one follows
    fun received(r: WatchReport): Pair<ByteArray, Boolean> {
        val before = state.report?.percent
        val seen = System.currentTimeMillis()
        update { it.copy(report = r.copy(dev = null), lastSeen = seen) } // (dev kept on its own: devText)
        if (r.percent != null) {
            logBattery(r.percent, r.charging)
            lowBattery(r.percent, before, r)
        }
        if (r.dev != null) {
            update { it.copy(devText = r.dev, devAt = seen) }
            DevFiles.addReport(r.dev, seen, r.percent, r.millivolts)
        }
        if (r.cities.isNotEmpty() && r.cities != state.cities) update { it.copy(cities = r.cities) }
        heard?.invoke(r)
        if (weatherIsFresh()) return answer(r) to false
        val now = if (state.setTime) System.currentTimeMillis() / 1000 else null
        return Answer.make(
            Link.Status.FETCHING, now, null, emptyList(), r.fahrenheit, state.dev,
        ) to true
    }

    suspend fun answerAfterFetch(r: WatchReport): ByteArray {
        val joined = fetching != null
        val began = System.currentTimeMillis()
        refresh()
        if (joined && !weatherFailed && !weatherIsFresh() && System.currentTimeMillis() - began < 5000) refresh()
        return answer(r)
    }

    private fun answer(r: WatchReport): ByteArray {
        val nowMs = System.currentTimeMillis()
        val list = watchCities.mapNotNull { c ->
            val w = state.weather[c.key]
            if (w != null && nowMs - w.fetched < USABLE_MS) c to w else null
        }
        val now = if (state.setTime) System.currentTimeMillis() / 1000 else null
        val all = watchCities
        if (list.isEmpty() || list.size != all.size) {
            return Answer.make(Link.Status.NO_WEATHER, now, null, emptyList(), r.fahrenheit, state.dev)
        }
        update { it.copy(weatherSent = System.currentTimeMillis()) }
        val weatherAt = list.map { it.second.fetched }.minOrNull()?.let { it / 1000 }
        return Answer.make(Link.Status.OK, now, weatherAt, list, r.fahrenheit, state.dev)
    }

    // The exchange is over (the watch hung up): the visit goes to the log
    fun exchanged(seconds: Double, rssi: Int?) {
        update { it.copy(lastExchange = seconds) }
        val r = state.report ?: return
        val t = state.lastSeen ?: return
        val v = Visit(t, r.percent, r.millivolts, r.charging, r.onUSB, seconds, rssi)
        update { it.copy(visits = (it.visits + v).takeLast(VISITS_KEPT)) }
        DevFiles.addVisit(v)
    }

    // 20 % and 10 %: a notification (not while it charges; once a threshold)
    private fun lowBattery(p: Int, before: Int?, r: WatchReport) {
        val (alert, told) = LowBattery.check(p, before, r.charging || r.onUSB, state.lowTold)
        if (told != state.lowTold) update { it.copy(lowTold = told) }
        if (alert == null || state.demo) return
        val left = battery(System.currentTimeMillis()).left?.let { Math.round(it).toInt() }
        val title = Words.now.lowTitle(p)
        val body = Words.now.lowBody(left)
        alerts.post(title, body, foreground)
    }

    val lowDue: Boolean
        get() = state.report?.let { !it.charging && !it.onUSB && (it.percent ?: 100) <= LowBattery.at[0] } ?: false

    // The app came to the front: a low-battery notification that waited for the permission goes now
    fun opened() {
        foreground = true
        alerts.opened(lowDue)
    }

    fun onNotificationPermission(granted: Boolean) {
        alerts.onPermissionResult(granted, lowDue)
    }

    // A note that fades by itself
    fun flash(text: String) {
        hint = text
        hintJob?.cancel()
        hintJob = scope.launch {
            delay(3000)
            hint = null
        }
    }

    private fun logBattery(pct: Int, charging: Boolean) {
        val t = System.currentTimeMillis()
        var log = state.batteryLog.filter { t - it.t < 4 * 86_400_000L }
        if (log.isNotEmpty() && t - log.last().t < 120_000) log = log.dropLast(1)
        log = log + BatteryPoint(t, pct, charging)
        update { it.copy(batteryLog = log) }
    }

    // ---- the battery, as the station counts it (energy.h's run: unplugged at, its percent then) ----

    fun battery(nowMs: Long): BatteryNow {
        val r = state.report ?: return BatteryNow()
        var b = BatteryNow(pct = r.percent, charging = r.charging, onUSB = r.onUSB)
        val u = r.unplugged
        val e = r.plugged
        if (u != null && e == null && !r.onUSB) { // on battery
            b = b.copy(since = u, run = nowMs - u)
            val p0 = r.unpluggedPercent
            val p = r.percent
            val seen = state.lastSeen
            if (p0 != null && p != null && seen != null) {
                val hours = (seen - u) / 3_600_000.0
                val drop = (p0 - p).toDouble()
                if (hours >= 0.5 && drop >= 1) b = b.copy(rate = drop / hours)
            }
            val rate = b.rate
            if (rate != null && rate > 0 && p != null) {
                val sinceLast = state.lastSeen?.let { (nowMs - it) / 3_600_000.0 } ?: 0.0
                b = b.copy(left = maxOf(0.0, p.toDouble() / rate - sinceLast))
            }
        } else if (u != null && e != null && e > u) { // charging: the last run
            b = b.copy(run = e - u)
            val pts = state.batteryLog.filter { it.t >= u && it.t <= e + 60_000 && !it.charging }
            val a = pts.firstOrNull()
            val z = pts.lastOrNull()
            if (a != null && z != null && z.t - a.t >= 1_800_000 && a.pct > z.pct) {
                b = b.copy(rate = (a.pct - z.pct).toDouble() / ((z.t - a.t) / 3_600_000.0))
            } else if (r.unpluggedPercent != null && z != null && z.pct < r.unpluggedPercent!! && z.t > u) {
                b = b.copy(rate = (r.unpluggedPercent!! - z.pct).toDouble() / ((z.t - u) / 3_600_000.0))
            }
        }
        val rate = b.rate
        if (rate != null && rate > 0) b = b.copy(full = 100 / rate)
        return b
    }

    fun paired(id: String, name: String) {
        update { it.copy(pairedID = id, watchName = name, demo = false) }
    }

    fun forget() {
        update {
            it.copy(
                pairedID = null, report = null, lastSeen = null, lastExchange = null, weatherSent = null,
                batteryLog = emptyList(), visits = emptyList(), devText = null, devAt = null,
                lowTold = emptyList(), demo = false, onboarded = false,
            )
        }
        rssi = null
    }

    // "Sync now": the watch can't be called (its Bluetooth is off between visits) — the weather gets fresh now and
    // goes to the watch on its next visit; a tap on the watch brings that visit now (the hint says so)
    suspend fun syncNow() {
        if (syncing) return
        if (link != LinkState.EXCHANGING) flash(Words.now.tapToUpdate)
        syncing = true
        try {
            refresh()
            if (state.demo) {
                delay(700)
                demoVisit(System.currentTimeMillis())
                if (!weatherFailed) update { it.copy(weatherSent = System.currentTimeMillis()) }
            }
        } finally {
            syncing = false
        }
    }

    // ---- the demo watch: the app without a watch ----

    fun startDemo() {
        update {
            it.copy(
                demo = true,
                watchName = "PopkaWatch 2.06",
                cities = if (it.cities.isEmpty()) demoCities else it.cities,
                onboarded = true,
            )
        }
        demoVisit(System.currentTimeMillis() - 120_000)
        scope.launch {
            refresh()
            if (!weatherFailed) update { it.copy(weatherSent = it.lastSeen) }
        }
    }

    fun demoVisit(t: Long) {
        val n = System.currentTimeMillis()
        update {
            it.copy(
                report = demoReport(n),
                batteryLog = demoLog(n),
                lastSeen = t,
                lastExchange = 1.2,
                visits = demoVisits(t),
                devText = demoDev(t),
                devAt = t,
            )
        }
    }

    private fun demoDev(nowMs: Long): String {
        val zone = ZoneId.systemDefault()
        val f = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US).withZone(zone)
        fun at(minutes: Double): String = f.format(Instant.ofEpochMilli(nowMs - (minutes * 60_000).toLong()))
        val hist = (13 downTo 0).map { h ->
            val pct = Math.round(78 + 1.6 * h).toInt()
            val hour = if (h == 0) "now" else "-${h}h"
            " ".repeat(4 - hour.length) + hour + String.format(Locale.US, " %3d%% %4d mV", pct, 3300 + pct * 88 / 10)
        }
        val worn = if (state.dev.every > 0) "${state.dev.every} min (phone)" else "15 min"
        return (listOf(
            "PopkaWatch 2.10 · amoled206 · up 13:43:12 · boot: power on",
            "energy: on battery 13h43m · 100% → 78% · 1.6 %/h · 3980 mV",
            "  screen on 41m (5%) · AOD 9h12m · dark 3h50m · avg 7.9 mA",
            "  screen 62 mA · AOD 2.0 mA · dark 0.9 mA · BLE 11.4 mA",
            "hist (hour, %, mV):",
        ) + hist.map { "  $it" } + listOf(
            "mem: internal 182 KB free (min 141, block 96) · PSRAM 6.1 MB free",
            "link: visits 24 · ok 24 · lost 0 · worn every $worn · dark ${if (state.dev.whileDark) "every $worn" else "60 min"}",
            "  BLE on 24.7 s today · avg 1.3 s · last rssi -61 · mtu 185",
            "  report 64 B + dev 1.4 KB · answer 482 B in 3 pieces",
            "log:",
            "  ${at(15.05)} ble: up, advertising (worn, 15 min)",
            "  ${at(15.04)} ble: phone connected, mtu 185",
            "  ${at(15.03)} wx: 3 cities from the phone · time set (+0.4 s)",
            "  ${at(15.02)} ble: off after 1.2 s",
            "  ${at(9.0)} wake: raise · face Focus · last visit 6 min ago",
            "  ${at(8.8)} sleep: AOD after 12 s",
            "  ${at(0.03)} ble: up, advertising",
            "  ${at(0.02)} ble: phone connected, mtu 185",
        )).joinToString("\n")
    }

    companion object {
        const val FRESH_MS = 10 * 60 * 1000L
        const val USABLE_MS = 6 * 3600 * 1000L
        // The watch's visits (its firmware): when woken, every 15 min in Always On (worn), hourly while dark, and on events
        const val WORN = 15 * 60L
        const val STILL = 60 * 60L
        const val VISITS_KEPT = 200

        val demoCities = listOf(
            WatchCity("Moscow", 55.7522, 37.6156),
            WatchCity("Saint Petersburg", 59.9386, 30.3141),
            WatchCity("New York", 40.7143, -74.006),
        )

        fun demoReport(nowMs: Long = System.currentTimeMillis()): WatchReport {
            val pattern = listOf(0, 0, 0, 0, 0, 0, 0, 120, 640, 1210, 310, 180, 540, 820, 260, 1150, 1003, 700, 450, 900, 300, 120, 0, 0)
            val hours = pattern.mapIndexed { i, v -> if (i <= 16) v else 0 }
            val today = hours.sum()
            val steps = WatchReport.Steps(today, 10000, hours, listOf(8120, 11240, 6900, 12050, 9310, 4870, today))
            return WatchReport(
                percent = 78, millivolts = 3980, charging = false, onUSB = false, fahrenheit = false,
                cities = demoCities, unplugged = nowMs - (13 * 3600 + 45 * 60) * 1000L, plugged = null,
                unpluggedPercent = 100, steps = steps, firmware = "2.10",
            )
        }

        // the demo watch's visits: off the cable 13 h 45 m ago at 100 %, a visit every 45 min, 1.6 %/h
        fun demoLog(nowMs: Long = System.currentTimeMillis()): List<BatteryPoint> {
            val start = nowMs - (13 * 3600 + 45 * 60) * 1000L
            val pts = ArrayList<BatteryPoint>()
            var t = start
            while (t < nowMs - 120_000) {
                val h = (t - start) / 3_600_000.0
                pts.add(BatteryPoint(t, Math.round(100 - 1.6 * h).toInt(), false))
                t += 45 * 60 * 1000L
            }
            pts.add(BatteryPoint(nowMs - 120_000, 78, false))
            return pts
        }

        // the same run as visits: lying still hourly, then worn for the last 3 hours (every 15 min); about 1.2 s an
        // exchange, the signal −55…−67 dBm
        fun demoVisits(last: Long): List<Visit> {
            val agos = ArrayList<Long>()
            var a = 13 * 3600L + 30 * 60
            while (a > 3 * 3600L) { agos.add(a); a -= 3600 }
            var b = 3 * 3600L
            while (b >= 0) { agos.add(b); b -= 15 * 60 }
            return agos.mapIndexed { i, ago ->
                val pct = Math.round(78 + 1.6 * ago / 3600.0).toInt()
                Visit(
                    t = last - ago * 1000L, pct = pct, mv = 3300 + pct * 88 / 10,
                    charging = false, usb = false, seconds = 1.0 + (i * 7 % 6) / 10.0,
                    rssi = -55 - (i * 5) % 13,
                )
            }
        }
    }
}
