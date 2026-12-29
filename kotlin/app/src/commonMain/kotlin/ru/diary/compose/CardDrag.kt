package ru.diary.compose

import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.launch

private class DragGate {
    var childPressed = false
}

private val LocalDragGate = staticCompositionLocalOf<DragGate?> { null }

@Composable
internal fun <T> ReorderableCardList(
    controller: DiaryController, items: List<T>, key: (T) -> String, section: String,
    modifier: Modifier, groupId: String? = null, list: LazyListState = rememberLazyListState(),
    padding: PaddingValues = PaddingValues(0.dp), active: Boolean = true, searched: Boolean = false,
    orderKey: Any = items, canMove: (T, T) -> Boolean = { _, _ -> true },
    hasDivider: (Int) -> Boolean = { false },
    spacing: Dp = 8.dp, onReorder: (suspend (List<T>) -> Unit)? = null,
    empty: @Composable () -> Unit, card: @Composable (Int, T) -> Unit,
) {
    val gate = remember { DragGate() }
    val parent = LocalDragGate.current
    val saveOrder by rememberUpdatedState(onReorder)
    val colors = LocalDiaryColors.current
    val motion = LocalDiaryMotion.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current.takeIf { colors.mobile && motion }
    val density = LocalDensity.current
    var lifted by remember(groupId, active) { mutableStateOf<CardDrag<T>?>(null) }
    var preview by remember(groupId, active, orderKey) { mutableStateOf<CardDrag<T>?>(null) }
    val visible = preview?.entries ?: items

    fun finish(save: Boolean) {
        val drag = lifted?.takeUnless { it.released } ?: return
        val ids = drag.release(save)
        if (ids == null) {
            preview = null
        } else {
            // Keep the preview in place while the backend commits, including on slow devices.
            val reorder = saveOrder
            controller.work {
                try {
                    if (reorder != null) reorder(drag.entries)
                    else controller.update("reorder", "section" to section,
                        "group" to groupId, "ids" to ids)
                } finally {
                    if (preview === drag) preview = null
                }
            }
        }
        scope.launch {
            if (motion) animate(1f, 0f, animationSpec = spring(dampingRatio = .8f, stiffness = 520f)) { value, _ ->
                drag.remaining = value
            }
            if (lifted === drag) lifted = null
        }
    }

    val current = lifted
    if (current != null && !current.released) {
        LaunchedEffect(current, density) {
            with(density) { current.autoScroll(56.dp.toPx(), 720.dp.toPx()) }
        }
    }

    // Listen on the viewport so replacing or recycling a row cannot interrupt the gesture.
    // Both nested long-press detectors see the down before either consumes movement.
    val nested = if (parent == null || !active || items.size < 2) Modifier else Modifier.pointerInput(parent) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            parent.childPressed = true
            try {
                do {
                    val event = awaitPointerEvent()
                } while (event.changes.any { it.pressed })
            } finally {
                parent.childPressed = false
            }
        }
    }
    val gestures = if (!active || items.size < 2) Modifier else Modifier.pointerInput(orderKey, groupId, motion) {
        detectDragGesturesAfterLongPress(
            onDragStart = start@{ point ->
                if (preview != null || gate.childPressed) return@start
                val layout = list.layoutInfo
                val y = point.y - layout.beforeContentPadding
                val row = layout.visibleItemsInfo.firstOrNull { y >= it.offset && y < it.offset + it.size }
                    ?: return@start
                if (items.getOrNull(row.index)?.let(key) != row.key) return@start
                val dividerHeight = 8.dp.roundToPx() * 2 + 1.dp.roundToPx()
                val dividerAt = { index: Int -> if (hasDivider(index)) dividerHeight else 0 }
                val divider = dividerAt(row.index)
                val grab = y - row.offset - divider
                if (grab < 0f) return@start
                val drag = CardDrag(list, items, key, dividerAt, canMove,
                    row.index, grab, row.size - divider, haptics)
                if (drag.start(point.y)) {
                    lifted = drag
                    preview = drag
                }
            },
            onDragEnd = { finish(true) },
            onDragCancel = { finish(false) },
        ) { change, _ ->
            val drag = lifted?.takeUnless { it.released } ?: return@detectDragGesturesAfterLongPress
            change.consume()
            drag.move(change.position.y)
        }
    }

    // Draw the lifted card above the viewport. Its lazy row may be recycled at a scroll edge.
    val layer = if (current != null) rememberGraphicsLayer() else null
    val lift by animateFloatAsState(
        if (current != null && !current.released && motion) 1f else 0f,
        if (motion) tween(150) else snap(), label = "Подъём карточки",
    )
    val overlay = if (current == null || layer == null) Modifier else Modifier.clipToBounds().drawWithContent {
        drawContent()
        layer.translationX = padding.calculateLeftPadding(layoutDirection).toPx()
        layer.translationY = current.top()
        layer.scaleX = 1f + .03f * lift
        layer.scaleY = layer.scaleX
        layer.alpha = 1f - .08f * lift
        layer.shadowElevation = 10.dp.toPx() * lift
        drawLayer(layer)
    }
    LazyColumn(modifier.then(nested).then(gestures).then(overlay), state = list, contentPadding = padding,
        verticalArrangement = Arrangement.spacedBy(spacing)) {
        itemsIndexed(visible, key = { _, entry -> key(entry) }) { index, entry ->
            val drag = current?.takeIf { it.id == key(entry) }
            val placement = if (motion && drag == null && (!searched || current != null)) Modifier.animateItem(
                fadeInSpec = null, fadeOutSpec = null, placementSpec = tween(200, easing = LinearOutSlowInEasing),
            ) else Modifier
            Column(placement) {
                if (hasDivider(index)) {
                    HorizontalDivider(Modifier.padding(vertical = 8.dp), thickness = 1.dp, color = colors.softBorder)
                }
                val capture = if (drag == null || layer == null) Modifier else Modifier.drawWithContent {
                    layer.record { this@drawWithContent.drawContent() }
                    layer.setRoundRectOutline(cornerRadius = 16.dp.toPx())
                }
                Box(capture) {
                    CompositionLocalProvider(LocalDragGate provides gate) { card(index, entry) }
                }
            }
        }
        if (items.isEmpty()) item { empty() }
    }
}

