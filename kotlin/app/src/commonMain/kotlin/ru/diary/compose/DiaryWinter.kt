package ru.diary.compose

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.datetime.LocalDate
import kotlinx.datetime.number
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

internal val LocalNewYear = staticCompositionLocalOf { false }

internal fun newYearEnabled(mode: String, date: LocalDate): Boolean = when (mode) {
    "on" -> true
    "off" -> false
    else -> date.month.number == 12 || date.month.number <= 2
}

@Composable
internal fun rememberNewYear(mode: String): Boolean {
    if (mode != "auto") return newYearEnabled(mode, today())
    val enabled by produceState(newYearEnabled(mode, today())) {
        while (true) {
            val now = localCalendarTime()
            value = newYearEnabled(mode, now.date)
            // Recheck local time after sleep or a time zone change, and at midnight.
            delay((60 - now.second) * 1000L - now.nanosecond / 1_000_000)
        }
    }
    return enabled
}

// Static winter scenery keeps the user's wallpaper and adds no animation loop.
@Composable
internal fun WinterScenery(dark: Boolean) {
    Box(Modifier.fillMaxSize().drawWithCache {
        val random = Random(31)
        val ice = if (dark) Color(0xffb5e5ff) else Color(0xff477fa6)
        val pine = if (dark) Color(0xff68c4b8) else Color(0xff257c71)
        val flakes = Path()
        val snow = Path()
        val count = (size.width * size.height / (density * density * 3600f)).toInt().coerceIn(36, 500)
        repeat(count) { i ->
            val center = Offset(size.width * random.nextFloat(), size.height * random.nextFloat())
            if (i % 7 == 0) {
                val radius = (5f + random.nextFloat() * 5f) * density
                val phase = random.nextFloat()
                repeat(6) { arm ->
                    val angle = phase + arm * PI / 3
                    val ray = Offset(cos(angle).toFloat(), sin(angle).toFloat()) * radius
                    val joint = center + ray * .56f
                    val fork = Offset(-ray.y, ray.x) * .22f
                    flakes.moveTo(center.x, center.y)
                    flakes.lineTo(center.x + ray.x, center.y + ray.y)
                    for (side in listOf(-1f, 1f)) {
                        val tip = joint + ray * .23f + fork * side
                        flakes.moveTo(joint.x, joint.y)
                        flakes.lineTo(tip.x, tip.y)
                    }
                }
            } else {
                val radius = (.7f + random.nextFloat() * 1.4f) * density
                snow.addOval(androidx.compose.ui.geometry.Rect(center, radius))
            }
        }
        val height = minOf(size.height * .25f, 160.dp.toPx())
        val frost = Brush.verticalGradient(listOf(Color.Transparent, ice.copy(alpha = .14f)),
            startY = size.height - height * 1.6f, endY = size.height)
        val trees = Path()
        for (side in listOf(-1, 1)) {
            repeat(5) { i ->
                val x = (if (side == 1) 0f else size.width) + side * height * (.08f + .2f * i)
                val h = height * (1f - .16f * i) * (.75f + random.nextFloat() * .25f)
                repeat(4) { level ->
                    val y = size.height - h + level * h * .2f
                    val w = h * (.12f + level * .05f)
                    trees.moveTo(x, y)
                    trees.lineTo(x + w, y + h * .42f)
                    trees.lineTo(x - w, y + h * .42f)
                    trees.close()
                }
            }
        }
        onDrawBehind {
            drawRect(frost)
            drawPath(trees, pine.copy(alpha = .16f))
            drawPath(snow, ice.copy(alpha = if (dark) .19f else .26f))
            drawPath(flakes, ice.copy(alpha = if (dark) .18f else .24f), style = Stroke(1.2.dp.toPx()))
        }
    })
}

@Composable
internal fun NewYearLights() {
    val dark = LocalDiaryColors.current.dark
    val bulbs = remember { listOf(Color(0xffed6464), Color(0xffefad32), Color(0xff32b693), Color(0xff5d9de7)) }
    Canvas(Modifier.fillMaxWidth().height(16.dp)) {
        val wire = if (dark) Color(0xff90b8af) else Color(0xff36665d)
        val spans = (size.width / 168.dp.toPx()).roundToInt().coerceAtLeast(1)
        val width = size.width / spans
        val top = 1.dp.toPx()
        val sag = 6.dp.toPx()
        val path = Path().apply {
            moveTo(0f, top)
            repeat(spans) { quadraticTo((it + .5f) * width, top + sag * 2, (it + 1) * width, top) }
        }
        drawPath(path, wire.copy(alpha = .66f), style = Stroke(1.dp.toPx()))
        repeat(spans * 5) { i ->
            val t = (i % 5 + .5f) / 5
            val socket = Offset((i + .5f) * width / 5, top + 4 * sag * t * (1 - t))
            val center = socket + Offset(0f, 4.dp.toPx())
            val color = bulbs[i % bulbs.size]
            drawLine(wire, socket, center, 2.dp.toPx())
            drawCircle(color.copy(alpha = .16f), 5.dp.toPx(), center)
            drawCircle(color, 3.dp.toPx(), center)
            drawCircle(Color.White.copy(alpha = .78f), .9.dp.toPx(), center - Offset(.7.dp.toPx(), .7.dp.toPx()))
        }
    }
}
