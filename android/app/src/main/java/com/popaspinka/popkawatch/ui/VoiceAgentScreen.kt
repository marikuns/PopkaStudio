// VoiceAgentScreen.kt — Settings → Agent → Voice agent: speech recognition (Soniox cloud or Android's speech
// recognizer) and the answer provider (Ollama, an OpenAI-compatible API with a key — OpenAI, OpenRouter, OpenClaw —
// or a remote OpenCode server in a session picked here).
package com.popaspinka.popkawatch.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.popaspinka.popkawatch.R
import com.popaspinka.popkawatch.model.AppModel
import com.popaspinka.popkawatch.model.LlmEngine
import com.popaspinka.popkawatch.model.OpenCodeApi
import com.popaspinka.popkawatch.model.OpenCodeSession
import com.popaspinka.popkawatch.model.SttEngine
import com.popaspinka.popkawatch.model.VoiceConfig
import kotlinx.coroutines.launch

@Composable
fun VoiceAgentScreen(
    model: AppModel,
    onBack: () -> Unit,
    onOpenJournal: () -> Unit,
) {
    val cfg = model.voiceConfig
    val scope = rememberCoroutineScope()
    var sessions by remember { mutableStateOf<List<OpenCodeSession>?>(null) }
    var sessionErr by remember { mutableStateOf<String?>(null) }
    var loadingSessions by remember { mutableStateOf(false) }
    var showPicker by remember { mutableStateOf(false) }

    if (showPicker && sessions != null) {
        AlertDialog(
            onDismissRequest = { showPicker = false },
            containerColor = Palette.card,
            title = { Text(stringResource(R.string.voice_opencode_picker_title), color = Color.White) },
            text = {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(sessions!!, key = { it.id }) { s ->
                        Column(
                            Modifier.fillMaxWidth().clickable {
                                model.updateVoiceConfig { it.copy(openCodeSession = s.id, openCodeSessionTitle = s.title) }
                                showPicker = false
                            }.padding(vertical = 8.dp),
                        ) {
                            Text(s.title, color = Color.White, fontSize = 15.sp)
                            Text(s.id, color = Color(0xFF8E8E93), fontSize = 11.sp)
                            if (!s.directory.isNullOrBlank()) {
                                Text(s.directory, color = Color(0xFF8E8E93), fontSize = 11.sp)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showPicker = false }) {
                    Text(stringResource(R.string.cancel), color = Palette.tint)
                }
            },
        )
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        TitleHeader(stringResource(R.string.voice_agent_title), onBack = onBack)

        SectionTitle(stringResource(R.string.voice_stt_section))
        CardGroup {
            Selector(
                label = stringResource(R.string.voice_engine_label),
                value = stringResource(if (cfg.stt == SttEngine.ANDROID) R.string.voice_stt_android else R.string.voice_stt_soniox),
                options = listOf(
                    SttEngine.SONIOX to stringResource(R.string.voice_stt_soniox),
                    SttEngine.ANDROID to stringResource(R.string.voice_stt_android),
                ),
                onSelect = { e -> model.updateVoiceConfig { it.copy(stt = e) } },
            )
        }
        if (cfg.stt == SttEngine.SONIOX) {
            Field(
                label = stringResource(R.string.voice_soniox_key),
                value = cfg.sonioxKey,
                placeholder = stringResource(R.string.voice_soniox_key_hint),
                password = true,
                onChange = { v -> model.updateVoiceConfig { it.copy(sonioxKey = v) } },
            )
            Note(stringResource(R.string.voice_soniox_key_hint))
        } else {
            Field(
                label = stringResource(R.string.voice_language),
                value = cfg.language,
                placeholder = stringResource(R.string.voice_language_hint),
                onChange = { v -> model.updateVoiceConfig { it.copy(language = v) } },
            )
            Note(stringResource(R.string.voice_android_note))
            if (Build.VERSION.SDK_INT < 33) Note(stringResource(R.string.voice_android_old))
            CardGroup(Modifier.padding(top = 4.dp)) {
                SwitchRow(
                    label = stringResource(R.string.voice_android_on_device),
                    checked = cfg.androidOnDevice,
                    onChange = { v -> model.updateVoiceConfig { it.copy(androidOnDevice = v) } },
                )
            }
            Note(stringResource(R.string.voice_android_on_device_note))
        }

        SectionTitle(stringResource(R.string.voice_llm_section))
        CardGroup {
            Selector(
                label = stringResource(R.string.voice_engine_label),
                value = stringResource(
                    when (cfg.llm) {
                        LlmEngine.OLLAMA -> R.string.voice_llm_ollama
                        LlmEngine.OPENAI -> R.string.voice_llm_openai
                        LlmEngine.OPENCODE -> R.string.voice_llm_opencode
                    },
                ),
                options = listOf(
                    LlmEngine.OLLAMA to stringResource(R.string.voice_llm_ollama),
                    LlmEngine.OPENAI to stringResource(R.string.voice_llm_openai),
                    LlmEngine.OPENCODE to stringResource(R.string.voice_llm_opencode),
                ),
                onSelect = { e -> model.setVoiceLlm(e) },
            )
        }
        when (cfg.llm) {
            LlmEngine.OLLAMA -> {
                Field(
                    label = stringResource(R.string.voice_base_url_ollama),
                    value = cfg.baseUrl,
                    placeholder = stringResource(R.string.voice_base_url_ollama_hint),
                    onChange = { v -> model.updateVoiceConfig { it.copy(baseUrl = v) } },
                )
                Field(
                    label = stringResource(R.string.voice_model_ollama),
                    value = cfg.model,
                    placeholder = stringResource(R.string.voice_model_ollama_hint),
                    onChange = { v -> model.updateVoiceConfig { it.copy(model = v) } },
                )
                Note(stringResource(R.string.voice_ollama_note))
            }
            LlmEngine.OPENAI -> {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = {
                        model.updateVoiceConfig {
                            it.copy(
                                llm = LlmEngine.OPENAI,
                                baseUrl = VoiceConfig.DEFAULT_OPENAI_BASE,
                                model = VoiceConfig.DEFAULT_OPENAI_MODEL,
                                liveDrafts = false,
                            )
                        }
                    }) { Text(stringResource(R.string.voice_preset_openai), color = Palette.tint, fontSize = 14.sp) }
                    TextButton(onClick = {
                        model.updateVoiceConfig {
                            it.copy(
                                llm = LlmEngine.OPENAI,
                                baseUrl = if (it.baseUrl.trim().contains(":18789")) it.baseUrl
                                else "http://127.0.0.1:18789/v1",
                                model = VoiceConfig.DEFAULT_OPENCLAW_MODEL,
                                liveDrafts = false,
                            )
                        }
                    }) { Text(stringResource(R.string.voice_preset_openclaw), color = Palette.tint, fontSize = 14.sp) }
                }
                Field(
                    label = stringResource(R.string.voice_base_url_openai),
                    value = cfg.baseUrl,
                    placeholder = stringResource(R.string.voice_base_url_openai_hint),
                    onChange = { v -> model.updateVoiceConfig { it.copy(baseUrl = v) } },
                )
                Field(
                    label = stringResource(R.string.voice_api_key),
                    value = cfg.apiKey,
                    placeholder = stringResource(R.string.voice_api_key_hint),
                    password = true,
                    onChange = { v -> model.updateVoiceConfig { it.copy(apiKey = v) } },
                )
                Field(
                    label = stringResource(R.string.voice_model_openai),
                    value = cfg.model,
                    placeholder = stringResource(R.string.voice_model_openai_hint),
                    onChange = { v -> model.updateVoiceConfig { it.copy(model = v) } },
                )
                Note(stringResource(R.string.voice_openai_note))
                Note(stringResource(R.string.voice_openclaw_note))

                CardGroup(Modifier.padding(top = 8.dp)) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.voice_conversation), color = Color.White, fontSize = 15.sp)
                            Text(
                                stringResource(R.string.voice_conversation_value, cfg.conversationId),
                                color = Color(0xFF8E8E93), fontSize = 12.sp,
                            )
                        }
                        TextButton(onClick = { model.resetVoiceConversation() }) {
                            Text(stringResource(R.string.voice_new_conversation), color = Palette.tint, fontSize = 13.sp)
                        }
                    }
                }
                Note(stringResource(R.string.voice_conversation_note))
            }
            LlmEngine.OPENCODE -> {
                Field(
                    label = stringResource(R.string.voice_opencode_base),
                    value = cfg.openCodeBase,
                    placeholder = stringResource(R.string.voice_opencode_base_hint),
                    onChange = { v -> model.updateVoiceConfig { it.copy(openCodeBase = v) } },
                )
                Field(
                    label = stringResource(R.string.voice_opencode_key),
                    value = cfg.openCodeKey,
                    placeholder = stringResource(R.string.voice_opencode_key_hint),
                    password = true,
                    onChange = { v -> model.updateVoiceConfig { it.copy(openCodeKey = v) } },
                )
                CardGroup(Modifier.padding(top = 4.dp)) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.voice_opencode_session), color = Color.White, fontSize = 15.sp)
                            Text(
                                if (cfg.openCodeSession.isBlank()) stringResource(R.string.voice_opencode_none)
                                else cfg.openCodeSessionTitle.ifBlank { cfg.openCodeSession },
                                color = Color(0xFFAEAEB2), fontSize = 13.sp,
                            )
                            if (cfg.openCodeSessionTitle.isNotBlank() && cfg.openCodeSession.isNotBlank()) {
                                Text(cfg.openCodeSession, color = Color(0xFF8E8E93), fontSize = 11.sp)
                            }
                        }
                        if (loadingSessions) {
                            CircularProgressIndicator(Modifier.size(18.dp), color = Palette.tint, strokeWidth = 2.dp)
                        } else {
                            TextButton(onClick = {
                                loadingSessions = true
                                sessionErr = null
                                scope.launch {
                                    try {
                                        val got = OpenCodeApi.listSessions(cfg.openCodeBase, cfg.openCodeKey)
                                        sessions = got
                                        if (got.isEmpty()) sessionErr = "No sessions found"
                                        else showPicker = true
                                    } catch (e: Exception) {
                                        sessionErr = e.message ?: "Could not load sessions"
                                    } finally {
                                        loadingSessions = false
                                    }
                                }
                            }) {
                                Text(
                                    stringResource(R.string.voice_opencode_load),
                                    color = Palette.tint, fontSize = 14.sp,
                                )
                            }
                        }
                    }
                }
                Field(
                    label = stringResource(R.string.voice_opencode_session_id),
                    value = cfg.openCodeSession,
                    placeholder = stringResource(R.string.voice_opencode_session_id_hint),
                    onChange = { v ->
                        model.updateVoiceConfig {
                            it.copy(
                                openCodeSession = v.trim(),
                                openCodeSessionTitle = if (v.trim() == it.openCodeSession) it.openCodeSessionTitle else "",
                            )
                        }
                    },
                )
                if (sessionErr != null) Note(sessionErr!!)
                Note(stringResource(R.string.voice_opencode_note))
                Note(stringResource(R.string.voice_opencode_note_security))
            }
        }

        CardGroup(Modifier.padding(top = 12.dp)) {
            SwitchRow(
                label = stringResource(R.string.voice_live_drafts),
                checked = cfg.liveDrafts,
                onChange = { v -> model.updateVoiceConfig { it.copy(liveDrafts = v) } },
            )
        }
        Note(stringResource(R.string.voice_live_drafts_note))

        CardGroup(Modifier.padding(top = 12.dp)) {
            SwitchRow(
                label = stringResource(R.string.voice_watch_speech),
                checked = cfg.watchSpeech,
                onChange = { v -> model.updateVoiceConfig { it.copy(watchSpeech = v) } },
            )
        }
        Note(stringResource(R.string.voice_watch_speech_note))

        CardGroup(Modifier.padding(top = 12.dp)) {
            TextButton(
                onClick = onOpenJournal,
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            ) { Text(stringResource(R.string.voice_open_journal), color = Palette.tint, fontSize = 17.sp) }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun CardGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(18.dp)).background(Palette.card),
    ) { content() }
}

