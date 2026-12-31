package com.flectos.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.flectos.R

// ---------------------------------------------------------------------------
// Marchio orbitale Flectos — due ellissi ruotate + satellite, come da mockup.
// Disegnato con Canvas (nessun asset da mantenere) sull'unità del viewBox 32.
// Colori FISSI (ring chiaro + accento viola): il segno va posato su un chip
// scuro (FlectosLogoChip) così resta identico in Light "Umano" e Dark "Orbitale".
// ---------------------------------------------------------------------------

private val MarkRing = Color(0xFFF5F5F7)
private val MarkAccent = Color(0xFFA855F7)
private val ChipBorder = Color(0x38A855F7)

@Composable
fun FlectosMark(
    modifier: Modifier = Modifier,
    ring: Color = MarkRing,
    accent: Color = MarkAccent,
) {
    Canvas(modifier) {
        val u = size.minDimension / 32f // unità = viewBox del mockup (32)
        val c = Offset(size.width / 2f, size.height / 2f)
        val rx = 9f * u
        val ry = 4.6f * u
        fun ellipse(color: Color, deg: Float, strokeW: Float) {
            rotate(deg, c) {
                drawOval(
                    color = color,
                    topLeft = Offset(c.x - rx, c.y - ry),
                    size = Size(rx * 2f, ry * 2f),
                    style = Stroke(strokeW),
                )
            }
        }
        ellipse(ring, 28f, 1.5f * u)
        ellipse(accent, -32f, 1.3f * u)
        drawCircle(accent, radius = 1.5f * u, center = Offset(c.x + 6.5f * u, c.y + 1.5f * u))
    }
}

/**
 * Marchio dentro un chip scuro arrotondato — per la top bar (chip circolare) e il
 * login (quadrato arrotondato). `corner` = raggio degli angoli (metà lato = cerchio).
 */
@Composable
fun FlectosLogoChip(size: Dp, corner: Dp = size / 3) {
    val shape = RoundedCornerShape(corner)
    Box(
        modifier = Modifier
            .size(size)
            .clip(shape)
            .border(width = 1.dp, color = ChipBorder, shape = shape),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(R.drawable.flectos_brand_icon),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
    }
}
