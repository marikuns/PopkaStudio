// PhoneLink.kt — Bluetooth: finding the watch the first time, then a pending connection to it that never times out.
// A port of ios/PopkaWatch/Model/WatchLink.swift to Android's BluetoothGatt: the paired watch is kept with
// connectGatt(autoConnect = true) (the phone's closest thing to iOS's pending connection), inside a foreground
// service, and re-armed after every visit. The watch advertises 5 s for each visit, the phone connects the moment it
// appears; the exchange: subscribe to the report, the watch notifies it, the phone writes the answer (Proto.kt); the
// watch disconnects and turns Bluetooth off; the phone waits for the next visit.
package com.popaspinka.popkawatch.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import com.popaspinka.popkawatch.model.AppModel
import com.popaspinka.popkawatch.model.Assembler
import com.popaspinka.popkawatch.model.Link
import com.popaspinka.popkawatch.model.LinkState
import com.popaspinka.popkawatch.model.Nearby
import com.popaspinka.popkawatch.model.Pieces
import com.popaspinka.popkawatch.model.SttEngine
import com.popaspinka.popkawatch.model.VoiceSession
import com.popaspinka.popkawatch.model.VoiceSessionFactory
import com.popaspinka.popkawatch.model.WatchReport
import com.popaspinka.popkawatch.model.Words
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Every BLE call is guarded by the runtime permission checks below (hasConnect/hasScan or start/startScan) and by
// try/catch around SecurityException, so the lint's static MissingPermission check does not see it.
@SuppressLint("MissingPermission")
class PhoneLink(private val context: Context, private val model: AppModel) {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val adapter: BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private var scanner: BluetoothLeScanner? = null
    private var scanning = false
    private var wantScan = false
    private val found = HashMap<String, BluetoothDevice>()

    private var gatt: BluetoothGatt? = null
    private var connecting: BluetoothDevice? = null
    private var reportChar: BluetoothGattCharacteristic? = null
    private var answerChar: BluetoothGattCharacteristic? = null
    private var voiceChar: BluetoothGattCharacteristic? = null
    private var textChar: BluetoothGattCharacteristic? = null
    private val subscribeQueue = ArrayDeque<BluetoothGattCharacteristic>()

    private var voice: VoiceSession? = null
    private val textMsgs = ArrayDeque<ByteArray>()   // messages to the watch's text characteristic, in order
    private val textPieces = ArrayDeque<ByteArray>()
    private var pieces = Assembler()
    private val outbox = ArrayDeque<ByteArray>()
    private var started: Long? = null
    private var rssiNow: Int? = null

