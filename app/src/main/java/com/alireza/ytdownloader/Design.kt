package com.alireza.ytdownloader

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.min
import kotlin.random.Random

/** Visual identity of one platform tab. */
data class PlatformPalette(
    val baseTop: Color,
    val baseMid: Color,
    val baseBottom: Color,
    val glowA: Color,
    val glowB: Color,
    val accent: Color,
    val accentSoft: Color,
    val ctaGradient: List<Color>,
    val tabGradient: List<Color>
)

fun paletteOf(platform: Platform): PlatformPalette = when (platform) {
    Platform.YOUTUBE -> PlatformPalette(
        baseTop = Color(0xFF200708),
        baseMid = Color(0xFF100C0E),
        baseBottom = Color(0xFF060506),
        glowA = Color(0xFFFF1E2D),
        glowB = Color(0xFFFF6A00),
        accent = Color(0xFFFF3B47),
        accentSoft = Color(0xFFFF8A7A),
        ctaGradient = listOf(Color(0xFFFF4B3E), Color(0xFFE62117), Color(0xFFB3001B)),
        tabGradient = listOf(Color(0xFFFF4B3E), Color(0xFFC4001D))
    )
    Platform.INSTAGRAM -> PlatformPalette(
        baseTop = Color(0xFF240A44),
        baseMid = Color(0xFF34104E),
        baseBottom = Color(0xFF140722),
        glowA = Color(0xFFD62976),
        glowB = Color(0xFFFA7E1E),
        accent = Color(0xFFF24E7E),
        accentSoft = Color(0xFFF9A03F),
        ctaGradient = listOf(Color(0xFFF9A03F), Color(0xFFEE2A7B), Color(0xFF962FBF)),
        tabGradient = listOf(Color(0xFFFA7E1E), Color(0xFFD62976), Color(0xFF962FBF))
    )
    Platform.TIKTOK -> PlatformPalette(
        baseTop = Color(0xFF0B0B0F),
        baseMid = Color(0xFF070708),
        baseBottom = Color(0xFF000000),
        glowA = Color(0xFF25F4EE),
        glowB = Color(0xFFFE2C55),
        accent = Color(0xFFFE2C55),
        accentSoft = Color(0xFF25F4EE),
        ctaGradient = listOf(Color(0xFFFF4D6D), Color(0xFFFE2C55), Color(0xFFD9043D)),
        tabGradient = listOf(Color(0xFFFE2C55), Color(0xFFC21847))
    )
}

val InkPrimary = Color(0xFFF7F7FA)
val InkSecondary = Color(0xFFC9C9D4)
val InkMuted = Color(0xFFB4B4C2) // lightened for contrast on glass

/**
 * Layered cinematic background per platform: deep gradient base, soft light
 * halos, fine grain, hairline geometry. Crossfades when the tab changes.
 */
