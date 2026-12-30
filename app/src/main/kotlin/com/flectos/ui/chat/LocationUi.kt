package com.flectos.ui.chat

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.flectos.data.location.LocationProvider
import com.flectos.domain.geo.GeoPoint
import com.flectos.domain.geo.Geohash
import com.flectos.domain.geo.Precision
import java.util.Locale
import androidx.compose.ui.res.stringResource
import com.flectos.R

private fun formatRadius(m: Int): String =
    if (m >= 1000) "~${Math.round(m / 1000.0)} km" else "~$m m"

private enum class Status { LOCATING, LOCATED, ERROR }

/**
 * Selettore posizione (mittente). Prende la posizione GPS una volta, lascia scegliere
 * la precisione (default Approssimata) e un'etichetta opzionale, poi TRONCA le
 * coordinate alla cella geohash prima di comporre il messaggio: il preciso non lascia
 * il dispositivo quando la precisione non è Esatta. `onConfirm` riceve il content
 * (etichetta + geo: URI); il messaggio viaggia come un normale DM (nessun tag "g",
 * che su Flectos instraderebbe come messaggio di gruppo).
 */
@Composable
fun LocationShareSheet(
    onDismiss: () -> Unit,
    onConfirm: (content: String) -> Unit,
) {
    val context = LocalContext.current
    var status by remember { mutableStateOf(Status.LOCATING) }
    var raw by remember { mutableStateOf<GeoPoint?>(null) }
    var precision by remember { mutableStateOf(Precision.APPROX) }
    var label by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        val loc = LocationProvider.getCurrent(context)
        if (loc != null) {
            raw = GeoPoint(loc.latitude, loc.longitude)
            status = Status.LOCATED
        } else {
            status = Status.ERROR
        }
    }

    val preview = raw?.let { Geohash.truncate(it.lat, it.lon, precision) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(20.dp).widthIn(min = 280.dp)) {
                Text(
                    stringResource(R.string.location_share),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(16.dp))

                when (status) {
                    Status.LOCATING -> Text(
                        stringResource(R.string.location_getting),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Status.ERROR -> Text(
                        stringResource(R.string.location_error),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error
                    )
                    Status.LOCATED -> {
                        Text(
                            stringResource(R.string.location_accuracy),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(8.dp))
                        @Suppress("OPT_IN_USAGE")
                        androidx.compose.foundation.layout.FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Precision.entries.forEach { p ->
                                FilterChip(
                                    selected = precision == p,
                                    onClick = { precision = p },
                                    label = { Text(stringResource(p.labelRes)) }
                                )
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        preview?.let { pr ->
                            val nota = if (precision != Precision.EXACT)
                                " " + stringResource(R.string.location_not_precise) else ""
                            Text(
                                stringResource(
                                    R.string.location_shared_area,
                                    formatRadius(pr.uncertainty ?: 0)
                                ) + nota,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        OutlinedTextField(
                            value = label,
                            onValueChange = { if (it.length <= 80) label = it },
                            label = { Text(stringResource(R.string.location_label)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                Spacer(Modifier.height(20.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.common_cancel))
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        enabled = status == Status.LOCATED && raw != null,
                        onClick = {
                            val r = raw ?: return@Button
                            val p = Geohash.truncate(r.lat, r.lon, precision)
                            val uri = Geohash.buildGeoUri(p)
                            val l = label.trim()
                            onConfirm(if (l.isNotBlank()) "$l\n$uri" else uri)
                            onDismiss()
                        }
                    ) { Text(stringResource(R.string.common_send)) }
                }
            }
        }
    }
}

/**
 * Card per un messaggio di posizione (geo: URI nel content). PRIVACY: nessuna tile
 * scaricata — disegna localmente in Canvas un cerchio d'incertezza. La mappa reale si
 * apre solo al tap, delegando all'app mappe del device via Intent geo:.
 */
@Composable
fun LocationCard(content: String, isOwn: Boolean, textColor: Color) {
    val geo = Geohash.parseGeoUri(content) ?: return
    val label = Geohash.extractLabel(content)
    val context = LocalContext.current

    val ring = if (isOwn) textColor.copy(alpha = 0.9f) else MaterialTheme.colorScheme.primary
    val fill = ring.copy(alpha = 0.15f)
    val grid = textColor.copy(alpha = 0.12f)
    val radiusLabel = geo.uncertainty?.let { formatRadius(it) }
    val defaultLocationLabel = stringResource(R.string.location_default_label)
    val coordinatesLabel = stringResource(R.string.clip_label_coordinates)

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (isOwn) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
                else MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 260.dp)
            .clickable {
                val lat = String.format(Locale.US, "%.6f", geo.lat)
                val lon = String.format(Locale.US, "%.6f", geo.lon)
                val q = Uri.encode(label ?: defaultLocationLabel)
                val uri = Uri.parse("geo:$lat,$lon?q=$lat,$lon($q)")
                val started = runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }.isSuccess
                if (!started) {
                    val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                    cm?.setPrimaryClip(android.content.ClipData.newPlainText(coordinatesLabel, "$lat, $lon"))
                    android.widget.Toast.makeText(context, R.string.location_no_maps_app, android.widget.Toast.LENGTH_SHORT).show()
                }
            }
    ) {
        Column {
            Canvas(Modifier.fillMaxWidth().height(90.dp)) {
                val w = size.width
                val h = size.height
                // Griglia neutra disegnata localmente (niente tile scaricate).
                val step = 26f
                var x = 0f
                while (x < w) { drawLine(grid, Offset(x, 0f), Offset(x, h)); x += step }
                var y = 0f
                while (y < h) { drawLine(grid, Offset(0f, y), Offset(w, y)); y += step }
                val c = Offset(w / 2, h / 2)
                val r = h * 0.32f
                drawCircle(fill, radius = r, center = c)
                drawCircle(ring, radius = r, center = c, style = Stroke(width = 3f))
                drawCircle(ring, radius = h * 0.06f, center = c)
            }
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Text(
                    "📍 " + (label ?: stringResource(R.string.location_shared)),
                    color = textColor,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1
                )
                Text(
                    "${String.format(Locale.US, "%.4f", geo.lat)}, ${String.format(Locale.US, "%.4f", geo.lon)}" +
                        (radiusLabel?.let {
                            " · " + stringResource(R.string.location_accuracy).lowercase() + " $it"
                        } ?: ""),
                    color = textColor.copy(alpha = 0.75f),
                    style = MaterialTheme.typography.labelSmall
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    stringResource(R.string.location_open_in_maps),
                    color = if (isOwn) textColor else MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}
