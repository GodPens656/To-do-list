package ru.diary.compose

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.roundToInt

internal const val ALL_TASKS = "__all_tasks__"
private const val ACTION_PANEL_SIZE_DIVISOR = 1.1f
private val mobileActionHeight = 62.dp / ACTION_PANEL_SIZE_DIVISOR
internal val taskSortOptions = listOf("disabled" to "Отключено",
    "priority_desc" to "По важности - по убыванию", "priority_asc" to "По важности - по возрастанию",
    "deadline_desc" to "По дедлайну - по убыванию", "deadline_asc" to "По дедлайну - по возрастанию",
    "execution_period_asc" to "По периоду выполнения - по приближенности",
    "execution_period_desc" to "По периоду выполнения - по удаленности")
internal val taskStatusOptions = listOf("disabled" to "Отключено",
    "incomplete_first" to "Невыполненные сначала", "complete_first" to "Выполненные сначала")

internal data class TaskFilter(val sort: String, val status: String)

internal fun DiaryState.visibleGroups(): List<Group> =
    groups.filterNot { it.id == "default" && it.name == "Без группы" && it.type == "tasks" && !it.isShared }

internal fun DiaryController.groupFor(state: DiaryState) =
    state.visibleGroups().firstOrNull { it.id == activeGroup } ?: Group(ALL_TASKS, "Все дела")

