// DeveloperScreen.kt — Settings → Developer: testing the watch's battery life and its link with the phone. The
// settings go to the watch in every answer (the 'C' block, Proto.kt), its developer text comes back in its reports
// ('D' blocks); the visits the phone saw, and the files in the app's folder to share (DevFiles.kt).
// A port of DeveloperView.swift.
package com.popaspinka.popkawatch.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.popaspinka.popkawatch.R
import com.popaspinka.popkawatch.model.AppModel
import com.popaspinka.popkawatch.model.DevFiles
import com.popaspinka.popkawatch.model.DevSettings
import com.popaspinka.popkawatch.model.Visit
import kotlinx.coroutines.delay
import java.util.Locale

private val LineColor = Color.White.copy(alpha = 0.08f)

@Composable
fun DeveloperScreen(model: AppModel, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val now = model.now
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }

    Column(Modifier.padding(bottom = 24.dp).verticalScroll(rememberScrollState())) {
        TitleHeader(stringResource(R.string.nav_developer), onBack = onBack)

        SectionTitle(stringResource(R.string.dev_reports_section))
        CardGroup {
            ToggleRow(stringResource(R.string.dev_reports_toggle), model.dev.reports) { v ->
                model.updateDev { it.copy(reports = v) }
            }
            HLine()
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.dev_visit_every), color = Color.White, fontSize = 15.sp, modifier = Modifier.weight(1f))
                var menu by remember { mutableStateOf(false) }
                Box {
                    TextButton(onClick = { menu = true }) {
                        Text(everyLabel(ctx, model.dev.every), color = Palette.tint, fontSize = 15.sp)
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false },
                        containerColor = Palette.card) {
                        for (c in DevSettings.choices) {
                            DropdownMenuItem(
                                text = { Text(everyLabel(ctx, c), color = Color.White) },
                                onClick = {
                                    model.updateDev { it.copy(every = c) }
                                    menu = false
                                },
                            )
                        }
                    }
                }
            }
            HLine()
            ToggleRow(stringResource(R.string.dev_also_dark), model.dev.whileDark) { v ->
                model.updateDev { it.copy(whileDark = v) }
            }
        }
        Footer(stringResource(R.string.dev_reports_footer))

        SectionTitle(stringResource(R.string.dev_last_report))
        CardGroup {
            val text = model.devText
            if (text != null) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.dev_received), color = Color.White, fontSize = 15.sp, modifier = Modifier.weight(1f))
                    Text(model.devAt?.let { whenText(ctx, it, now) } ?: "—", color = Color(0xFFAEAEB2), fontSize = 15.sp)
                }
                HLine()
                SelectionContainer {
                    Text(
                        text,
                        color = Color.White,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = {
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("report", text))
                        copied = true
                    }) {
                        Text(stringResource(if (copied) R.string.dev_copied else R.string.dev_copy), color = Palette.tint)
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { shareText(ctx, text) }) {
                        Icon(Icons.Default.Share, contentDescription = null, tint = Palette.tint, modifier = Modifier.width(18.dp))
                        Text(" " + stringResource(R.string.dev_share), color = Palette.tint)
                    }
                }
            } else {
                Text(
                    stringResource(R.string.dev_no_report),
                    color = Color(0xFFAEAEB2), fontSize = 15.sp,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }

        SectionTitle(stringResource(R.string.dev_visits_section, model.visits.size))
        CardGroup {
            DevFileRow(ctx, DevFiles.visits)
            HLine()
            DevFileRow(ctx, DevFiles.reports)
            val rows = visitRows(ctx, model.visits, now)
            if (rows.isEmpty()) {
                HLine()
                Text(
                    stringResource(R.string.dev_no_visits),
                    color = Color(0xFFAEAEB2), fontSize = 15.sp,
                    modifier = Modifier.padding(16.dp),
                )
            } else {
                for ((v, day) in rows) {
                    if (day != null) {
                        Text(
                            day, color = Color(0xFFAEAEB2), fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(start = 14.dp, top = 10.dp, bottom = 2.dp),
                        )
                    }
                    VisitRow(v)
                }
            }
        }
        Footer(stringResource(R.string.dev_files_footer))
    }
}

@Composable
private fun CardGroup(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(RoundedCornerShape(18.dp)).background(Palette.card)) {
        content()
    }
}

