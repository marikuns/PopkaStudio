// Components.kt — the shared drawings: the watch (at 1:1 and scaled), its glyph, the signal bars, the status line, the
// hint toast and the small cards. A port of WatchDrawing.swift and Theme.swift.
package com.popaspinka.popkawatch.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Build
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.popaspinka.popkawatch.R
import com.popaspinka.popkawatch.model.AppModel
import com.popaspinka.popkawatch.model.LinkState

@Composable
fun Ring(value: Double, color: Color, modifier: Modifier = Modifier, track: Color = Color.White.copy(alpha = 0.13f), line: Dp = 6.dp) {
    Canvas(modifier) {
        val stroke = line.toPx()
        val inset = stroke / 2
        val arcSize = Size(size.width - stroke, size.height - stroke)
        drawArc(track, 0f, 360f, false, Offset(inset, inset), arcSize, style = Stroke(stroke))
        val sweep = 360f * value.coerceIn(0.0, 1.0).toFloat()
        if (sweep > 0f) {
            drawArc(color, -90f, sweep, false, Offset(inset, inset), arcSize,
                style = Stroke(stroke, cap = StrokeCap.Round))
        }
    }
}

@Composable
fun WatchDrawing(
    model: AppModel,
    width: Dp,
    steps: Int? = null,
    goal: Int = 10000,
    dimmed: Boolean = false,
    wide: Boolean = false,
    battery: Int? = null,
    batteryColor: Color = Palette.battery,
) {
    val round = model.report?.round == true
    val now = model.now
    Box(Modifier.alpha(if (dimmed) 0.55f else 1f)) {
        when {
            round -> RoundWatch(now, width, steps, goal, battery, batteryColor)
            wide -> WideWatch(now, width, steps, goal, battery, batteryColor)
            else -> RectWatch(now, width, steps, goal, battery, batteryColor)
        }
    }
}

@Composable
private fun RoundWatch(now: Long, width: Dp, steps: Int?, goal: Int, battery: Int?, batteryColor: Color) {
    val k = width.value / 506f
    Box(
        Modifier.size(width).clip(CircleShape).background(Color(0xFF1B1C20))
            .border(maxOf(1.dp, 3.dp * k), Color(0xFF34353A), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size((466 * k).dp).clip(CircleShape).background(Color.Black)) {
            Glass(now, k, 70f, 300f, steps, goal, battery, batteryColor)
        }
    }
}

@Composable
private fun RectWatch(now: Long, width: Dp, steps: Int?, goal: Int, battery: Int?, batteryColor: Color) {
    val k = width.value / 450f
    val shape = RoundedCornerShape((134 * k).dp)
    Box(Modifier.size(width, (542 * k).dp).clip(shape).background(Color(0xFF1B1C20)).border(maxOf(1.dp, 3.dp * k), Color(0xFF34353A), shape)) {
        Box(
            Modifier.offset(x = (20 * k).dp, y = (20 * k).dp)
                .size((410 * k).dp, (502 * k).dp)
                .clip(RoundedCornerShape((114 * k).dp))
                .background(Color.Black),
        ) {
            Glass(now, k, 58f, 318f, steps, goal, battery, batteryColor)
        }
    }
}

@Composable
private fun WideWatch(now: Long, width: Dp, steps: Int?, goal: Int, battery: Int?, batteryColor: Color) {
    val k = width.value / 542f
    val shape = RoundedCornerShape((134 * k).dp)
    Box(
        Modifier.size(width, (450 * k).dp).clip(shape)
            .background(Brush.linearGradient(listOf(Color(0xFF2A2B30), Color(0xFF141518))))
            .border(maxOf(1.dp, 3.dp * k), Color(0xFF34353A), shape),
    ) {
        Box(
            Modifier.offset(x = (20 * k).dp, y = (20 * k).dp)
                .size((502 * k).dp, (410 * k).dp)
                .clip(RoundedCornerShape((114 * k).dp))
                .background(Color.Black),
        ) {
            Glass(now, k, 46f, 270f, steps, goal, battery, batteryColor)
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.Glass(
    now: Long, k: Float, top: Float, pill: Float,
    steps: Int?, goal: Int, battery: Int?, batteryColor: Color,
) {
    Text(
        Fmt.dayShort(now),
        color = Palette.face,
        fontSize = (31 * k).sp,
        fontFamily = AppFont,
        style = TextStyle(fontFeatureSettings = "tnum"),
        modifier = Modifier.align(Alignment.TopCenter).offset(y = (top * k).dp),
    )
    Text(
        Fmt.hm(now),
        color = Palette.warm,
        fontSize = (128 * k).sp,
        fontFamily = AppFont,
        style = TextStyle(fontFeatureSettings = "tnum"),
        modifier = Modifier.align(Alignment.TopCenter).offset(y = ((top + 42) * k).dp),
    )
    if (battery != null) {
        Box(
            Modifier.align(Alignment.TopCenter).offset(y = (pill * k).dp)
                .size((270 * k).dp, (96 * k).dp)
                .clip(CircleShape).background(Palette.pill),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy((16 * k).dp),
                modifier = Modifier.align(Alignment.CenterStart).padding(start = (26 * k).dp),
            ) {
                Ring(
                    value = battery / 100.0,
                    color = batteryColor,
                    track = Color(0xFF4A4C52),
                    line = (8 * k).dp,
                    modifier = Modifier.size((68 * k).dp),
                )
                Text(
                    "$battery%",
                    color = Palette.warm,
                    fontSize = (48 * k).sp,
                    fontFamily = AppFont,
                    maxLines = 1,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                )
            }
        }
    } else if (steps != null) {
        Box(
            Modifier.align(Alignment.TopCenter).offset(y = (pill * k).dp)
                .size((270 * k).dp, (96 * k).dp)
                .clip(CircleShape).background(Palette.pill),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy((16 * k).dp),
                modifier = Modifier.align(Alignment.CenterStart).padding(start = (16 * k).dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Ring(
                        value = steps.toDouble() / maxOf(goal, 1),
                        color = Palette.steps,
                        track = Color(0xFF4A4C52),
                        line = (8 * k).dp,
                        modifier = Modifier.size((68 * k).dp),
                    )
                    Canvas(Modifier.size((26 * k).dp)) {
                        drawCircle(Palette.steps)
                    }
                }
                Text(
                    Fmt.steps(steps),
                    color = Palette.warm,
                    fontSize = (48 * k).sp,
                    fontFamily = AppFont,
                    maxLines = 1,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                )
            }
        }
    }
}

// The watch as a glyph (a tall rounded screen with straps) — for the settings row and the nearby list
@Composable
fun WatchGlyph(size: Dp = 29.dp, round: Boolean = false) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val r = w * 0.26f
        drawRoundRect(Color(0xFF3A3A3C), cornerRadius = CornerRadius(r, r))
        val strapW = w * 0.3f
        val strapH = h * 0.1f
        drawRect(Color.White.copy(alpha = 0.9f), Offset((w - strapW) / 2f, 0f), Size(strapW, strapH))
        drawRect(Color.White.copy(alpha = 0.9f), Offset((w - strapW) / 2f, h - strapH), Size(strapW, strapH))
        val stroke = maxOf(1.5f, w * 0.07f)
        if (round) {
            val d = w * 0.5f
            drawCircle(Color.White, radius = d / 2f - stroke / 2f, center = Offset(w / 2f, h / 2f),
                style = Stroke(stroke))
        } else {
            val gw = w * 0.44f
            val gh = h * 0.52f
            drawRoundRect(
                Color.White,
                topLeft = Offset((w - gw) / 2f, (h - gh) / 2f),
                size = Size(gw, gh),
                cornerRadius = CornerRadius(w * 0.12f, w * 0.12f),
                style = Stroke(stroke),
            )
        }
    }
}