internal fun DiaryController.filterFor(state: DiaryState, group: Group) =
    filters[group.id] ?: TaskFilter(
        group.defaultFilter?.value("sort") ?: state.settings.value("default_task_sort", "disabled"),
        group.defaultFilter?.value("status_sort") ?: state.settings.value("default_task_status_sort", "disabled"),
    )

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun HomePage(controller: DiaryController, state: DiaryState) {
    val colors = LocalDiaryColors.current
    val mobile = controller.platform.mobile
    val groups = remember(state.groups) { listOf(Group(ALL_TASKS, "Все дела")) + state.visibleGroups() }
    val selected = controller.groupFor(state)
    val isNotes = selected.type == "notes"
    val activeFilter = controller.filterFor(state, selected)
    var search by rememberSaveable { mutableStateOf("") }
    var showSearch by rememberSaveable { mutableStateOf(false) }
    val entries = remember(state.tasks, state.notes, selected.id) {
        if (isNotes) state.notes[selected.id].orEmpty()
        else state.tasks.filter { selected.id == ALL_TASKS || it.group == selected.id }
    }
    val order = remember(activeFilter) { taskComparator(activeFilter) }
    val visible = remember(entries, search, isNotes, order, selected.splitByDates) {
        val matched = if (search.isBlank()) entries else entries.filter { it.title.contains(search, ignoreCase = true) }
        when {
            isNotes -> matched
            activeFilter != TaskFilter("disabled", "disabled") -> matched.sortedWith(order)
            selected.splitByDates -> matched.groupBy { it.created }.toSortedDateGroups().flatten()
            else -> matched
        }
    }
    val groupPosition = state.settings.value("group_panel_position", "top")
    val toolbarPosition = state.settings.value("action_panel_position", if (mobile) "bottom" else "left")
    val sideToolbar = toolbarPosition == "left" || toolbarPosition == "right"
    val bottomOverlay = mobile && toolbarPosition == "bottom"
    val floatingAdd = bottomOverlay && colors.glass != "none"
    val editorTitle = if (isNotes) "Добавить заметку" else "Добавить новое дело"
    fun select(id: String) {
        if (id == selected.id) return
        controller.activeGroup = id
        search = ""
        showSearch = false
    }
    fun addEntry() {
        val editor = EditorData(if (isNotes) "notes" else "tasks", if (selected.id == ALL_TASKS) "default" else selected.id)
        if (isNotes && !state.settings.flag("notes_accepted")) {
            controller.alert = Confirmation("Примечание о заметках",
                "Заметки сохраняются на устройстве и синхронизируются, когда вы вошли в аккаунт.") {
                controller.settings("notes_accepted", true)
                controller.editor = editor
            }
        } else controller.editor = editor
    }
    val actions = buildList {
        if (!floatingAdd) add(HomeAction("plusS", DiarySymbol.ADD, "Добавить", editorTitle, primary = true, click = ::addEntry))
        add(HomeAction("settings", DiarySymbol.SETTINGS, "Настройки") { controller.open("settings") })
        add(HomeAction("auth", DiarySymbol.PERSON, "Аккаунт", "Авторизация") { controller.open("account") })
        add(HomeAction(null, DiarySymbol.TODAY, "Сегодня", "Расписание на сегодня") { controller.open("calendar") })
        add(HomeAction(null, DiarySymbol.UNDO, "Отмена", "Отменить последнее действие", enabled = state.canUndo) { controller.perform("undo") })
        if (!mobile) add(HomeAction("update", DiarySymbol.REFRESH, "Обновить", "Обновить дела") { controller.refresh() })
    }

    val searchRow: @Composable () -> Unit = {
        Row(if (mobile) Modifier.fillMaxWidth() else Modifier.widthIn(max = 340.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            if (showSearch) {
                DiaryField(search, { search = it }, if (isNotes) "Найти заметку…" else "Найти дело…",
                    if (mobile) Modifier.weight(1f) else Modifier.width(220.dp), leading = DiarySymbol.SEARCH, autofocus = true)
                SymbolButton(DiarySymbol.CLOSE, "Закрыть поиск", size = 44.dp, radius = 22.dp) {
                    search = ""
                    showSearch = false
                }
            } else {
                DiaryAction("Поиск", if (mobile) Modifier.weight(1f) else Modifier.width(117.dp),
                    icon = DiarySymbol.SEARCH, minHeight = if (mobile) 44.dp else 34.dp) { showSearch = true }
            }
            if (!isNotes) SymbolButton(DiarySymbol.FILTER_ALT, "Фильтр дел", size = 44.dp, radius = 22.dp) {
                controller.open("filter")
            }
        }
    }
    val tabs: @Composable () -> Unit = {
        GroupTabBar(groups, selected, mobile, ::select, controller)
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 10.dp)
        .padding(vertical = if (mobile) 0.dp else 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (groupPosition == "top") tabs()
        if (toolbarPosition == "top") ActionBar(actions, controller, false, search = searchRow.takeIf { !mobile })
        Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (toolbarPosition == "left") ActionBar(actions, controller, true)
            Column(Modifier.weight(1f).fillMaxHeight()) {
                TaskOverview(selected, entries, visible.size, search.isNotBlank(), mobile)
                if (!mobile && sideToolbar) {
                    Spacer(Modifier.height(8.dp))
                    searchRow()
                }
                val swipe = if (!mobile) Modifier else Modifier.pointerInput(groups, selected.id) {
                    var dx = 0f
                    detectHorizontalDragGestures(onDragStart = { dx = 0f }, onDragEnd = {
                        if (abs(dx) >= 48.dp.toPx()) {
                            groups.getOrNull(groups.indexOf(selected) + if (dx < 0f) 1 else -1)?.let { select(it.id) }
                        }
                    }) { change, amount -> change.consume(); dx += amount }
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    key(selected.id) {
                        LazyColumn(Modifier.fillMaxSize().then(swipe),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(
                                top = if (mobile) 10.dp else 16.dp,
                                bottom = when {
                                    floatingAdd -> 200.dp / ACTION_PANEL_SIZE_DIVISOR
                                    bottomOverlay -> 104.dp / ACTION_PANEL_SIZE_DIVISOR
                                    else -> 10.dp
                                },
                            )) {
                            if (mobile) item("search") { searchRow() }
                            itemsIndexed(visible, key = { _, entry -> entry.id }) { index, entry ->
                                val previous = visible.getOrNull(index - 1)
                                if (selected.splitByDates && previous != null && previous.created != entry.created &&
                                    activeFilter == TaskFilter("disabled", "disabled")) {
                                    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp).height(1.dp).background(colors.softBorder))
                                }
                                val memberGroup = state.groups.firstOrNull { it.id == entry.group }
                                EntryCard(controller, entry, if (isNotes) "notes" else "tasks",
                                    state.settings.flag("dialog_animations", true),
                                    sourceGroup = memberGroup?.name?.takeIf { selected.id == ALL_TASKS && memberGroup.id != "default" },
                                    showCreatedDate = if (selected.id == ALL_TASKS) memberGroup?.showCreatedDate ?: true else selected.showCreatedDate,
                                    onReorder = { distance ->
                                        val sameBucket = visible.filter {
                                            order.compare(it, entry) == 0 &&
                                                (!selected.splitByDates || activeFilter != TaskFilter("disabled", "disabled") || it.created == entry.created)
                                        }
                                        val ids = reordered(sameBucket.map(Entry::id), entry.id, distance)
                                        if (ids != null) controller.perform("reorder",
                                            "section" to if (isNotes) "notes" else "tasks",
                                            "group" to selected.id.takeUnless { it == ALL_TASKS }, "ids" to ids)
                                    })
                            }
                            if (visible.isEmpty()) item("empty") { EmptyEntries(isNotes, search.isNotBlank()) }
                        }
                    }
                    if (bottomOverlay) {
                        if (floatingAdd) {
                            Box(Modifier.align(Alignment.BottomEnd)
                                .padding(end = 16.dp, bottom = 106.dp / ACTION_PANEL_SIZE_DIVISOR)
                                .size(mobileActionHeight)
                                .clip(RoundedCornerShape(14.dp / ACTION_PANEL_SIZE_DIVISOR)).background(colors.primary)
                                .clickable(role = Role.Button, onClick = ::addEntry)
                                .semantics { contentDescription = editorTitle }, contentAlignment = Alignment.Center) {
                                DiaryGlyph("plusS", DiarySymbol.ADD_CIRCLE_OUTLINE, 32.dp, colors.onPrimary)
                            }
                        }
                        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                            .padding(horizontal = if (floatingAdd) 10.dp else 0.dp, vertical = if (floatingAdd) 10.dp else 0.dp)) {
                            ActionBar(actions, controller, false)
                        }
                    }
                }
            }
            if (toolbarPosition == "right") ActionBar(actions, controller, true)
        }
        if (toolbarPosition == "bottom" && !bottomOverlay) ActionBar(actions, controller, false, search = searchRow)
        if (groupPosition == "bottom") tabs()
        if (mobile && colors.outlined) Spacer(Modifier.height(20.dp))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GroupTabBar(groups: List<Group>, selected: Group, mobile: Boolean, select: (String) -> Unit, controller: DiaryController) {
    val colors = LocalDiaryColors.current
    Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        SymbolButton(DiarySymbol.TUNE, "Управление вкладками", size = 32.dp, iconSize = 20.dp, fill = Color.Transparent) {
            controller.open("groups")
        }
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (group in groups) {
                val active = group.id == selected.id
                val ink = if (active) colors.onPrimary else colors.muted
                val requester = remember(group.id) { BringIntoViewRequester() }
                LaunchedEffect(active) { if (active) requester.bringIntoView() }
                val drag = if (group.id == ALL_TASKS) Modifier else Modifier.pointerInput(groups) {
                    var dx = 0f
                    detectDragGesturesAfterLongPress(onDragStart = { dx = 0f }, onDragEnd = {
                        val ids = reordered(groups.drop(1).map(Group::id), group.id, dragSteps(dx, 66.dp.toPx(), 26.dp.toPx()))
                        if (ids != null) controller.perform("reorder", "section" to "groups", "group" to null, "ids" to ids)
                    }) { change, amount -> change.consume(); dx += amount.x }
                }
                val label = group.name.let { if (it.length <= 24) it else it.take(23) + "…" }
                var menu by remember(group.id) { mutableStateOf(false) }
                val context = if (mobile || group.id == ALL_TASKS) Modifier else Modifier.pointerInput(group.id) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                                menu = true
                                event.changes.forEach { it.consume() }
                            }
                        }
                    }
                }
                Box {
                    Row(drag.then(context).bringIntoViewRequester(requester).height(32.dp).clip(CircleShape)
                        .background(if (active) colors.accent else Color.Transparent)
                        .clickable(role = Role.Tab) { select(group.id) }.padding(horizontal = 9.dp),
                        horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                        MaterialGlyph(if (group.type == "notes") DiarySymbol.NOTES else DiarySymbol.CHECKLIST, 18.dp, ink)
                        Text(label, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                        if (group.isShared) MaterialGlyph(DiarySymbol.LINK, 16.dp, ink)
                    }
                    if (!mobile && group.id != ALL_TASKS) GroupActionsMenu(controller, group, menu) { menu = false }
                }
            }
            SymbolButton(DiarySymbol.ADD, "Новая группа", size = 32.dp, iconSize = 20.dp, fill = Color.Transparent) {
                controller.open("group_new")
            }
        }
    }
}

