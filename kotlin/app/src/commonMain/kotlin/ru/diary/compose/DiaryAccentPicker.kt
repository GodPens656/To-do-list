package ru.diary.compose

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

private val hexColor = Regex("#?[0-9a-fA-F]{6}")

@Composable
internal fun DiaryAccentPicker(initial: String, dismiss: () -> Unit, save: (String) -> Unit) {
    val initialColor = remember(initial) { parseColor(initial, Color(0xff5659f0)) }
    val initialHsv = remember(initialColor) { initialColor.hsv() }
    var hue by remember(initialColor) { mutableFloatStateOf(initialHsv.hue) }
    var saturation by remember(initialColor) { mutableFloatStateOf(initialHsv.saturation) }
    var brightness by remember(initialColor) { mutableFloatStateOf(initialHsv.brightness) }
    var hex by remember(initialColor) { mutableStateOf(initialColor.hex()) }

    fun setPoint(x: Float, y: Float, width: Int, height: Int) {
        saturation = (x / width.coerceAtLeast(1)).coerceIn(0f, 1f)
        brightness = 1f - (y / height.coerceAtLeast(1)).coerceIn(0f, 1f)
        hex = Color.hsv(hue, saturation, brightness).hex()
    }

    val color = Color.hsv(hue, saturation, brightness)
    val colors = LocalDiaryColors.current
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Свой цвет") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Canvas(Modifier.fillMaxWidth().height(170.dp).clip(RoundedCornerShape(12.dp))
                    .semantics { contentDescription = "Насыщенность и яркость" }
                    .pointerInput(initialColor) {
                        detectTapGestures { point -> setPoint(point.x, point.y, size.width, size.height) }
                    }
                    .pointerInput(initialColor) {
                        detectDragGestures(onDragStart = { point -> setPoint(point.x, point.y, size.width, size.height) }) { change, _ ->
                            change.consume()
                            setPoint(change.position.x, change.position.y, size.width, size.height)
                        }
                    }) {
                    drawRect(Brush.horizontalGradient(listOf(Color.White, Color.hsv(hue, 1f, 1f))))
                    drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
                    val cursor = Offset(saturation * size.width, (1f - brightness) * size.height)
                    drawCircle(Color.Black, radius = 7.dp.toPx(), center = cursor, style = Stroke(3.dp.toPx()))
                    drawCircle(Color.White, radius = 7.dp.toPx(), center = cursor, style = Stroke(1.5.dp.toPx()))
                }
                Text("Оттенок", style = MaterialTheme.typography.bodySmall)
                Slider(hue, { angle ->
                    hue = angle
                    hex = Color.hsv(hue, saturation, brightness).hex()
                }, valueRange = 0f..360f)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)).background(color))
                    DiaryField(hex, { input ->
                        hex = input.take(7)
                        if (hexColor.matches(hex)) {
                            val parsed = parseColor(hex, color).hsv()
                            hue = parsed.hue
                            saturation = parsed.saturation
                            brightness = parsed.brightness
                        }
                    }, "#RRGGBB", Modifier.weight(1f))
                }
                if (!hexColor.matches(hex)) Text("Укажите цвет в формате #RRGGBB.", color = colors.danger)
            }
        },
        confirmButton = {
            DiaryAction("Применить", primary = true, enabled = hexColor.matches(hex)) {
                save(color.hex())
                dismiss()
            }
        },
        dismissButton = { DiaryAction("Отмена", onClick = dismiss) },
    )
}

private data class Hsv(val hue: Float, val saturation: Float, val brightness: Float)

private fun Color.hsv(): Hsv {
    val light = maxOf(red, green, blue)
    val range = light - minOf(red, green, blue)
    if (range == 0f) return Hsv(0f, 0f, light)
    val hue = when (light) {
        red -> (green - blue) / range
        green -> (blue - red) / range + 2f
        else -> (red - green) / range + 4f
    }
    return Hsv((hue * 60f).mod(360f), range / light, light)
}

private fun Color.hex(): String = "#" + (toArgb() and 0xffffff).toString(16).padStart(6, '0').uppercase()
