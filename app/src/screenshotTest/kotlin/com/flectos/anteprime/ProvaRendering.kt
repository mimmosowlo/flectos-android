package com.flectos.anteprime

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.android.tools.screenshot.PreviewTest
import com.flectos.R
import com.flectos.domain.settings.PrivacyPosture
import com.flectos.ui.settings.PostureBanner
import com.flectos.ui.settings.SettingGroupCaption
import com.flectos.ui.settings.SettingToggleRow

/**
 * Anteprime dei componenti veri, rese in PNG dal motore di layoutlib.
 *
 * Sono componenti REALI dell'app (`PostureBanner`, `SettingToggleRow`) con le
 * chiavi di risorsa vere, in inglese e in italiano: e' la verifica a schermo che
 * su questa macchina l'emulatore non puo' dare.
 *
 * `@PreviewTest` e' l'annotazione che il motore cerca per scoprire le anteprime.
 * Normalmente la inietta un plugin del compilatore Kotlin; qui e' scritta a mano
 * perche' quel plugin non gira (vedi `PIANO-i18n-android.md` §5.7).
 */

private val AVATAR_ESTERNI = PrivacyPosture.Exposure("avatar-esterni", R.string.settings_posture_avatars)
private val RICERCA_RELAY = PrivacyPosture.Exposure("relay-discovery", R.string.settings_posture_relay_discovery)
private val ANTEPRIMA_ELENCO = PrivacyPosture.Exposure("anteprima-elenco", R.string.settings_privacy_preview)
private val MEDIA_TERZI = PrivacyPosture.Exposure("media-terzi", R.string.settings_posture_third_party)

@PreviewTest
@Preview(name = "postura-pulita-en", locale = "en", showBackground = true, widthDp = 360)
@Composable
fun PosturaPulitaInglese() = Cornice { PostureBanner(exposures = emptyList()) }

@PreviewTest
@Preview(name = "postura-pulita-it", locale = "it", showBackground = true, widthDp = 360)
@Composable
fun PosturaPulitaItaliana() = Cornice { PostureBanner(exposures = emptyList()) }

@PreviewTest
@Preview(name = "postura-una-en", locale = "en", showBackground = true, widthDp = 360)
@Composable
fun PosturaUnaInglese() = Cornice { PostureBanner(exposures = listOf(AVATAR_ESTERNI)) }

@PreviewTest
@Preview(name = "postura-una-it", locale = "it", showBackground = true, widthDp = 360)
@Composable
fun PosturaUnaItaliana() = Cornice { PostureBanner(exposures = listOf(AVATAR_ESTERNI)) }

@PreviewTest
@Preview(name = "postura-quattro-en", locale = "en", showBackground = true, widthDp = 360)
@Composable
fun PosturaQuattroInglese() =
    Cornice { PostureBanner(exposures = listOf(AVATAR_ESTERNI, RICERCA_RELAY, ANTEPRIMA_ELENCO, MEDIA_TERZI)) }

@PreviewTest
@Preview(name = "postura-quattro-it", locale = "it", showBackground = true, widthDp = 360)
@Composable
fun PosturaQuattroItaliana() =
    Cornice { PostureBanner(exposures = listOf(AVATAR_ESTERNI, RICERCA_RELAY, ANTEPRIMA_ELENCO, MEDIA_TERZI)) }

@PreviewTest
@Preview(name = "riga-impostazione-en", locale = "en", showBackground = true, widthDp = 360)
@Composable
fun RigaImpostazioneInglese() = Cornice {
    SettingToggleRow(
        title = stringResource(R.string.settings_language),
        description = stringResource(R.string.settings_language_subtitle),
        checked = true,
        onCheckedChange = {},
    )
}

@PreviewTest
@Preview(name = "riga-impostazione-it", locale = "it", showBackground = true, widthDp = 360)
@Composable
fun RigaImpostazioneItaliana() = Cornice {
    SettingToggleRow(
        title = stringResource(R.string.settings_language),
        description = stringResource(R.string.settings_language_subtitle),
        checked = true,
        onCheckedChange = {},
    )
}

@PreviewTest
@Preview(name = "riga-che-espone-en", locale = "en", showBackground = true, widthDp = 360)
@Composable
fun RigaCheEsponeInglese() = Cornice {
    SettingToggleRow(
        title = stringResource(R.string.settings_posture_avatars),
        description = stringResource(R.string.settings_language_subtitle),
        checked = false,
        onCheckedChange = {},
        exposes = true,
    )
}

