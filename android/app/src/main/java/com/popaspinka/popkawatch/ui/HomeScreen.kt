// HomeScreen.kt — the main screen as a cover (mockup iphone-cover.html variant 5): the gear in the bar, the watch
// drawn lying (it opens the watch), the percent with the time on battery and the time left, the chart of the charge
// since the cable came out with the forecast dashed, the visits of the last 24 hours, and the link at the bottom.
// One page, no scrolling (Sync Now is on the Watch screen). A port of HomeView.swift.
package com.popaspinka.popkawatch.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.popaspinka.popkawatch.R
import com.popaspinka.popkawatch.model.AppModel
import com.popaspinka.popkawatch.model.BatteryNow
import com.popaspinka.popkawatch.model.BatteryPoint
import com.popaspinka.popkawatch.model.LinkState
import com.popaspinka.popkawatch.model.Visit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@Composable
fun HomeScreen(model: AppModel, onWatch: () -> Unit, onSettings: () -> Unit) {
    val now = model.now
    val b = model.battery(now)
    val live = model.recent(now) || model.demo
    val color = if (live) Palette.battery(b.pct, b.charging) else Color.Gray
    val screenWidth = LocalConfiguration.current.screenWidthDp.dp
    val watchWidth = minOf(330.dp, screenWidth - 48.dp)

    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
        Row(
            Modifier.fillMaxWidth().height(48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End,
        ) {
            IconButton(onClick = onSettings) {
                Icon(Icons.Default.Settings, contentDescription = stringResource(R.string.settings_cd), tint = Palette.tint)
            }
        }
        Box(Modifier.fillMaxWidth().clickable(onClick = onWatch), contentAlignment = Alignment.Center) {
            WatchDrawing(model, width = watchWidth, dimmed = !live, wide = true, battery = b.pct, batteryColor = color)
        }
        ChargeRow(model, b, live, Modifier.padding(top = 20.dp))
        BatteryChart(model, b, now, live, Modifier.padding(top = 14.dp))
        VisitStrip(model.visits, now, Modifier.padding(top = 18.dp))
        Spacer(Modifier.weight(1f))
        LinkLine(model, now, Modifier.padding(bottom = 6.dp))
    }
}

@Composable
private fun ChargeRow(model: AppModel, battery: BatteryNow, live: Boolean, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val b = battery
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
        Row(verticalAlignment = Alignment.Bottom) {
            if (b.charging) {
                Text("⚡", color = Palette.mid, fontSize = 24.sp, modifier = Modifier.padding(end = 2.dp, bottom = 8.dp))
            }
            Text(
                b.pct?.toString() ?: "--",
                color = if (live) Palette.warm else Color.Gray,
                fontSize = 58.sp,
                fontFamily = AppFont,
                style = TextStyle(fontFeatureSettings = "tnum"),
            )
            if (b.pct != null) {
                Text("%", color = Color(0xFFAEAEB2), fontSize = 26.sp, modifier = Modifier.padding(bottom = 10.dp))
            }
        }
        Spacer(Modifier.weight(1f))
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val first: String = when {
                b.charging || b.onUSB -> {
                    val run = b.run
                    if (run != null) ctx.getString(R.string.last_run, Fmt.span(ctx, run))
                    else if (b.charging) stringResource(R.string.charging) else stringResource(R.string.on_usb)
                }
                else -> {
                    val run = b.run
                    if (run != null) ctx.getString(R.string.on_battery, Fmt.span(ctx, run))
                    else if (model.report == null) stringResource(R.string.waiting_for_watch)
                    else stringResource(R.string.on_battery_short)
                }
            }
            Text(first, color = Color.White, fontSize = 15.sp, fontFamily = AppFont)
            val second: String? = if (b.charging || b.onUSB) {
                b.full?.let { ctx.getString(R.string.full_lasts, it.roundToInt()) }
            } else {
                b.left?.let { l ->
                    if (l >= 72) ctx.getString(R.string.left_days, (l / 24).toInt(), l.toInt() % 24)
                    else ctx.getString(R.string.left_hours, l.roundToInt())
                }
            }
            if (second != null) Text(second, color = Color(0xFFAEAEB2), fontSize = 15.sp)
        }
    }
}

