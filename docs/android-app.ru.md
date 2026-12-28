# PopkaWatch для Android

[Главная страница](../README.ru.md) · [по-английски](android-app.md)

**PopkaWatch для Android** — телефонная сторона часов AMOLED 2.06 и 1.75, порт iPhone-приложения из `ios/`.
Передаёт на часы погоду их городов и точное время по Bluetooth, показывает на телефоне заряд часов, шаги и визиты,
умеет спросить Агента голосом (распознавание Soniox + языковая модель в Ollama на вашем компьютере). Прошивке часов
нужна подпись платформы телефона («Paired with Android» / «Paired with iPhone» — 5-й байт блока `'P'` в ответе), а для
озвучивания ответа динамиком часов — ещё и текущие `voice.h` / `sound.h`.

Исходники в `android/` (Kotlin + Jetpack Compose, minSdk 29 — Android 10 и новее, targetSdk 35).

## Что в приложении

- **Home**: часы лёжа, заряд, время на батарее и сколько осталось, график заряда с прогнозом, визиты за 24 ч и
  строка связи.
- **Watch**: состояние связи, сигнал, заряд, последний обмен, следующий визит, прошивка, **Sync Now**,
  **Forget This Watch**.
- **Settings**: Watch, About, Developer (отчёты, интервал визитов, «Also while dark», последний developer-отчёт,
  файлы `visits.csv` / `dev-reports.txt` с «Поделиться», список визитов).
- **First run**: соседние часы, **Connect**, **Try the demo**; демо-часы работают без железа.
- **Связь**: тот же BLE-протокол, что в iOS (`Proto.kt` — порт `Proto.swift`): сервис
  `8B3C0101-7A1E-4B5D-9C2F-504F504B5354`, характеристики report/answer/voice/text, разбор отчёта и запись ответа
  кусками.
- **Фон**: спаренные часы держатся через `connectGatt(autoConnect = true)` в foreground-сервисе
  (`WatchLinkService`, тип `connectedDevice`, тихое постоянное уведомление) и перевзводятся после каждого визита.
  Точного аналога `bluetooth-central` на Android нет, поэтому при спаренных часах висит постоянное уведомление
  «Waiting for your watch to visit»; держите приложение запущенным (на агрессивных телефонах может помочь
  исключение из оптимизации батареи).
- **Уведомления**: о низком заряде часов на 20 % и 10 %; на Android 13+ разрешение на уведомления спрашивается при
  первом срабатывании на переднем плане, как в iOS.
- **Локализация**: все видимые строки в `app/src/main/res/values/strings.xml`; позже добавляется
  `values-ru/strings.xml` (пока только английский, как договорились).

## Голосовой Агент (Настройки → Agent)

Часы шлют IMA ADPCM по характеристике `voice`; телефон декодирует и отвечает по `text` (`Voice.kt`). Экран
**Agent → Voice agent** выбирает обе половины без пересборки:

| Распознавание речи (`stt`) | Провайдер ответа (`llm`) |
| --- | --- |
| **Soniox (облако)** — WebSocket `stt-rt.soniox.com` (`stt-rt-v6`, односторонний перевод на английский), ключ из поля или файла `soniox.key` | **Ollama** — `/api/chat` на вашем компьютере, URL и модель из полей (пустые поля — берутся из `agent.json`) |
| **Распознавание Android** — on-device ML Kit GenAI Speech Recognition (Basic mode, `com.google.mlkit:genai-speech-recognition`, Android 12 / API 31+): PCM часов подаётся через pipe `ParcelFileDescriptor` (`AudioSource.fromPfd`, 16 кГц моно PCM16), язык задаётся полем (`ru-RU` по умолчанию), модель докачивается при первом использовании; разрешение на микрофон в этом режиме не нужно. Переключатель **Use ML Kit on-device recognition** оставляет запасной путь — системный `SpeechRecognizer` с `EXTRA_AUDIO_SOURCE` (Android 13+, только на распознавателях, поддерживающих чужой звук; нужны `RECORD_AUDIO` и тип `microphone` у foreground-сервиса) | **OpenAI-совместимый API** — любой `{base}/chat/completions` с Bearer-ключом: OpenAI (`https://api.openai.com/v1`, `gpt-4o-mini`), OpenRouter, локальный сервер или OpenClaw. **Сервер OpenCode** — удалённый OpenCode V2, конкретная сессия выбирается в приложении (см. ниже) |

**Удалённый сервер OpenCode.** На компьютере запусти OpenCode с постоянным паролем и адресом в LAN:

```bash
OPENCODE_PASSWORD="a-long-secret" opencode serve --hostname 0.0.0.0 --port 4096
```

