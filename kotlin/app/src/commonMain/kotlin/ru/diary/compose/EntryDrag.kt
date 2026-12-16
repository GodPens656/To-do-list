package ru.diary.compose

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType

internal fun List<Entry>.hasDateDivider(index: Int, split: Boolean) =
    split && index in 1 until size && this[index - 1].created != this[index].created

internal class EntryDrag(
    private val list: LazyListState,
    private val data: HomeEntries,
    private val split: Boolean,
    private val dividerHeight: Int,
    private val from: Int,
    private val grabOffset: Float,
    private val height: Int,
    private val haptics: HapticFeedback?,
) {
    private val entry = data.visible[from]
    val id = entry.id
    // Keep hidden entries and entries in other sort/date groups out of the save request.
    private val slots = data.visible.indices.filter { index ->
        val other = data.visible[index]
        data.order.compare(other, entry) == 0 && (!split || other.created == entry.created)
    }
    private var target = from
    private var pointerY by mutableFloatStateOf(0f)
    var entries by mutableStateOf(data.visible)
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

    private fun divider(index: Int) = if (entries.hasDateDivider(index, split)) dividerHeight else 0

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
        entries = if (index == from) data.visible else entries.toMutableList().apply {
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
        return if (target == from) null else slots.map { entries[it].id }
    }
}
