// VoiceJournalScreen.kt — Settings → Agent → Agent journal: the voice assistant's log in the app (press, speech
// recognition start, final question, ask to the provider, answer, errors, cancellations), newest first; copy, share,
// clear.
package com.popaspinka.popkawatch.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.popaspinka.popkawatch.R
import com.popaspinka.popkawatch.model.JournalEntry
import com.popaspinka.popkawatch.model.VoiceJournal
import kotlinx.coroutines.delay
import java.util.Locale

@Composable
fun VoiceJournalScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val entries = VoiceJournal.entries // Compose state: new entries show up at once
    val now = System.currentTimeMillis()
    var confirmClear by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = Palette.card,
            title = { Text(stringResource(R.string.journal_clear_title), color = Color.White) },
            text = { Text(stringResource(R.string.journal_clear_message), color = Color(0xFFAEAEB2)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    VoiceJournal.clear()
                }) { Text(stringResource(R.string.journal_clear), color = Palette.steps) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) {
                    Text(stringResource(R.string.cancel), color = Palette.tint)
                }
            },
        )
    }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Column {
                TitleHeader(stringResource(R.string.voice_journal_title), onBack = onBack)
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        if (entries.isEmpty()) stringResource(R.string.dev_none_yet)
                        else stringResource(R.string.voice_journal_count, entries.size),
                        color = Color(0xFF8E8E93), fontSize = 13.sp, modifier = Modifier.weight(1f).padding(start = 8.dp),
                    )
                    TextButton(
                        enabled = entries.isNotEmpty(),
                        onClick = {
                            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("agent-journal", VoiceJournal.exportText()))
                            copied = true
                        },
                    ) {
                        Text(stringResource(if (copied) R.string.journal_copied else R.string.journal_copy),
                            color = if (entries.isEmpty()) Color(0xFF6E6E73) else Palette.tint, fontSize = 14.sp)
                    }
                    TextButton(
                        enabled = entries.isNotEmpty(),
                        onClick = { shareJournal(ctx) },
                    ) {
                        Text(stringResource(R.string.journal_share),
                            color = if (entries.isEmpty()) Color(0xFF6E6E73) else Palette.tint, fontSize = 14.sp)
                    }
                    TextButton(
                        enabled = entries.isNotEmpty(),
                        onClick = { confirmClear = true },
                    ) {
                        Text(stringResource(R.string.journal_clear),
                            color = if (entries.isEmpty()) Color(0xFF6E6E73) else Palette.steps, fontSize = 14.sp)
                    }
                }
            }
        }
        if (entries.isEmpty()) {
            item {
                Box(Modifier.fillMaxWidth().padding(24.dp)) {
                    Text(
                        stringResource(R.string.voice_journal_empty),
                        color = Color(0xFFAEAEB2), fontSize = 15.sp,
                    )
                }
            }
        }
        itemsIndexed(entries) { _, e -> JournalRow(ctx, e, now) }
    }
}

@Composable
private fun JournalRow(ctx: Context, e: JournalEntry, now: Long) {
    val stamp = if (Fmt.isSameDay(e.t, now)) Fmt.hms(e.t) else Fmt.dayShort(e.t) + " " + Fmt.hms(e.t)
    val kindColor = when (e.kind) {
        "error" -> Palette.steps
        "answer" -> Palette.battery
        "question" -> Palette.tint
        "ask" -> Palette.mid
        "voice", "press" -> Palette.weather
        else -> Color(0xFFAEAEB2)
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(12.dp)).background(Palette.card).padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stamp, color = Color(0xFF8E8E93), fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            Text(
                e.kind.uppercase(Locale.US),
                color = kindColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        SelectionContainer {
            Text(e.text, color = Color.White, fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

private fun shareJournal(ctx: Context) {
    val i = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, VoiceJournal.exportText())
    }
    ctx.startActivity(Intent.createChooser(i, ctx.getString(R.string.journal_share)))
}
