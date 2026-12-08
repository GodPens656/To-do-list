package ru.diary.compose

import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

@Composable
internal fun HomeGroupPager(
    groups: List<Group>, selected: String, select: (String) -> Unit,
    pageModifier: Modifier = Modifier,
    header: @Composable () -> Unit = {},
    overlay: @Composable BoxScope.() -> Unit = {},
    content: @Composable (Group) -> Unit,
) {
    val motion = LocalDiaryMotion.current
    val mobile = LocalDiaryColors.current.mobile
    val selectedPage = groups.indexOfFirst { it.id == selected }.coerceAtLeast(0)
    val groupIds = remember(groups) { groups.map(Group::id) }
    val pager = rememberPagerState(initialPage = selectedPage) { groups.size }
    val density = LocalDensity.current
    val threshold = with(density) { (if (mobile) 48.dp else 28.dp).toPx() }
    val flickDistance = with(density) { 12.dp.toPx() }
    val flickVelocity = with(density) { 420.dp.toPx() }
    val animation = tween<Float>(240, easing = LinearOutSlowInEasing)
    val scope = rememberCoroutineScope()
    val latestPage by rememberUpdatedState(selectedPage)
    val selectGroup by rememberUpdatedState(select)
    var dragPage by remember { mutableIntStateOf(selectedPage) }
    var traveled by remember { mutableFloatStateOf(0f) }
    var pageOffset by remember { mutableFloatStateOf(0f) }
    var wheelSettle by remember { mutableStateOf<Job?>(null) }

    LaunchedEffect(selectedPage, groupIds, motion) {
        wheelSettle?.cancel()
        if (motion) pager.animateScrollToPage(selectedPage, animationSpec = animation)
        else pager.scrollToPage(selectedPage)
    }

    suspend fun startDrag() {
        pager.stopScroll()
        dragPage = latestPage
        traveled = 0f
        pageOffset = (pager.currentPage - dragPage + pager.currentPageOffsetFraction) * pager.layoutInfo.pageSize
    }

    fun moveDrag(delta: Float) {
        val pageWidth = pager.layoutInfo.pageSize.toFloat()
        val min = if (dragPage > 0) -pageWidth else 0f
        val max = if (dragPage < groups.lastIndex) pageWidth else 0f
        traveled = (traveled + delta).coerceIn(-pageWidth, pageWidth)
        val nextOffset = (pageOffset + delta).coerceIn(min, max)
        if (motion) pageOffset += pager.dispatchRawDelta(nextOffset - pageOffset)
    }

    suspend fun finishDrag(velocity: Float = 0f) {
        val flick = !mobile && abs(traveled) >= flickDistance && abs(velocity) >= flickVelocity && traveled * velocity > 0f
        val step = if (abs(traveled) >= threshold || flick) if (traveled > 0f) 1 else -1 else 0
        val destination = (dragPage + step).coerceIn(groups.indices)
        if (destination != latestPage) selectGroup(groups[destination].id)
        else if (motion) pager.animateScrollToPage(destination, animationSpec = animation)
    }

    val drag = rememberDraggableState { moveDrag(-it) }
    val wheel = if (groups.size < 2) Modifier else Modifier.pointerInput(groupIds, motion, mobile) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull() ?: continue
                val scroll = change.scrollDelta
                if (event.type != PointerEventType.Scroll || change.isConsumed || abs(scroll.x) <= abs(scroll.y)) continue
                change.consume()
                val starting = wheelSettle?.isActive != true
                wheelSettle?.cancel()
                wheelSettle = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    if (starting) startDrag()
                    moveDrag(scroll.x * 32.dp.toPx())
                    delay(140)
                    if (dragPage == latestPage) finishDrag()
                }
            }
        }
    }
    Column(Modifier.fillMaxSize().then(wheel).draggable(drag, Orientation.Horizontal,
        enabled = groups.size > 1,
        onDragStarted = {
            wheelSettle?.cancel()
            startDrag()
        },
        onDragStopped = { finishDrag(-it) })) {
        header()
        Box(Modifier.weight(1f).fillMaxWidth()) {
            HorizontalPager(state = pager, userScrollEnabled = false, key = { groups[it].id },
                modifier = Modifier.fillMaxSize().clipToBounds().then(pageModifier)) { page -> content(groups[page]) }
            overlay()
        }
    }
}

internal data class HomeEntries(
    val entries: List<Entry>, val visible: List<Entry>, val order: Comparator<Entry>, val filtered: Boolean,
)

