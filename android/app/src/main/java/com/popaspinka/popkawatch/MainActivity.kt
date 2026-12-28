package com.popaspinka.popkawatch

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.popaspinka.popkawatch.ble.WatchLinkService
import com.popaspinka.popkawatch.model.AndroidSpeechMlKit
import com.popaspinka.popkawatch.model.SttEngine
import com.popaspinka.popkawatch.model.VoiceJournal
import com.popaspinka.popkawatch.model.WatchSpeech
import com.popaspinka.popkawatch.ui.DeveloperScreen
import com.popaspinka.popkawatch.ui.FirstRunScreen
import com.popaspinka.popkawatch.ui.HintToast
import com.popaspinka.popkawatch.ui.HomeScreen
import com.popaspinka.popkawatch.ui.PopkaTheme
import com.popaspinka.popkawatch.ui.SettingsScreen
import com.popaspinka.popkawatch.ui.VoiceAgentScreen
import com.popaspinka.popkawatch.ui.VoiceJournalScreen
import com.popaspinka.popkawatch.ui.WatchScreen
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val app get() = application as PopkaApp

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.BLACK),
        )
        setContent { PopkaTheme { AppRoot() } }
    }

    // Keep the watch link's foreground service running; with Android speech recognition chosen, and the microphone
    // permission granted, upgrade it (while this activity is visible) to the microphone type so the recognizer may
    // run while the app is in the background (Android 11+ / Android 14 while-in-use rules).
    fun syncMicService() {
        val m = app.model
        if (m.demo || m.pairedID == null) return
        val wantMic = m.voiceConfig.stt == SttEngine.ANDROID && !m.voiceConfig.androidOnDevice &&
            Build.VERSION.SDK_INT >= 30 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        WatchLinkService.start(this, wantMic)
    }

    override fun onStart() {
        super.onStart()
        val m = app.model
        m.opened()
        syncMicService()
        // Warm the speech + TTS service bindings every time the app becomes visible: background voice sessions then
        // reuse them instead of a refused background bindService.
        lifecycleScope.launch {
            val cfg = m.voiceConfig
            if (cfg.stt == SttEngine.ANDROID && cfg.androidOnDevice) {
                val result = try {
                    AndroidSpeechMlKit.prepare(cfg.language)
                } catch (e: Exception) {
                    "error: ${e.message ?: e.javaClass.simpleName}"
                }
                VoiceJournal.add("info", "Android speech model: $result")
            }
            if (cfg.watchSpeech) {
                val result = try {
                    WatchSpeech.warm(applicationContext, cfg.language)
                } catch (e: Exception) {
                    "error: ${e.message ?: e.javaClass.simpleName}"
                }
                VoiceJournal.add("info", "Watch speech engine: $result")
            }
        }
    }

    override fun onStop() {
        super.onStop()
        app.model.foreground = false
    }

    override fun onResume() {
        super.onResume()
        val m = app.model
        m.now = System.currentTimeMillis()
        if (m.onboarded) lifecycleScope.launch { m.refreshIfOld() }
    }
}