@Composable
fun PlatformBackground(platform: Platform, modifier: Modifier = Modifier) {
    Crossfade(targetState = platform, animationSpec = tween(650), label = "bg", modifier = modifier) { p ->
        val palette = paletteOf(p)
        val grain = remember(p) {
            val rnd = Random(p.ordinal * 7919 + 13)
            List(420) { Offset(rnd.nextFloat(), rnd.nextFloat()) to rnd.nextFloat() }
        }
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width; val h = size.height
            // Base
            drawRect(
                Brush.verticalGradient(
                    listOf(palette.baseTop, palette.baseMid, palette.baseBottom)
                )
            )
            // Light halos
            val glowACenter = when (p) {
                Platform.YOUTUBE -> Offset(w * 0.85f, h * 0.02f)
                Platform.INSTAGRAM -> Offset(w * 0.12f, h * 0.10f)
                Platform.TIKTOK -> Offset(w * 0.05f, h * 0.04f)
            }
            val glowBCenter = when (p) {
                Platform.YOUTUBE -> Offset(w * 0.05f, h * 0.42f)
                Platform.INSTAGRAM -> Offset(w * 0.95f, h * 0.72f)
                Platform.TIKTOK -> Offset(w * 0.98f, h * 0.62f)
            }
            drawCircle(
                Brush.radialGradient(
                    listOf(palette.glowA.copy(alpha = 0.42f), Color.Transparent),
                    center = glowACenter, radius = w * 0.95f
                ),
                radius = w * 0.95f, center = glowACenter
            )
            drawCircle(
                Brush.radialGradient(
                    listOf(palette.glowB.copy(alpha = 0.30f), Color.Transparent),
                    center = glowBCenter, radius = w * 0.85f
                ),
                radius = w * 0.85f, center = glowBCenter
            )
            when (p) {
                Platform.YOUTUBE -> {
                    // Giant ghost play triangle, cinematic outline
                    val cx = w * 0.78f; val cy = h * 0.30f; val s = w * 0.34f
                    val tri = Path().apply {
                        moveTo(cx - s * 0.55f, cy - s * 0.72f)
                        lineTo(cx - s * 0.55f, cy + s * 0.72f)
                        lineTo(cx + s * 0.85f, cy)
                        close()
                    }
                    drawPath(tri, Color.White.copy(alpha = 0.045f), style = Stroke(width = 1.6f))
                    drawPath(
                        tri, palette.glowA.copy(alpha = 0.05f),
                        style = Stroke(width = 7f)
                    )
                }
                Platform.INSTAGRAM -> {
                    // Sunset orb + concentric glass rings
                    val orb = Offset(w * 0.88f, h * 0.20f)
                    drawCircle(
                        Brush.radialGradient(
                            listOf(
                                Color(0xFFFEDA75).copy(alpha = 0.55f),
                                Color(0xFFFA7E1E).copy(alpha = 0.35f),
                                Color.Transparent
                            ),
                            center = orb, radius = w * 0.42f
                        ),
                        radius = w * 0.42f, center = orb
                    )
                    for (i in 1..3) {
                        drawCircle(
                            Color.White.copy(alpha = 0.07f - i * 0.015f),
                            radius = w * (0.16f + i * 0.11f),
                            center = Offset(w * 0.06f, h * 0.55f),
                            style = Stroke(width = 1.3f)
                        )
                    }
                }
                Platform.TIKTOK -> {
                    // Chromatic double rings (cyan / pink offset)
                    val center = Offset(w * 0.92f, h * 0.16f)
                    for (i in 0..2) {
                        val r = w * (0.18f + i * 0.13f)
                        drawCircle(
                            palette.glowA.copy(alpha = 0.16f - i * 0.04f), radius = r,
                            center = center + Offset(-5f, 0f), style = Stroke(width = 1.6f)
                        )
                        drawCircle(
                            palette.glowB.copy(alpha = 0.16f - i * 0.04f), radius = r,
                            center = center + Offset(5f, 0f), style = Stroke(width = 1.6f)
                        )
                    }
                }
            }
            // Diagonal hairlines
            for (i in 0..4) {
                val y = h * (0.08f + i * 0.19f)
                drawLine(
                    Color.White.copy(alpha = 0.028f),
                    Offset(-w * 0.1f, y + w * 0.22f),
                    Offset(w * 1.1f, y - w * 0.22f),
                    strokeWidth = 1f
                )
            }
            // Fine grain
            grain.forEach { (pos, a) ->
                drawCircle(
                    Color.White.copy(alpha = 0.02f + a * 0.035f),
                    radius = 1.1f,
                    center = Offset(pos.x * w, pos.y * h)
                )
            }
            // Bottom vignette for readability
            drawRect(
                Brush.verticalGradient(
                    listOf(Color.Transparent, Color.Black.copy(alpha = 0.45f)),
                    startY = h * 0.55f, endY = h
                )
            )
        }
    }
}