    private var pairing = false
    private var pairTimeout: Job? = null
    private var safety: Job? = null
    private var rearmJob: Job? = null
    private var writeBusy = false
    private var textBusy = false
    private var voiceWake: PowerManager.WakeLock? = null
    private var mtu = 23
    private var ready = false
    private var discoverStarted = false

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, intent: Intent?) {
            when (intent?.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_OFF -> onBluetoothOff()
                BluetoothAdapter.STATE_ON -> onBluetoothOn()
            }
        }
    }

    init {
        ContextCompat.registerReceiver(
            context, btReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED,
        )
    }

    // ---- permissions ----

    private fun hasConnect(): Boolean = try {
        if (Build.VERSION.SDK_INT >= 31) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    } catch (_: Exception) {
        false
    }

    private fun hasScan(): Boolean = try {
        if (Build.VERSION.SDK_INT >= 31) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) ==
                PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        }
    } catch (_: Exception) {
        false
    }

    private fun enabled(): Boolean? = try {
        adapter?.isEnabled
    } catch (_: SecurityException) {
        null
    }

    // ---- start / search ----

    fun start() {
        if (adapter == null) {
            model.link = LinkState.UNSUPPORTED
            return
        }
        if (!hasConnect()) {
            model.link = LinkState.UNAUTHORIZED
            return
        }
        when (enabled()) {
            null -> model.link = LinkState.UNAUTHORIZED
            false -> {
                model.link = LinkState.OFF
                return
            }
            true -> Unit
        }
        if (model.pairedID != null) waitForWatch()
        else if (model.link != LinkState.SEARCHING && model.link != LinkState.CONNECTING) model.link = LinkState.IDLE
    }

    fun onPermissionsChanged() {
        if (wantScan) search() else start()
    }

    fun search() {
        wantScan = true
        start()
        startScan()
    }

    fun stopSearch() {
        wantScan = false
        stopScan()
        if (model.link == LinkState.SEARCHING) model.link = LinkState.IDLE
    }

    private fun startScan() {
        if (!wantScan || scanning) return
        if (adapter == null) {
            model.link = LinkState.UNSUPPORTED
            return
        }
        if (!hasScan() || !hasConnect()) {
            model.link = LinkState.UNAUTHORIZED
            return
        }
        if (enabled() != true) {
            model.link = LinkState.OFF
            return
        }
        val s = try { adapter.bluetoothLeScanner } catch (_: SecurityException) { null }
        if (s == null) {
            model.link = LinkState.UNSUPPORTED
            return
        }
        scanner = s
        found.clear()
        model.nearby = emptyList()
        scanning = true
        model.link = LinkState.SEARCHING
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(Link.service)).build()
        try {
            s.startScan(listOf(filter), settings, scanCallback)
        } catch (_: SecurityException) {
            scanning = false
            model.link = LinkState.UNAUTHORIZED
        } catch (_: Exception) {
            scanning = false
            model.link = LinkState.UNSUPPORTED
        }
    }

    private fun stopScan() {
        if (!scanning) return
        scanning = false
        try { scanner?.stopScan(scanCallback) } catch (_: Exception) { }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (!wantScan && !pairing) return
            val dev = try { result.device } catch (_: SecurityException) { return }
            val addr = try { dev.address } catch (_: SecurityException) { return } ?: return
            val r = result.rssi
            if (r >= 0) return // (127 — not measured)
            val name = result.scanRecord?.deviceName ?: safeName(dev) ?: "PopkaWatch"
            main.post {
                if (!wantScan && !pairing) return@post
                if (!hasConnect()) return@post
                found[addr] = dev
                val list = model.nearby.toMutableList()
                val i = list.indexOfFirst { it.id == addr }
                if (i >= 0) list[i] = list[i].copy(rssi = (list[i].rssi * 3 + r) / 4, name = name)
                else list.add(Nearby(addr, name, r))
                model.nearby = list
            }
        }

        override fun onScanFailed(errorCode: Int) {
            main.post {
                scanning = false
                if (wantScan) model.link = if (errorCode == ScanCallback.SCAN_FAILED_FEATURE_UNSUPPORTED) {
                    LinkState.UNSUPPORTED
                } else {
                    LinkState.IDLE
                }
            }
        }
    }

    private fun safeName(dev: BluetoothDevice?): String? = try { dev?.name } catch (_: SecurityException) { null }
    private fun safeAddress(dev: BluetoothDevice?): String? = try { dev?.address } catch (_: SecurityException) { null }

    // ---- pairing ----

    fun pair(id: String) {
        if (pairing) return
        val dev = found[id] ?: return
        if (enabled() != true || !hasConnect()) return
        stopSearch()
        pairing = true
        model.pairNote = null
        model.pairingWith = id
        model.link = LinkState.CONNECTING
        closeGatt(disconnect = true)
        connecting = dev
        val g = connectGatt(dev, autoConnect = false)
        if (g == null) {
            cancelPairing()
            model.pairNote = Words.now.noAnswer
            return
        }
        gatt = g
        // A watch advertises for 5 s at a time: no link in 20 s — it has gone to sleep
        pairTimeout?.cancel()
        pairTimeout = scope.launch {
            delay(20_000)
            if (pairing && started == null) {
                cancelPairing()
                model.pairNote = Words.now.noAnswer
            }
        }
    }

    fun cancelPairing() {
        if (!pairing) return
        endPairing()
        finish()
        closeGatt(disconnect = true)
        model.link = LinkState.IDLE
        search()
    }

    private fun endPairing() {
        pairing = false
        model.pairingWith = null
        pairTimeout?.cancel()
        pairTimeout = null
    }

    fun forget() {
        endPairing()
        finish()
        closeGatt(disconnect = true)
        stopScan()
        wantScan = false
        connecting = null
        model.forget()
        model.link = LinkState.IDLE
        WatchLinkService.stop(context)
    }

    // ---- the link ----

    @SuppressLint("MissingPermission")
    private fun connectGatt(dev: BluetoothDevice, autoConnect: Boolean): BluetoothGatt? {
        if (!hasConnect()) return null
        return try {
            dev.connectGatt(context, autoConnect, gattCallback, BluetoothDevice.TRANSPORT_LE)
        } catch (_: Exception) {
            null
        }
    }

    private fun waitForWatch() {
        if (adapter == null) {
            model.link = LinkState.UNSUPPORTED
            return
        }
        if (!hasConnect()) {
            model.link = LinkState.UNAUTHORIZED
            return
        }
        if (enabled() != true) {
            model.link = LinkState.OFF
            return
        }
        val id = model.pairedID ?: return
        if (pairing || gatt != null) return
        val dev = try { adapter.getRemoteDevice(id) } catch (_: Exception) { null }
        if (dev == null) {
            model.link = LinkState.IDLE
            return
        }
        model.link = LinkState.WAITING
        rearmJob?.cancel()
        val g = connectGatt(dev, autoConnect = true)
        if (g == null) {
            model.link = LinkState.IDLE
            return
        }
        gatt = g
    }

    private fun closeGatt(disconnect: Boolean) {
        safety?.cancel()
        safety = null
        val g = gatt
        gatt = null
        clearChars()
        ready = false
        writeBusy = false
        textBusy = false
        outbox.clear()
        textMsgs.clear()
        textPieces.clear()
        subscribeQueue.clear()
        pieces = Assembler()
        voice?.cancel("link closed")
        voice = null
        try {
            if (voiceWake?.isHeld == true) voiceWake?.release()
        } catch (_: Exception) {
        }
        if (g != null) {
            try {
                if (disconnect) g.disconnect()
                g.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun clearChars() {
        reportChar = null
        answerChar = null
        voiceChar = null
        textChar = null
        subscribeQueue.clear()
    }

    // The exchange is over: the watch hung up, or Bluetooth went off
    private fun finish() {
        safety?.cancel()
        safety = null
        voice?.cancel()
        voice = null
        val s = started
        val seen = model.lastSeen
        if (s != null && seen != null && seen >= s) {
            model.exchanged((System.currentTimeMillis() - s) / 1000.0, rssiNow)
        }
        started = null
        ready = false
        writeBusy = false
        textBusy = false
        outbox.clear()
        textMsgs.clear()
        textPieces.clear()
        try {
            if (voiceWake?.isHeld == true) voiceWake?.release()
        } catch (_: Exception) {
        }
    }

    private fun begin(g: BluetoothGatt, dev: BluetoothDevice) {
        started = System.currentTimeMillis()
        rssiNow = null
        pieces = Assembler()
        outbox.clear()
        clearChars()
        voice?.cancel()
        voice = null
        textMsgs.clear()
        textPieces.clear()
        ready = false
        writeBusy = false
        textBusy = false
        discoverStarted = false
        mtu = 23
        model.link = LinkState.EXCHANGING
        keepAlive(g, false)
        try { g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) } catch (_: Exception) { }
        val requested = try { g.requestMtu(247) } catch (_: Exception) { false }
        if (!requested) startDiscover(g)
        // (some phones do not raise onMtuChanged: go on to the services anyway)
        main.postDelayed({ if (gatt === g && started != null) startDiscover(g) }, 1500)
    }

    private fun startDiscover(g: BluetoothGatt) {
        if (gatt !== g || discoverStarted) return
        discoverStarted = true
        try { g.discoverServices() } catch (_: Exception) { }
    }

    // (an exchange takes 1–2 s; the watch hangs up itself — this is in case it doesn't; a voice session moves it on.
    // A voice visit's link stands while the Agent is on the watch's screen — voice.h: half an hour from its last sign)
    private fun keepAlive(g: BluetoothGatt, standing: Boolean) {
        safety?.cancel()
        val wait = if (standing) 1_800_000L else 25_000L
        safety = scope.launch {
            delay(wait)
            if (gatt === g && started != null) {
                try { g.disconnect() } catch (_: Exception) { }
            }
        }
    }

    private fun subscribeNext(g: BluetoothGatt) {
        if (gatt !== g) return
        val ch = subscribeQueue.firstOrNull()
        if (ch == null) {
            ready = true
            writeNext(g)
            nextText(g)
            return
        }
        if (reportChar == null && answerChar == null) {
            // (not a watch's service — nothing to subscribe to)
            subscribeQueue.clear()
            ready = true
            nextText(g)
            return
        }
        val enable = ByteArray(2)
        enable[0] = if (ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) 0x01 else 0x02
        enable[1] = 0x00
        val cccd = ch.getDescriptor(CCCD_UUID)
        try {
            g.setCharacteristicNotification(ch, true)
            if (cccd == null) {
                subscribeQueue.removeFirstOrNull()
                subscribeNext(g)
                return
            }
            val ok = if (Build.VERSION.SDK_INT >= 33) {
                g.writeDescriptor(cccd, enable) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                cccd.value = enable
                @Suppress("DEPRECATION")
                g.writeDescriptor(cccd)
            }
            if (!ok) {
                subscribeQueue.removeFirstOrNull()
                subscribeNext(g)
            }
        } catch (_: SecurityException) {
            subscribeQueue.clear()
        }
    }

    private fun clearText() {
        textMsgs.clear()
        textPieces.clear()
        releaseVoiceWakeIfIdle()
    }

    // Keep the CPU awake while a question is recognized, answered (TTS), and its text + voice packets go out; the
    // screen may be off and the app in the background. Released when the voice session is closed and all its queued
    // messages have been written (10 minutes at most if something never acknowledges).
    private fun acquireVoiceWake() {
        if (voiceWake == null) {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val wl = try {
                pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PopkaWatch:voice")
            } catch (_: Exception) {
                null
            }
            wl?.setReferenceCounted(false)
            voiceWake = wl
        }
        try {
            voiceWake?.acquire(10 * 60 * 1000L)
        } catch (_: Exception) {
        }
    }

    private fun releaseVoiceWakeIfIdle() {
        if (voiceWake?.isHeld != true) return
        if ((voice == null || voice?.closed == true) && textMsgs.isEmpty() && textPieces.isEmpty() && !textBusy) {
            try {
                voiceWake?.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun startVoice(g: BluetoothGatt) {
        voice?.cancel()
        // a new question: the last answer's words and its voice still queued must not reach the new session ('Z' would
        // end it, 'V' would speak the old answer while the finger listens)
        clearText()
        acquireVoiceWake()
        // each session takes the settings as they are now (Settings → Agent)
        voice = VoiceSessionFactory.create(context, model.voiceConfig) { d ->
            main.post { if (gatt === g && started != null) sendText(d, g) }
        }
    }

    // The Agent's words to the watch: a newer question replaces one still waiting (only the latest guess matters)
    private fun sendText(d: ByteArray, g: BluetoothGatt) {
        if (d.isNotEmpty() && d[0] == 'Q'.code.toByte()) textMsgs.removeAll { it.firstOrNull() == 'Q'.code.toByte() }
        textMsgs.addLast(d)
        nextText(g)
    }

    @SuppressLint("MissingPermission")
    private fun nextText(g: BluetoothGatt) {
        if (gatt !== g || !ready || textBusy) return
        val ch = textChar ?: return
        val size = maxOf(20, mtu - 3)
        if (textPieces.isEmpty()) {
            val msg = textMsgs.removeFirstOrNull()
            if (msg == null) {
                releaseVoiceWakeIfIdle()
                return
            }
            textPieces.addAll(Pieces.split(msg, size))
        }
        if (textPieces.isEmpty()) return
        val piece = textPieces.removeFirst()
        textBusy = true
        val ok = writeChar(g, ch, piece, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
        if (!ok) {
            textPieces.addFirst(piece)
            textBusy = false
            main.postDelayed({ if (gatt === g && ready) nextText(g) }, 120)
        }
    }

    private fun got(g: BluetoothGatt, bytes: ByteArray) {
        val r = try { WatchReport.parse(bytes) } catch (_: Exception) { return }
        keepAlive(g, voiceChar != null)
        val addr = safeAddress(g.device)
        if (r.linkState == 3) { // Unpair on the watch: it says goodbye — forgotten here too
            if (pairing || model.pairedID == addr) {
                forget()
                model.pairNote = Words.now.unpaired
            }
            return
        }
        if (r.othersWatch) { // paired with another phone: it would not take this one's answers
            val mine = model.pairedID == addr
            endPairing()
            if (mine) {
                forget()
            } else {
                closeGatt(disconnect = true)
                connecting = null
                model.link = LinkState.IDLE
                search()
            }
            model.pairNote = Words.now.othersWatch
            return
        }
        if (pairing) {
            endPairing()
            val name = safeName(g.device) ?: "PopkaWatch"
            if (addr != null) model.paired(addr, name)
            model.pairNote = null
            val mic = model.voiceConfig.stt == SttEngine.ANDROID && !model.voiceConfig.androidOnDevice &&
                Build.VERSION.SDK_INT >= 30 &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            WatchLinkService.start(context, mic)
        }
        val (now, follows) = model.received(r)
        send(now, g)
        if (follows) {
            scope.launch {
                val d = model.answerAfterFetch(r)
                if (gatt === g) send(d, g)
            }
        }
    }

    private fun send(d: ByteArray, g: BluetoothGatt) {
        val idle = outbox.isEmpty()
        val size = maxOf(20, mtu - 3)
        outbox.addAll(Pieces.split(d, size))
        if (idle) writeNext(g)
    }

    @SuppressLint("MissingPermission")
    private fun writeNext(g: BluetoothGatt) {
        if (gatt !== g || !ready || writeBusy) return
        val ch = answerChar ?: return
        if (outbox.isEmpty()) return
        val piece = outbox.removeFirst()
        writeBusy = true
        val ok = writeChar(g, ch, piece, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
        if (!ok) {
            outbox.addFirst(piece)
            writeBusy = false
            main.postDelayed({ if (gatt === g && ready) writeNext(g) }, 120)
        }
    }

    @SuppressLint("MissingPermission")
    private fun writeChar(
        g: BluetoothGatt,
        ch: BluetoothGattCharacteristic,
        value: ByteArray,
        writeType: Int,
    ): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeCharacteristic(ch, value, writeType) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                ch.writeType = writeType
                @Suppress("DEPRECATION")
                ch.value = value
                @Suppress("DEPRECATION")
                g.writeCharacteristic(ch)
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun onBluetoothOff() {
        endPairing()
        finish()
        closeGatt(disconnect = false)
        stopScan()
        connecting = null
        model.nearby = emptyList()
        model.link = LinkState.OFF
    }

    private fun onBluetoothOn() {
        if (wantScan) search()
        else if (model.pairedID != null) waitForWatch()
        else model.link = LinkState.IDLE
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            main.post {
                if (gatt !== g) {
                    try { g.close() } catch (_: Exception) { }
                    return@post
                }
                when (newState) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        pairTimeout?.cancel()
                        val dev = try { g.device } catch (_: SecurityException) { null }
                        if (dev != null) begin(g, dev) else {
                            closeGatt(disconnect = true)
                            model.link = LinkState.IDLE
                        }
                    }
                    BluetoothProfile.STATE_DISCONNECTED -> {
                        val was = started != null
                        val wasPairing = pairing
                        finish()
                        try { g.close() } catch (_: Exception) { }
                        if (gatt === g) {
                            gatt = null
                            clearChars()
                        }
                        connecting = null
                        if (wasPairing) {
                            cancelPairing()
                            if (!was) model.pairNote = Words.now.noAnswer
                        } else if (model.pairedID != null && !pairing) {
                            model.link = LinkState.WAITING
                            rearmJob?.cancel()
                            rearmJob = scope.launch {
                                delay(800)
                                if (model.pairedID != null && !pairing && gatt == null) waitForWatch()
                            }
                        } else if (!pairing && model.link == LinkState.EXCHANGING) {
                            model.link = LinkState.IDLE
                        }
                    }
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            main.post {
                if (gatt !== g) return@post
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    try { g.disconnect() } catch (_: Exception) { }
                    return@post
                }
                val s = try { g.getService(Link.service) } catch (_: Exception) { null }
                if (s == null) {
                    try { g.disconnect() } catch (_: Exception) { }
                    return@post
                }
                reportChar = s.getCharacteristic(Link.report)
                answerChar = s.getCharacteristic(Link.answer)
                voiceChar = s.getCharacteristic(Link.voice)
                textChar = s.getCharacteristic(Link.text)
                subscribeQueue.clear()
                voiceChar?.let { subscribeQueue.addLast(it) }
                reportChar?.let { subscribeQueue.addLast(it) }
                keepAlive(g, voiceChar != null)
                subscribeNext(g)
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            main.post {
                if (gatt !== g) return@post
                if (descriptor.uuid == CCCD_UUID) {
                    subscribeQueue.removeFirstOrNull()
                    subscribeNext(g)
                }
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            val value = try { ch.value } catch (_: Exception) { null }
            if (value == null) return
            val uuid = ch.uuid
            val copy = value.copyOf()
            main.post { if (gatt === g) onNotify(g, uuid, copy) }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
            main.post {
                if (gatt !== g) return@post
                when (ch.uuid) {
                    Link.text -> {
                        textBusy = false
                        nextText(g)
                        releaseVoiceWakeIfIdle()
                    }
                    Link.answer -> {
                        writeBusy = false
                        writeNext(g)
                    }
                    else -> Unit
                }
            }
        }

        override fun onReadRemoteRssi(g: BluetoothGatt, rssi: Int, status: Int) {
            main.post {
                if (gatt === g && status == BluetoothGatt.GATT_SUCCESS) {
                    model.rssi = rssi
                    rssiNow = rssi
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtuValue: Int, status: Int) {
            main.post {
                if (gatt !== g) return@post
                mtu = if (status == BluetoothGatt.GATT_SUCCESS) mtuValue else 23
                startDiscover(g)
            }
        }
    }

    private fun onNotify(g: BluetoothGatt, uuid: java.util.UUID, b: ByteArray) {
        if (uuid == Link.voice) {
            if (b.isEmpty()) return
            when (b[0].toInt()) {
                'P'.code -> { // (a finger pressed: Soniox opened now — the voice comes ~0.35 s later, if it holds)
                    if (voice == null || voice?.began == true || voice?.closed == true) startVoice(g)
                    voice?.note("pressed")
                    voice?.prepare()
                }
                'C'.code -> { // (a tap after all, or the Agent left: nothing more)
                    voice?.cancel("dropped by the watch")
                    voice = null
                    clearText()
                }
                'S'.code -> {
                    if (voice == null || voice?.began == true || voice?.closed == true) startVoice(g)
                    voice?.packet(b)
                }
                else -> voice?.packet(b)
            }
            keepAlive(g, true)
            return
        }
        if (uuid != Link.report) return
        val whole = pieces.add(b) ?: return
        got(g, whole)
    }

    companion object {
        private val CCCD_UUID: java.util.UUID = java.util.UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