@Composable
internal fun rememberHomeEntries(state: DiaryState, group: Group, filter: TaskFilter, search: String): HomeEntries {
    val isNotes = group.type == "notes"
    val entries = remember(state.tasks, state.notes, group.id, isNotes) {
        if (isNotes) state.notes[group.id].orEmpty()
        else state.tasks.filter { group.id == ALL_TASKS || it.group == group.id }
    }
    val order = remember(filter) { taskComparator(filter) }
    val filtered = filter != TaskFilter("disabled", "disabled")
    return remember(entries, search, isNotes, order, group.splitByDates) {
        val matched = if (search.isBlank()) entries else entries.filter { it.title.contains(search, ignoreCase = true) }
        val visible = when {
            isNotes -> matched
            filtered -> matched.sortedWith(order)
            group.splitByDates -> matched.groupBy { it.created }.toSortedDateGroups().flatten()
            else -> matched
        }
        HomeEntries(entries, visible, order, filtered)
    }
}

@Composable
internal fun HomeEntryList(
    controller: DiaryController, group: Group, groupsById: Map<String, Group>, data: HomeEntries,
    searched: Boolean, active: Boolean, padding: PaddingValues, empty: @Composable () -> Unit,
) {
    val colors = LocalDiaryColors.current
    val motion = LocalDiaryMotion.current
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var draggedId by remember { mutableStateOf<String?>(null) }
    var targetId by remember { mutableStateOf<String?>(null) }
    var offset by remember { mutableFloatStateOf(0f) }
    var settle by remember { mutableStateOf<Job?>(null) }
    val section = if (group.type == "notes") "notes" else "tasks"
    val cardShape = RoundedCornerShape(16.dp)

    fun finish(entry: Entry, bucket: Set<String>, save: Boolean) {
        if (draggedId != entry.id) return
        val target = targetId
        targetId = null
        val ids = if (save && target != null) {
            val ordered = bucket.toList()
            reordered(ordered, entry.id, ordered.indexOf(target) - ordered.indexOf(entry.id))
        } else null
        if (ids != null) controller.perform("reorder", "section" to section,
            "group" to group.id.takeUnless { it == ALL_TASKS }, "ids" to ids)
        settle = scope.launch {
            if (motion) animate(offset, 0f, animationSpec = tween(180, easing = LinearOutSlowInEasing)) { value, _ -> offset = value }
            offset = 0f
            draggedId = null
        }
    }

    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = padding,
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        itemsIndexed(data.visible, key = { _, entry -> entry.id }) { index, entry ->
            val drag = if (!active || data.visible.size < 2) Modifier else Modifier.pointerInput(entry.id, data, group) {
                var bucket = emptySet<String>()
                detectDragGesturesAfterLongPress(onDragStart = {
                    settle?.cancel()
                    bucket = data.visible.filter {
                        data.order.compare(it, entry) == 0 && (!group.splitByDates || data.filtered || it.created == entry.created)
                    }.mapTo(linkedSetOf(), Entry::id)
                    draggedId = entry.id.takeIf { bucket.size > 1 }
                    offset = 0f
                    targetId = null
                }, onDragEnd = { finish(entry, bucket, true) }, onDragCancel = { finish(entry, bucket, false) }) { change, amount ->
                    if (draggedId != entry.id) return@detectDragGesturesAfterLongPress
                    change.consume()
                    offset += amount.y
                    val items = list.layoutInfo.visibleItemsInfo
                    val source = items.firstOrNull { it.key == entry.id } ?: return@detectDragGesturesAfterLongPress
                    val center = source.offset + source.size / 2f + offset
                    val candidates = items.filter { it.key in bucket }
                    val target = if (offset > 0f) candidates.lastOrNull {
                        it.index > source.index && center >= it.offset + it.size / 2f
                    } else candidates.firstOrNull {
                        it.index < source.index && center <= it.offset + it.size / 2f
                    }
                    targetId = target?.key as? String
                }
            }
            val lifted = draggedId == entry.id
            val placement = if (motion && !searched) Modifier.animateItem(
                fadeInSpec = null, fadeOutSpec = null, placementSpec = tween(200, easing = LinearOutSlowInEasing),
            ) else Modifier
            Column(placement.zIndex(if (lifted) 1f else 0f).then(drag)) {
                val previous = data.visible.getOrNull(index - 1)
                if (group.splitByDates && previous != null && previous.created != entry.created && !data.filtered) {
                    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = colors.softBorder)
                }
                val memberGroup = groupsById[entry.group]
                Box(Modifier.graphicsLayer {
                    translationY = if (lifted) offset else 0f
                    alpha = when {
                        lifted -> .9f
                        targetId == entry.id -> .55f
                        else -> 1f
                    }
                    if (lifted) {
                        shape = cardShape
                        shadowElevation = 6.dp.toPx()
                    }
                }) {
                    EntryCard(controller, entry, section, motion,
                        sourceGroup = memberGroup?.name?.takeIf { group.id == ALL_TASKS && memberGroup.id != "default" },
                        showCreatedDate = if (group.id == ALL_TASKS) memberGroup?.showCreatedDate ?: true else group.showCreatedDate)
                }
            }
        }
        if (data.visible.isEmpty()) item { empty() }
    }
}