/** Frosted-glass surface used for every card: translucent fill, gradient hairline border, soft depth. */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    corner: Dp = 24.dp,
    fillAlpha: Float = 0.055f,
    content: @Composable BoxScope.() -> Unit
) {
    val shape = RoundedCornerShape(corner)
    Box(
        modifier
            .shadow(18.dp, shape, clip = false, ambientColor = Color.Black.copy(alpha = 0.55f),
                spotColor = Color.Black.copy(alpha = 0.55f))
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(
                        Color.White.copy(alpha = fillAlpha + 0.035f),
                        Color.White.copy(alpha = fillAlpha),
                        Color.White.copy(alpha = fillAlpha * 0.55f)
                    )
                )
            )
            .border(
                1.dp,
                Brush.linearGradient(
                    listOf(Color.White.copy(alpha = 0.20f), Color.White.copy(alpha = 0.05f),
                        Color.White.copy(alpha = 0.12f))
                ),
                shape
            ),
        content = content
    )
}

/** Hand-drawn vector brand icons (no emoji, no stock glyphs). */
@Composable
fun PlatformIcon(
    platform: Platform,
    modifier: Modifier = Modifier,
    tint: Color? = null
) {
    Canvas(modifier) {
        val w = size.width; val h = size.height
        val s = min(w, h)
        val ox = (w - s) / 2f; val oy = (h - s) / 2f
        fun x(f: Float) = ox + s * f
        fun y(f: Float) = oy + s * f
        when (platform) {
            Platform.YOUTUBE -> {
                val brush = if (tint != null) Brush.linearGradient(listOf(tint, tint))
                else Brush.linearGradient(listOf(Color(0xFFFF4B3E), Color(0xFFD90429)))
                drawRoundRect(
                    brush,
                    topLeft = Offset(x(0.04f), y(0.16f)),
                    size = Size(s * 0.92f, s * 0.68f),
                    cornerRadius = CornerRadius(s * 0.20f, s * 0.20f)
                )
                val tri = Path().apply {
                    moveTo(x(0.42f), y(0.34f))
                    lineTo(x(0.42f), y(0.66f))
                    lineTo(x(0.68f), y(0.50f))
                    close()
                }
                drawPath(tri, if (tint != null) Color(0xFF141418) else Color.White)
            }
            Platform.INSTAGRAM -> {
                val brush = if (tint != null) Brush.linearGradient(listOf(tint, tint))
                else Brush.linearGradient(
                    listOf(Color(0xFFF9A03F), Color(0xFFEE2A7B), Color(0xFF962FBF)),
                    start = Offset(x(0f), y(1f)), end = Offset(x(1f), y(0f))
                )
                val stroke = s * 0.085f
                drawRoundRect(
                    brush,
                    topLeft = Offset(x(0.08f), y(0.08f)),
                    size = Size(s * 0.84f, s * 0.84f),
                    cornerRadius = CornerRadius(s * 0.26f, s * 0.26f),
                    style = Stroke(width = stroke)
                )
                drawCircle(
                    brush, radius = s * 0.21f, center = Offset(x(0.5f), y(0.5f)),
                    style = Stroke(width = stroke)
                )
                drawCircle(brush, radius = s * 0.055f, center = Offset(x(0.755f), y(0.245f)))
            }
            Platform.TIKTOK -> {
                fun note(color: Color, dx: Float) {
                    val stem = Path().apply {
                        moveTo(x(0.56f) + dx, y(0.74f))
                        lineTo(x(0.56f) + dx, y(0.14f))
                        quadraticBezierTo(x(0.58f) + dx, y(0.34f), x(0.84f) + dx, y(0.38f))
                    }
                    drawPath(
                        stem, color,
                        style = Stroke(width = s * 0.13f, cap = StrokeCap.Round)
                    )
                    drawCircle(color, radius = s * 0.17f, center = Offset(x(0.39f) + dx, y(0.74f)))
                }
                if (tint == null) {
                    note(Color(0xFF25F4EE).copy(alpha = 0.85f), -s * 0.045f)
                    note(Color(0xFFFE2C55).copy(alpha = 0.85f), s * 0.045f)
                    note(Color.White, 0f)
                } else {
                    note(tint, 0f)
                }
            }
        }
    }
}

