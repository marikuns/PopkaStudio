// SettingsScreen.kt — only Watch, About and Developer (as in the iOS settings). WatchScreen: its link, its numbers,
// Sync, Forget. A port of SettingsView.swift (SettingsView + WatchView).
package com.popaspinka.popkawatch.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.List
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.popaspinka.popkawatch.BuildConfig
import com.popaspinka.popkawatch.R
import com.popaspinka.popkawatch.ble.PhoneLink
import com.popaspinka.popkawatch.model.AppModel
import com.popaspinka.popkawatch.model.LinkState
import com.popaspinka.popkawatch.model.VoiceJournal
import com.popaspinka.popkawatch.model.WatchReport
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.ceil

private val DividerColor = Color.White.copy(alpha = 0.08f)

@Composable
fun SettingsScreen(
    model: AppModel,
    link: PhoneLink,
    onBack: () -> Unit,
    onWatch: () -> Unit,
    onDeveloper: () -> Unit,
    onVoice: () -> Unit,
    onJournal: () -> Unit,
) {
    val ctx = LocalContext.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        TitleHeader(stringResource(R.string.nav_settings), onBack = onBack)
        SectionTitle(stringResource(R.string.section_watch))
        CardGroup {
            Row(
                Modifier.fillMaxWidth().clickable(onClick = onWatch).padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                WatchGlyph(size = 40.dp, round = model.report?.round == true)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(model.shownName, color = Color.White, fontSize = 17.sp)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Box(Modifier.size(7.dp).background(if (model.recent()) Color(0xFF34C759) else Color.Gray, CircleShape))
                        Text(statusText(ctx, model), color = Color(0xFFAEAEB2), fontSize = 13.sp)
                    }
                }
            }
        }
        SectionTitle(stringResource(R.string.section_about))
        CardGroup {
            InfoRow(stringResource(R.string.about_app)) {
                Text("${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", color = Color.White, fontSize = 15.sp)
            }
            HLine()
            InfoRow(stringResource(R.string.about_firmware)) {
                Text(model.report?.firmware ?: "—", color = Color.White, fontSize = 15.sp)
            }
        }
        if (model.demo) {
            CardGroup(Modifier.padding(top = 16.dp)) {
                TextButton(
                    onClick = { link.forget() },
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                ) { Text(stringResource(R.string.leave_demo), color = Palette.tint, fontSize = 17.sp) }
            }
            Text(
                stringResource(R.string.leave_demo_footer),
                color = Color(0xFFAEAEB2), fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
            )
        }
        SectionTitle(stringResource(R.string.section_agent))
        CardGroup {
            Row(
                Modifier.fillMaxWidth().clickable(onClick = onVoice).padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                IconTile(Icons.Default.Call, Color(0xFF5E5CE6))
                Text(stringResource(R.string.voice_agent_title), color = Color.White, fontSize = 17.sp, modifier = Modifier.weight(1f))
                Text(model.voiceConfig.summary, color = Color(0xFF8E8E93), fontSize = 13.sp)
            }
            HLine()
            Row(
                Modifier.fillMaxWidth().clickable(onClick = onJournal).padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val count = VoiceJournal.entries.size
                IconTile(Icons.Default.List, Color(0xFF5E5CE6))
                Text(stringResource(R.string.voice_journal_title), color = Color.White, fontSize = 17.sp, modifier = Modifier.weight(1f))
                Text(
                    if (count == 0) stringResource(R.string.dev_none_yet) else stringResource(R.string.voice_journal_count, count),
                    color = Color(0xFF8E8E93), fontSize = 13.sp,
                )
            }
        }
        CardGroup(Modifier.padding(top = 16.dp)) {
            Row(
                Modifier.fillMaxWidth().clickable(onClick = onDeveloper).padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                DevIconTile()
                Text(stringResource(R.string.nav_developer), color = Color.White, fontSize = 17.sp, modifier = Modifier.weight(1f))
                Text(devSummary(ctx, model), color = Color(0xFF8E8E93), fontSize = 15.sp)
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun CardGroup(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(RoundedCornerShape(18.dp)).background(Palette.card),
    ) { content() }
}

@Composable
private fun HLine() {
    Box(Modifier.fillMaxWidth().padding(start = 16.dp).height(0.5.dp).background(DividerColor))
}

@Composable
private fun InfoRow(label: String, value: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = Color.White, fontSize = 15.sp, modifier = Modifier.weight(1f))
        value()
    }
}

private fun statusText(ctx: Context, model: AppModel): String {
    if (model.demo) return ctx.getString(R.string.status_demo_watch)
    val seen = model.lastSeen ?: return if (model.pairedID == null) {
        ctx.getString(R.string.status_not_paired)
    } else {
        ctx.getString(R.string.status_waiting)
    }
    val ago = Fmt.ago(ctx, seen, model.now)
    val pct = model.report?.percent
    return if (pct != null) ctx.getString(R.string.updated_ago_pct, ago, pct)
    else ctx.getString(R.string.updated_ago, ago)
}

private fun devSummary(ctx: Context, model: AppModel): String {
    val d = model.dev
    return listOfNotNull(
        if (d.reports) ctx.getString(R.string.dev_summary_reports) else null,
        if (d.every > 0) ctx.getString(R.string.dev_minutes, d.every) else null,
        if (d.whileDark) ctx.getString(R.string.dev_summary_dark) else null,
    ).joinToString(" · ")
}

