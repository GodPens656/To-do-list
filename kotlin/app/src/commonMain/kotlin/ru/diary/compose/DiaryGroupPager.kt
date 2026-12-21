package ru.diary.compose

import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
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
    val completing: Set<String>,
)

@Composable
internal fun rememberHomeEntries(state: DiaryState, group: Group, filter: TaskFilter, search: String): HomeEntries {
    val isNotes = group.type == "notes"
    val entries = remember(state.tasks, state.notes, group.id, isNotes) {
        if (isNotes) state.notes[group.id].orEmpty()
        else state.tasks.filter { group.id == ALL_TASKS || it.group == group.id }
    }
    val completing = if (!isNotes && filter.status != "disabled") LocalTaskCompletions.current.keys else emptySet()
    val order = remember(filter, completing) { taskComparator(filter, completing) }
    val filtered = filter != TaskFilter("disabled", "disabled")
    return remember(entries, search, isNotes, order, group.splitByDates) {
        val matched = if (search.isBlank()) entries else entries.filter { it.title.contains(search, ignoreCase = true) }
        val visible = when {
            isNotes -> matched
            filtered -> matched.sortedWith(order)
            group.splitByDates -> matched.groupBy { it.created }.toSortedDateGroups().flatten()
            else -> matched
        }
        HomeEntries(entries, visible, order, filtered, completing)
    }
}

@Composable
internal fun HomeEntryList(
    controller: DiaryController, group: Group, groupsById: Map<String, Group>, data: HomeEntries,
    searched: Boolean, active: Boolean, padding: PaddingValues,
    list: LazyListState = rememberLazyListState(), empty: @Composable () -> Unit,
) {
    val motion = LocalDiaryMotion.current
    val section = if (group.type == "notes") "notes" else "tasks"
    val split = group.splitByDates && !data.filtered
    var previousData by remember(group.id) { mutableStateOf(data, referentialEqualityPolicy()) }

    SideEffect {
        val previous = previousData
        previousData = data
        if (section == "tasks" && data.filtered && previous !== data) {
            val first = list.firstVisibleItemIndex
            val anchor = previous.visible.getOrNull(first)
            val firstKey = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == first }?.key
            if (anchor != null && anchor.id == firstKey && data.visible.getOrNull(first)?.id != anchor.id &&
                data.visible.any { it.id == anchor.id && (it.status != anchor.status || it.id in previous.completing) }) {
                // A completion can move the anchor to another section. Keep its old slot in view.
                list.requestScrollToItem(first, list.firstVisibleItemScrollOffset)
            }
        }
    }

    ReorderableCardList(controller, data.visible, Entry::id, section, Modifier.fillMaxSize(),
        groupId = group.id.takeUnless { it == ALL_TASKS }, list = list, padding = padding,
        active = active, searched = searched, orderKey = group to data,
        canMove = { entry, other ->
            data.order.compare(other, entry) == 0 && (!split || other.created == entry.created)
        },
        hasDivider = { index ->
            split && index in 1 until data.visible.size &&
                data.visible[index - 1].created != data.visible[index].created
        },
        empty = empty,
    ) { index, entry ->
        val memberGroup = groupsById[entry.group]
        Box(if (active && index == 0) Modifier.tutorialTarget(Tip.Card) else Modifier) {
            EntryCard(controller, entry, section, motion,
                sourceGroup = memberGroup?.name?.takeIf { group.id == ALL_TASKS && memberGroup.id != "default" },
                showCreatedDate = if (group.id == ALL_TASKS) memberGroup?.showCreatedDate ?: true else group.showCreatedDate)
        }
    }
}