@Composable
private fun BatteryChart(model: AppModel, battery: BatteryNow, now: Long, live: Boolean, modifier: Modifier = Modifier) {
    val pts = ArrayList<BatteryPoint>()
    var proj: Triple<Long, Int, Long>? = null
    var end = now
    val since = battery.since
    if (since != null) {
        pts.addAll(model.batteryLog.filter { it.t >= since - 60_000 && !it.charging })
        val p0 = model.report?.unpluggedPercent
        if (p0 != null && (pts.firstOrNull()?.let { it.t - since > 300_000 } ?: true)) {
            pts.add(0, BatteryPoint(since, p0, false))
        }
    } else {
        pts.addAll(model.batteryLog.filter { now - it.t < 86_400_000L })
    }
    val first = pts.firstOrNull()
    val last = pts.lastOrNull()
    if (first == null || last == null) {
        val msg = if (model.report == null) R.string.chart_empty_no_watch else R.string.chart_empty_next
        Box(modifier.fillMaxWidth().height(82.dp), contentAlignment = Alignment.Center) {
            Text(stringResource(msg), color = Color(0xFFAEAEB2), fontSize = 13.sp)
        }
        return
    }
    val rate = battery.rate
    if (since != null && rate != null && rate > 0) {
        val e = last.t + (last.pct.toDouble() / rate * 3_600_000).toLong()
        end = min(max(e, now), first.t + 7 * 86_400_000L)
        proj = Triple(last.t, last.pct, e)
    }
    if (end - first.t < 3_600_000L) end = first.t + 3_600_000L
    val startT = first.t
    val span = max(1L, end - startT)
    val color = if (live) Palette.battery else Color.Gray

    Column(modifier.fillMaxWidth()) {
        Canvas(Modifier.fillMaxWidth().height(74.dp)) {
            val w = size.width
            val h = size.height
            fun x(t: Long): Float = ((t - startT).toFloat() / span * w).coerceIn(0f, w)
            fun y(pct: Int): Float = h * (1f - pct.coerceIn(0, 100) / 100f)
            // grid lines at 0, 50, 100
            for (g in listOf(0, 50, 100)) {
                drawLine(Color.White.copy(alpha = 0.08f), Offset(0f, y(g)), Offset(w, y(g)), 1.dp.toPx())
            }
            // area under the line
            if (pts.size >= 1) {
                val area = Path()
                area.moveTo(x(pts[0].t), h)
                for (p in pts) area.lineTo(x(p.t), y(p.pct))
                area.lineTo(x(pts.last().t), h)
                area.close()
                drawPath(area, color.copy(alpha = 0.14f))
            }
            // the past line
            val line = Path()
            pts.forEachIndexed { i, p ->
                if (i == 0) line.moveTo(x(p.t), y(p.pct)) else line.lineTo(x(p.t), y(p.pct))
            }
            if (pts.size >= 2) {
                drawPath(line, color, style = Stroke(2.4.dp.toPx(), cap = StrokeCap.Round))
            }
            // the forecast to empty, dashed
            val pr = proj
            if (pr != null) {
                val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()), 0f)
                val fc = Path()
                fc.moveTo(x(pr.first), y(pr.second))
                fc.lineTo(x(pr.third), y(0))
                drawPath(fc, color.copy(alpha = 0.7f), style = Stroke(2.dp.toPx(), pathEffect = dash))
            }
            // "now"
            drawLine(Color.White.copy(alpha = 0.5f), Offset(x(now), 0f), Offset(x(now), h), 1.dp.toPx())
            // the last point
            drawCircle(Color.White, radius = 4.dp.toPx(), center = Offset(x(last.t), y(last.pct)))
        }
        // the times under it: the start, "now" under its line, the end of the forecast
        BoxWithConstraints(Modifier.fillMaxWidth().height(14.dp)) {
            val ctx = LocalContext.current
            val total = maxWidth.value
            val f = (now - startT).toFloat() / span
            val xNow = (f * total).coerceIn(40f, total - (if (proj != null) 70f else 14f))
            Text(Fmt.time(ctx, startT, now),
                color = Color(0xFFAEAEB2), fontSize = 11.sp, modifier = Modifier.align(Alignment.CenterStart))
            if (proj != null) {
                Text(Fmt.time(ctx, end, now), color = Color(0xFFAEAEB2), fontSize = 11.sp,
                    modifier = Modifier.align(Alignment.CenterEnd))
            }
            Text(stringResource(R.string.now), color = Color.White, fontSize = 11.sp,
                modifier = Modifier.offset(x = xNow.dp))
        }
    }
}

@Composable
private fun VisitStrip(visits: List<Visit>, now: Long, modifier: Modifier = Modifier) {
    val day = visits.filter { now - it.t < 86_400_000L }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.visits_title), color = Color(0xFFAEAEB2), fontSize = 13.sp, fontFamily = AppFont)
            Spacer(Modifier.weight(1f))
            Text(
                if (day.size == 1) stringResource(R.string.visits_one) else stringResource(R.string.visits_many, day.size),
                color = Color(0xFF8E8E93), fontSize = 13.sp, fontFamily = AppFont,
            )
        }
        Canvas(Modifier.fillMaxWidth().height(22.dp)) {
            val w = size.width
            val h = size.height
            drawLine(Color.White.copy(alpha = 0.06f), Offset(0f, h / 2f), Offset(w, h / 2f), 2.dp.toPx(), cap = StrokeCap.Round)
            for (v in day) {
                val f = 1f - (now - v.t).toFloat() / 86_400_000f
                val x = (f * w).coerceIn(1.5.dp.toPx(), w - 1.5.dp.toPx())
                val col = if (v.charging || v.usb) Palette.mid else Palette.tint
                drawLine(col, Offset(x, h / 2f - 9.dp.toPx()), Offset(x, h / 2f + 9.dp.toPx()), 3.dp.toPx(), cap = StrokeCap.Round)
            }
        }
    }
}

@Composable
private fun LinkLine(model: AppModel, now: Long, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val (text, on) = when (model.link) {
        LinkState.OFF -> stringResource(R.string.link_bt_off) to false
        LinkState.UNAUTHORIZED -> stringResource(R.string.link_bt_not_allowed) to false
        LinkState.UNSUPPORTED -> stringResource(R.string.link_no_bt) to false
        LinkState.EXCHANGING -> stringResource(R.string.link_connected_now) to true
        else -> {
            if (model.demo && model.syncing) {
                stringResource(R.string.updating) to true
            } else if (model.lastSeen == null) {
                (if (model.pairedID == null && !model.demo) stringResource(R.string.link_no_watch_yet)
                else stringResource(R.string.link_waiting)) to false
            } else {
                val s = model.lastSeen!!
                if (model.recent(now) || model.demo) {
                    ctx.getString(R.string.link_connected_ago, Fmt.ago(ctx, s, now)) to true
                } else {
                    ctx.getString(R.string.link_not_seen, Fmt.ago(ctx, s, now)) to false
                }
            }
        }
    }
    Row(modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(8.dp).background(if (on) Color(0xFF34C759) else Color.Gray, CircleShape))
        Text(text, color = if (on) Color.White else Color(0xFFAEAEB2), fontSize = 15.sp, fontFamily = AppFont)
        if (model.demo) DemoBadge()
    }
}
