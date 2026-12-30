package com.flectos.ui.theme

import android.provider.Settings
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

val LocalReducedMotion = staticCompositionLocalOf { false }

@Composable
fun rememberSystemReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        }.getOrDefault(false)
    }
}

object FlectosMotion {
    val OutExpo = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
    val OutQuart = CubicBezierEasing(0.25f, 1f, 0.5f, 1f)

    const val FastMs = 150
    const val MediumMs = 240
    const val SlowMs = 360

    fun <T> springSnappy(): SpringSpec<T> = spring(dampingRatio = 0.78f, stiffness = 460f)
    fun <T> springGentle(): SpringSpec<T> = spring(dampingRatio = 0.85f, stiffness = 320f)
}

fun Modifier.pressScale(
    interactionSource: InteractionSource,
    enabled: Boolean = true,
    pressedScale: Float = 0.965f,
): Modifier = composed {
    val pressed by interactionSource.collectIsPressedAsState()
    val reduced = LocalReducedMotion.current
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled && !reduced) pressedScale else 1f,
        animationSpec = spring(dampingRatio = 0.75f, stiffness = 550f),
        label = "press_scale",
    )
    graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

fun Modifier.obsidianChatPattern(dark: Boolean): Modifier = drawBehind {
    val step = 24.dp.toPx()
    val radius = 1.dp.toPx()
    val dotColor = if (dark) Color.White.copy(alpha = 0.04f) else Color(0xFF7C3AED).copy(alpha = 0.055f)
    var y = step / 2f
    while (y < size.height) {
        var x = step / 2f
        while (x < size.width) {
            drawCircle(color = dotColor, radius = radius, center = Offset(x, y))
            x += step
        }
        y += step
    }
}

fun Modifier.obsidianAmbientGlow(
    dark: Boolean,
    centerYFraction: Float = 0.30f,
    radiusFraction: Float = 0.85f,
): Modifier = drawBehind {
    val center = Offset(size.width / 2f, size.height * centerYFraction)
    val radius = maxOf(size.width, size.height) * radiusFraction
    if (radius <= 0f) return@drawBehind
    drawRect(
        brush = Brush.radialGradient(
            colors = listOf(
                Color(0xFF7C3AED).copy(alpha = if (dark) 0.16f else 0.09f),
                Color(0xFFA855F7).copy(alpha = if (dark) 0.05f else 0.03f),
                Color.Transparent,
            ),
            center = center,
            radius = radius,
        ),
    )
}

@Composable
fun ShimmerBox(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(10.dp),
) {
    val dark = LocalFlectosDark.current
    val reduced = LocalReducedMotion.current
    val baseColor = if (dark) Color(0xFF14101D) else Color(0xFFEEE6FA)
    val highlightColor = if (dark) Color(0xFF221B30) else Color(0xFFF8F4FF)

    if (reduced) {
        Box(
            modifier = modifier
                .clip(shape)
                .background(baseColor),
        )
    } else {
        val transition = rememberInfiniteTransition(label = "shimmer")
        val progress by transition.animateFloat(
            initialValue = -1f,
            targetValue = 2f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1250, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "shimmer_x",
        )
        Box(
            modifier = modifier
                .clip(shape)
                .drawBehind {
                    val startX = size.width * progress
                    drawRect(
                        brush = Brush.linearGradient(
                            colors = listOf(baseColor, highlightColor, baseColor),
                            start = Offset(startX - size.width * 0.6f, 0f),
                            end = Offset(startX + size.width * 0.6f, size.height * 0.4f),
                        ),
                    )
                },
        )
    }
}

@Composable
fun FloatingHeroImage(
    @DrawableRes drawableRes: Int,
    size: Dp = 128.dp,
    modifier: Modifier = Modifier,
) {
    val dark = LocalFlectosDark.current
    val reduced = LocalReducedMotion.current
    val offsetYPx = if (reduced) {
        0f
    } else {
        val transition = rememberInfiniteTransition(label = "hero_float")
        transition.animateFloat(
            initialValue = -4f,
            targetValue = 4f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 3800, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "hero_float_y",
        ).value
    }

    Box(
        modifier = modifier
            .size(size * 1.25f)
            .drawBehind {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color(0xFF7C3AED).copy(alpha = if (dark) 0.24f else 0.14f),
                            Color(0xFFA855F7).copy(alpha = if (dark) 0.08f else 0.04f),
                            Color.Transparent,
                        ),
                    ),
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(drawableRes),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .size(size)
                .graphicsLayer { translationY = offsetYPx.dp.toPx() },
        )
    }
}

@Composable
fun BrandGradientButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = RoundedCornerShape(16.dp),
    content: @Composable RowScope.() -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val contentColor = if (enabled) FlectosBrand.onGradient() else MaterialTheme.colorScheme.outline
    Box(
        modifier = modifier
            .pressScale(interactionSource = interactionSource, enabled = enabled)
            .clip(shape)
            .background(
                if (enabled) FlectosBrand.gradient()
                else SolidColor(MaterialTheme.colorScheme.surfaceVariant),
            )
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .heightIn(min = 52.dp)
            .padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            ProvideTextStyle(MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    content = content,
                )
            }
        }
    }
}