/**
 * La riga dei tre pulsanti della lingua, ricomposta con gli stessi componenti
 * Material e le stesse chiavi di `SettingsScreen`. NON e' la schermata vera
 * (quella sta dentro una `LazyColumn` con Hilt, e non si puo' montare qui): e'
 * la domanda che conta — «i tre testi ci stanno in 360 dp?» — posta al renderer
 * con il markup vero dei pulsanti.
 */
@PreviewTest
@Preview(name = "selettore-lingua-en", locale = "en", showBackground = true, widthDp = 360)
@Composable
fun SelettoreLinguaInglese() = SelettoreLingua()

@PreviewTest
@Preview(name = "selettore-lingua-it", locale = "it", showBackground = true, widthDp = 360)
@Composable
fun SelettoreLinguaItaliana() = SelettoreLingua()

@Composable
private fun SelettoreLingua() {
    Cornice {
        Text(
            stringResource(R.string.settings_language),
            style = MaterialTheme.typography.labelMedium,
        )
        Spacer(Modifier.height(10.dp))
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            SegmentedButton(
                selected = true,
                onClick = {},
                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 3),
            ) { Text(stringResource(R.string.settings_language_system)) }
            SegmentedButton(
                selected = false,
                onClick = {},
                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 3),
            ) { Text(stringResource(R.string.settings_language_en)) }
            SegmentedButton(
                selected = false,
                onClick = {},
                shape = SegmentedButtonDefaults.itemShape(index = 2, count = 3),
            ) { Text(stringResource(R.string.settings_language_it)) }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.settings_language_subtitle),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun Cornice(contenuto: @Composable () -> Unit) {
    MaterialTheme {
        Column(
            Modifier
                .fillMaxWidth()
                .background(Color.White)
                .padding(12.dp)
        ) { contenuto() }
    }
}

/**
 * Le didascalie PIU' LUNGHE dell'app, nelle righe vere delle Impostazioni.
 * `settings_backup_hint` e' la stringa piu' lunga del dizionario (168 caratteri in
 * inglese): se una riga si deve rompere, si rompe qui.
 */
@PreviewTest
@Preview(name = "riga-lunghissima-en", locale = "en", showBackground = true, widthDp = 360)
@Composable
fun RigaLunghissimaInglese() = Cornice {
    SettingToggleRow(
        title = stringResource(R.string.settings_backup),
        description = stringResource(R.string.settings_backup_hint),
        checked = true,
        onCheckedChange = {},
    )
}

@PreviewTest
@Preview(name = "riga-lunghissima-it", locale = "it", showBackground = true, widthDp = 360)
@Composable
fun RigaLunghissimaItaliana() = Cornice {
    SettingToggleRow(
        title = stringResource(R.string.settings_backup),
        description = stringResource(R.string.settings_backup_hint),
        checked = true,
        onCheckedChange = {},
    )
}

@PreviewTest
@Preview(name = "righe-lunghe-en", locale = "en", showBackground = true, widthDp = 360)
@Composable
fun RigheLungheInglese() = Cornice {
    SettingGroupCaption(stringResource(R.string.settings_calls_caption))
    SettingToggleRow(
        title = stringResource(R.string.settings_sync_contacts),
        description = stringResource(R.string.settings_sync_contacts_hint),
        checked = false,
        onCheckedChange = {},
    )
    SettingToggleRow(
        title = stringResource(R.string.settings_backup),
        description = stringResource(R.string.settings_retention_hint),
        checked = false,
        onCheckedChange = {},
    )
}

@PreviewTest
@Preview(name = "righe-lunghe-it", locale = "it", showBackground = true, widthDp = 360)
@Composable
fun RigheLungheItaliana() = Cornice {
    SettingGroupCaption(stringResource(R.string.settings_calls_caption))
    SettingToggleRow(
        title = stringResource(R.string.settings_sync_contacts),
        description = stringResource(R.string.settings_sync_contacts_hint),
        checked = false,
        onCheckedChange = {},
    )
    SettingToggleRow(
        title = stringResource(R.string.settings_backup),
        description = stringResource(R.string.settings_retention_hint),
        checked = false,
        onCheckedChange = {},
    )
}
