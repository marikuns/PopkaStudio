# PopkaWatch for Android

[A home page](../README.md) · [in Russian](android-app.ru.md)

**PopkaWatch for Android** is the phone side of the AMOLED 2.06 and 1.75 watch, a port of the iPhone app in `ios/`. It
gives the watch the weather of its cities and the exact time over Bluetooth, shows the watch's battery, steps and
visits on the phone, and can ask the Agent by voice (Soniox speech-to-text + a language model in Ollama on your
computer). The watch's firmware needs the phone platform label ("Paired with Android" / "Paired with iPhone", the 5th
byte of the answer's `'P'` block); speaking the answer on the watch's speaker also needs the current `voice.h` /
`sound.h` firmware.

The source is in `android/` (Kotlin + Jetpack Compose, minSdk 29 — Android 10 and newer, targetSdk 35).

## What is in the app

- **Home**: the watch drawn on its side, charge, the time on battery and the time left, the charge chart with the
  forecast, the visits of the last 24 h and the link line.
- **Watch**: link state, signal, battery, last exchange, the next visit, firmware, **Sync Now**, **Forget This Watch**.
- **Settings**: Watch, About, Developer (developer reports, visit interval, "also while dark", the watch's last
  developer report, the files `visits.csv` / `dev-reports.txt` to share, the visits list).
- **First run**: nearby watches, **Connect**, **Try the demo**; the demo watch works without hardware.
- **Link**: the same BLE protocol as the iOS app (`Proto.kt`, port of `Proto.swift`): service
  `8B3C0101-7A1E-4B5D-9C2F-504F504B5354`, report/answer/voice/text characteristics, the report parsed, the answer
  written in pieces.
- **Background**: the paired watch is kept with `connectGatt(autoConnect = true)` in a foreground service
  (`WatchLinkService`, type `connectedDevice`, quiet ongoing notification) and re-armed after every visit. Android has
  no exact `bluetooth-central` equivalent, so the app shows a permanent "Waiting for your watch to visit" notification
  while paired; keep it running (battery optimisation exclusion may help on aggressive phones).
- **Notifications**: a low-battery alert at 20 % and 10 %; Android 13+ asks for the notification permission the first
  time one is due in front, as the iOS app does.
- **Localisation**: every visible string is in `app/src/main/res/values/strings.xml`; add `values-ru/strings.xml`
  later to translate (English only for now, as agreed).

## Voice Agent (Settings → Agent)

The watch streams IMA ADPCM voice over the `voice` characteristic; the phone decodes it and answers back on the `text`
characteristic (`Voice.kt`). Settings → **Agent → Voice agent** chooses both halves without rebuilding:

| Speech recognition (`stt`) | Answer provider (`llm`) |
| --- | --- |
| **Soniox (cloud)** — WebSocket `stt-rt.soniox.com` (`stt-rt-v6`, one-way translation to English), key from the field or `soniox.key` file | **Ollama** — `/api/chat` on your computer, URL and model from the fields (empty fields fall back to `agent.json`) |
| **Android speech recognition** — Google’s on-device ML Kit GenAI Speech Recognition, Basic mode (`com.google.mlkit:genai-speech-recognition`, Android 12 / API 31+): the watch's PCM is streamed through a `ParcelFileDescriptor` (`AudioSource.fromPfd`, 16 kHz mono PCM16), language field (`ru-RU` default), the model downloads on first use; no phone microphone permission is needed in this mode. A **Use ML Kit on-device recognition** switch keeps the platform `SpeechRecognizer` + `EXTRA_AUDIO_SOURCE` fallback (Android 13+, only on recognizers that honor caller audio; needs `RECORD_AUDIO` and the foreground service's `microphone` type) | **OpenAI-compatible API** — any `{base}/chat/completions` with a Bearer key: OpenAI (`https://api.openai.com/v1`, `gpt-4o-mini`), OpenRouter, a local server, or OpenClaw. **OpenCode server** — a remote OpenCode V2 server in a specific session picked in the app (see below) |

**Remote OpenCode server.** Start OpenCode on the computer with a fixed password and a LAN address:

```bash
OPENCODE_PASSWORD="a-long-secret" opencode serve --hostname 0.0.0.0 --port 4096
```

