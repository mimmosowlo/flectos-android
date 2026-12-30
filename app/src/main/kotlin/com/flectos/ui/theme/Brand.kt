package com.flectos.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

// ---------------------------------------------------------------------------
// Accenti a gradiente del brand Flectos.
//
// Material 3 non ha token "gradient": i gradienti si applicano via Brush sui
// singoli componenti. Da usare su: bolle dei messaggi PROPRI, FAB "Nuova chat",
// bottone Invia, bottoni primari (login), badge/CTA salienti.
//
// Esempi d'uso in Compose:
//   Box(Modifier.background(FlectosBrand.gradient(), MaterialTheme.shapes.large))
//   Button(colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent),
//          modifier = Modifier.background(FlectosBrand.gradient(), CircleShape)) { ... }
// ---------------------------------------------------------------------------
object FlectosBrand {

    // Light "Umano": viola → viola acceso (contrasto AA >= 5.3:1 su testo bianco).
    private val LightStart = Color(0xFF7C3AED)
    private val LightEnd = Color(0xFF9333EA)
    private val DarkStart = Color(0xFFA855F7)
    private val DarkEnd = Color(0xFFC084FC)

    /** Colore del testo/icona da usare SOPRA il gradiente (per contrasto). */
    @Composable
    @ReadOnlyComposable
    fun onGradient(dark: Boolean = LocalFlectosDark.current): Color =
        if (dark) Color(0xFF1A0B2E) else Color(0xFFFFFFFF)

    /** Gradiente diagonale del brand, adattato al tema corrente. */
    @Composable
    @ReadOnlyComposable
    fun gradient(dark: Boolean = LocalFlectosDark.current): Brush =
        Brush.linearGradient(
            colors = if (dark) listOf(DarkStart, DarkEnd) else listOf(LightStart, LightEnd),
        )

    /** Bordo sottile Obsidian & Violet per card e pillole. */
    @Composable
    @ReadOnlyComposable
    fun subtleBorder(dark: Boolean = LocalFlectosDark.current): Color =
        if (dark) Color(0x2EA855F7) else Color(0x247C3AED)
}

/** Colori semantici ad alto contrasto (WCAG AA) adattati al tema corrente. */
object FlectosSemanticColors {
    @Composable
    @ReadOnlyComposable
    fun successText(dark: Boolean = LocalFlectosDark.current): Color =
        if (dark) Color(0xFF4ADE80) else Color(0xFF15803D)

    @Composable
    @ReadOnlyComposable
    fun warningText(dark: Boolean = LocalFlectosDark.current): Color =
        if (dark) Color(0xFFFACC15) else Color(0xFFA16207)

    @Composable
    @ReadOnlyComposable
    fun errorText(dark: Boolean = LocalFlectosDark.current): Color =
        if (dark) Color(0xFFF87171) else Color(0xFFB91C1C)
}