В **Настройки → Agent → Voice agent** выбери **Answer provider → OpenCode server**, укажи URL сервера
(`http://<компьютер>:4096`), пароль (или pairing-токен: `opencode pair`, либо `POST /api/pair` с паролем и затем
`GET /auth/connect/<code>` с `Accept: application/json`), нажми **Load sessions** и выбери сессию из списка (или
вставь её id). Каждый голосовой вопрос уходит как `POST /api/session/{id}/prompt` самим текстом вопроса, без
приписок (у выбранной сессии свои инструкции и агент; просьбу отвечать коротко задавай в её промпте); ответ
стримится из `GET /api/event` (`session.text.delta` этой сессии, завершение —
`session.execution.succeeded` / `session.idle`), а если текста в потоке нет — читается последнее сообщение
ассистента через `GET /api/session/{id}/message`. Отмена вопроса по возможности вызывает
`/api/session/{id}/interrupt`. Авторизация — HTTP Basic, логин `opencode`. Сервер запускает агента с контекстом
и инструментами этой сессии и может выполнять команды и менять файлы на том компьютере — держи его в доверенной
LAN/VPN и не выставляй в интернет.

**OpenClaw не требует особой опции на стороне клиента — это обычный OpenAI-совместимый endpoint, но на сервере
надо включить две вещи:** endpoint **по умолчанию выключен** (`gateway.http.endpoints.chatCompletions.enabled: true`
в `~/.openclaw/openclaw.json`), а авторизация — токен Gateway (`gateway.auth.token` / `OPENCLAW_GATEWAY_TOKEN`),
передаваемый как `Authorization: Bearer …`. Base URL: `http://<компьютер>:18789/v1`, модель:
`openclaw/default` (или `openclaw/<agentId>`), и Gateway должен слушать LAN/VPN (`gateway.bind`, не loopback) —
телефон это другой хост. Приложение шлёт поле OpenAI `user` как `conv:<id>`, чтобы OpenClaw продолжал одну
сессию; кнопка **New conversation** меняет id. Стриминг (`stream: true`, SSE) поддерживается. Токен даёт полный
доступ оператора: держите endpoint в LAN/VPN, никогда в интернете. Пресет **OpenClaw preset** подставляет модель и
URL (хост поправьте), **OpenAI preset** — официальный URL/модель OpenAI. **Live English drafts** для OpenClaw
выключены, потому что каждый драфт запускал бы новый прогон агента.

Старые файлы работают как запасной вариант, если поле пустое:

```powershell
adb push soniox.key \sdcard\Android\data\com.popaspinka.popkawatch\files\soniox.key
adb push agent.json \sdcard\Android\data\com.popaspinka.popkawatch\files\agent.json
```

`agent.json`: `{"url": "http://<ваш-компьютер>:11434", "model": "gemma3:4b"}`. Открытый HTTP разрешён в манифесте
для локальной Ollama / OpenClaw.

### Ответ вслух на часах

Переключатель **Speak answers on the watch** (Настройки → Agent → Voice agent, включён по умолчанию) заставляет
часы озвучивать показанный ответ. Телефон синтезирует ответ через Android `TextToSpeech` во временный WAV (голос
выбирается по тексту: кириллица → `ru-RU`, латиница → `en-US`, иначе язык распознавания), переводит его в моно
16 кГц PCM16, кодирует в пакеты IMA ADPCM по 960 отсчётов (60 мс, 484 байта = ровно два куска MTU-247; в заголовке
каждого пакета — предсказатель и индекс шага, поэтому потеря пакета стоит только его самого) и шлёт их сообщениями
`'V'` (`'V' [predictor i16] [index u8] [nibbles]`) в характеристику `text` перед `'Z'`. В `voice.h` на часах они декодируются в
PSRAM-кольцо 512 КБ (16 с при 16 кГц) и играют через динамик платы (`sound.h` `snd_phone`); если шина динамика уже
работает на другой частоте (22 050 Гц), заполнение линейно пересэмплирует. Новое нажатие или уход с экрана Agent
останавливают голос. Плата без динамика игнорирует `'V'` (текст работает как раньше); старая прошивка часов тоже
его игнорирует. Ошибка TTS не теряет текстовый ответ: в журнале будет `Watch speech skipped: ...`, а при успехе —
`Watch speech: <язык>, <секунды> с, <пакеты> пакетов`. Для Android TTS нужен установленный движок речи с выбранным
языком; запись `<queries>` в манифесте позволяет Android 11+ его найти.

### Журнал голосового помощника

Каждая сессия пишется в журнал в приложении: **Настройки → Agent → Agent journal** показывает записи от новых к
старым со временем и типом (`press`, `voice`, `question`, `ask`, `answer`, `error`, `cancel`, `info`) — запуск
распознавания, финальный вопрос, запрос к провайдеру/модели, ответ, ошибки распознавателя или API. Журнал хранится
между запусками (`voice-journal.jsonl` в общей папке приложения, последние 300 записей), его можно скопировать,
отправить или очистить. Совместимый с iOS `voice.txt` в той же папке хранит подробные тайминги сессий. API-ключи и
токены в журнал не пишутся.

