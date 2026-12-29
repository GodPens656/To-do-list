package ru.diary.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.number
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*
import kotlin.time.Clock

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CalendarPage(controller: DiaryController, state: DiaryState, startMonth: Boolean = false) {
    var selected by rememberSaveable { mutableStateOf("") }
    val now by produceState(localCalendarTime()) {
        while (true) {
            delay((60 - value.second) * 1000L)
            value = localCalendarTime()
        }
    }
    val currentDay = now.date
    val day = LocalDate.parse(selected.ifEmpty { currentDay.toString() })
    var month by rememberSaveable { mutableStateOf(startMonth) }
    var table by rememberSaveable { mutableStateOf(false) }
    var group by rememberSaveable { mutableStateOf(ALL_TASKS) }
    var status by rememberSaveable { mutableStateOf(controller.filterFor(state, controller.groupFor(state)).status) }
    var revision by remember { mutableIntStateOf(0) }
    var popupDay by remember { mutableStateOf<LocalDate?>(null) }
    var popupHour by remember(day, table) { mutableStateOf<ScheduleHour?>(null) }
    var details by remember(day) { mutableStateOf<JsonObject?>(null) }
    val groups = state.groups.filter { it.type == "tasks" }
    val first = if (month) LocalDate(day.year, day.month, 1) else day
    val last = if (month) first.plus(1, DateTimeUnit.MONTH).plus(-1, DateTimeUnit.DAY) else day
    val filter = group.takeUnless { it == ALL_TASKS || groups.none { groupItem -> groupItem.id == it } }
    val shownGroups = groups.filter { filter == null || it.id == filter }
    var calendar by remember(first, last, filter) { mutableStateOf(JsonObject(emptyMap())) }
    val completing = LocalTaskCompletions.current.keys
    LaunchedEffect(first, last, filter, revision, state.tasks, state.repeats, state.postponed, currentDay, completing) {
        // A refresh can remove a completed overdue task from the schedule altogether.
        if (completing.isNotEmpty() && calendar.isNotEmpty()) return@LaunchedEffect
        try {
            calendar = controller.platform.call("calendar", "start" to first.toString(),
                "end" to last.toString(), "group" to filter).jsonObject
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            controller.notify(error.message ?: "Не удалось загрузить расписание.")
        }
    }

    fun openNew(hour: Int? = null, targetGroup: String? = null) {
        val active = controller.activeGroup.takeIf { id -> groups.any { it.id == id } }
        controller.editor = EditorData("tasks", targetGroup ?: filter ?: active ?: "default", initialDate = day.legacyText(), initialHour = hour)
    }
    val entries = calendar.scheduleEntries("entries")
    val byDate = remember(entries) { entries.groupBy { it.value("date") } }
    val periods = calendar.scheduleEntries("periods")
    val due = calendar.scheduleEntries("due")
    val overdue = calendar.scheduleEntries("overdue")
    val hours = calendar.obj("hours")
    val agendaEntries = if (table) periods else periods + overdue + due
    val activePeriods = if (day == currentDay) periods.filter { event ->
        !event.flag("completed") && event.periodTime("start")?.let { it <= now } == true &&
            event.periodTime("end")?.let { now < it } == true
    }.toSet() else emptySet()
    val nextPeriod = if (day == currentDay) periods.firstOrNull {
        !it.flag("completed") && it.periodTime("start")?.let { start -> start > now } == true
    } else null
    val showDetails: (JsonObject) -> Unit = { details = it }
    val colors = LocalDiaryColors.current
    val mobile = controller.platform.mobile

    DiaryScreen(if (month) "Расписание на месяц" else "Расписание на день", controller::back, mobile = false, width = 1200.dp) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val compact = mobile || maxWidth < if (month) 680.dp else 820.dp
            val docked = mobile && !month && colors.glass != "none"
            val groupPicker: @Composable () -> Unit = {
                Row(Modifier.fillMaxWidth().tutorialTarget(Tip.CalendarGroup), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.weight(1f)) {
                        Choice("Группа дел", filter ?: ALL_TASKS, listOf(ALL_TASKS to "Все группы") + groups.map { it.id to it.name }) { group = it }
                    }
                    if (!month) SymbolButton(DiarySymbol.REFRESH, "Обновить расписание", radius = 20.dp) { revision++ }
                }
            }
            val controls: @Composable () -> Unit = {
                Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    val navigation: @Composable () -> Unit = {
                        CalendarNavigation(day, month, day == currentDay,
                            previous = { selected = day.plus(-1, if (month) DateTimeUnit.MONTH else DateTimeUnit.DAY).toString() },
                            next = { selected = day.plus(1, if (month) DateTimeUnit.MONTH else DateTimeUnit.DAY).toString() },
                            goToday = { selected = "" })
                    }
                    val modes: @Composable () -> Unit = {
                        Row(Modifier.tutorialTarget(Tip.CalendarMode), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            ScheduleSegments("День", "Месяц", month, compact) { month = it }
                            if (month) DiaryAction("Сегодня", minHeight = if (compact) 40.dp else 34.dp) { selected = today().toString() }
                        }
                    }
                    if (compact) {
                        navigation()
                        modes()
                        groupPicker()
                    } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.width(322.dp)) { navigation() }
                        modes()
                        Spacer(Modifier.weight(1f))
                        Box(Modifier.width(if (month) 240.dp else 286.dp)) { groupPicker() }
                    }
                    if (!month) {
                        FlowRow(Modifier.tutorialTarget(Tip.Agenda), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!mobile) {
                                DiaryAction("Назад", icon = DiarySymbol.ARROW_BACK, minHeight = 34.dp, onClick = controller::back)
                                DiaryAction("Добавить дело", icon = DiarySymbol.ADD, primary = true, minHeight = 34.dp) { openNew() }
                            }
                            ScheduleSegments("Список", "Таблица", table, compact) { table = it }
                            SymbolButton(DiarySymbol.EMOJI_EVENTS, "Таблица лидеров", radius = 20.dp) {
                                controller.open("leaderboard")
                            }
                            Box(if (compact) Modifier.fillMaxWidth() else Modifier.width(250.dp)) {
                                Choice("Дополнительный фильтр", status, taskStatusOptions) { status = it }
                            }
                        }
                        val groupCount = agendaEntries.map { it.value("group") }.toSet().size
                        val dayLabel = if (day == currentDay) "на сегодня" else "на выбранный день"
                        val futureDeadline = !table && due.any { it.value("kind") == "deadline" && it.value("date") > day.toString() }
                        Text("Дел ${if (futureDeadline) "в расписании" else dayLabel}: ${agendaEntries.size}   ·   Групп с делами: $groupCount",
                            color = colors.muted, style = MaterialTheme.typography.bodySmall)
                        if (agendaEntries.isEmpty()) Text(
                            "${dayLabel.replaceFirstChar { it.uppercase() }} ${if (table) "нет дел с периодом выполнения." else "ничего не запланировано."}",
                            color = colors.muted, style = MaterialTheme.typography.bodySmall)
                    } else Text("Событий в месяце: ${entries.size}   ·   Дней с делами: ${byDate.size}",
                        color = colors.muted, style = MaterialTheme.typography.bodySmall)
                }
            }
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val panel = Modifier.fillMaxWidth().weight(1f).diaryPanel(16)
                if (!compact && !table && !month) {
                    Column(panel.padding(14.dp)) {
                        controls()
                        Spacer(Modifier.height(10.dp))
                        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            agenda(controller, state, periods, due, overdue, status, day, activePeriods, nextPeriod, showDetails)
                        }
                    }
                } else {
                    LazyColumn(panel.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = if (docked) 90.dp else 6.dp)) {
                        item("controls") { controls() }
                        when {
                            month -> item("month") {
                                CalendarMonth(first, last, day, byDate, compact) { date, hasEvents ->
                                    selected = date.toString()
                                    if (!compact && hasEvents) popupDay = date
                                }
                            }
                            table -> item("hours") {
                                DayScheduleTable(controller, state, shownGroups, hours, status, day, ::openNew,
                                    showHour = { popupHour = it }, showDetails = showDetails)
                            }
                            else -> agenda(controller, state, periods, due, overdue, status, day, activePeriods, nextPeriod, showDetails)
                        }
                    }
                }
                if (mobile && !month && !docked) CalendarActions(controller, Modifier.fillMaxWidth(), ::openNew)
            }
            if (docked) CalendarActions(controller, Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .padding(start = 10.dp, end = 10.dp, bottom = 10.dp), ::openNew)
        }
    }

    popupDay?.let { date ->
        DiaryDialog(onDismissRequest = { popupDay = null }, title = { Text(displayDate(date)) },
            text = {
                LazyColumn(Modifier.heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(byDate[date.toString()].orEmpty()) { CalendarEntry(controller, state, it) { popupDay = null } }
                }
            }, confirmButton = { DiaryAction("Закрыть") { popupDay = null } })
    }
    popupHour?.let { hour ->
        val groupName = shownGroups.find { it.id == hour.group }?.name
        if (groupName != null) {
            ScheduleHourDialog(controller, state, day, hour, groupName, hours.cellEntries(hour, status),
                dismiss = { popupHour = null }, showDetails = showDetails)
        }
    }
    details?.let { event ->
        val groupName = groups.find { it.id == event.value("group") }?.name.orEmpty()
        val close = { details = null }
        DiaryDialog(onDismissRequest = close, title = { Text("Дело в расписании") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    LinkedText(event.value("name"))
                    Text(scheduleLabel(event, day).ifBlank { eventKind(event.value("kind")) })
                    if (groupName.isNotBlank()) Text("Группа: $groupName")
                    if (event.flag("completed")) Text("Выполнено")
                }
            }, confirmButton = { DiaryAction("Закрыть", onClick = close) })
    }
}

