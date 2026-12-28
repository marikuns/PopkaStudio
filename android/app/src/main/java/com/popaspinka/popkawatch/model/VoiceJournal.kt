// VoiceJournal.kt — the voice assistant's journal shown in the app (Settings → Agent → Journal): every press, speech
// recognition start, final question, ask to the provider, answer, error and cancellation, with time. Kept in memory
// (Compose state) and appended to voice-journal.jsonl in the app's shared folder (the last 300 entries load back).
package com.popaspinka.popkawatch.model

import androidx.compose.runtime.mutableStateListOf
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class JournalEntry(
    val t: Long,     // epoch ms
    val kind: String, // press, voice, question, ask, answer, error, cancel, info
    val text: String,
)

object VoiceJournal {
    private const val FILE = "voice-journal.jsonl"
    private const val KEEP = 300
    private const val FILE_LIMIT = 256 * 1024
    private val json = Json { ignoreUnknownKeys = true }
    private val _entries = mutableStateListOf<JournalEntry>()
    val entries: List<JournalEntry> get() = _entries
    private var loaded = false

    fun load() {
        if (loaded) return
        loaded = true
        try {
            val f = DevFiles.url(FILE)
            if (!f.exists()) return
            val lines = f.readLines(Charsets.UTF_8).takeLast(KEEP)
            val parsed = lines.mapNotNull { line ->
                try { json.decodeFromString<JournalEntry>(line) } catch (_: Exception) { null }
            }
            _entries.clear()
            // the file is oldest → newest; the screen shows newest first
            _entries.addAll(parsed.reversed())
        } catch (_: Exception) {
        }
    }

    fun add(kind: String, text: String) {
        load()
        val e = JournalEntry(System.currentTimeMillis(), kind, text.take(4000))
        _entries.add(0, e)
        while (_entries.size > KEEP) _entries.removeAt(_entries.lastIndex)
        try {
            val f = DevFiles.url(FILE)
            f.parentFile?.mkdirs()
            if (f.exists() && f.length() > FILE_LIMIT) {
                // rewrite just the kept entries (oldest first)
                f.writeText(_entries.reversed().joinToString("\n") { json.encodeToString(it) } + "\n", Charsets.UTF_8)
            } else {
                f.appendText(json.encodeToString(e) + "\n", Charsets.UTF_8)
            }
        } catch (_: Exception) {
        }
    }

    fun clear() {
        load()
        _entries.clear()
        try { DevFiles.url(FILE).writeText("", Charsets.UTF_8) } catch (_: Exception) { }
    }

    fun exportText(): String =
        _entries.reversed().joinToString("\n") { "${DevFiles.stamp(it.t)} [${it.kind}] ${it.text}" }
}