@Composable
fun WatchScreen(model: AppModel, link: PhoneLink, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val now = model.now
    val scope = rememberCoroutineScope()
    var askForget by remember { mutableStateOf(false) }
    val recent = model.recent(now)

    if (askForget) {
        AlertDialog(
            onDismissRequest = { askForget = false },
            containerColor = Palette.card,
            title = { Text(stringResource(R.string.forget_title), color = Color.White) },
            text = { Text(stringResource(R.string.forget_message), color = Color(0xFFAEAEB2)) },
            confirmButton = {
                TextButton(onClick = {
                    askForget = false
                    link.forget()
                }) { Text(stringResource(R.string.forget), color = Palette.steps) }
            },
            dismissButton = {
                TextButton(onClick = { askForget = false }) { Text(stringResource(R.string.cancel), color = Palette.tint) }
            },
        )
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        TitleHeader(stringResource(R.string.nav_watch), onBack = onBack)
        Column(
            Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            WatchDrawing(
                model = model,
                width = 112.dp,
                steps = model.report?.steps?.today,
                goal = model.report?.steps?.goal ?: 10000,
                dimmed = !recent && !model.demo,
            )
            Text(model.shownName, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 6.dp))
            StatusLine(model)
        }

        CardGroup(Modifier.padding(top = 8.dp)) {
            InfoRow(stringResource(R.string.watch_signal)) {
                val r = model.rssi
                when {
                    r != null && !model.demo -> Row(verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        SignalBars(r)
                        Text("$r dBm", color = Color.White, fontSize = 15.sp)
                    }
                    model.demo -> Row(verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        SignalBars(-58)
                        Text("−58 dBm", color = Color.White, fontSize = 15.sp)
                    }
                    else -> Text("—", color = Color.White, fontSize = 15.sp)
                }
            }
            HLine()
            InfoRow(stringResource(R.string.watch_battery)) {
                Text(batteryText(ctx, model.report), color = Color.White, fontSize = 15.sp)
            }
            HLine()
            InfoRow(stringResource(R.string.watch_last_exchange)) {
                val s = model.lastSeen
                val text = if (s == null) "—" else {
                    val ago = Fmt.ago(ctx, s, now)
                    val sec = model.lastExchange
                    if (sec != null) ctx.getString(R.string.exchange_value, ago, sec) else ago
                }
                Text(text, color = Color.White, fontSize = 15.sp)
            }
            HLine()
            InfoRow(stringResource(R.string.watch_next)) {
                val (whenText, rule) = nextVisit(ctx, model, now)
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(whenText, color = Color.White, fontSize = 15.sp, textAlign = TextAlign.End)
                    Text(rule, color = Color(0xFF8E8E93), fontSize = 12.sp, textAlign = TextAlign.End)
                }
            }
            HLine()
            InfoRow(stringResource(R.string.watch_firmware)) {
                Text(model.report?.firmware?.let { ctx.getString(R.string.firmware_popka, it) } ?: "—",
                    color = Color.White, fontSize = 15.sp)
            }
        }

        CardGroup(Modifier.padding(top = 16.dp)) {
            Button(
                onClick = { scope.launch { model.syncNow() } },
                enabled = !model.syncing,
                colors = ButtonDefaults.buttonColors(containerColor = Palette.card, contentColor = Palette.tint,
                    disabledContainerColor = Palette.card),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            ) {
                if (model.syncing) {
                    CircularProgressIndicator(Modifier.size(18.dp).padding(end = 4.dp), color = Palette.tint, strokeWidth = 2.dp)
                }
                Text(stringResource(if (model.syncing) R.string.updating else R.string.sync_now), color = Palette.tint, fontSize = 17.sp)
            }
        }
        Text(
            stringResource(if (model.demo) R.string.watch_footer_demo else R.string.watch_footer_real),
            color = Color(0xFFAEAEB2), fontSize = 13.sp,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
        )

        CardGroup(Modifier.padding(top = 10.dp)) {
            TextButton(
                onClick = { askForget = true },
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            ) {
                Text(
                    stringResource(if (model.demo) R.string.leave_demo else R.string.forget_this_watch),
                    color = Palette.steps, fontSize = 17.sp,
                )
            }
        }
    }
}

private fun batteryText(ctx: Context, r: WatchReport?): String {
    if (r == null || r.percent == null) return "—"
    val pct = if (r.charging) ctx.getString(R.string.battery_pct_charging, r.percent)
    else ctx.getString(R.string.battery_pct, r.percent)
    val volts = String.format(Locale.US, "%.2f", r.millivolts / 1000.0)
    return ctx.getString(R.string.battery_value, pct, volts)
}

private fun nextVisit(ctx: Context, model: AppModel, now: Long): Pair<String, String> {
    val worn = model.visitWorn
    val still = model.visitStill
    val everyMin = (worn / 60).toInt()
    val dev = if (model.dev.every > 0 || model.dev.whileDark) ctx.getString(R.string.next_marker) else ""
    val rule = if (still == worn) ctx.getString(R.string.next_rule_same, everyMin, dev)
    else ctx.getString(R.string.next_rule_diff, everyMin, dev)
    if (model.pairedID == null && !model.demo) return "—" to rule
    val s = model.lastSeen
    if (s == null || !model.recent(now)) return ctx.getString(R.string.next_near) to rule
    val e = (now - s) / 1000
    fun within(t: Long): String = ctx.getString(R.string.next_within, maxOf(1, ceil((t - e) / 60.0).toInt()))
    if (e < worn) {
        val text = if (still > worn) {
            ctx.getString(R.string.next_within_if_worn, maxOf(1, ceil((worn - e) / 60.0).toInt()))
        } else within(worn)
        return text to rule
    }
    if (e < still) return within(still) to rule
    return ctx.getString(R.string.next_soon) to rule
}