/** Small line glyphs drawn by hand so the whole UI shares one stroke language. */
enum class Glyph { DOWNLOAD, PASTE, LINK, CHECK, ALERT, MUSIC, PLAY, REFRESH, CLEAR, FILM, CLOCK,
    PAUSE, SEARCH, TRASH, SHARE, EXPAND, VOLUME, MUTE, REPEAT }

@Composable
fun GlyphIcon(glyph: Glyph, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width; val h = size.height
        val s = min(w, h)
        val ox = (w - s) / 2f; val oy = (h - s) / 2f
        fun x(f: Float) = ox + s * f
        fun y(f: Float) = oy + s * f
        val stroke = Stroke(width = s * 0.09f, cap = StrokeCap.Round)
        when (glyph) {
            Glyph.DOWNLOAD -> {
                drawLine(color, Offset(x(0.5f), y(0.12f)), Offset(x(0.5f), y(0.62f)), s * 0.10f, StrokeCap.Round)
                val head = Path().apply {
                    moveTo(x(0.28f), y(0.44f)); lineTo(x(0.5f), y(0.66f)); lineTo(x(0.72f), y(0.44f))
                }
                drawPath(head, color, style = stroke)
                drawLine(color, Offset(x(0.16f), y(0.86f)), Offset(x(0.84f), y(0.86f)), s * 0.10f, StrokeCap.Round)
            }
            Glyph.PASTE -> {
                drawRoundRect(
                    color, topLeft = Offset(x(0.22f), y(0.14f)),
                    size = Size(s * 0.56f, s * 0.72f),
                    cornerRadius = CornerRadius(s * 0.10f, s * 0.10f), style = stroke
                )
                drawRoundRect(
                    color, topLeft = Offset(x(0.36f), y(0.06f)),
                    size = Size(s * 0.28f, s * 0.16f),
                    cornerRadius = CornerRadius(s * 0.07f, s * 0.07f)
                )
            }
            Glyph.LINK -> {
                val left = Path().apply {
                    moveTo(x(0.44f), y(0.56f))
                    quadraticBezierTo(x(0.30f), y(0.70f), x(0.20f), y(0.60f))
                    quadraticBezierTo(x(0.10f), y(0.50f), x(0.20f), y(0.40f))
                    quadraticBezierTo(x(0.30f), y(0.30f), x(0.44f), y(0.44f))
                }
                val right = Path().apply {
                    moveTo(x(0.56f), y(0.44f))
                    quadraticBezierTo(x(0.70f), y(0.30f), x(0.80f), y(0.40f))
                    quadraticBezierTo(x(0.90f), y(0.50f), x(0.80f), y(0.60f))
                    quadraticBezierTo(x(0.70f), y(0.70f), x(0.56f), y(0.56f))
                }
                drawPath(left, color, style = stroke)
                drawPath(right, color, style = stroke)
                drawLine(color, Offset(x(0.38f), y(0.62f)), Offset(x(0.62f), y(0.38f)), s * 0.09f, StrokeCap.Round)
            }
            Glyph.CHECK -> {
                val p = Path().apply {
                    moveTo(x(0.18f), y(0.54f)); lineTo(x(0.42f), y(0.76f)); lineTo(x(0.84f), y(0.26f))
                }
                drawPath(p, color, style = Stroke(width = s * 0.11f, cap = StrokeCap.Round))
            }
            Glyph.ALERT -> {
                drawLine(color, Offset(x(0.5f), y(0.20f)), Offset(x(0.5f), y(0.58f)), s * 0.11f, StrokeCap.Round)
                drawCircle(color, radius = s * 0.065f, center = Offset(x(0.5f), y(0.80f)))
            }
            Glyph.MUSIC -> {
                val stem = Path().apply {
                    moveTo(x(0.62f), y(0.78f)); lineTo(x(0.62f), y(0.16f))
                    quadraticBezierTo(x(0.64f), y(0.34f), x(0.86f), y(0.38f))
                }
                drawPath(stem, color, style = Stroke(width = s * 0.10f, cap = StrokeCap.Round))
                drawCircle(color, radius = s * 0.16f, center = Offset(x(0.46f), y(0.78f)))
            }
            Glyph.PLAY -> {
                val tri = Path().apply {
                    moveTo(x(0.34f), y(0.22f)); lineTo(x(0.34f), y(0.78f)); lineTo(x(0.80f), y(0.5f)); close()
                }
                drawPath(tri, color)
            }
            Glyph.REFRESH -> {
                drawArc(
                    color, startAngle = -40f, sweepAngle = 290f, useCenter = false,
                    topLeft = Offset(x(0.16f), y(0.16f)), size = Size(s * 0.68f, s * 0.68f),
                    style = stroke
                )
                val head = Path().apply {
                    moveTo(x(0.86f), y(0.10f)); lineTo(x(0.86f), y(0.34f)); lineTo(x(0.62f), y(0.26f)); close()
                }
                drawPath(head, color)
            }
            Glyph.CLEAR -> {
                drawLine(color, Offset(x(0.28f), y(0.28f)), Offset(x(0.72f), y(0.72f)), s * 0.10f, StrokeCap.Round)
                drawLine(color, Offset(x(0.72f), y(0.28f)), Offset(x(0.28f), y(0.72f)), s * 0.10f, StrokeCap.Round)
            }
            Glyph.FILM -> {
                drawRoundRect(
                    color, topLeft = Offset(x(0.10f), y(0.20f)),
                    size = Size(s * 0.80f, s * 0.60f),
                    cornerRadius = CornerRadius(s * 0.10f, s * 0.10f), style = stroke
                )
                val tri = Path().apply {
                    moveTo(x(0.44f), y(0.38f)); lineTo(x(0.44f), y(0.62f)); lineTo(x(0.64f), y(0.5f)); close()
                }
                drawPath(tri, color)
            }
            Glyph.CLOCK -> {
                drawCircle(color, radius = s * 0.36f, center = Offset(x(0.5f), y(0.5f)), style = stroke)
                drawLine(color, Offset(x(0.5f), y(0.5f)), Offset(x(0.5f), y(0.30f)), s * 0.09f, StrokeCap.Round)
                drawLine(color, Offset(x(0.5f), y(0.5f)), Offset(x(0.66f), y(0.58f)), s * 0.09f, StrokeCap.Round)
            }

            Glyph.PAUSE -> {
                drawRoundRect(color, topLeft = Offset(x(0.30f), y(0.22f)),
                    size = Size(s * 0.14f, s * 0.56f),
                    cornerRadius = CornerRadius(s * 0.05f, s * 0.05f))
                drawRoundRect(color, topLeft = Offset(x(0.56f), y(0.22f)),
                    size = Size(s * 0.14f, s * 0.56f),
                    cornerRadius = CornerRadius(s * 0.05f, s * 0.05f))
            }
            Glyph.SEARCH -> {
                drawCircle(color, radius = s * 0.27f, center = Offset(x(0.44f), y(0.44f)), style = stroke)
                drawLine(color, Offset(x(0.64f), y(0.64f)), Offset(x(0.86f), y(0.86f)), s * 0.11f, StrokeCap.Round)
            }
            Glyph.TRASH -> {
                drawLine(color, Offset(x(0.18f), y(0.26f)), Offset(x(0.82f), y(0.26f)), s * 0.10f, StrokeCap.Round)
                drawLine(color, Offset(x(0.40f), y(0.26f)), Offset(x(0.40f), y(0.14f)), s * 0.10f, StrokeCap.Round)
                drawLine(color, Offset(x(0.60f), y(0.26f)), Offset(x(0.60f), y(0.14f)), s * 0.10f, StrokeCap.Round)
                val bin = Path().apply {
                    moveTo(x(0.26f), y(0.26f)); lineTo(x(0.32f), y(0.84f))
                    lineTo(x(0.68f), y(0.84f)); lineTo(x(0.74f), y(0.26f))
                }
                drawPath(bin, color, style = stroke)
                drawLine(color, Offset(x(0.44f), y(0.42f)), Offset(x(0.46f), y(0.68f)), s * 0.08f, StrokeCap.Round)
                drawLine(color, Offset(x(0.56f), y(0.42f)), Offset(x(0.54f), y(0.68f)), s * 0.08f, StrokeCap.Round)
            }
            Glyph.SHARE -> {
                drawLine(color, Offset(x(0.5f), y(0.62f)), Offset(x(0.5f), y(0.16f)), s * 0.10f, StrokeCap.Round)
                val head = Path().apply {
                    moveTo(x(0.32f), y(0.34f)); lineTo(x(0.5f), y(0.14f)); lineTo(x(0.68f), y(0.34f))
                }
                drawPath(head, color, style = stroke)
                val tray = Path().apply {
                    moveTo(x(0.24f), y(0.52f)); lineTo(x(0.24f), y(0.84f))
                    lineTo(x(0.76f), y(0.84f)); lineTo(x(0.76f), y(0.52f))
                }
                drawPath(tray, color, style = stroke)
            }
            Glyph.EXPAND -> {
                drawLine(color, Offset(x(0.16f), y(0.40f)), Offset(x(0.16f), y(0.16f)), s * 0.10f, StrokeCap.Round)
                drawLine(color, Offset(x(0.16f), y(0.16f)), Offset(x(0.40f), y(0.16f)), s * 0.10f, StrokeCap.Round)
                drawLine(color, Offset(x(0.60f), y(0.16f)), Offset(x(0.84f), y(0.16f)), s * 0.10f, StrokeCap.Round)
                drawLine(color, Offset(x(0.84f), y(0.16f)), Offset(x(0.84f), y(0.40f)), s * 0.10f, StrokeCap.Round)
                drawLine(color, Offset(x(0.84f), y(0.60f)), Offset(x(0.84f), y(0.84f)), s * 0.10f, StrokeCap.Round)
                drawLine(color, Offset(x(0.84f), y(0.84f)), Offset(x(0.60f), y(0.84f)), s * 0.10f, StrokeCap.Round)
                drawLine(color, Offset(x(0.40f), y(0.84f)), Offset(x(0.16f), y(0.84f)), s * 0.10f, StrokeCap.Round)
                drawLine(color, Offset(x(0.16f), y(0.84f)), Offset(x(0.16f), y(0.60f)), s * 0.10f, StrokeCap.Round)
            }
            Glyph.VOLUME -> {
                val speaker = Path().apply {
                    moveTo(x(0.14f), y(0.40f)); lineTo(x(0.34f), y(0.40f))
                    lineTo(x(0.56f), y(0.22f)); lineTo(x(0.56f), y(0.78f))
                    lineTo(x(0.34f), y(0.60f)); lineTo(x(0.14f), y(0.60f)); close()
                }
                drawPath(speaker, color)
                drawArc(color, -55f, 110f, false,
                    topLeft = Offset(x(0.52f), y(0.30f)), size = Size(s * 0.34f, s * 0.40f), style = stroke)
                drawArc(color, -55f, 110f, false,
                    topLeft = Offset(x(0.58f), y(0.20f)), size = Size(s * 0.42f, s * 0.60f), style = stroke)
            }
            Glyph.MUTE -> {
                val speaker = Path().apply {
                    moveTo(x(0.12f), y(0.40f)); lineTo(x(0.32f), y(0.40f))
                    lineTo(x(0.54f), y(0.22f)); lineTo(x(0.54f), y(0.78f))
                    lineTo(x(0.32f), y(0.60f)); lineTo(x(0.12f), y(0.60f)); close()
                }
                drawPath(speaker, color)
                drawLine(color, Offset(x(0.66f), y(0.38f)), Offset(x(0.88f), y(0.62f)), s * 0.10f, StrokeCap.Round)
                drawLine(color, Offset(x(0.88f), y(0.38f)), Offset(x(0.66f), y(0.62f)), s * 0.10f, StrokeCap.Round)
            }
            Glyph.REPEAT -> {
                drawArc(color, -30f, 250f, false,
                    topLeft = Offset(x(0.18f), y(0.18f)), size = Size(s * 0.64f, s * 0.64f), style = stroke)
                val head = Path().apply {
                    moveTo(x(0.84f), y(0.18f)); lineTo(x(0.84f), y(0.42f)); lineTo(x(0.60f), y(0.34f)); close()
                }
                drawPath(head, color)
                drawArc(color, 150f, 250f, false,
                    topLeft = Offset(x(0.18f), y(0.18f)), size = Size(s * 0.64f, s * 0.64f), style = stroke)
                val head2 = Path().apply {
                    moveTo(x(0.16f), y(0.82f)); lineTo(x(0.16f), y(0.58f)); lineTo(x(0.40f), y(0.66f)); close()
                }
                drawPath(head2, color)
            }
        }
    }
}

