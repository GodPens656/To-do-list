package ru.diary.compose

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.IntSize
import org.jetbrains.compose.resources.decodeToImageBitmap
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream

internal actual fun decodePreviewImage(data: ByteArray, bounds: IntSize): ImageBitmap {
    MemoryCacheImageInputStream(ByteArrayInputStream(data)).use { input ->
        val readers = ImageIO.getImageReaders(input)
        if (readers.hasNext()) {
            val reader = readers.next()
            try {
                reader.input = input
                val width = reader.getWidth(0)
                val height = reader.getHeight(0)
                val target = previewImageSize(width, height, bounds)
                val sample = maxOf(width, height) / maxOf(target.width, target.height)
                val params = reader.defaultReadParam.apply { setSourceSubsampling(sample, sample, 0, 0) }
                return reader.read(0, params).toComposeImageBitmap().resizePreview(target)
            } finally {
                reader.dispose()
            }
        }
    }
    val bitmap = data.decodeToImageBitmap()
    return bitmap.resizePreview(previewImageSize(bitmap.width, bitmap.height, bounds))
}