## Инструменты (лежат в `D:\Development\Android\`)

| Инструмент | Версия | Откуда скачано | Куда распаковано |
| --- | --- | --- | --- |
| Eclipse Temurin JDK | 21 LTS (21.0.13.1) | `https://api.adoptium.net/v3/binary/latest/21/ga/windows/x64/jdk/hotspot/normal/eclipse` | `D:\Development\Android\jdk` |
| Gradle | 8.9 (bin zip) | `https://services.gradle.org/distributions/gradle-8.9-bin.zip` | `D:\Development\Android\gradle\gradle-8.9` |
| Android command-line tools | build 13114758 (latest) | `https://dl.google.com/android/repository/commandlinetools-win-13114758_latest.zip` | `D:\Development\Android\sdk\cmdline-tools\latest` |
| Пакеты SDK (`sdkmanager`) | platform-tools 37.0.3, `platforms;android-35`, `build-tools;35.0.0` | через `sdkmanager` | `D:\Development\Android\sdk` |
| Кэш зависимостей Gradle | — | скачивает Gradle | `D:\Development\Android\gradle-home` |
| Домашняя папка Android (ключи adb и пр.) | — | создают инструменты | `D:\Development\Android\android-home` |

Намеренно не качали: Android Studio (GUI-IDE, не обязательна — сборка идёт из командной строки) и эмулятор с
образами системы (~2 ГБ, а в эмуляторе всё равно нет Bluetooth LE для проверки связи с часами). Существующую папку
`D:\Development\Android\apk-decompiler_1.1` не трогали.

Переменные окружения для сборки (PowerShell):

```powershell
$env:JAVA_HOME         = 'D:\Development\Android\jdk'
$env:ANDROID_HOME      = 'D:\Development\Android\sdk'
$env:ANDROID_USER_HOME = 'D:\Development\Android\android-home'
$env:GRADLE_USER_HOME  = 'D:\Development\Android\gradle-home'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
```

## Сборка и тесты

```powershell
cd android
.\gradlew.bat :app:testDebugUnitTest   # JVM-тесты: протокол, куски, байт платформы, ADPCM
.\gradlew.bat :app:assembleDebug       # app/build/outputs/apk/debug/app-debug.apk
```

Установка на телефон по USB (включена отладка):

```powershell
D:\Development\Android\sdk\platform-tools\adb.exe install -r app\build\outputs\apk\debug\app-debug.apk
```

Либо открыть `android/` в Android Studio на любой машине с SDK; путь к SDK для этого чекаута — в
`android/local.properties` (в git не попадает).

## Первый запуск на телефоне

1. Разрешите **Устройства рядом** (Bluetooth) — Android 12+; на Android 10–11 для сканирования нужна ещё
   **Геолокация** (так там устроен доступ к BLE-сканированию).
2. Если попросит — включите Bluetooth.
3. На часах откройте **Phone → Pair** (или разбудите экран) и выберите их в **NEARBY → Connect**. Часы рекламируются
   5 с на визит; если уснули — разбудите ещё раз.
4. Оставляйте приложение в фоне: foreground-сервис держит отложенное `autoConnect`-подключение. Часы приходят сами
   (касание или подъём, каждые 15 мин на руке, раз в час лёжа с тёмным экраном, при кабеле, низком заряде, 10 000
   шагах). Позвонить на часы нельзя: **Sync Now** готовит свежую погоду к следующему визиту.

## Изменения вне `android/`

- `firmware/PopkaWatch/wxble.h`: сохраняет платформу телефона из блока `'P'` ответа (5-й байт; во flash как `pos`),
  наружу — `wxb_phone_os()`.
- `firmware/PopkaWatch/phone.h`: экран сопряжения пишет **Paired with Android** / **Связан с Android**, если
  `wxb_phone_os() == 1`, иначе **Paired with iPhone** / **Связан с iPhone** (в том числе для старых приложений с
  4 байтами).
- `ios/PopkaWatch/Model/Proto.swift`: iPhone-приложение теперь явно шлёт байт платформы (`0`).

## Что здесь не проверено на железе

Чекаут собран на Windows без живого Android-телефона и часов: APK собирается, JVM-тесты протокола проходят, но
реальный BLE-обмен, фоновые визиты, голосовая сессия и новая подпись на часах на устройстве ещё не проверялись.
iOS-правка не компилировалась (нужен Mac с Xcode), правки прошивки не компилировались ESP32-тулчейном здесь.
