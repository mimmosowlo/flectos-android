package com.flectos.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flectos.domain.settings.PrivacyPosture
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.flectos.R

/**
 * Riepilogo della postura, in cima alle Impostazioni.
 *
 * Risponde alla domanda che altrimenti richiede di leggere tutti i controlli:
 * «sono esposto?». Verde quando non c'è niente da segnalare — un avviso sempre
 * acceso smette di essere letto, quindi lo stato tranquillo deve esistere ed
 * essere raggiungibile.
 *
 * La ✕ nasconde l'avviso SOLO per questa apertura: lo stato è locale e non
 * persistito. È la differenza fra «nascondi» e «non mostrare più» — un flag
 * salvato spegnerebbe il promemoria una volta e per sempre, mentre la
 * configurazione continua a cambiare. E nascondere non perde informazione: le
 * righe interessate restano marcate più sotto.
 */
@Composable
fun PostureBanner(
    exposures: List<PrivacyPosture.Exposure>,
    onSelectCategory: ((PrivacyPosture.SettingsCategory) -> Unit)? = null,
) {
    var nascosto by remember { mutableStateOf(false) }
    if (nascosto) return

    if (exposures.isEmpty()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0x1A047857))
                .border(1.dp, Color(0x33047857), RoundedCornerShape(12.dp))
                .padding(12.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                Icons.Default.Shield,
                contentDescription = null,
                tint = Color(0xFF059669),
                modifier = Modifier.size(18.dp),
            )
            Text(
                stringResource(R.string.settings_posture_clean),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
            )
        }
        return
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(PostureColors.tint())
            .border(1.dp, PostureColors.bar().copy(alpha = 0.35f), RoundedCornerShape(12.dp))
            .padding(start = 12.dp, top = 12.dp, end = 4.dp, bottom = 12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                Icons.Default.WarningAmber,
                contentDescription = null,
                tint = PostureColors.bar(),
                modifier = Modifier.size(18.dp),
            )
            Text(
                pluralStringResource(
                    R.plurals.settings_posture_exposed,
                    PrivacyPosture.exposureCount(exposures),
                    PrivacyPosture.exposureCount(exposures)
                ),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { nascosto = true }) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = stringResource(R.string.settings_posture_dismiss),
                    tint = PostureColors.bar().copy(alpha = 0.7f),
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        exposures.forEach { e ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .then(
                        if (onSelectCategory != null) Modifier.clickable { onSelectCategory(e.category) }
                        else Modifier,
                    )
                    .padding(start = 28.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    "· " + stringResource(e.labelRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = PostureColors.bar(),
                    modifier = Modifier.weight(1f),
                )
                if (onSelectCategory != null) {
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = PostureColors.bar().copy(alpha = 0.8f),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}
