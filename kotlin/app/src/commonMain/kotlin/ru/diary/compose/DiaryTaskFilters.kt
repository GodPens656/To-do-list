package ru.diary.compose

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

internal data class SpecialTaskFilter(
    val group: String = ALL_TASKS,
    val repeatType: String = "",
    val repeatState: String = "",
    val date: String = "",
    val sort: String = "disabled",
) {
    fun applyTo(entries: List<Entry>, search: String): List<Entry> {
        val query = search.trim()
        if (query.isEmpty() && this == SpecialTaskFilter()) return entries
        val day = date.takeIf(String::isNotEmpty)?.let(::legacyDate)
        val matched = entries.filter { entry ->
            (group == ALL_TASKS || entry.group == group) &&
                (repeatType.isEmpty() || entry.repeatType == repeatType) &&
                (repeatState.isEmpty() || entry.disabled == (repeatState == "paused")) &&
                (day == null || legacyDate(entry.date) == day) &&
                (query.isEmpty() || entry.title.contains(query, ignoreCase = true))
        }
        return if (sort == "disabled") matched else matched.sortedWith(comparator())
    }

    fun comparator(): Comparator<Entry> = when (sort) {
        "appearance_asc", "appearance_desc" -> {
            val order = compareBy<Entry> { legacyDate(it.date) }.thenBy { it.appearanceTime }
            if (sort == "appearance_asc") order else order.reversed()
        }
        else -> taskComparator(TaskFilter(sort, "disabled"))
    }

    companion object {
        val saver = listSaver<SpecialTaskFilter, String>(
            save = { listOf(it.group, it.repeatType, it.repeatState, it.date, it.sort) },
            restore = { SpecialTaskFilter(it[0], it[1], it[2], it[3], it[4]) },
        )
    }
}

@Composable
internal fun SpecialTaskFilterDialog(
    current: SpecialTaskFilter, groups: List<Group>, repeating: Boolean,
    dismiss: () -> Unit, apply: (SpecialTaskFilter) -> Unit,
) {
    var draft by rememberSaveable(stateSaver = SpecialTaskFilter.saver) { mutableStateOf(current) }
    var selectDate by rememberSaveable { mutableStateOf(false) }
    DiaryDialog(onDismissRequest = dismiss, title = { Text("Фильтр дел") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Choice("Группа дел", draft.group, listOf(ALL_TASKS to "Все группы") + groups.map { it.id to it.name }) {
                draft = draft.copy(group = it)
            }
            if (repeating) {
                Choice("Тип повторения", draft.repeatType, listOf("" to "Все типы", "day" to "Дни",
                    "week" to "Неделя", "month" to "Месяц", "year" to "Год")) {
                    draft = draft.copy(repeatType = it)
                }
                Choice("Состояние", draft.repeatState, listOf("" to "Все повторы",
                    "active" to "Включённые", "paused" to "Отключённые")) {
                    draft = draft.copy(repeatState = it)
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("Дата появления", color = LocalDiaryColors.current.muted, style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        DiaryAction(draft.date.ifEmpty { "Любая дата" }, Modifier.weight(1f), icon = DiarySymbol.CALENDAR_MONTH,
                            minHeight = 48.dp, contentAlignment = Alignment.Start) { selectDate = true }
                        if (draft.date.isNotEmpty()) SymbolButton(DiarySymbol.CLOSE, "Убрать дату", size = 48.dp) {
                            draft = draft.copy(date = "")
                        }
                    }
                }
            }
            val sorts = taskSortOptions.filterNot { repeating && it.first.startsWith("deadline_") }
            Choice("Сортировка", draft.sort, if (repeating) sorts else sorts + listOf(
                "appearance_asc" to "Сначала ближайшие", "appearance_desc" to "Сначала дальние")) {
                draft = draft.copy(sort = it)
            }
        }
    }, confirmButton = { DiaryAction("Применить", primary = true) { apply(draft) } },
        dismissButton = { DiaryAction("Сбросить") { apply(SpecialTaskFilter()) } })
    if (selectDate) DateSelection(draft.date, { selectDate = false }) { draft = draft.copy(date = it) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TaskFilterScreen(controller: DiaryController, state: DiaryState) {
    val group = controller.groupFor(state)
    val current = controller.filterFor(state, group)
    var sort by remember(group.id) { mutableStateOf(current.sort) }
    var status by remember(group.id) { mutableStateOf(current.status) }
    val hasGroup = group.id != ALL_TASKS
    val colors = LocalDiaryColors.current

    fun saveDefault(reset: Boolean) = controller.work {
        controller.update("settings", "names" to listOf("default_task_sort", "default_task_status_sort"),
            "values" to if (reset) listOf("disabled", "disabled") else listOf(sort, status))
        controller.filters.remove(group.id)
        controller.back()
    }

    fun saveGroup(reset: Boolean) = controller.work {
        controller.update("group_filter", "id" to group.id, "sort" to if (reset) null else sort, "status" to status)
        controller.filters.remove(group.id)
        controller.back()
    }

    DiaryScreen("Фильтр дел", controller::back, controller.platform.mobile) {
        Column(Modifier.fillMaxWidth().weight(1f).diaryPanel(16).verticalScroll(rememberScrollState()).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            TutorialGroup(Tip.Sort) {
                Text("Основной фильтр", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                Choice("", sort, taskSortOptions) { sort = it }
                HorizontalDivider(color = colors.softBorder)
                Text("Дополнительный фильтр", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                Choice("", status, taskStatusOptions) { status = it }
            }
            HorizontalDivider(color = colors.softBorder)
            Text("Группа: ${group.name}. " + if (group.defaultFilter == null) "Используется общий фильтр." else "Задан фильтр группы.")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                DiaryAction("Сохранить для этой группы", icon = DiarySymbol.CHECK, enabled = hasGroup && !controller.busy) { saveGroup(false) }
                DiaryAction("Использовать общий фильтр", icon = DiarySymbol.RESTART_ALT,
                    enabled = hasGroup && group.defaultFilter != null && !controller.busy) { saveGroup(true) }
            }
            Text("При открытии группы применяется её фильтр по умолчанию. Если он не задан, применяется общий фильтр.")
            FlowRow(Modifier.tutorialTarget(Tip.DefaultSort), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                DiaryAction("Сохранить общий фильтр", icon = DiarySymbol.CHECK, enabled = !controller.busy) { saveDefault(false) }
                DiaryAction("Сбросить общий фильтр", icon = DiarySymbol.RESTART_ALT, enabled = !controller.busy) { saveDefault(true) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DiaryAction("Назад", onClick = controller::back)
                DiaryAction("Применить", primary = true) {
                    controller.filters[group.id] = TaskFilter(sort, status)
                    controller.back()
                }
            }
        }
    }
}
