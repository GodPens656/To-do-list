package ru.diary.compose

import androidx.compose.animation.core.animateRectAsState
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs

internal const val ALL_TASKS = "__all_tasks__"
private val homeSearchHeight = 48.dp
private val mobileActionHeight = 56.dp
private const val mobileActionRadius = 24
internal val taskSortOptions = listOf("disabled" to "Отключено",
    "priority_desc" to "По важности - по убыванию", "priority_asc" to "По важности - по возрастанию",
    "deadline_desc" to "По дедлайну - по убыванию", "deadline_asc" to "По дедлайну - по возрастанию",
    "execution_period_asc" to "По периоду выполнения - по приближенности",
    "execution_period_desc" to "По периоду выполнения - по удаленности")
internal val taskStatusOptions = listOf("disabled" to "Отключено",
    "incomplete_first" to "Невыполненные сначала", "complete_first" to "Выполненные сначала")

internal data class TaskFilter(val sort: String, val status: String)

@Composable
internal fun TaskFilterButton(active: Boolean, onClick: () -> Unit) {
    val colors = LocalDiaryColors.current
    SymbolButton(DiarySymbol.FILTER_ALT, "Фильтр дел",
        Modifier.semantics { if (active) stateDescription = "Фильтр активен" },
        size = homeSearchHeight, fill = if (active) colors.primary else colors.button,
        tint = if (active) colors.onPrimary else colors.text, click = onClick)
}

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
    val groupsById = remember(state.groups) { state.groups.associateBy(Group::id) }
    val selected = controller.groupFor(state)
    val isNotes = selected.type == "notes"
    val activeFilter = controller.filterFor(state, selected)
    var search by rememberSaveable { mutableStateOf("") }
    var showSearch by rememberSaveable { mutableStateOf(false) }
    val selectedEntries = rememberHomeEntries(state, selected, activeFilter, search)
    val entries = selectedEntries.entries
    val visible = selectedEntries.visible
    val groupPosition = state.settings.value("group_panel_position", "top")
    val toolbarPosition = state.settings.value("action_panel_position", if (mobile) "bottom" else "left")
    val bottomOverlay = mobile && toolbarPosition == "bottom"
    val floatingAdd = bottomOverlay && colors.glass != "none"
    val glassBackdrop = if (bottomOverlay && colors.glass == "liquid_glass_half") {
        val radius = with(LocalDensity.current) { 9.dp.toPx() }
        val blur = remember(radius) { BlurEffect(radius, radius, TileMode.Clamp) }
        if (blur.isSupported()) rememberGraphicsLayer() to blur else null
    } else null
    val pageModifier = glassBackdrop?.first?.let { layer ->
        Modifier.drawWithContent {
            layer.record { this@drawWithContent.drawContent() }
            drawLayer(layer)
        }
    } ?: Modifier
    val editorTitle = if (isNotes) "Добавить заметку" else "Добавить новое дело"
    val searchLabel = if (isNotes) "Найти заметку" else "Найти дело"
    val count = remember(entries, isNotes) { if (isNotes) 0 else entries.count(Entry::status) }
    val filterApplied = activeFilter != TaskFilter("disabled", "disabled")
    fun select(id: String) {
        if (id == controller.activeGroup) return
        controller.activeGroup = id
        search = ""
        showSearch = false
    }
    fun addEntry() {
        // A swipe can change the active group before the add button recomposes.
        val current = controller.groupFor(state)
        val note = current.type == "notes"
        val editor = EditorData(if (note) "notes" else "tasks", if (current.id == ALL_TASKS) "default" else current.id)
        if (note && !state.settings.flag("notes_accepted")) {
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

    val searchRow: @Composable (Dp) -> Unit = { width ->
        val uploading = controller.uploadPending
        val uploadSucceeded = controller.showUploadSuccess
        val showIndicator = controller.page == "home" && controller.editor == null &&
            (controller.busy || uploading || uploadSucceeded)
        val minimumInlineWidth = if (showSearch) 304.dp else 280.dp
        val uploadBelowSearch = showIndicator && (uploading || uploadSucceeded) && width < minimumInlineWidth
        Column(Modifier.width(width).tutorialTarget(Tip.Search), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (showIndicator && !uploadBelowSearch) {
                    DiaryOperationIndicator(uploading, uploadHeight = homeSearchHeight, uploadSucceeded = uploadSucceeded)
                }
                if (showSearch) {
                    DiaryField(search, { search = it }, "$searchLabel…", Modifier.weight(1f),
                        leading = DiarySymbol.SEARCH, autofocus = true)
                    SymbolButton(DiarySymbol.CLOSE, "Закрыть поиск", size = homeSearchHeight) {
                        search = ""
                        showSearch = false
                    }
                } else {
                    DiaryAction(searchLabel, Modifier.weight(1f), icon = DiarySymbol.SEARCH, minHeight = homeSearchHeight,
                        contentAlignment = Alignment.Start) { showSearch = true }
                }
                if (!isNotes) TaskFilterButton(filterApplied) { controller.open("filter") }
            }
            if (uploadBelowSearch) {
                DiaryOperationIndicator(uploading, uploadHeight = homeSearchHeight, uploadSucceeded = uploadSucceeded)
            }
        }
    }
    val tabs: @Composable () -> Unit = {
        GroupTabBar(groups, selected, mobile, ::select, controller)
    }
    val gutter = if (mobile) 12.dp else 20.dp
    Column(Modifier.fillMaxSize().padding(horizontal = gutter)
        .padding(vertical = if (mobile) 0.dp else 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (groupPosition == "top") tabs()
        if (toolbarPosition == "top") ActionBar(actions, controller, false)
        Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(gutter)) {
            if (toolbarPosition == "left") ActionBar(actions, controller, true)
            Column(Modifier.weight(1f).fillMaxHeight()) {
                HomeGroupPager(groups, selected.id, ::select, pageModifier = pageModifier,
                    header = {
                        BoxWithConstraints(Modifier.fillMaxWidth()) {
                            val headerWidth = maxWidth
                            if (headerWidth >= 560.dp) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                                    Box(Modifier.weight(1f)) {
                                        TaskOverview(selected, entries.size, count, visible.size, search.isNotBlank(), mobile)
                                    }
                                    searchRow(288.dp)
                                }
                            } else {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    TaskOverview(selected, entries.size, count, visible.size, search.isNotBlank(), mobile)
                                    searchRow(headerWidth)
                                }
                            }
                        }
                    },
                    overlay = {
                        if (bottomOverlay) {
                            if (floatingAdd) {
                                SymbolButton(DiarySymbol.ADD, editorTitle,
                                    Modifier.align(Alignment.BottomEnd).padding(end = 4.dp, bottom = 84.dp).tutorialTarget(Tip.Add),
                                    asset = "plusS", size = 56.dp, iconSize = 26.dp, radius = 16.dp,
                                    fill = colors.primary, tint = colors.onPrimary, click = ::addEntry)
                            }
                            MobileActionDock(actions, controller, glassBackdrop, Modifier.align(Alignment.BottomCenter))
                        }
                    }) { group ->
                    val active = group.id == selected.id
                    val data = if (active) selectedEntries else rememberHomeEntries(state, group, controller.filterFor(state, group), "")
                    val searched = active && search.isNotBlank()
                    HomeEntryList(controller, group, groupsById, data, searched, active,
                        PaddingValues(top = if (mobile) 12.dp else 20.dp, bottom = when {
                            floatingAdd -> 160.dp
                            bottomOverlay -> 88.dp
                            else -> 12.dp
                        })) {
                        EmptyEntries(group.type == "notes", searched) {
                            if (searched) search = "" else if (active) addEntry()
                        }
                    }
                }
            }
            if (toolbarPosition == "right") ActionBar(actions, controller, true)
        }
        if (toolbarPosition == "bottom" && !bottomOverlay) ActionBar(actions, controller, false)
        if (groupPosition == "bottom") tabs()
        if (mobile && colors.outlined) Spacer(Modifier.height(20.dp))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GroupTabBar(groups: List<Group>, selected: Group, mobile: Boolean, select: (String) -> Unit, controller: DiaryController) {
    val colors = LocalDiaryColors.current
    val motion = LocalDiaryMotion.current
    val buttonSize = if (mobile) 48.dp else 40.dp
    val labelHeight = MaterialTheme.typography.labelLarge.lineHeight
    val lensHeight = with(LocalDensity.current) { (labelHeight.toDp() + 14.dp).toPx() }
    val tabBounds = remember { mutableStateMapOf<String, Rect>() }
    var firstBounds by remember { mutableStateOf<Rect?>(null) }
    val lens = firstBounds?.let { initial ->
        animateRectAsState(tabBounds[selected.id] ?: initial,
            if (motion) tween(250, easing = LinearOutSlowInEasing) else snap(), label = "Активная группа")
    }
    Column(Modifier.tutorialTarget(Tip.Groups)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            SymbolButton(DiarySymbol.TUNE, "Управление вкладками", size = buttonSize, iconSize = 20.dp, fill = Color.Transparent) {
                controller.open("groups")
            }
            Row(Modifier.weight(1f, fill = mobile).horizontalScroll(rememberScrollState()).selectableGroup().drawBehind {
                lens?.value?.let { bounds ->
                    drawRoundRect(colors.accent, bounds.topLeft, bounds.size, CornerRadius(bounds.height / 2f))
                }
            },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (group in groups) key(group.id) {
                    val active = group.id == selected.id
                    val center = tabBounds[group.id]?.center
                    val covered = if (center != null && lens != null) lens.value.contains(center) else active
                    val ink = if (covered) colors.onAccent else colors.muted
                    val requester = remember { BringIntoViewRequester() }
                    LaunchedEffect(active) { if (active) requester.bringIntoView() }
                    val drag = if (group.id == ALL_TASKS) Modifier else Modifier.pointerInput(groups) {
                        var dx = 0f
                        detectDragGesturesAfterLongPress(onDragStart = { dx = 0f }, onDragEnd = {
                            val ids = reordered(groups.drop(1).map(Group::id), group.id, dragSteps(dx, 66.dp.toPx(), 26.dp.toPx()))
                            if (ids != null) controller.perform("reorder", "section" to "groups", "group" to null, "ids" to ids)
                        }) { change, amount -> change.consume(); dx += amount.x }
                    }
                    var menu by remember { mutableStateOf(false) }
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
                    DisposableEffect(group.id) { onDispose { tabBounds.remove(group.id) } }
                    Box(Modifier.onPlaced { coordinates ->
                        val offset = coordinates.positionInParent()
                        val height = minOf(coordinates.size.height.toFloat(), lensHeight)
                        val top = offset.y + (coordinates.size.height - height) / 2f
                        val bounds = Rect(Offset(offset.x, top), Size(coordinates.size.width.toFloat(), height))
                        tabBounds[group.id] = bounds
                        if (active && firstBounds == null) firstBounds = bounds
                    }) {
                        Box(drag.then(context).bringIntoViewRequester(requester).heightIn(min = buttonSize)
                            .clip(CircleShape).selectable(active, role = Role.Tab) { select(group.id) },
                            contentAlignment = Alignment.Center) {
                            Row(Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                MaterialGlyph(if (group.type == "notes") DiarySymbol.NOTES else DiarySymbol.CHECKLIST, 16.dp, ink)
                                Text(group.name, Modifier.widthIn(max = 164.dp), color = ink, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                                if (group.isShared) MaterialGlyph(DiarySymbol.LINK, 14.dp, ink)
                            }
                        }
                        if (!mobile && group.id != ALL_TASKS) GroupActionsMenu(controller, group, menu) { menu = false }
                    }
                }
            }
            SymbolButton(DiarySymbol.ADD, "Новая группа", size = buttonSize, iconSize = 20.dp, fill = Color.Transparent) {
                controller.open("group_new")
            }
        }
        HorizontalDivider(Modifier.padding(top = 4.dp), color = colors.softBorder)
    }
}