@Composable
private fun HLine() {
    Box(Modifier.fillMaxWidth().padding(start = 16.dp).height(0.5.dp).background(LineColor))
}

@Composable
private fun Footer(text: String) {
    Text(
        text, color = Color(0xFFAEAEB2), fontSize = 13.sp,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
    )
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = Color.White, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedTrackColor = Palette.tint),
        )
    }
}

private fun everyLabel(ctx: Context, m: Int): String =
    if (m == 0) ctx.getString(R.string.dev_watch_default) else ctx.getString(R.string.dev_minutes, m)

private fun whenText(ctx: Context, d: Long, now: Long): String =
    Fmt.time(ctx, d, now) + " · " + Fmt.ago(ctx, d, now)

private fun dayLabel(ctx: Context, d: Long, now: Long): String = when {
    Fmt.isSameDay(d, now) -> ctx.getString(R.string.dev_today)
    Fmt.yesterday(d, now) -> ctx.getString(R.string.dev_yesterday)
    else -> Fmt.dayLong(d)
}

// newest first; the day over its first row
private fun visitRows(ctx: Context, visits: List<Visit>, now: Long): List<Pair<Visit, String?>> {
    val result = ArrayList<Pair<Visit, String?>>()
    var newer: Long? = null
    for (v in visits.reversed()) {
        val first = newer?.let { !Fmt.isSameDay(it, v.t) } ?: true
        result.add(v to if (first) dayLabel(ctx, v.t, now) else null)
        newer = v.t
    }
    return result
}

@Composable
private fun VisitRow(v: Visit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val mono = FontFamily.Monospace
        Text(Fmt.hm(v.t), color = Color.White, fontSize = 12.sp, fontFamily = mono, modifier = Modifier.width(42.dp))
        Text(
            v.pct?.let { "$it %" } ?: "—", color = Color.White, fontSize = 12.sp, fontFamily = mono,
            textAlign = TextAlign.End, modifier = Modifier.width(40.dp),
        )
        Text("${v.mv} mV", color = Color(0xFFAEAEB2), fontSize = 12.sp, fontFamily = mono,
            textAlign = TextAlign.End, modifier = Modifier.width(62.dp))
        Box(Modifier.width(14.dp), contentAlignment = Alignment.Center) {
            when {
                v.charging -> Text("⚡", color = Palette.battery, fontSize = 12.sp)
                v.usb -> Text("🔌", color = Color(0xFFAEAEB2), fontSize = 11.sp)
            }
        }
        Spacer(Modifier.weight(1f))
        Text(v.seconds?.let { String.format(Locale.US, "%.1f s", it) } ?: "—",
            color = Color(0xFFAEAEB2), fontSize = 12.sp, fontFamily = mono)
        Text(v.rssi?.let { (if (it < 0) "\u2212" else "") + Math.abs(it) + " dBm" } ?: "—",
            color = Color(0xFFAEAEB2), fontSize = 12.sp, fontFamily = mono,
            textAlign = TextAlign.End, modifier = Modifier.width(56.dp))
    }
}

@Composable
private fun DevFileRow(ctx: Context, name: String) {
    val size = DevFiles.size(name)
    if (size != null) {
        Row(
            Modifier.fillMaxWidth().clickable { shareFile(ctx, name) }.padding(horizontal = 16.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(name, color = Color.White, fontSize = 15.sp, modifier = Modifier.weight(1f))
            Text(
                if (size < 1024) "$size B" else String.format(Locale.US, "%.1f KB", size / 1024.0),
                color = Color(0xFFAEAEB2), fontSize = 13.sp,
            )
            Icon(Icons.Default.Share, contentDescription = stringResource(R.string.dev_share), tint = Color(0xFFAEAEB2))
        }
    } else {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(name, color = Color(0xFFAEAEB2), fontSize = 15.sp, modifier = Modifier.weight(1f))
            Text(stringResource(R.string.dev_none_yet), color = Color(0xFFAEAEB2), fontSize = 13.sp)
        }
    }
}

private fun shareText(ctx: Context, text: String) {
    val i = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }
    ctx.startActivity(Intent.createChooser(i, ctx.getString(R.string.dev_share)))
}

private fun shareFile(ctx: Context, name: String) {
    try {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", DevFiles.url(name))
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "*/*"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ctx.startActivity(Intent.createChooser(i, ctx.getString(R.string.share_chooser, name)))
    } catch (_: Exception) {
    }
}