@Composable
private fun AppRoot() {
    val activity = LocalContext.current as ComponentActivity
    val app = activity.application as PopkaApp
    val model = app.model
    val link = app.link
    val ctx = LocalContext.current

    // the screens' clock: on each new minute
    LaunchedEffect(Unit) {
        while (true) {
            val n = System.currentTimeMillis()
            model.now = n
            val next = n + (60_000 - n % 60_000)
            delay(maxOf(100L, next - n + 50))
        }
    }

    // Bluetooth (and location on Android 10–11, needed to scan) permissions; RECORD_AUDIO when Android's speech
    // recognition is chosen (EXTRA_AUDIO_SOURCE still goes through SpeechRecognizer)
    val voiceStt = model.voiceConfig.stt
    val androidMlKit = model.voiceConfig.androidOnDevice
    val perms = remember(voiceStt, androidMlKit) {
        buildList {
            if (Build.VERSION.SDK_INT >= 31) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
            // ML Kit reads the watch's PCM through a pipe (no phone microphone); the platform fallback needs the mic
            if (voiceStt == SttEngine.ANDROID && !androidMlKit) add(Manifest.permission.RECORD_AUDIO)
        }
    }
    fun missing(): List<String> = perms.filter {
        ContextCompat.checkSelfPermission(ctx, it) != PackageManager.PERMISSION_GRANTED
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        link.onPermissionsChanged()
        (activity as? MainActivity)?.syncMicService()
    }
    val requestPerms: () -> Unit = {
        val m = missing()
        if (m.isNotEmpty()) permLauncher.launch(m.toTypedArray()) else link.onPermissionsChanged()
    }
    LaunchedEffect(perms) {
        val m = missing()
        if (m.isNotEmpty()) permLauncher.launch(m.toTypedArray())
    }
    // switching the speech engine in Settings → Agent: bring the service's microphone type up to date at once
    LaunchedEffect(voiceStt, androidMlKit) {
        (activity as? MainActivity)?.syncMicService()
    }
    // Android speech recognition (ML Kit): check / download the language model and keep its client bound & warmed
    // while the app is visible, so a voice question from the background reuses the existing service connection
    val speechLang = model.voiceConfig.language
    LaunchedEffect(voiceStt, androidMlKit, speechLang) {
        if (voiceStt == SttEngine.ANDROID && androidMlKit) {
            val result = try {
                AndroidSpeechMlKit.prepare(speechLang)
            } catch (e: Exception) {
                "error: ${e.message ?: e.javaClass.simpleName}"
            }
            VoiceJournal.add("info", "Android speech model: $result")
        }
    }
    // Same for the watch speaker's TTS engine: bind it while the app is visible; synthesizing later in the
    // background then uses the existing bound engine (Android refuses a fresh background bindService on this phone)
    val watchSpeechOn = model.voiceConfig.watchSpeech
    LaunchedEffect(watchSpeechOn, speechLang) {
        if (watchSpeechOn) {
            val result = try {
                WatchSpeech.warm(ctx.applicationContext, speechLang)
            } catch (e: Exception) {
                "error: ${e.message ?: e.javaClass.simpleName}"
            }
            VoiceJournal.add("info", "Watch speech engine: $result")
        }
    }

    val enableBt = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        link.onPermissionsChanged()
    }
    val requestEnableBt: () -> Unit = {
        try {
            enableBt.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        } catch (_: Exception) {
            requestPerms()
        }
    }

    // the notification permission (asked the first time a low-battery notification is due while in front)
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        model.onNotificationPermission(granted)
    }
    val wantNotif = model.alertsPermissionRequest
    LaunchedEffect(wantNotif) {
        if (wantNotif) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    // navigation: a small stack (Home → Watch/Settings → Developer)
    val stack = remember { mutableStateListOf<String>() }
    LaunchedEffect(model.onboarded) { stack.clear() }
    fun pop() { if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex) }
    BackHandler(enabled = model.onboarded && stack.isNotEmpty()) { pop() }

    Box(
        Modifier.fillMaxSize().background(Color.Black).systemBarsPadding(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        if (!model.onboarded) {
            FirstRunScreen(model, link, requestPerms, requestEnableBt)
        } else {
            when (stack.lastOrNull()) {
                null -> HomeScreen(
                    model,
                    onWatch = { stack.add("watch") },
                    onSettings = { stack.add("settings") },
                )
                "watch" -> WatchScreen(model, link, onBack = { pop() })
                "settings" -> SettingsScreen(
                    model, link,
                    onBack = { pop() },
                    onWatch = { stack.add("watch") },
                    onDeveloper = { stack.add("developer") },
                    onVoice = { stack.add("voice") },
                    onJournal = { stack.add("journal") },
                )
                "developer" -> DeveloperScreen(model, onBack = { pop() })
                "voice" -> VoiceAgentScreen(model, onBack = { pop() }, onOpenJournal = { stack.add("journal") })
                "journal" -> VoiceJournalScreen(onBack = { pop() })
            }
        }
        HintToast(model)
    }
}
