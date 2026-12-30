package com.flectos.ui.settings

import com.flectos.ui.theme.LocalFlectosDark
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import com.flectos.R

// Primitivi condivisi delle Impostazioni, gemelli di
// `src/components/settings/SettingControls.tsx` sul web.
//
// Prima ogni riga era un Row+Column+Switch riscritto a mano: sette copie della
// stessa struttura, che è il modo in cui una schermata smette lentamente di
// essere coerente con sé stessa.

/** Ambra dell'esposizione. Un semantico, distinto dall'accento del brand. */
object PostureColors {
    private val LightBar = Color(0xFFB45309)
    private val LightTint = Color(0x14B45309)
    private val DarkBar = Color(0xFFFBBF24)
    private val DarkTint = Color(0x1FFBBF24)

    @Composable
    fun bar(dark: Boolean = LocalFlectosDark.current): Color = if (dark) DarkBar else LightBar

    @Composable
    fun tint(dark: Boolean = LocalFlectosDark.current): Color = if (dark) DarkTint else LightTint
}

/**
 * Riga di impostazione con interruttore.
 *
 * [exposes] marca la riga quando l'impostazione, COM'È ADESSO, espone qualcosa:
 * barra ambra a sinistra e sfondo appena tinto. Va passato come condizione sul
 * valore corrente, non come proprietà fissa dell'opzione — "avatar da server
 * esterni" da spento non toglie privacy a nessuno, e marcarlo comunque
 * insegnerebbe a ignorare il marcatore.
 *
 * Il colore dell'interruttore resta quello standard di Material e dice SOLO lo
 * stato: acceso o spento. Colorarlo di ambra userebbe lo stesso segnale per due
 * stati opposti, e non distinguerebbe più niente.
 */
@Composable
fun SettingToggleRow(
    title: String,
    description: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    exposes: Boolean = false,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (exposes) {
                    Modifier
                        .clip(RoundedCornerShape(topEnd = 8.dp, bottomEnd = 8.dp))
                        .background(
                            Brush.horizontalGradient(
                                listOf(PostureColors.tint(), Color.Transparent)
                            )
                        )
                } else Modifier
            )
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        if (exposes) {
            Box(
                Modifier
                    .width(3.dp)
                    .heightIn(min = 48.dp)
                    .background(PostureColors.bar())
            )
        }
        Column(
            Modifier
                .weight(1f)
                .padding(start = if (exposes) 9.dp else 0.dp, end = 12.dp, top = 8.dp, bottom = 8.dp)
        ) {
            val exposesLabel = if (exposes) stringResource(R.string.settings_exposes) else null
            val exposesColor = PostureColors.bar()
            val exposesFontSize = MaterialTheme.typography.labelSmall.fontSize
            Text(
                text = buildAnnotatedString {
                    append(title)
                    if (exposesLabel != null) {
                        append("  ·  ")
                        withStyle(
                            SpanStyle(
                                color = exposesColor,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = exposesFontSize,
                            )
                        ) {
                            append(exposesLabel)
                        }
                    }
                },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            if (description != null) {
                Text(
                    description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

/**
 * Sottotitolo di gruppo: dice UNA volta la premessa comune a più righe.
 *
 * Esiste perché i tre interruttori di sincronizzazione avevano tre descrizioni
 * che ripetevano tre volte la stessa cosa — che il dato è cifrato e leggibile
 * solo dal proprietario.
 */
@Composable
fun SettingGroupCaption(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 4.dp),
    )
}