internal class CardDrag<T>(
    private val list: LazyListState,
    private val original: List<T>,
    private val key: (T) -> String,
    private val divider: (Int) -> Int,
    canMove: (T, T) -> Boolean,
    private val from: Int,
    private val grabOffset: Float,
    private val height: Int,
    private val haptics: HapticFeedback?,
) {
    private val entry = original[from]
    val id = key(entry)
    private val slots = original.indices.filter { canMove(entry, original[it]) }
    private var target = from
    private var pointerY by mutableFloatStateOf(0f)
    var entries by mutableStateOf(original)
        private set
    var released by mutableStateOf(false)
        private set
    var remaining by mutableFloatStateOf(1f)
    private var moved = false

    fun start(y: Float): Boolean {
        if (slots.size < 2) return false
        pointerY = y
        haptics?.performHapticFeedback(HapticFeedbackType.LongPress)
        return true
    }

    // The pointer stays in viewport coordinates even as the lazy list remeasures and scrolls.
    fun top(): Float {
        val held = pointerY - grabOffset
        if (!released) return held
        val layout = list.layoutInfo
        val row = layout.visibleItemsInfo.firstOrNull { it.key == id }
        val destination = when {
            row != null -> layout.beforeContentPadding + row.offset + divider(row.index)
            target < list.firstVisibleItemIndex -> -height
            else -> layout.viewportSize.height
        }
        return destination + (held - destination) * remaining
    }

    private fun place(index: Int) {
        if (index == target) return
        // Otherwise LazyColumn follows the old first key when it moves to another slot.
        val first = list.firstVisibleItemIndex
        if (first in minOf(target, index)..maxOf(target, index)) {
            list.requestScrollToItem(first, list.firstVisibleItemScrollOffset)
        }
        val start = slots.binarySearch(target)
        val end = slots.binarySearch(index)
        entries = if (index == from) original else entries.toMutableList().apply {
            if (start < end) {
                for (i in start until end) this[slots[i]] = this[slots[i + 1]]
            } else {
                for (i in start downTo end + 1) this[slots[i]] = this[slots[i - 1]]
            }
            this[index] = entry
        }
        target = index
    }

    fun move(y: Float) {
        if (released) return
        moved = true
        pointerY = y
        val layout = list.layoutInfo
        val top = y - grabOffset - layout.beforeContentPadding
        val bottom = top + height
        // Several pointer moves may arrive before the list measures the latest preview.
        val measured = layout.visibleItemsInfo.firstOrNull { it.key == id }?.index ?: target
        var next = measured
        for (row in layout.visibleItemsInfo) {
            if (row.index == measured || slots.binarySearch(row.index) < 0) continue
            val center = row.offset + (row.size + divider(row.index)) / 2f
            if (row.index > measured && bottom >= center) next = maxOf(next, row.index)
            if (row.index < measured && top <= center) next = minOf(next, row.index)
        }
        if (next != target) {
            place(next)
            haptics?.performHapticFeedback(HapticFeedbackType.SegmentTick)
        }
    }

    suspend fun autoScroll(edge: Float, speed: Float) {
        var previous = withFrameNanos { it }
        while (!released) {
            val now = withFrameNanos { it }
            val seconds = (now - previous).coerceIn(0L, 50_000_000L) / 1e9f
            previous = now
            if (!moved || released) continue
            val layout = list.layoutInfo
            val end = layout.viewportSize.height - layout.afterContentPadding
            val zone = minOf(edge, end / 3f)
            if (zone <= 0f) continue
            val proximity = when {
                pointerY < zone && target > slots.first() -> (pointerY - zone) / zone
                pointerY > end - zone && target < slots.last() -> (pointerY - end + zone) / zone
                else -> 0f
            }.coerceIn(-1f, 1f)
            if (proximity != 0f && list.scrollBy(proximity * speed * seconds) != 0f) move(pointerY)
        }
    }

    fun release(save: Boolean): List<String>? {
        released = true
        if (!save) place(from)
        return if (target == from) null else slots.map { key(entries[it]) }
    }
}