In **Settings → Agent → Voice agent** pick **Answer provider → OpenCode server**, enter the server URL
(`http://<computer>:4096`), the password (or a pairing token: `opencode pair`, or `POST /api/pair` with the password
then `GET /auth/connect/<code>` with `Accept: application/json`), press **Load sessions** and pick a session from the
list (or paste its id). Every voice question is sent as `POST /api/session/{id}/prompt` as the recognized question
text, with no extra prompt added (the chosen session keeps its own instructions/agent; short-answer instructions
belong in that session's agent/prompt); the reply streams from `GET /api/event` (`session.text.delta` for that session,
finished by `session.execution.succeeded` / `session.idle`) and falls back to reading the last assistant message via
`GET /api/session/{id}/message`. Cancelling the voice question best-effort calls `/api/session/{id}/interrupt`.
Authentication is HTTP Basic with username `opencode`. The server runs its agent with that session's project context
and tools and can run commands and edit files on that computer — keep it on a trusted LAN/VPN and never expose it to
the internet.

**OpenClaw needs no special client option — it is a normal OpenAI-compatible endpoint, with two server-side things
to turn on:** the endpoint is **disabled by default** (`gateway.http.endpoints.chatCompletions.enabled: true` in
`~/.openclaw/openclaw.json`), and auth is the Gateway token (`gateway.auth.token` / `OPENCLAW_GATEWAY_TOKEN`) sent as
`Authorization: Bearer …`. Use Base URL `http://<computer>:18789/v1`, Model `openclaw/default` (or
`openclaw/<agentId>`), and let the Gateway listen on your LAN/VPN (`gateway.bind`, not loopback) — the phone is
another host. The app sends the OpenAI `user` field as `conv:<id>` so OpenClaw continues one session; **New
conversation** rotates the id. Streaming (`stream: true` SSE) is supported. Treat the token as full operator access:
keep the endpoint on your LAN/VPN, never on the public internet. The **OpenClaw preset** fills the model and URL
(edit the host), and the **OpenAI preset** fills the official OpenAI URL/model. **Live English drafts** are turned off
for OpenClaw because each draft would start another agent run.

The legacy files still work as fallbacks when a field is empty:

```powershell
adb push soniox.key \sdcard\Android\data\com.popaspinka.popkawatch\files\soniox.key
adb push agent.json \sdcard\Android\data\com.popaspinka.popkawatch\files\agent.json
```

`agent.json`: `{"url": "http://<your-computer>:11434", "model": "gemma3:4b"}`. Cleartext HTTP is allowed in the
manifest for the local Ollama / OpenClaw.

### Spoken answers on the watch

**Speak answers on the watch** (Settings → Agent → Voice agent, on by default) makes the watch read the shown answer
aloud. The phone synthesizes the answer with Android's `TextToSpeech` into a temporary WAV (the voice is picked from
the text: Cyrillic → `ru-RU`, Latin → `en-US`, else the recognition language), converts it to 16 kHz mono PCM16,
encodes it as IMA ADPCM packets of 960 samples (60 ms, 484 bytes = two MTU-247 pieces; each packet carries its
predictor and step index, so a lost packet costs only that packet) and sends them as `'V'` messages
(`'V' [predictor i16] [index u8] [nibbles]`) on the `text` characteristic before `'Z'`. The watch's `voice.h` decodes them into a 512 KB PSRAM ring
(16 s at 16 kHz) and plays them through the board's speaker (`sound.h` `snd_phone`); if the speaker bus already
runs at another rate (22 050 Hz) the fill resamples linearly. A new press or leaving the Agent screen stops the voice.
A board without a speaker ignores `'V'` (text works as before); an older watch firmware also ignores it. A TTS
failure never drops the text answer: the journal logs `Watch speech skipped: ...`, and a successful one
`Watch speech: <locale>, <seconds> s, <packets> packets`. Android TTS needs a speech engine with the chosen language
installed; the manifest's `<queries>` entry lets Android 11+ find it.

### Voice assistant journal

