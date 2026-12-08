package ru.diary.compose

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import org.jetbrains.compose.resources.decodeToImageBitmap
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

internal enum class AttachmentAction { SAVE, OPEN, COPY }

internal data class AttachmentLink(val name: String, val isImage: Boolean, val fields: List<Pair<String, Any?>>)

internal fun Attachment.link(section: String, entry: Entry) = AttachmentLink(name, isImage, listOf(
    "section" to section, "group" to entry.group, "id" to entry.id, "attachment" to id))

internal suspend fun DiaryPlatform.localAttachment(file: LocalFile): AttachmentLink {
    val info = call("file", "operation" to "inspect_local", "path" to file.path, "name" to file.name).jsonObject
    return AttachmentLink(file.name, info.flag("is_image"), listOf("source" to file.path, "name" to file.name))
}

internal suspend fun DiaryPlatform.attachmentFile(
    attachment: AttachmentLink, operation: String = "attachment", edit: JsonObject? = null,
): LocalFile {
    val file = temporaryFile(if (operation == "clipboard_image") "clipboard.png" else attachment.name)
    val result = call("file", "operation" to operation, "path" to file.path, "edit" to edit,
        *attachment.fields.toTypedArray()).jsonObject
    return file.copy(name = result.value("name", attachment.name))
}

internal data class AttachmentPreview(val attachment: AttachmentLink, val file: LocalFile)

@Composable
internal fun AttachmentRow(
    controller: DiaryController, attachment: AttachmentLink, edit: JsonObject? = null,
    displayName: String = attachment.name, openEditor: (() -> Unit)? = null, remove: (() -> Unit)? = null,
) {
    val colors = LocalDiaryColors.current
    val openImage = openEditor ?: { controller.previewAttachment(attachment) }
    val name: @Composable (Modifier) -> Unit = { modifier ->
        Text(displayName, modifier.clickable {
            if (attachment.isImage) openImage() else controller.useAttachment(attachment, AttachmentAction.SAVE, edit)
        }, style = MaterialTheme.typography.bodySmall)
    }
    val actions: @Composable () -> Unit = {
        Row(horizontalArrangement = Arrangement.spacedBy(if (!colors.mobile && colors.glass != "none") 8.dp else 0.dp)) {
            if (attachment.isImage) AttachmentIcon(
                if (openEditor == null) DiarySymbol.VISIBILITY else DiarySymbol.EDIT,
                if (openEditor == null) "Показать изображение" else "Редактировать изображение", openImage)
            AttachmentIcon(DiarySymbol.DOWNLOAD, "Скачать файл") { controller.useAttachment(attachment, AttachmentAction.SAVE, edit) }
            if (!attachment.isImage) AttachmentIcon(DiarySymbol.OPEN_IN_NEW, "Открыть в другом приложении") {
                controller.useAttachment(attachment, AttachmentAction.OPEN, edit)
            }
            if (attachment.isImage || !colors.mobile) AttachmentIcon(DiarySymbol.CONTENT_COPY, "Скопировать файл в буфер обмена") {
                controller.useAttachment(attachment, AttachmentAction.COPY, edit)
            }
            if (remove != null) AttachmentIcon(DiarySymbol.CLOSE, "Убрать вложение", remove)
        }
    }
    if (colors.mobile) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        name(Modifier.weight(1f, fill = false))
        actions()
    } else Column {
        name(Modifier)
        actions()
    }
}

@Composable
private fun AttachmentIcon(symbol: DiarySymbol, label: String, click: () -> Unit) {
    SymbolButton(symbol, label, size = 38.dp, iconSize = 21.dp, radius = 19.dp, fill = Color.Transparent, click = click)
}

