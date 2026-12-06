package ru.diary.compose

// Based on Frontend/wallpaper.py, adapted from MixiYT/dayplanner (Apache 2.0).
// The original license is distributed in assets/licenses/dayplanner-LICENSE.txt.

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

@Composable
internal fun DiaryWallpaper(mode: String, intensity: Float, accent: Color, dark: Boolean) {
    val palette = remember(accent, dark) { WallpaperPalette(accent, dark) }
    val particles = remember(mode) {
        when (mode) {
            "bubbles" -> List(48) { WallpaperParticle(bubble = true) }
            "stars" -> List(160) { WallpaperParticle(bubble = false) }
            else -> emptyList()
        }
    }
    var elapsed by remember(mode) { mutableFloatStateOf(3f) }
    LaunchedEffect(mode) {
        var previous = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val duration = now - previous
            if (duration >= 32_000_000L) {
                elapsed += (duration / 1_000_000_000f).coerceAtMost(.065f)
                previous = now
            }
        }
    }
    Canvas(Modifier.fillMaxSize()) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        val time = elapsed
        when (mode) {
            "waves" -> drawWaves(time, intensity, palette.colors)
            "aurora" -> drawAurora(time, intensity, palette.colors, dark)
            "gradient" -> drawGradient(time, intensity, palette)
            "stars" -> drawStars(time, intensity, palette, particles)
            "bubbles" -> drawBubbles(time, intensity, palette, particles)
        }
    }
}

private val auroraBlobs = listOf(
    AuroraBlob(.2f, .18f, .62f, .07f), AuroraBlob(.85f, .35f, .55f, .09f),
    AuroraBlob(.45f, .88f, .7f, .06f), AuroraBlob(.9f, .95f, .45f, .1f),
)

private data class AuroraBlob(val x: Float, val y: Float, val radius: Float, val speed: Float)

private class WallpaperPalette(accent: Color, val dark: Boolean) {
    private val high = maxOf(accent.red, accent.green, accent.blue)
    private val low = minOf(accent.red, accent.green, accent.blue)
    private val difference = high - low
    private val lightness = (high + low) / 2f
    val hue = when {
        difference == 0f -> 0f
        high == accent.red -> ((accent.green - accent.blue) / difference).mod(6f) * 60f
        high == accent.green -> ((accent.blue - accent.red) / difference + 2f) * 60f
        else -> ((accent.red - accent.green) / difference + 4f) * 60f
    }
    val saturation = if (difference == 0f) .65f else
        (difference / (1f - abs(2f * lightness - 1f))).coerceIn(.65f, .95f)
    private val baseLightness = if (dark) .55f else .56f
    val colors = listOf(tint(0f, baseLightness), tint(40f, baseLightness), tint(320f, baseLightness + .04f))

    fun tint(shift: Float, lightness: Float, alpha: Float = 1f) =
        Color.hsl((hue + shift).mod(360f), saturation, lightness, alpha)
}

private class WallpaperParticle(bubble: Boolean) {
    val x = Random.nextFloat()
    val y = Random.nextFloat()
    val radius = if (bubble) 8f + Random.nextFloat() * 46f else .5f + Random.nextFloat() * 1.6f
    val speed = if (bubble) 6f + Random.nextFloat() * 18f else .6f + Random.nextFloat() * 1.8f
    val phase = Random.nextFloat() * (2 * PI).toFloat()
    val drift = 2f + Random.nextFloat() * 10f
}

private fun DrawScope.drawWaves(time: Float, intensity: Float, colors: List<Color>) {
    val points = ceil(size.width / density / 16f).toInt().coerceIn(16, 64)
    for (wave in 0..3) {
        val path = Path().apply { moveTo(0f, size.height) }
        val base = size.height * (.62f + wave * .1f)
        val amplitude = (14 + wave * 9) * density
        val frequency = (.004f - wave * .0004f) / density
        val phase = time * (.5f + wave * .18f) + wave
        for (index in 0..points) {
            val x = size.width * index / points
            val frequencyX = x * frequency
            val y = base + sin(frequencyX + phase) * amplitude + sin(frequencyX * 2.1f - time * .4f) * amplitude * .4f
            path.lineTo(x, y)
        }
        path.lineTo(size.width, size.height)
        path.close()
        drawPath(path, colors[wave % colors.size].copy(alpha = (.12f + .3f * intensity) * (1f - wave * .16f)))
    }
}