Every session is logged in the app: **Settings → Agent → Agent journal** shows newest-first entries with time and kind
(`press`, `voice`, `question`, `ask`, `answer`, `error`, `cancel`, `info`) — speech engine start, final question,
provider/model asked, streamed answer, errors from the recognizer or API. The journal is kept across launches
(`voice-journal.jsonl` in the app's shared folder, last 300 entries), and can be copied, shared or cleared. The
iOS-compatible `voice.txt` in the same folder keeps the detailed per-session timings too. API keys and tokens are
never written to the journal.

## Tools (installed in `D:\Development\Android\`)

| Tool | Version | Download | Installed to |
| --- | --- | --- | --- |
| Eclipse Temurin JDK | 21 LTS (21.0.13.1) | `https://api.adoptium.net/v3/binary/latest/21/ga/windows/x64/jdk/hotspot/normal/eclipse` | `D:\Development\Android\jdk` |
| Gradle | 8.9 (bin zip) | `https://services.gradle.org/distributions/gradle-8.9-bin.zip` | `D:\Development\Android\gradle\gradle-8.9` |
| Android command-line tools | build 13114758 (latest) | `https://dl.google.com/android/repository/commandlinetools-win-13114758_latest.zip` | `D:\Development\Android\sdk\cmdline-tools\latest` |
| Android SDK packages (`sdkmanager`) | platform-tools 37.0.3, `platforms;android-35`, `build-tools;35.0.0` | via `sdkmanager` | `D:\Development\Android\sdk` |
| Gradle dependency cache | — | downloaded by Gradle | `D:\Development\Android\gradle-home` |
| Android user home (adb keys, etc.) | — | created by tools | `D:\Development\Android\android-home` |

Not downloaded on purpose: Android Studio (a GUI IDE, optional — the build works from the command line) and the
emulator with system images (~2 GB, and an emulator has no Bluetooth LE to test the watch link). The existing
`D:\Development\Android\apk-decompiler_1.1` folder was not touched.

Environment variables used for builds (PowerShell):

```powershell
$env:JAVA_HOME        = 'D:\Development\Android\jdk'
$env:ANDROID_HOME     = 'D:\Development\Android\sdk'
$env:ANDROID_USER_HOME = 'D:\Development\Android\android-home'
$env:GRADLE_USER_HOME = 'D:\Development\Android\gradle-home'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
```

## Build and test

```powershell
cd android
.\gradlew.bat :app:testDebugUnitTest   # JVM tests: protocol, pieces, answer/platform byte, ADPCM
.\gradlew.bat :app:assembleDebug       # app/build/outputs/apk/debug/app-debug.apk
```

Install on a phone over USB (debugging enabled):

```powershell
D:\Development\Android\sdk\platform-tools\adb.exe install -r app\build\outputs\apk\debug\app-debug.apk
```

or open `android/` in Android Studio on any machine with `local.properties` pointing at an SDK. The Android SDK
location for this checkout is in `android/local.properties` (git-ignored).

## First run on the phone

1. Allow **Nearby devices** (Bluetooth) — Android 12+; on Android 10–11 the scan also needs **Location**, because
   that is how those versions gate BLE scanning.
2. Turn Bluetooth on if asked.
3. On the watch open **Phone → Pair** (or wake it) and pick it in **NEARBY → Connect**. The watch advertises for 5 s
   per visit; wake it again if it fell asleep.
4. Leave the app running in the background: the foreground service keeps the pending `autoConnect` link. The watch
   visits by itself (a tap or raise, every 15 min worn, hourly while dark, on the cable, low battery, 10 000 steps).
   The phone can't call it: **Sync Now** gets fresh weather for its next visit.

## Changes outside `android/`

- `firmware/PopkaWatch/wxble.h`: stores the phone's platform from the answer's `'P'` block (5th byte; saved in flash
  as `pos`), exposes `wxb_phone_os()`.
- `firmware/PopkaWatch/phone.h`: the paired screen says **Paired with Android** / **Связан с Android** when
  `wxb_phone_os() == 1`, otherwise **Paired with iPhone** / **Связан с iPhone** (also for older apps that send 4 bytes).
- `ios/PopkaWatch/Model/Proto.swift`: the iPhone's answer now carries the platform byte explicitly (`0`).

## Not tried on hardware here

This checkout was built on Windows without a physical Android phone or watch: the APK builds, all JVM protocol tests
pass, but the real BLE exchange, background visits, voice session and the watch's new label have not been exercised on
a device yet. The iOS change was not compiled (needs a Mac with Xcode), and the firmware changes were not compiled
with the ESP32 toolchain here.