@Composable
private fun PhotoDialog(title: String, width: androidx.compose.ui.unit.Dp, dismiss: () -> Unit,
                        modal: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val colors = LocalDiaryColors.current
    Dialog(dismiss, properties = DialogProperties(dismissOnClickOutside = !modal, usePlatformDefaultWidth = false)) {
        Column(Modifier.padding(16.dp).width(width).clip(DiaryDialogShape).background(colors.dialog)
            .border(1.dp, colors.softBorder, DiaryDialogShape).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

@Composable
internal fun ImagePreviewDialog(controller: DiaryController, preview: AttachmentPreview) {
    val colors = LocalDiaryColors.current
    val close = { controller.image = null }
    var turns by remember(preview) { mutableIntStateOf(0) }
    var view by remember(preview) { mutableStateOf(ImageViewport()) }
    var viewportSize by remember(preview) { mutableStateOf(IntSize.Zero) }
    val decodeBounds = if (turns % 2 == 0) viewportSize else IntSize(viewportSize.height, viewportSize.width)
    val image by loadImage(controller.platform, preview.file, decodeBounds)
    var copied by remember(preview) { mutableStateOf(false) }
    fun zoomBy(multiplier: Float, focus: Offset = Offset(viewportSize.width / 2f, viewportSize.height / 2f), pan: Offset = Offset.Zero) {
        val center = Offset(viewportSize.width / 2f, viewportSize.height / 2f)
        val next = view.zoomAt(multiplier, focus - center, pan, .25f)
        val x = viewportSize.width * (1f + next.zoom) / 2f
        val y = viewportSize.height * (1f + next.zoom) / 2f
        view = next.copy(pan = Offset(next.pan.x.coerceIn(-x, x), next.pan.y.coerceIn(-y, y)))
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = (maxWidth - 80.dp).coerceIn(120.dp, 900.dp)
        val height = (maxHeight - if (colors.mobile) 380.dp else 220.dp).coerceIn(120.dp, 650.dp)
        PhotoDialog(preview.file.name, width + 32.dp, close) {
            val bitmap = image?.getOrNull()
            Box(Modifier.fillMaxWidth().height(height).clipToBounds().onSizeChanged { viewportSize = it }
                .pointerInput(preview) { detectTransformGestures { focus, pan, zoom, _ -> zoomBy(zoom, focus, pan) } }
                .wheelZoom(preview) { focus, zoom -> zoomBy(zoom, focus) }, contentAlignment = Alignment.Center) {
                if (bitmap != null) Canvas(Modifier.fillMaxSize()) {
                    drawPhoto(bitmap, turns, view.imageBounds(bitmap, turns, size))
                }
                else if (image?.isFailure == true) Text("Не удалось открыть изображение", color = colors.danger)
            }
            if (copied) Text("Файл скопирован в буфер обмена", style = MaterialTheme.typography.bodySmall)
            val zoomControls: @Composable () -> Unit = {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    AttachmentIcon(DiarySymbol.ZOOM_OUT, "Уменьшить") { zoomBy(1 / 1.25f) }
                    TextButton(onClick = { view = ImageViewport() }) { Text("Сбросить положение", color = colors.text) }
                    AttachmentIcon(DiarySymbol.ZOOM_IN, "Увеличить") { zoomBy(1.25f) }
                }
                Text(if (colors.mobile) "Масштаб — двумя пальцами. Фото можно перетаскивать."
                    else "Масштаб — колёсиком мыши. Фото можно перетаскивать.",
                    Modifier.fillMaxWidth(), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
            }
            val rotate: @Composable () -> Unit = { PhotoAction("Повернуть на 90°", DiarySymbol.ROTATE_RIGHT) { turns = (turns + 1) % 4 } }
            val copy: @Composable () -> Unit = { PhotoAction("В буфер обмена", DiarySymbol.CONTENT_COPY) {
                controller.useAttachment(preview.attachment, AttachmentAction.COPY) { copied = true }
            } }
            val download: @Composable () -> Unit = { PhotoAction("Скачать") {
                controller.useAttachment(preview.attachment, AttachmentAction.SAVE)
            } }
            if (!colors.mobile && width >= 492.dp) {
                zoomControls()
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                    rotate()
                    copy()
                    download()
                    PhotoAction("Закрыть", click = close)
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { rotate(); download() }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { copy(); PhotoAction("Закрыть", click = close) }
                zoomControls()
            }
        }
    }
}

@Composable
private fun PhotoAction(label: String, icon: DiarySymbol? = null, enabled: Boolean = true, click: () -> Unit) {
    TextButton(onClick = click, enabled = enabled, contentPadding = PaddingValues(horizontal = 8.dp)) {
        val colors = LocalDiaryColors.current
        val tint = if (enabled) colors.text else colors.muted.copy(alpha = .55f)
        if (icon != null) {
            MaterialGlyph(icon, 18.dp, tint)
            Spacer(Modifier.width(6.dp))
        }
        Text(label, color = tint, style = MaterialTheme.typography.bodySmall)
    }
}

private val fullCrop = Rect(0f, 0f, 1f, 1f)

internal data class PhotoEdit(val turns: Int = 0, val crop: Rect = fullCrop) {
    fun rotate(clockwise: Boolean): PhotoEdit {
        val (left, top, right, bottom) = crop
        return if (clockwise) PhotoEdit((turns + 1) % 4, Rect(1f - bottom, left, 1f - top, right))
        else PhotoEdit((turns + 3) % 4, Rect(top, 1f - right, bottom, 1f - left))
    }

    fun json(): JsonObject? = if (this == PhotoEdit()) null else jsonObject("turns" to turns,
        "crop" to if (crop == fullCrop) null else listOf(crop.left, crop.top, crop.right, crop.bottom))
}

@Composable
internal fun ImageCropDialog(platform: DiaryPlatform, file: LocalFile, prior: PhotoEdit, dismiss: () -> Unit,
                            applyEdit: suspend (PhotoEdit) -> Unit) {
    val colors = LocalDiaryColors.current
    val image by loadImage(platform, file)
    val scope = rememberCoroutineScope()
    var edit by remember(file) { mutableStateOf(prior) }
    var resetView by remember(file) { mutableIntStateOf(0) }
    var busy by remember(file) { mutableStateOf(false) }
    var error by remember(file) { mutableStateOf("") }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = (maxWidth - 64.dp).coerceIn(120.dp, 840.dp)
        val height = (maxHeight - 300.dp).coerceIn(60.dp, 560.dp)
        PhotoDialog("Редактирование изображения", width + 32.dp, { if (!busy) dismiss() }, modal = true) {
            Text(if (colors.mobile) "Потяните за угол или сторону рамки."
                else "Потяните за угол или сторону рамки. Колесо мыши меняет масштаб.", style = MaterialTheme.typography.bodySmall)
            val bitmap = image?.getOrNull()
            if (bitmap == null) Box(Modifier.fillMaxWidth().height(height).background(Color.Black), contentAlignment = Alignment.Center) {
                if (image?.isFailure == true) Text("Не удалось открыть изображение", color = Color.White)
            } else key(resetView) {
                CropPhotoCanvas(bitmap, edit, Modifier.fillMaxWidth().height(height), enabled = !busy) { crop ->
                    edit = edit.copy(crop = crop)
                    error = ""
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                fun turn(clockwise: Boolean) {
                    edit = edit.rotate(clockwise)
                    error = ""
                }
                SymbolButton(DiarySymbol.ROTATE_LEFT, "Повернуть влево на 90°", enabled = !busy && bitmap != null,
                    fill = Color.Transparent) { turn(false) }
                SymbolButton(DiarySymbol.ROTATE_RIGHT, "Повернуть вправо на 90°", enabled = !busy && bitmap != null,
                    fill = Color.Transparent) { turn(true) }
                PhotoAction("Сбросить", enabled = !busy) {
                    edit = PhotoEdit()
                    resetView++
                    error = ""
                }
            }
            if (error.isNotEmpty()) Text(error, style = MaterialTheme.typography.bodySmall, color = colors.danger)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                PhotoAction("Отмена", enabled = !busy, click = dismiss)
                PhotoAction("Применить", enabled = !busy && bitmap != null && edit != prior) {
                    scope.launch {
                        busy = true
                        try {
                            applyEdit(edit)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            error = failure.message ?: "Не удалось изменить изображение."
                        } finally {
                            busy = false
                        }
                    }
                }
            }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun CropPhotoCanvas(bitmap: ImageBitmap, edit: PhotoEdit, modifier: Modifier, enabled: Boolean, changeCrop: (Rect) -> Unit) {
    val turns = edit.turns
    val crop by rememberUpdatedState(edit.crop)
    val onCrop by rememberUpdatedState(changeCrop)
    var view by remember(bitmap, turns) { mutableStateOf(ImageViewport()) }
    val gestures = if (!enabled) Modifier else Modifier.pointerHoverIcon(PointerIcon.Crosshair)
        .pointerInput(bitmap, turns) {
            var drag: CropDrag? = null
            var origin = Offset.Zero
            detectDragGestures(
                orientationLock = null,
                onDragStart = { down, _, _ ->
                    origin = down.position
                    val area = Size(size.width.toFloat(), size.height.toFloat())
                    val bounds = view.imageBounds(bitmap, turns, area, clamp = true)
                    drag = CropDrag.start(origin, crop, bounds, view.copy(pan = bounds.center - area.center), 16.dp.toPx())
                },
                onDrag = { change, _ ->
                    change.consume()
                    val delta = change.position - origin
                    drag?.let { active ->
                        if (active.hasEdge) onCrop(active.move(delta, 20.dp.toPx()))
                        else view = active.view.copy(pan = active.view.pan + delta)
                    }
                },
            )
        }.wheelZoom(turns) { focus, zoom ->
            val area = Size(size.width.toFloat(), size.height.toFloat())
            val bounds = view.imageBounds(bitmap, turns, area, clamp = true)
            val visibleView = view.copy(pan = bounds.center - area.center)
            view = visibleView.zoomAt(zoom, focus - area.center, Offset.Zero, 1f)
            view = view.copy(pan = view.imageBounds(bitmap, turns, area, clamp = true).center - area.center)
        }
    Canvas(modifier.clipToBounds().background(Color.Black).then(gestures)) {
        val bounds = view.imageBounds(bitmap, turns, size, clamp = true)
        drawPhoto(bitmap, turns, bounds)
        drawCrop(crop.inside(bounds), bounds)
    }
}

private val attachmentDecoders = Dispatchers.Default.limitedParallelism(2)

@Composable
private fun loadImage(platform: DiaryPlatform, file: LocalFile, bounds: IntSize? = null): State<Result<ImageBitmap>?> =
    key(platform, file) {
        produceState<Result<ImageBitmap>?>(null, bounds) {
            if (bounds != null && (bounds.width <= 0 || bounds.height <= 0)) return@produceState
            value = try {
                val data = platform.readFile(file)
                val bitmap = withContext(attachmentDecoders) {
                    if (bounds == null) data.decodeToImageBitmap() else decodePreviewImage(data, bounds)
                }
                Result.success(bitmap)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Result.failure(failure)
            }
        }
    }

private fun Modifier.wheelZoom(key: Any, zoom: androidx.compose.ui.input.pointer.AwaitPointerEventScope.(Offset, Float) -> Unit) =
    pointerInput(key) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent()
                if (event.type != PointerEventType.Scroll) continue
                val change = event.changes.firstOrNull() ?: continue
                if (change.scrollDelta.y == 0f) continue
                zoom(change.position, 1.2f.pow((-change.scrollDelta.y).coerceIn(-4f, 4f)))
                change.consume()
            }
        }
    }

private data class ImageViewport(val zoom: Float = 1f, val pan: Offset = Offset.Zero) {
    fun zoomAt(multiplier: Float, focus: Offset, drag: Offset, minimum: Float): ImageViewport {
        val target = (zoom * multiplier).coerceIn(minimum, 8f)
        return ImageViewport(target, focus + (pan - focus) * (target / zoom) + drag)
    }

    fun imageBounds(bitmap: ImageBitmap, turns: Int, viewport: Size, clamp: Boolean = false): Rect {
        val rotated = turns % 2 != 0
        val width = if (rotated) bitmap.height else bitmap.width
        val height = if (rotated) bitmap.width else bitmap.height
        val fit = minOf(viewport.width / width, viewport.height / height) * zoom
        val fitted = Size(width * fit, height * fit)
        val maxX = ((fitted.width - viewport.width) / 2f).coerceAtLeast(0f)
        val maxY = ((fitted.height - viewport.height) / 2f).coerceAtLeast(0f)
        val offset = if (clamp) Offset(pan.x.coerceIn(-maxX, maxX), pan.y.coerceIn(-maxY, maxY)) else pan
        return Rect(viewport.center + offset - Offset(fitted.width / 2, fitted.height / 2), fitted)
    }
}

private fun Rect.inside(bounds: Rect) = Rect(bounds.left + left * bounds.width, bounds.top + top * bounds.height,
    bounds.left + right * bounds.width, bounds.top + bottom * bounds.height)

private data class CropDrag(
    val crop: Rect, val bounds: Rect, val view: ImageViewport, val horizontal: Int, val vertical: Int,
) {
    val hasEdge get() = horizontal != 0 || vertical != 0

    fun move(delta: Offset, minimum: Float): Rect {
        val dx = delta.x / bounds.width
        val dy = delta.y / bounds.height
        val minWidth = minOf(crop.width, minimum / bounds.width)
        val minHeight = minOf(crop.height, minimum / bounds.height)
        return Rect(
            if (horizontal < 0) (crop.left + dx).coerceIn(0f, crop.right - minWidth) else crop.left,
            if (vertical < 0) (crop.top + dy).coerceIn(0f, crop.bottom - minHeight) else crop.top,
            if (horizontal > 0) (crop.right + dx).coerceIn(crop.left + minWidth, 1f) else crop.right,
            if (vertical > 0) (crop.bottom + dy).coerceIn(crop.top + minHeight, 1f) else crop.bottom,
        )
    }

    companion object {
        fun start(position: Offset, crop: Rect, bounds: Rect, view: ImageViewport, hitSlop: Float): CropDrag {
            val frame = crop.inside(bounds)
            fun edge(value: Float, start: Float, end: Float, across: Float, low: Float, high: Float): Int {
                if (across !in (low - hitSlop)..(high + hitSlop)) return 0
                val slop = if (value in start..end) minOf(hitSlop, (end - start) / 3) else hitSlop
                val fromStart = abs(value - start)
                val fromEnd = abs(value - end)
                if (minOf(fromStart, fromEnd) > slop) return 0
                return if (fromStart <= fromEnd) -1 else 1
            }
            return CropDrag(crop, bounds, view,
                edge(position.x, frame.left, frame.right, position.y, frame.top, frame.bottom),
                edge(position.y, frame.top, frame.bottom, position.x, frame.left, frame.right))
        }
    }
}

private fun DrawScope.drawPhoto(bitmap: ImageBitmap, turns: Int, bounds: Rect) {
    val rotated = turns % 2 != 0
    val width = (if (rotated) bounds.height else bounds.width).roundToInt().coerceAtLeast(1)
    val height = (if (rotated) bounds.width else bounds.height).roundToInt().coerceAtLeast(1)
    withTransform({
        translate(bounds.center.x, bounds.center.y)
        rotate(turns * 90f, Offset.Zero)
    }) {
        drawImage(bitmap, dstOffset = IntOffset(-width / 2, -height / 2), dstSize = IntSize(width, height))
    }
}

private fun DrawScope.drawCrop(frame: Rect, image: Rect) {
    val shade = Color.Black.copy(alpha = .55f)
    fun mask(left: Float, top: Float, right: Float, bottom: Float) {
        drawRect(shade, Offset(left, top), Size(right - left, bottom - top))
    }
    mask(image.left, image.top, image.right, frame.top)
    mask(image.left, frame.bottom, image.right, image.bottom)
    mask(image.left, frame.top, frame.left, frame.bottom)
    mask(frame.right, frame.top, image.right, frame.bottom)
    drawRect(Color.White.copy(alpha = .7f), frame.topLeft, frame.size, style = Stroke(1.dp.toPx()))
    val width = minOf(20.dp.toPx(), frame.width / 3)
    val height = minOf(20.dp.toPx(), frame.height / 3)
    val line = minOf(3.dp.toPx(), frame.width / 2, frame.height / 2)
    for (x in listOf(frame.left, frame.right - width)) {
        for (y in listOf(frame.top, frame.bottom - height)) {
            drawRect(Color.White, Offset(x, if (y == frame.top) y else frame.bottom - line), Size(width, line))
            drawRect(Color.White, Offset(if (x == frame.left) x else frame.right - line, y), Size(line, height))
        }
    }
    for (y in listOf(frame.top, frame.bottom - line)) drawRect(Color.White, Offset(frame.center.x - width / 2, y), Size(width, line))
    for (x in listOf(frame.left, frame.right - line)) drawRect(Color.White, Offset(x, frame.center.y - height / 2), Size(line, height))
}