private data class HomeAction(
    val asset: String?, val symbol: DiarySymbol, val label: String, val description: String = label,
    val primary: Boolean = false, val enabled: Boolean = true, val click: () -> Unit,
)

@Composable
private fun MobileActionDock(
    actions: List<HomeAction>, controller: DiaryController, backdrop: Pair<GraphicsLayer, BlurEffect>?, modifier: Modifier,
) {
    val colors = LocalDiaryColors.current
    var dockOffset by remember { mutableStateOf(Offset.Zero) }
    val trackDock = if (backdrop == null) Modifier else Modifier.onPlaced { dockOffset = it.positionInParent() }
    Box(modifier.fillMaxWidth().then(trackDock).padding(bottom = 8.dp)) {
        backdrop?.let { (layer, blur) ->
            Box(Modifier.matchParentSize().clip(RoundedCornerShape(mobileActionRadius.dp))
                .background(colors.background.copy(alpha = .82f))
                .graphicsLayer { renderEffect = blur }
                .drawBehind { translate(-dockOffset.x, -dockOffset.y) { drawLayer(layer) } })
        }
        ActionBar(actions, controller, false)
    }
}

@Composable
private fun ActionBar(actions: List<HomeAction>, controller: DiaryController, vertical: Boolean) {
    val colors = LocalDiaryColors.current
    val mobile = controller.platform.mobile
    val busyLocally = controller.busy && !controller.uploadPending
    if (vertical) {
        Column(Modifier.width(88.dp).fillMaxHeight().diaryPanel(18, toolbar = true)
            .verticalScroll(rememberScrollState()).padding(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            actions.forEach { ActionBarButton(it, labelled = true, Modifier.fillMaxWidth()) }
            if (busyLocally) LoadingRing()
        }
    } else {
        Column(Modifier.fillMaxWidth().diaryPanel(if (mobile) mobileActionRadius else 16, toolbar = true).padding(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                actions.forEach { action ->
                    ActionBarButton(action, mobile, if (mobile) Modifier.weight(1f) else Modifier)
                }
                if (!mobile && busyLocally) LoadingRing()
            }
            if (mobile && busyLocally) {
                androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(3.dp),
                    color = colors.accent, trackColor = colors.progressTrack)
            }
        }
    }
}