@Composable
fun SignalBars(rssi: Int) {
    val n = when {
        rssi >= -60 -> 4
        rssi >= -70 -> 3
        rssi >= -80 -> 2
        else -> 1
    }
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(1.6.dp)) {
        for (i in 0 until 4) {
            Box(
                Modifier.width(3.6.dp).height((4 + i * 3.2).dp)
                    .background(
                        if (i < n) Color.White else Color.White.copy(alpha = 0.22f),
                        RoundedCornerShape(1.dp),
                    ),
            )
        }
    }
}

@Composable
fun IconTile(icon: androidx.compose.ui.graphics.vector.ImageVector, color: Color, size: Dp = 29.dp) {
    Box(
        Modifier.size(size).background(color, RoundedCornerShape(size * 0.26f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(size * 0.55f))
    }
}

@Composable
fun DevIconTile() {
    IconTile(Icons.Default.Build, Color(0xFF8E8E93))
}

@Composable
fun DemoBadge() {
    Text(
        stringResource(R.string.demo_badge),
        color = Color.White,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.background(Color.White.copy(alpha = 0.12f), CircleShape)
            .padding(horizontal = 7.dp, vertical = 2.dp),
    )
}

@Composable
fun StatusLine(model: AppModel, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val now = model.now
    val on = model.link == LinkState.EXCHANGING || model.recent(now)
    val text = when {
        model.link == LinkState.EXCHANGING || (model.demo && model.syncing) -> stringResource(R.string.updating)
        model.lastSeen == null -> if (model.pairedID == null && !model.demo) {
            stringResource(R.string.link_no_watch_yet)
        } else {
            stringResource(R.string.status_waiting)
        }
        else -> ctx.getString(R.string.updated_ago, Fmt.ago(ctx, model.lastSeen!!, now))
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Box(Modifier.size(8.dp).background(if (on) Color(0xFF34C759) else Color.Gray, CircleShape))
        Text(text, color = Color(0xFFAEAEB2), fontSize = 15.sp, fontFamily = AppFont)
        if (model.demo) DemoBadge()
    }
}

@Composable
fun HintToast(model: AppModel) {
    val h = model.hint ?: return
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
        Text(
            h,
            color = Color.White,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(bottom = 18.dp)
                .background(Color(0xE62C2C2E), CircleShape)
                .border(1.dp, Color.White.copy(alpha = 0.08f), CircleShape)
                .padding(horizontal = 18.dp, vertical = 12.dp),
        )
    }
}

@Composable
fun CardBox(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(
        modifier.fillMaxWidth().background(Palette.card, RoundedCornerShape(18.dp)).padding(16.dp),
    ) { content() }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        color = Color(0xFFAEAEB2),
        fontSize = 13.sp,
        fontFamily = AppFont,
        modifier = modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@Composable
fun TitleHeader(title: String, onBack: (() -> Unit)? = null, trailing: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            androidx.compose.material3.IconButton(onClick = onBack, modifier = Modifier.size(40.dp)) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.back),
                    tint = Palette.tint,
                )
            }
        } else {
            androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
        }
        Text(
            title,
            color = Color.White,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = AppFont,
            modifier = Modifier.weight(1f),
        )
        trailing()
    }
}