@Composable
private fun Field(
    label: String,
    value: String,
    placeholder: String,
    password: Boolean = false,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        placeholder = { if (placeholder.isNotEmpty()) Text(placeholder, color = Color(0xFF6E6E73), fontSize = 13.sp) },
        singleLine = true,
        visualTransformation = if (password) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        textStyle = TextStyle(color = Color.White, fontFamily = AppFont, fontSize = 15.sp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = Color.White,
            unfocusedTextColor = Color.White,
            focusedBorderColor = Palette.tint,
            unfocusedBorderColor = Color.White.copy(alpha = 0.2f),
            cursorColor = Palette.tint,
            focusedLabelColor = Palette.tint,
            unfocusedLabelColor = Color(0xFFAEAEB2),
        ),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

@Composable
private fun <T> Selector(
    label: String,
    value: String,
    options: List<Pair<T, String>>,
    onSelect: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = Color.White, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Box {
            TextButton(onClick = { open = true }) {
                Text(value, color = Palette.tint, fontSize = 15.sp)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = Palette.card) {
                for ((item, title) in options) {
                    DropdownMenuItem(
                        text = { Text(title, color = Color.White) },
                        onClick = {
                            open = false
                            onSelect(item)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(label, color = Color.White, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedTrackColor = Palette.tint),
        )
    }
}

@Composable
private fun Note(text: String) {
    Text(
        text,
        color = Color(0xFFAEAEB2),
        fontSize = 12.sp,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
    )
}