@Composable
private fun CalendarNavigation(day: LocalDate, month: Boolean, isToday: Boolean, previous: () -> Unit, next: () -> Unit, goToday: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (month) SymbolButton(DiarySymbol.CHEVRON_LEFT, "Предыдущий месяц", radius = 20.dp, click = previous)
        Text(if (month) "${monthNames[day.month.number - 1]} ${day.year}" else displayDate(day),
            Modifier.weight(1f), fontSize = 17.sp, textAlign = if (month) androidx.compose.ui.text.style.TextAlign.Center else null,
            fontWeight = FontWeight.SemiBold)
        if (!month) SymbolButton(DiarySymbol.CHEVRON_LEFT, "Предыдущий день", radius = 20.dp, click = previous)
        SymbolButton(DiarySymbol.CHEVRON_RIGHT, if (month) "Следующий месяц" else "Следующий день", radius = 20.dp, click = next)
        if (!month) SymbolButton(DiarySymbol.TODAY, "Перейти к сегодняшнему дню", radius = 20.dp, enabled = !isToday, click = goToday)
    }
}

@Composable
private fun ScheduleSegments(first: String, second: String, selectedSecond: Boolean, compact: Boolean, change: (Boolean) -> Unit) {
    val colors = LocalDiaryColors.current
    Row(Modifier.clip(CircleShape).border(1.dp, colors.softBorder, CircleShape)
        .height(if (compact) 40.dp else 34.dp), verticalAlignment = Alignment.CenterVertically) {
        for ((key, title) in listOf(false to first, true to second)) {
            Box(Modifier.fillMaxHeight().background(if (key == selectedSecond) colors.accent.copy(alpha = .23f) else colors.background)
                .clickable(role = Role.Tab) { change(key) }.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                Text(title, fontSize = 13.sp, color = colors.text)
            }
        }
    }
}