@Composable
private fun ActionBarButton(action: HomeAction, labelled: Boolean, modifier: Modifier = Modifier) {
    val colors = LocalDiaryColors.current
    val target = when (action.symbol) {
        DiarySymbol.PERSON -> Tip.OpenAccount
        DiarySymbol.ADD -> Tip.Add
        DiarySymbol.TODAY -> Tip.Today
        DiarySymbol.SETTINGS -> Tip.Settings
        DiarySymbol.UNDO -> Tip.Undo
        DiarySymbol.REFRESH -> Tip.Refresh
        else -> null
    }
    val button = if (target != null) modifier.tutorialTarget(target) else modifier
    if (!labelled) {
        SymbolButton(action.symbol, action.description, button, asset = action.asset,
            size = 44.dp, iconSize = 24.dp, radius = 12.dp, fill = if (action.primary) colors.primary else Color.Transparent,
            tint = if (action.primary) colors.onPrimary else colors.text, enabled = action.enabled, click = action.click)
        return
    }
    val ink = if (action.primary) colors.onPrimary else colors.text
    Column(button.heightIn(min = mobileActionHeight).clip(RoundedCornerShape(14.dp))
        .background(if (action.primary) colors.primary else Color.Transparent)
        .alpha(if (action.enabled) 1f else .38f)
        .clickable(enabled = action.enabled, role = Role.Button, onClick = action.click)
        .semantics { contentDescription = action.description }.padding(horizontal = 2.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)) {
        if (action.asset == null) MaterialGlyph(action.symbol, 24.dp, ink) else DiaryGlyph(action.asset, action.symbol, 24.dp, ink)
        Text(action.label, color = ink, style = MaterialTheme.typography.labelSmall,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun TaskOverview(group: Group, total: Int, complete: Int, shown: Int, searched: Boolean, mobile: Boolean) {
    if (!group.showTitle && !group.showCompletionCounter && !searched) return
    val colors = LocalDiaryColors.current
    Column(Modifier.fillMaxWidth().tutorialTarget(Tip.Progress), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (group.showTitle) {
            Text(group.name, Modifier.semantics { heading() }, fontWeight = FontWeight.SemiBold,
                style = if (mobile) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.headlineMedium,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        val summary = when {
            searched -> "Найдено $shown из $total"
            !group.showCompletionCounter || total == 0 -> null
            group.type == "notes" -> "Заметок: $total"
            else -> "Выполнено $complete из $total  ·  Осталось ${total - complete}"
        }
        if (summary != null) Text(summary, color = colors.muted, style = MaterialTheme.typography.bodySmall)
        if (!searched && group.showCompletionCounter && group.type != "notes" && total > 0) key(group.id) {
            val target = complete.toFloat() / total
            val progress by animateFloatAsState(target, if (LocalDiaryMotion.current) tween(250) else snap(), label = "Прогресс дел")
            Box(Modifier.widthIn(max = 320.dp).fillMaxWidth().height(5.dp).clip(CircleShape)
                .background(colors.progressTrack).drawBehind {
                    val width = size.width * progress
                    if (width > 0f) drawRoundRect(colors.accent, size = Size(width, size.height),
                        cornerRadius = CornerRadius(size.height / 2))
                }.semantics { progressBarRangeInfo = ProgressBarRangeInfo(target, 0f..1f) })
        }
    }
}

@Composable
private fun EmptyEntries(notes: Boolean, searched: Boolean, action: () -> Unit) {
    val colors = LocalDiaryColors.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        val icon = if (searched) DiarySymbol.SEARCH else if (notes) DiarySymbol.NOTES else DiarySymbol.CHECKLIST
        Box(Modifier.size(52.dp).background(colors.categoryBackground, RoundedCornerShape(16.dp)), contentAlignment = Alignment.Center) {
            MaterialGlyph(icon, 24.dp, colors.categoryIcon)
        }
        Text(if (searched) "Ничего не найдено" else if (notes) "Здесь пока нет заметок" else "Здесь пока нет дел",
            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        DiaryAction(if (searched) "Очистить поиск" else if (notes) "Добавить заметку" else "Добавить дело",
            icon = if (searched) null else DiarySymbol.ADD, primary = !searched, minHeight = 48.dp, onClick = action)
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

internal fun Map<String, List<Entry>>.toSortedDateGroups(): List<List<Entry>> =
    entries.sortedWith(compareByDescending { legacyDate(it.key) }).map { it.value }

internal fun taskComparator(filter: TaskFilter, completing: Set<String> = emptySet()): Comparator<Entry> {
    val priority = listOf("Неважно", "Важно", "Очень важно")
    fun finished(entry: Entry) = entry.status && entry.id !in completing
    return Comparator { first, second ->
        val byStatus = when (filter.status) {
            "incomplete_first" -> finished(first).compareTo(finished(second))
            "complete_first" -> finished(second).compareTo(finished(first))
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
