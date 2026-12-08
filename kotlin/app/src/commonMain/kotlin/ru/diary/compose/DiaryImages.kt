package ru.diary.compose

import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

internal expect fun decodePreviewImage(data: ByteArray, bounds: IntSize): ImageBitmap

internal fun previewImageSize(width: Int, height: Int, bounds: IntSize): IntSize {
    val scale = minOf(1.0, bounds.width.toDouble() / width, bounds.height.toDouble() / height)
    return IntSize((width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1))
}

internal fun ImageBitmap.resizePreview(target: IntSize): ImageBitmap {
    if (width == target.width && height == target.height) return this
    val output = ImageBitmap(target.width, target.height)
    Canvas(output).drawImageRect(this, srcSize = IntSize(width, height), dstSize = target,
        paint = Paint().apply { filterQuality = FilterQuality.Medium })
    return output
}
