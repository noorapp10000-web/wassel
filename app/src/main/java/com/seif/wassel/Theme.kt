package com.seif.wassel

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val Accent = Color(0xFF3DDAD7)          // teal: speed
val Accent2 = Color(0xFF6C8CFF)         // blue
val Warn = Color(0xFFFFA24C)
val Bad = Color(0xFFFF6B6B)
val BgDark = Color(0xFF0A0E1A)
val CardDark = Color(0xFF151B2E)
val TextDim = Color(0xFF9AA6C4)

val Tajawal = FontFamily(
    Font(R.font.tajawal_regular, FontWeight.Normal),
    Font(R.font.tajawal_medium, FontWeight.Medium),
    Font(R.font.tajawal_bold, FontWeight.SemiBold),
    Font(R.font.tajawal_bold, FontWeight.Bold),
)

private fun ts(size: Int, w: FontWeight, lh: Int = 0) =
    TextStyle(fontFamily = Tajawal, fontWeight = w, fontSize = size.sp, lineHeight = (if (lh == 0) size + 6 else lh).sp)

private val Dark = darkColorScheme(
    primary = Accent, onPrimary = Color(0xFF04211F),
    secondary = Accent2, onSecondary = Color.White,
    background = BgDark, onBackground = Color(0xFFEAEFFB),
    surface = BgDark, onSurface = Color(0xFFEAEFFB),
    surfaceVariant = CardDark, onSurfaceVariant = TextDim,
    outline = Color(0xFF2A3350),
    error = Bad,
)

@Composable
fun WasselTheme(content: @Composable () -> Unit) {
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.SideEffect {
        val w = (view.context as? android.app.Activity)?.window
        if (w != null) {
            val ic = androidx.core.view.WindowCompat.getInsetsController(w, view)
            ic.isAppearanceLightStatusBars = false
            ic.isAppearanceLightNavigationBars = false
        }
    }
    MaterialTheme(
        colorScheme = Dark,
        typography = Typography(
            displayLarge = ts(40, FontWeight.Bold, 48),
            headlineMedium = ts(24, FontWeight.Bold, 32),
            titleLarge = ts(19, FontWeight.SemiBold, 26),
            titleMedium = ts(16, FontWeight.SemiBold, 22),
            bodyLarge = ts(15, FontWeight.Normal, 22),
            bodyMedium = ts(13, FontWeight.Normal, 19),
            bodySmall = ts(11, FontWeight.Normal, 16),
            labelLarge = ts(13, FontWeight.Medium, 18),
            labelMedium = ts(12, FontWeight.Medium, 16),
        ),
        content = content,
    )
}
