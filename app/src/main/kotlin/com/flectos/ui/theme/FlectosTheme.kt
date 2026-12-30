package com.flectos.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

// ---------------------------------------------------------------------------
// Brand Flectos — schema colori Material 3 completo.
// Light = "Umano" (bianco caldo violaceo, accento viola).
// Dark  = "Orbitale" (near-black AMOLED, accento viola acceso che riprende il
//         motivo del logo). dynamicColor resta OFF: identità di brand fissa e
//         coerente con web e (futuro) iOS.
// I gradienti di brand (bolle proprie, FAB, bottoni primari) sono in Brand.kt e
// si applicano via Brush sui singoli componenti (Material 3 non ha token gradient).
// ---------------------------------------------------------------------------

private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF7C3AED),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFEDE4FF),
    onPrimaryContainer = Color(0xFF2A0A4A),
    secondary = Color(0xFF6B21A8),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE9DBFB),
    onSecondaryContainer = Color(0xFF23104A),
    tertiary = Color(0xFFA855F7),
    onTertiary = Color(0xFFFFFFFF),
    background = Color(0xFFFAF7FF),
    onBackground = Color(0xFF1D1A24),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1D1A24),
    surfaceVariant = Color(0xFFECE4FB),
    onSurfaceVariant = Color(0xFF5F5670),
    outline = Color(0xFF8776A6),
    outlineVariant = Color(0xFFE5DAF7),
)

private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFFC084FC),
    onPrimary = Color(0xFF1A0B2E),
    primaryContainer = Color(0xFF3A2B56),
    onPrimaryContainer = Color(0xFFEDE4FF),
    secondary = Color(0xFFC4A0FF),
    onSecondary = Color(0xFF1A0B2E),
    secondaryContainer = Color(0xFF2A2137),
    onSecondaryContainer = Color(0xFFEDE4FF),
    tertiary = Color(0xFFA855F7),
    onTertiary = Color(0xFF10032B),
    background = Color(0xFF000000),
    onBackground = Color(0xFFF5F5F7),
    surface = Color(0xFF09090D),
    onSurface = Color(0xFFF5F5F7),
    surfaceVariant = Color(0xFF171320),
    onSurfaceVariant = Color(0xFFA99FBB),
    outline = Color(0xFF786A90),
    outlineVariant = Color(0xFF251E33),
)

// Corner coerenti col linguaggio del brand (bolle/card arrotondate, campi pill).
private val FlectosShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun FlectosTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    // Brand fisso: dynamicColor OFF di default (Material You non attivo).
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }
    // Il tema SCELTO nell'app, non quello del sistema: chi disegna fuori da
    // MaterialTheme (gradiente del brand, barre della postura) lo legge da qui.
    // Prima leggevano isSystemInDarkTheme(), e con un tema forzato diverso dal
    // sistema il testo finiva su uno sfondo pensato per l'altro tema, fino a un
    // contrasto di 1,4:1 (audit 2026-12-05, A-UX-3).
    val reducedMotion = rememberSystemReducedMotion()
    CompositionLocalProvider(
        LocalFlectosDark provides darkTheme,
        LocalReducedMotion provides reducedMotion,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = FlectosTypography,
            shapes = FlectosShapes,
            content = content,
        )
    }
}

/** Il tema scuro è quello in uso nell'app (scelto dall'utente o dal sistema). */
val LocalFlectosDark = staticCompositionLocalOf { false }