private data class HomeAction(
    val asset: String?, val symbol: DiarySymbol, val label: String, val description: String = label,
    val primary: Boolean = false, val enabled: Boolean = true, val click: () -> Unit,
)

@Composable
private fun ActionBar(actions: List<HomeAction>, controller: DiaryController, vertical: Boolean, search: (@Composable () -> Unit)? = null) {
    val colors = LocalDiaryColors.current
    val labelled = controller.platform.mobile
    val rounded = colors.glass != "none" || labelled
    val radius = ((if (labelled) 40 else if (rounded) 50 else 20) / ACTION_PANEL_SIZE_DIVISOR).roundToInt()
    if (vertical) {
        Column(Modifier.width(95.dp / ACTION_PANEL_SIZE_DIVISOR).fillMaxHeight().diaryPanel(radius, toolbar = true)
            .verticalScroll(rememberScrollState()).padding(horizontal = 8.dp / ACTION_PANEL_SIZE_DIVISOR,
                vertical = (if (rounded) 25.dp else 8.dp) / ACTION_PANEL_SIZE_DIVISOR),
            verticalArrangement = Arrangement.spacedBy(10.dp / ACTION_PANEL_SIZE_DIVISOR),
            horizontalAlignment = Alignment.CenterHorizontally) {
            actions.forEach { ActionBarButton(it, labelled) }
            if (controller.busy) DiaryBusyIndicator()
        }
    } else {
        Column(Modifier.fillMaxWidth().diaryPanel(radius, toolbar = true)
            .padding((if (labelled) 6.dp else 8.dp) / ACTION_PANEL_SIZE_DIVISOR)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy((if (labelled) 2.dp else 10.dp) / ACTION_PANEL_SIZE_DIVISOR)) {
                actions.forEach { action -> ActionBarButton(action, labelled, if (labelled) Modifier.weight(1f) else Modifier) }
                search?.invoke()
                if (!labelled && controller.busy) DiaryBusyIndicator()
            }
            if (labelled && controller.busy) androidx.compose.material3.LinearProgressIndicator(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp).height(4.dp), color = colors.accent, trackColor = colors.progressTrack)
        }
    }
}

