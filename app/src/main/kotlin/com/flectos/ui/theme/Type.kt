package com.flectos.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.flectos.R

// ---------------------------------------------------------------------------
// Tipografia Flectos — Inter self-hosted (come il web), nessun Downloadable
// Font da Google (che sarebbe un fetch a rete esterna → contro la privacy).
// I .ttf sono in app/src/main/res/font/ (ottica 18pt, pesi 400/500/600/700).
// ---------------------------------------------------------------------------
private val Inter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
    Font(R.font.inter_bold, FontWeight.Bold),
)

// Parte dalla scala Material 3 di default e ne sostituisce solo la famiglia
// con Inter, mantenendo dimensioni/interlinea/tracking standard.
private val d = Typography()

val FlectosTypography = Typography(
    displayLarge = d.displayLarge.copy(fontFamily = Inter),
    displayMedium = d.displayMedium.copy(fontFamily = Inter),
    displaySmall = d.displaySmall.copy(fontFamily = Inter),
    headlineLarge = d.headlineLarge.copy(fontFamily = Inter),
    headlineMedium = d.headlineMedium.copy(fontFamily = Inter),
    headlineSmall = d.headlineSmall.copy(fontFamily = Inter),
    titleLarge = d.titleLarge.copy(fontFamily = Inter),
    titleMedium = d.titleMedium.copy(fontFamily = Inter),
    titleSmall = d.titleSmall.copy(fontFamily = Inter),
    bodyLarge = d.bodyLarge.copy(fontFamily = Inter),
    bodyMedium = d.bodyMedium.copy(fontFamily = Inter),
    bodySmall = d.bodySmall.copy(fontFamily = Inter),
    labelLarge = d.labelLarge.copy(fontFamily = Inter),
    labelMedium = d.labelMedium.copy(fontFamily = Inter),
    labelSmall = d.labelSmall.copy(fontFamily = Inter),
)