/** TriVid brand mark: dark tile, tri-platform ring arcs, download arrow. */
@Composable
fun BrandMark(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val s = min(size.width, size.height)
        drawRoundRect(
            Brush.linearGradient(
                listOf(Color(0xFF1B0B2E), Color(0xFF0A0A14)),
                start = Offset(0f, size.height), end = Offset(size.width, 0f)
            ),
            cornerRadius = CornerRadius(s * 0.30f, s * 0.30f)
        )
        drawRoundRect(
            Brush.linearGradient(
                listOf(Color.White.copy(alpha = 0.16f), Color.Transparent),
                start = Offset(0f, 0f), end = Offset(0f, size.height * 0.6f)
            ),
            cornerRadius = CornerRadius(s * 0.30f, s * 0.30f)
        )
        val cx = size.width / 2f; val cy = size.height / 2f
        val r = s * 0.30f
        val ringStroke = Stroke(width = s * 0.085f, cap = StrokeCap.Round)
        val arcSize = Size(r * 2, r * 2)
        val arcTopLeft = Offset(cx - r, cy - r)
        // Three arcs: YouTube red (top), Instagram magenta (right), TikTok cyan.
        drawArc(Color(0xFFFF3B47), -170f, 100f, false, arcTopLeft, arcSize, style = ringStroke)
        drawArc(Color(0xFFEE2A7B), -50f, 100f, false, arcTopLeft, arcSize, style = ringStroke)
        drawArc(Color(0xFF25F4EE), 70f, 100f, false, arcTopLeft, arcSize, style = ringStroke)
        // Download arrow
        drawLine(
            Color.White, Offset(cx, cy - s * 0.17f), Offset(cx, cy + s * 0.09f),
            strokeWidth = s * 0.085f, cap = StrokeCap.Round
        )
        val head = Path().apply {
            moveTo(cx - s * 0.125f, cy - s * 0.015f)
            lineTo(cx, cy + s * 0.11f)
            lineTo(cx + s * 0.125f, cy - s * 0.015f)
        }
        drawPath(
            head, Color.White,
            style = Stroke(width = s * 0.085f, cap = StrokeCap.Round)
        )
        drawLine(
            Color.White, Offset(cx - s * 0.13f, cy + s * 0.225f),
            Offset(cx + s * 0.13f, cy + s * 0.225f),
            strokeWidth = s * 0.075f, cap = StrokeCap.Round
        )
    }
}