@Composable
private fun DiaryBusyIndicator() {
    androidx.compose.material3.CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp, color = LocalDiaryColors.current.text)
}

@Composable
private fun ActionBarButton(action: HomeAction, labelled: Boolean, modifier: Modifier = Modifier) {
    val colors = LocalDiaryColors.current
    if (!labelled) {
        SymbolButton(action.symbol, action.description, modifier, asset = action.asset,
            size = 60.dp / ACTION_PANEL_SIZE_DIVISOR, iconSize = 40.dp,
            radius = 15.dp / ACTION_PANEL_SIZE_DIVISOR, fill = if (action.primary) colors.primary else colors.button,
            tint = if (action.primary) colors.onPrimary else colors.buttonText, enabled = action.enabled, click = action.click)
        return
    }
    Column(modifier.height(mobileActionHeight).clip(RoundedCornerShape(30.dp / ACTION_PANEL_SIZE_DIVISOR))
        .alpha(if (action.enabled) 1f else .38f)
        .clickable(enabled = action.enabled, role = Role.Button, onClick = action.click)
        .semantics { contentDescription = action.description },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp / ACTION_PANEL_SIZE_DIVISOR, Alignment.CenterVertically)) {
        if (action.asset == null) MaterialGlyph(action.symbol, 32.dp) else DiaryGlyph(action.asset, action.symbol, 32.dp)
        Text(action.label, color = colors.text, style = MaterialTheme.typography.labelSmall,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun TaskOverview(group: Group, entries: List<Entry>, shown: Int, searched: Boolean, mobile: Boolean) {
    if (!group.showTitle && !group.showCompletionCounter && !searched) return
    val colors = LocalDiaryColors.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (group.showTitle) Text(group.name, fontSize = (if (mobile) 24 else 28).sp, lineHeight = (if (mobile) 29 else 34).sp,
            fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (group.type == "notes" && (group.showCompletionCounter || searched)) {
            Text(if (searched) "Найдено: $shown из ${entries.size}" else if (entries.isEmpty()) "Сохраните первую заметку"
                else "Заметок: ${entries.size}", color = colors.muted, fontSize = 13.sp)
        } else if (group.showCompletionCounter) {
            val complete = entries.count(Entry::status)
            Text(if (entries.isEmpty()) "Всё начинается с первого дела" else
                "Выполнено $complete из ${entries.size}  ·  Осталось ${entries.size - complete}",
                color = colors.muted, fontSize = 13.sp)
            if (entries.isNotEmpty()) {
                val fraction = complete.toFloat() / entries.size
                Row(Modifier.fillMaxWidth().height(6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (fraction > 0) Box(Modifier.weight(fraction).fillMaxHeight().background(colors.accent, CircleShape))
                    if (fraction < 1) Box(Modifier.weight(1f - fraction).fillMaxHeight().background(colors.progressTrack, CircleShape))
                }
            }
        }
    }
}

@Composable
private fun EmptyEntries(notes: Boolean, searched: Boolean) {
    val colors = LocalDiaryColors.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        MaterialGlyph(if (notes) DiarySymbol.NOTES else DiarySymbol.CHECKLIST, 40.dp, colors.muted)
        Text(if (searched) "Ничего не найдено" else if (notes) "Здесь пока нет заметок" else "Здесь пока нет дел",
            fontSize = 20.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        if (!notes && !searched) Text("Добавьте первое дело — начните с самого простого.", textAlign = TextAlign.Center, color = colors.muted)
    }
}

internal fun dragSteps(distance: Float, row: Float, threshold: Float): Int =
    if (abs(distance) < threshold) 0 else (distance / row).toInt().let { if (it != 0) it else if (distance > 0) 1 else -1 }

internal fun reordered(ids: List<String>, id: String, distance: Int): List<String>? {
    val from = ids.indexOf(id)
    if (from < 0) return null
    val to = (from + distance).coerceIn(0, ids.lastIndex)
    if (from == to) return null
    return ids.toMutableList().apply { removeAt(from); add(to, id) }
}

private fun Map<String, List<Entry>>.toSortedDateGroups(): List<List<Entry>> =
    entries.sortedWith(compareByDescending { legacyDate(it.key) }).map { it.value }

internal fun taskComparator(filter: TaskFilter): Comparator<Entry> {
    val priority = listOf("Неважно", "Важно", "Очень важно")
    return Comparator { first, second ->
        val byStatus = when (filter.status) {
            "incomplete_first" -> first.status.compareTo(second.status)
            "complete_first" -> second.status.compareTo(first.status)
            else -> 0
        }
        if (byStatus != 0) byStatus else when (filter.sort) {
            "priority_desc" -> priority.indexOf(second.priority).compareTo(priority.indexOf(first.priority))
            "priority_asc" -> priority.indexOf(first.priority).compareTo(priority.indexOf(second.priority))
            "deadline_asc", "deadline_desc" -> compareOptional(legacyDate(first.deadline), legacyDate(second.deadline), filter.sort.endsWith("desc"))
            "execution_period_asc", "execution_period_desc" -> compareOptional(
                first.starts.takeIf(String::isNotBlank), second.starts.takeIf(String::isNotBlank), filter.sort.endsWith("desc"))
            else -> 0
        }
    }
}

private fun <T : Comparable<T>> compareOptional(first: T?, second: T?, descending: Boolean): Int = when {
    first == null && second == null -> 0
    first == null -> 1
    second == null -> -1
    descending -> second.compareTo(first)
    else -> first.compareTo(second)
}
