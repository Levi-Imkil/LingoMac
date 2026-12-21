package com.lingomac.android.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val LingoBlue = Color(0xFF2563EB)
val LingoIndigo = Color(0xFF4F46E5)

private val LightColors = lightColorScheme(
    primary = LingoBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDBEAFE),
    onPrimaryContainer = Color(0xFF1E3A8A),
    secondary = LingoIndigo,
    onSecondary = Color.White,
    background = Color(0xFFF1F5F9),
    onBackground = Color(0xFF0F172A),
    surface = Color.White,
    surfaceVariant = Color(0xFFE2E8F0),
    onSurface = Color(0xFF0F172A),
    onSurfaceVariant = Color(0xFF475569),
    outlineVariant = Color(0xFFCBD5E1),
    surfaceContainer = Color(0xFFF8FAFC),
    surfaceContainerLow = Color.White,
    surfaceContainerHigh = Color(0xFFE2E8F0)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF60A5FA),
    onPrimary = Color(0xFF0F172A),
    primaryContainer = Color(0xFF1E3A8A),
    onPrimaryContainer = Color(0xFFDBEAFE),
    secondary = Color(0xFF818CF8),
    onSecondary = Color(0xFF0F172A),
    background = Color(0xFF0B1120),
    onBackground = Color(0xFFF8FAFC),
    surface = Color(0xFF111827),
    surfaceVariant = Color(0xFF1E293B),
    onSurface = Color(0xFFF8FAFC),
    onSurfaceVariant = Color(0xFF94A3B8),
    outlineVariant = Color(0xFF334155),
    surfaceContainer = Color(0xFF111827),
    surfaceContainerLow = Color(0xFF0F172A),
    surfaceContainerHigh = Color(0xFF1E293B)
)

@Composable
fun LingoTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content
    )
}

@Composable
fun LingoLogoBadge(sizeDp: Dp = 28.dp, modifier: Modifier = Modifier) {
    val corner = sizeDp * 0.25f
    Box(
        modifier = modifier
            .size(sizeDp)
            .clip(RoundedCornerShape(corner))
            .background(Brush.linearGradient(listOf(LingoBlue, LingoIndigo))),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = "译",
            color = Color.White,
            fontSize = (sizeDp.value * 0.56f).sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}