@Composable
private fun CalendarActions(controller: DiaryController, modifier: Modifier, create: (Int?, String?) -> Unit) {
    Row(modifier.diaryPanel(40, toolbar = true).padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
        CalendarAction("Назад", DiarySymbol.ARROW_BACK, onClick = controller::back)
        CalendarAction("Добавить дело", DiarySymbol.ADD, asset = "plusS") { create(null, null) }
        CalendarAction("Отмена", DiarySymbol.UNDO, enabled = controller.state?.canUndo == true) {
            controller.perform("undo")
        }
    }
}

@Composable
private fun RowScope.CalendarAction(
    name: String, icon: DiarySymbol, asset: String? = null, enabled: Boolean = true, onClick: () -> Unit,
) {
    Column(Modifier.weight(1f).height(62.dp).clip(CircleShape).alpha(if (enabled) 1f else .38f)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
        if (asset == null) MaterialGlyph(icon, 32.dp) else DiaryGlyph(asset, icon, 32.dp)
        Text(name, style = MaterialTheme.typography.labelSmall, color = LocalDiaryColors.current.text,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private data class AgendaSection(val title: String, val events: List<JsonObject>, val overdue: Boolean = false)

private fun LazyListScope.agenda(controller: DiaryController, state: DiaryState, periods: List<JsonObject>, due: List<JsonObject>,
                                overdue: List<JsonObject>, status: String, day: LocalDate, active: Set<JsonObject>,
                                next: JsonObject?, details: (JsonObject) -> Unit) {
    val completed = (overdue + periods + due).filter { it.flag("completed") }
    val sections = listOf(AgendaSection("Просрочено", overdue, true), AgendaSection("По времени", periods), AgendaSection("До конца дня", due))
    val rows = if (status == "disabled") sections else {
        val incomplete = sections.map { row -> row.copy(events = row.events.filterNot { it.flag("completed") }) }
        val finished = AgendaSection("Выполненные", completed)
        if (status == "complete_first") listOf(finished) + incomplete else incomplete + finished
    }
    for (row in rows.filter { it.events.isNotEmpty() }) {
        item { Text(row.title, fontWeight = FontWeight.Medium, fontSize = 15.sp) }
        items(row.events, key = { "agenda-${it.value("task_id")}" }) { event ->
            val label = when {
                event in active -> "Сейчас"
                event == next -> "Следующее"
                else -> ""
            }
            CalendarEntry(controller, state, event, overdue = row.overdue, day = day, periodStatus = label,
                showPriority = true, showDetails = { details(event) })
        }
    }
}

@Composable
private fun CalendarMonth(first: LocalDate, last: LocalDate, selected: LocalDate, byDate: Map<String, List<JsonObject>>,
                          compact: Boolean, selectDay: (LocalDate, Boolean) -> Unit) {
    val colors = LocalDiaryColors.current
    val gridStart = first.plus(1 - first.dayOfWeek.isoDayNumber, DateTimeUnit.DAY)
    val weeks = (last.day + first.dayOfWeek.isoDayNumber + 5) / 7
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс").forEach { title ->
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Text(title, color = colors.muted, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        for (week in 0 until weeks) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            for (offset in 0..6) {
                val cell = gridStart.plus(week * 7 + offset, DateTimeUnit.DAY)
                val events = byDate[cell.toString()].orEmpty()
                val isSelected = cell == selected
                val isCurrentMonth = cell.month == first.month
                val fill = when {
                    isSelected -> colors.accent.copy(alpha = .23f)
                    isCurrentMonth -> colors.button
                    else -> colors.surface
                }
                val shape = RoundedCornerShape(8.dp)
                Column(Modifier.weight(1f).height(if (compact) 42.dp else 103.dp).clip(shape).background(fill)
                    .border(1.dp, colors.softBorder, shape).clickable { selectDay(cell, events.isNotEmpty()) }.padding(if (compact) 3.dp else 6.dp),
                    horizontalAlignment = if (compact) Alignment.CenterHorizontally else Alignment.Start,
                    verticalArrangement = Arrangement.spacedBy(2.dp, if (compact) Alignment.CenterVertically else Alignment.Top)) {
                    Text(cell.day.toString(), color = if (isCurrentMonth) colors.text else colors.muted,
                        style = MaterialTheme.typography.bodySmall, fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal)
                    if (compact) Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        events.distinctBy { it.value("kind") }.take(4).forEach {
                            Box(Modifier.size(4.dp).background(eventColor(it), CircleShape))
                        }
                    } else {
                        events.take(3).forEach { MonthEvent(it) }
                        if (events.size > 3) Text("Ещё ${events.size - 3}", style = MaterialTheme.typography.bodySmall, color = colors.muted)
                    }
                }
            }
        }
        if (compact) {
            Spacer(Modifier.height(8.dp))
            Text("${selected.legacyText().replace('-', '.')} · ${weekdays[selected.dayOfWeek.isoDayNumber - 1]}", fontWeight = FontWeight.Medium)
            val events = byDate[selected.toString()].orEmpty()
            if (events.isEmpty()) Text("На этот день дел в расписании нет.", color = colors.muted)
            else events.forEach { MonthEvent(it) }
        }
    }
}

@Composable
private fun MonthEvent(event: JsonObject) {
    val colors = LocalDiaryColors.current
    val tint = eventColor(event)
    val shape = RoundedCornerShape(5.dp)
    Row(Modifier.fillMaxWidth().clip(shape).background(tint.copy(alpha = .10f)).heightIn(min = 16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(3.dp).height(if (colors.mobile) 46.dp else 18.dp).background(tint))
        Column(Modifier.weight(1f).padding(horizontal = 7.dp, vertical = if (colors.mobile) 4.dp else 0.dp)) {
            if (colors.mobile) Text(event.value("detail").ifBlank { eventKind(event.value("kind")) }, color = tint, fontSize = 11.sp, maxLines = 1)
            Text(event.value("name").replace("{N}", "\n"), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun eventColor(event: JsonObject): Color {
    val colors = LocalDiaryColors.current
    return when (event.value("kind")) {
        "repeat" -> if (colors.dark) Color(0xffc4b5fd) else Color(0xff6d47b1)
        "postponed" -> if (colors.dark) Color(0xff86bffa) else Color(0xff2466a9)
        "deadline" -> if (colors.dark) Color(0xfff5bd80) else Color(0xffa45119)
        "execution_period" -> colors.accent
        else -> colors.muted
    }
}

private fun eventKind(kind: String): String = when (kind) {
    "repeat" -> "Повтор"
    "postponed" -> "Отложенное дело"
    "deadline" -> "Дедлайн"
    "execution_period" -> "Период выполнения"
    else -> "Дело"
}

internal fun localCalendarTime() = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())

internal fun JsonObject.scheduleEntries(key: String) = (get(key) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()

private fun JsonObject.periodTime(key: String): LocalDateTime? =
    runCatching { LocalDateTime.parse(value(key).replace(' ', 'T')) }.getOrNull()

private fun scheduleLabel(event: JsonObject, day: LocalDate?, compact: Boolean = false): String {
    val start = event.periodTime("start")
    val end = event.periodTime("end")
    if (start != null && end != null) {
        fun format(time: LocalDateTime): String {
            val clock = time.time.toString().take(5)
            if (compact || time.date == day) return clock
            return "${time.date.legacyText().replace('-', '.').take(5)} $clock"
        }
        return "${format(start)}–${format(end)}"
    }
    if (event.value("kind") == "deadline" && event.value("date").isNotBlank()) {
        return "На ${event.value("date").split('-').asReversed().joinToString(".")}"
    }
    return event.value("detail").ifBlank { eventKind(event.value("kind")) }
}

@Composable
internal fun CalendarEntry(
    controller: DiaryController, state: DiaryState, event: JsonObject, overdue: Boolean = false,
    compactCell: Boolean = false, day: LocalDate? = null, periodStatus: String = "",
    showPriority: Boolean = false, showDetails: (() -> Unit)? = null, openParent: () -> Unit = {},
) {
    val colors = LocalDiaryColors.current
    val mobile = controller.platform.mobile
    val id = event.value("task_id")
    val task = state.tasks.find { it.id == id }
    val repeat = state.repeats.find { it.id == id }
    val record = task ?: repeat ?: state.postponed.find { it.id == id }
    val section = when {
        task != null -> "tasks"
        repeat != null -> "repeat_tasks"
        else -> "postponed"
    }
    val group = state.groups.find { it.id == event.value("group") }?.name.orEmpty()
    val completed = task?.status ?: event.flag("completed")
    val completion = LocalTaskCompletions.current[id]
    val alpha by androidx.compose.animation.core.animateFloatAsState(if (completed) .6f else 1f,
        androidx.compose.animation.core.tween(if (state.settings.flag("dialog_animations", true)) 160 else 0))
    val start = event.periodTime("start")
    val end = event.periodTime("end")
    val label = scheduleLabel(event, day, compactCell)
    val isDeadline = event.value("kind") == "deadline"
    val color = when {
        isDeadline -> deadlineColor(runCatching { LocalDate.parse(event.value("date")) }.getOrNull(), colors)
        overdue -> colors.danger
        compactCell -> colors.text
        start != null && end != null -> if (completed) colors.success else colors.accent
        else -> colors.muted
    }
    val shape = if (colors.glass == "none") 14 else 26
    val open = Modifier.clickable(enabled = showDetails != null || record != null) {
        if (showDetails != null) showDetails()
        else if (record != null) {
            openParent()
            controller.editor = EditorData(section, record.group, record)
        }
    }
    val title: @Composable () -> Unit = {
        LinkedText(event.value("name").replace("{N}", "\n"), maxLines = if (compactCell) 2 else Int.MAX_VALUE, strike = completed)
    }
    val metadata: @Composable () -> Unit = {
        if (start != null && end != null) {
            val periodTint = executionPeriodTone(start, end)
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.width(3.dp).fillMaxHeight().background(periodTint))
                Text(label, color = color, style = MaterialTheme.typography.bodySmall)
                if (periodStatus.isNotEmpty()) Text(periodStatus, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
            }
            if (!compactCell && group.isNotBlank()) Text(group, style = MaterialTheme.typography.bodySmall, color = colors.muted)
        } else if (isDeadline) {
            Text(buildAnnotatedString {
                withStyle(SpanStyle(color = color)) { append(label) }
                if (group.isNotBlank()) append(" · $group")
            }, style = MaterialTheme.typography.bodySmall, color = colors.muted)
        } else {
            Text(listOf(label, group).filter(String::isNotBlank).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = color)
        }
        if (showPriority && record?.infoType == "priority") PriorityBadge(record.priority)
    }
    val check: @Composable () -> Unit = {
        if (record != null) TaskIcon(record, if (compactCell) 34.dp else 40.dp)
        if (task != null) {
            CompletionControl(task.status, LocalDiaryMotion.current, if (compactCell) 34.dp else 40.dp,
                completion, "Выполнено: ${task.title}") {
                controller.completeTask(task, it)
            }
        }
    }
    val menu: @Composable () -> Unit = {
        if (record != null) EntryMenu(controller, record, section, size = if (compactCell) 36.dp else 40.dp, beforeChange = openParent)
    }
    val card = Modifier.fillMaxWidth().alpha(alpha).diaryPanel(if (compactCell) 14 else shape, taskCard = true)
        .completionHighlight(completion, colors.success).then(open)
    if (compactCell) {
        Column(card.padding(horizontal = 8.dp, vertical = 4.dp)) {
            title()
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Column(Modifier.weight(1f)) { metadata() }
                check()
                menu()
            }
        }
    } else Row(card.padding(if (mobile) 6.dp else 12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (mobile) 4.dp else 10.dp)) {
        if (!mobile) menu()
        check()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) { title(); metadata() }
                if (mobile) menu()
            }
            if (record != null && record.attachments.isNotEmpty()) EntryAttachments(controller, section, record)
        }
    }
}

