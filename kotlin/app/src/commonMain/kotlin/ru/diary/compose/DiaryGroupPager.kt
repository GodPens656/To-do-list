package ru.diary.compose

import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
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
    val colors = LocalDiaryColors.current
    val motion = LocalDiaryMotion.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current.takeIf { colors.mobile && motion }
    val section = if (group.type == "notes") "notes" else "tasks"
    val split = group.splitByDates && !data.filtered
    val density = LocalDensity.current
    var lifted by remember(group.id, active) { mutableStateOf<EntryDrag?>(null) }
    var preview by remember(group, active, data) { mutableStateOf<EntryDrag?>(null) }
    val visible = preview?.entries ?: data.visible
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

    fun finish(save: Boolean) {
        val drag = lifted?.takeUnless { it.released } ?: return
        val ids = drag.release(save)
        if (ids == null) {
            preview = null
        } else {
            // Keep the preview in place while the backend commits, including on slow devices.
            controller.work {
                try {
                    controller.update("reorder", "section" to section,
                        "group" to group.id.takeUnless { it == ALL_TASKS }, "ids" to ids)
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
    val gestures = if (!active || data.visible.size < 2) Modifier else Modifier.pointerInput(data, group, motion) {
        detectDragGesturesAfterLongPress(
            onDragStart = start@{ point ->
                if (preview != null) return@start
                val layout = list.layoutInfo
                val y = point.y - layout.beforeContentPadding
                val row = layout.visibleItemsInfo.firstOrNull { y >= it.offset && y < it.offset + it.size }
                    ?: return@start
                if (data.visible.getOrNull(row.index)?.id != row.key) return@start
                val dividerHeight = 8.dp.roundToPx() * 2 + 1.dp.roundToPx()
                val divider = if (data.visible.hasDateDivider(row.index, split)) dividerHeight else 0
                val grab = y - row.offset - divider
                if (grab < 0f) return@start
                val drag = EntryDrag(list, data, split, dividerHeight, row.index, grab, row.size - divider, haptics)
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
    LazyColumn(Modifier.fillMaxSize().then(gestures).then(overlay), state = list, contentPadding = padding,
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        itemsIndexed(visible, key = { _, entry -> entry.id }) { index, entry ->
            val drag = current?.takeIf { it.id == entry.id }
            val placement = if (motion && drag == null && (!searched || current != null)) Modifier.animateItem(
                fadeInSpec = null, fadeOutSpec = null, placementSpec = tween(200, easing = LinearOutSlowInEasing),
            ) else Modifier
            Column(placement) {
                if (visible.hasDateDivider(index, split)) {
                    HorizontalDivider(Modifier.padding(vertical = 8.dp), thickness = 1.dp, color = colors.softBorder)
                }
                val memberGroup = groupsById[entry.group]
                val capture = if (drag == null || layer == null) Modifier else Modifier.drawWithContent {
                    layer.record { this@drawWithContent.drawContent() }
                    layer.setRoundRectOutline(cornerRadius = 16.dp.toPx())
                }
                Box(if (active && index == 0) capture.tutorialTarget(Tip.Card) else capture) {
                    EntryCard(controller, entry, section, motion,
                        sourceGroup = memberGroup?.name?.takeIf { group.id == ALL_TASKS && memberGroup.id != "default" },
                        showCreatedDate = if (group.id == ALL_TASKS) memberGroup?.showCreatedDate ?: true else group.showCreatedDate)
                }
            }
        }
        if (data.visible.isEmpty()) item { empty() }
    }
}
