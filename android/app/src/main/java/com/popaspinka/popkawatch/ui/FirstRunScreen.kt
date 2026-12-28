// FirstRunScreen.kt — the first launch: the phone looks for the watch nearby (it advertises while awake), Connect
// pairs it; "Try the demo" opens the app with a made-up watch. A port of FirstRunView.swift.
package com.popaspinka.popkawatch.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.popaspinka.popkawatch.R
import com.popaspinka.popkawatch.ble.PhoneLink
import com.popaspinka.popkawatch.model.AppModel
import com.popaspinka.popkawatch.model.LinkState

@Composable
fun FirstRunScreen(
    model: AppModel,
    link: PhoneLink,
    onRequestPermissions: () -> Unit,
    onEnableBluetooth: () -> Unit,
) {
    val done = model.pairedID != null
    val scroll = rememberScrollState()

    LaunchedEffect(done) { if (!done) link.search() }
    DisposableEffect(Unit) {
        onDispose {
            link.cancelPairing()
            link.stopSearch()
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(scroll).padding(bottom = 30.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(240.dp).padding(top = 24.dp), contentAlignment = Alignment.Center) {
            if (!done) PulsingCircles()
            WatchDrawing(model = model, width = 150.dp, steps = if (done) model.report?.steps?.today else null)
        }

        Text(
            stringResource(if (done) R.string.first_run_all_set else R.string.first_run_find),
            color = Color.White,
            fontSize = 28.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 8.dp),
        )
        Text(
            if (done) stringResource(R.string.first_run_all_set_sub) else hint(model),
            color = Color(0xFFAEAEB2),
            fontSize = 15.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 30.dp).padding(top = 6.dp, bottom = 24.dp),
        )

        if (done) {
            Button(
                onClick = { model.setOnboarded(true) },
                colors = ButtonDefaults.buttonColors(containerColor = Palette.tint, contentColor = Color.Black),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(50.dp),
            ) {
                Text(stringResource(R.string.first_run_continue), fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
            }
        } else {
            NearbyList(model, link)
            when (model.link) {
                LinkState.OFF -> Button(
                    onClick = onEnableBluetooth,
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.tint, contentColor = Color.Black),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.padding(top = 12.dp),
                ) { Text(stringResource(R.string.enable_bluetooth)) }
                LinkState.UNAUTHORIZED -> Button(
                    onClick = onRequestPermissions,
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.tint, contentColor = Color.Black),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.padding(top = 12.dp),
                ) { Text(stringResource(R.string.allow_permissions)) }
                else -> Unit
            }
        }

        TextButton(onClick = { model.startDemo() }, modifier = Modifier.padding(top = 18.dp)) {
            Text(stringResource(R.string.first_run_demo), color = Palette.tint, fontSize = 15.sp)
        }
    }
}

@Composable
private fun PulsingCircles() {
    val transition = rememberInfiniteTransition(label = "pulse")
    val t by transition.animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2400, easing = LinearEasing), RepeatMode.Restart),
        label = "p",
    )
    Canvas(Modifier.size(240.dp)) {
        val c = Offset(size.width / 2f, size.height / 2f)
        for (i in 0..1) {
            val p = (t + i * 0.5f) % 1f
            val r = size.minDimension / 2f * (0.6f + 0.7f * p)
            drawCircle(Palette.tint, radius = r, center = c,
                alpha = 0.55f * (1f - p), style = Stroke(2.dp.toPx()))
        }
    }
}

@Composable
private fun hint(model: AppModel): String = when (model.link) {
    LinkState.UNSUPPORTED -> stringResource(R.string.first_run_hint_no_bt)
    LinkState.UNAUTHORIZED -> stringResource(R.string.first_run_hint_unauthorized)
    LinkState.OFF -> stringResource(R.string.first_run_hint_off)
    else -> model.pairNote ?: stringResource(R.string.first_run_hint_default)
}

@Composable
private fun NearbyList(model: AppModel, link: PhoneLink) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Text(
            stringResource(R.string.first_run_nearby),
            color = Color(0xFFAEAEB2), fontSize = 13.sp,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Palette.card),
        ) {
            model.nearby.forEach { w ->
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    WatchGlyph(size = 29.dp)
                    Column(Modifier.weight(1f)) {
                        Text(w.name, color = Color.White, fontSize = 17.sp)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            SignalBars(w.rssi)
                            Text(
                                stringResource(
                                    when {
                                        w.rssi >= -65 -> R.string.signal_strong
                                        w.rssi >= -80 -> R.string.signal_good
                                        else -> R.string.signal_weak
                                    },
                                ),
                                color = Color(0xFFAEAEB2), fontSize = 12.sp,
                            )
                        }
                    }
                    if (model.pairingWith == w.id) {
                        CircularProgressIndicator(Modifier.size(18.dp), color = Palette.tint, strokeWidth = 2.dp)
                        TextButton(
                            onClick = { link.cancelPairing() },
                            modifier = Modifier.background(Color(0xFF2C2C2E), CircleShape),
                        ) { Text(stringResource(R.string.cancel), color = Palette.tint, fontSize = 14.sp) }
                    } else {
                        TextButton(
                            onClick = { link.pair(w.id) },
                            enabled = model.pairingWith == null,
                            modifier = Modifier.background(Color(0xFF2C2C2E), CircleShape),
                        ) { Text(stringResource(R.string.connect), color = Palette.tint, fontSize = 14.sp) }
                    }
                }
                Spacer(Modifier.height(0.5.dp).fillMaxWidth().background(Color.White.copy(alpha = 0.08f)).padding(start = 57.dp))
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (model.link == LinkState.SEARCHING) {
                    CircularProgressIndicator(Modifier.size(20.dp), color = Palette.tint, strokeWidth = 2.dp)
                } else {
                    Spacer(Modifier.width(20.dp))
                }
                Text(
                    stringResource(if (model.link == LinkState.SEARCHING) R.string.first_run_searching else R.string.first_run_not_looking),
                    color = Color(0xFFAEAEB2), fontSize = 15.sp,
                )
            }
        }
        Text(
            stringResource(R.string.first_run_note),
            color = Color(0xFFAEAEB2), fontSize = 13.sp,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
}