private fun displayDate(day: LocalDate): String = if (day == today()) "Сегодня, ${day.day} ${monthsGenitive[day.month.number - 1]}"
    else "${day.legacyText().replace('-', '.')} · ${weekdays[day.dayOfWeek.isoDayNumber - 1]}"

private val monthNames = listOf("Январь", "Февраль", "Март", "Апрель", "Май", "Июнь", "Июль",
    "Август", "Сентябрь", "Октябрь", "Ноябрь", "Декабрь")
private val monthsGenitive = listOf("января", "февраля", "марта", "апреля", "мая", "июня", "июля",
    "августа", "сентября", "октября", "ноября", "декабря")
private val weekdays = listOf("Понедельник", "Вторник", "Среда", "Четверг", "Пятница", "Суббота", "Воскресенье")

@Composable
internal fun SpecialTasksPage(controller: DiaryController, state: DiaryState, section: String) {
    val repeating = section == "repeat_tasks"
    val entries = if (repeating) state.repeats else state.postponed
    val groups = remember(state.groups) { state.groups.filter { it.type == "tasks" } }
    val focus = LocalFocusManager.current
    var search by rememberSaveable(section) { mutableStateOf("") }
    var filter by rememberSaveable(section, stateSaver = SpecialTaskFilter.saver) { mutableStateOf(SpecialTaskFilter()) }
    var showFilter by rememberSaveable(section) { mutableStateOf(false) }
    LaunchedEffect(groups, filter.group) {
        if (filter.group != ALL_TASKS && groups.none { it.id == filter.group }) {
            filter = filter.copy(group = ALL_TASKS)
        }
    }
    val active = filter != SpecialTaskFilter()
    val visible = remember(entries, search, filter) { filter.applyTo(entries, search) }
    val list = rememberLazyListState()
    Column(Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PageTitle(if (repeating) "Повторяющиеся дела" else "Отложенные дела", controller::back) {
            DiaryIcon("plusS", "+", "Добавить дело") { controller.editor = EditorData(section, "default") }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            DiaryField(search, { search = it; list.requestScrollToItem(0) }, "Найти дело…", Modifier.weight(1f),
                leading = DiarySymbol.SEARCH, submit = { focus.clearFocus() })
            if (search.isNotEmpty()) SymbolButton(DiarySymbol.CLOSE, "Очистить поиск", size = 48.dp) {
                search = ""
                list.requestScrollToItem(0)
            }
            TaskFilterButton(active) {
                focus.clearFocus()
                showFilter = true
            }
        }
        val order = remember(filter.sort) { filter.comparator() }
        ReorderableCardList(controller, visible, Entry::id, section, Modifier.weight(1f).fillMaxWidth(),
            list = list, searched = search.isNotBlank(), orderKey = filter to visible,
            canMove = { entry, other -> order.compare(entry, other) == 0 },
            empty = {
                Text(if (entries.isEmpty()) "Нет дел" else "Ничего не найдено", Modifier.padding(12.dp))
            },
        ) { _, entry ->
            EntryCard(controller, entry, section, state.settings.flag("dialog_animations", true),
                sourceGroup = groups.find { it.id == entry.group }?.name)
        }
    }
    if (showFilter) SpecialTaskFilterDialog(filter, groups, repeating, dismiss = { showFilter = false }) {
        filter = it
        showFilter = false
        list.requestScrollToItem(0)
    }
}
