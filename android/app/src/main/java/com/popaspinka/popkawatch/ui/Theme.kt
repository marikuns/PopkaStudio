// Theme.kt — the app's look (studio/web/mockups/iphone-app.html, variant A): Android dark mode with the watch's
// colours (warm white numbers, steps coral as on the face) and the watch's font, Google Sans Flex, for numbers.
package com.popaspinka.popkawatch.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import com.popaspinka.popkawatch.R

object Palette {
    val tint = Color(0xFF78AAFF)
    val warm = Color(0xFFFFF8EE)
    val steps = Color(0xFFFF8A80)
    val battery = Color(0xFF6DD58C)
    val mid = Color(0xFFFFC979)
    val weather = Color(0xFF8FC1FF)
    val card = Color(0xFF1C1C1E)
    val face = Color(0xFF9E9E9E)
    val pill = Color(0xFF2D2F2F)

    fun battery(pct: Int?, charging: Boolean): Color = when {
        pct == null -> Color.Gray
        charging || pct > 50 -> battery
        pct > 20 -> mid
        else -> steps
    }
}

val AppFont = FontFamily(Font(R.font.google_sans_flex, weight = FontWeight.Normal))
val AppFontBold = FontFamily(Font(R.font.google_sans_flex, weight = FontWeight.Bold))

private val scheme = darkColorScheme(
    primary = Palette.tint,
    onPrimary = Color.Black,
    background = Color.Black,
    onBackground = Color.White,
    surface = Palette.card,
    onSurface = Color.White,
    surfaceVariant = Color(0xFF2C2C2E),
    onSurfaceVariant = Color(0xFFAEAEB2),
    secondary = Palette.tint,
    error = Palette.steps,
)

@Composable
fun PopkaTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = scheme,
        typography = Typography(
            bodyLarge = TextStyle(fontFamily = AppFont, fontSize = 17.sp),
            bodyMedium = TextStyle(fontFamily = AppFont, fontSize = 15.sp),
            bodySmall = TextStyle(fontFamily = AppFont, fontSize = 13.sp),
            titleLarge = TextStyle(fontFamily = AppFontBold, fontSize = 22.sp),
            titleMedium = TextStyle(fontFamily = AppFont, fontSize = 17.sp, fontWeight = FontWeight.Medium),
            labelLarge = TextStyle(fontFamily = AppFont, fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
        ),
        content = content,
    )
}