private fun DrawScope.drawAurora(time: Float, intensity: Float, colors: List<Color>, dark: Boolean) {
    for ((index, blob) in auroraBlobs.withIndex()) {
        val x = (blob.x + sin(time * blob.speed + index * 1.7f) * .16f) * size.width
        val y = (blob.y + cos(time * blob.speed * 1.2f + index) * .13f) * size.height
        val radius = blob.radius * size.maxDimension * (.85f + .15f * sin(time * .2f + index))
        val tint = colors[index % colors.size]
        val center = Offset(x, y)
        drawRect(Brush.radialGradient(listOf(tint.copy(alpha = .2f + .48f * intensity), tint.copy(alpha = 0f)),
            center, radius), blendMode = if (dark) BlendMode.Plus else BlendMode.SrcOver)
    }
}

private fun DrawScope.drawGradient(time: Float, intensity: Float, palette: WallpaperPalette) {
    val shift = sin(time * .08f) * 40f
    val alpha = .16f + .5f * intensity
    val dark = palette.dark
    drawRect(Brush.linearGradient(
        0f to palette.tint(shift, if (dark) .4f else .58f, alpha),
        .5f to palette.tint(shift + 50f, if (dark) .35f else .64f, alpha * .8f),
        1f to palette.tint(shift - 50f, if (dark) .3f else .56f, alpha),
        start = Offset(size.width * (.5f + .5f * sin(time * .05f)), 0f),
        end = Offset(size.width * (.5f - .5f * cos(time * .06f)), size.height),
    ))
}

private fun DrawScope.drawStars(time: Float, intensity: Float, palette: WallpaperPalette, particles: List<WallpaperParticle>) {
    val count = (size.width * size.height / (density * density * 5200f) * (.4f + intensity))
        .roundToInt().coerceIn(1, particles.size)
    for (index in 0 until count) {
        val particle = particles[index]
        val y = (particle.y * size.height + time * particle.drift * density).mod(size.height)
        val level = (31f * (.5f + .5f * sin(time * particle.speed + particle.phase))).roundToInt()
        val tint = if (particle.radius > 1.5f) palette.colors[1] else if (palette.dark) Color.White else palette.colors[0]
        drawCircle(tint.copy(alpha = (.35f + .65f * level / 31f) * (.4f + .6f * intensity)),
            particle.radius * density, Offset(particle.x * size.width, y))
    }
}

private fun DrawScope.drawBubbles(time: Float, intensity: Float, palette: WallpaperPalette, particles: List<WallpaperParticle>) {
    val count = (size.width * size.height / (density * density * 26000f) * (.5f + intensity))
        .roundToInt().coerceIn(1, particles.size)
    for (index in 0 until count) {
        val particle = particles[index]
        val radius = particle.radius * density
        val y = (particle.y * size.height - (time - 3f) * particle.speed * density + radius)
            .mod(size.height + radius * 2f) - radius
        val drift = 8f * (cos(particle.phase) - cos(time * .5f + particle.phase)) * density
        val center = Offset(particle.x * size.width + drift, y)
        val tint = palette.colors[index % palette.colors.size]
        val alpha = .14f + .4f * intensity
        drawCircle(Brush.radialGradient(listOf(tint.copy(alpha = alpha * .6f), tint.copy(alpha = alpha * 1.4f)),
            center - Offset(radius * .3f, radius * .3f), radius), radius, center)
        drawCircle((if (palette.dark) Color.White else tint).copy(alpha = .24f * intensity + .07f),
            radius, center, style = Stroke(width = density))
    }
}
