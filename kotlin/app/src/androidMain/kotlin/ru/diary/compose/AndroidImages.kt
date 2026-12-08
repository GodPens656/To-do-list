package ru.diary.compose

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntSize

internal actual fun decodePreviewImage(data: ByteArray, bounds: IntSize): ImageBitmap {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(data, 0, data.size, options)
    val width = options.outWidth
    val height = options.outHeight
    require(width > 0 && height > 0) { "Не удалось открыть изображение" }
    val target = previewImageSize(width, height, bounds)
    val sample = maxOf(width, height) / maxOf(target.width, target.height)
    options.inSampleSize = Integer.highestOneBit(sample)
    options.inJustDecodeBounds = false
    val bitmap = requireNotNull(BitmapFactory.decodeByteArray(data, 0, data.size, options)) {
        "Не удалось открыть изображение"
    }
    return bitmap.asImageBitmap().resizePreview(target)
}
