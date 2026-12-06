package ru.diary.compose

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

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
            Text("Основной фильтр", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Choice("", sort, taskSortOptions) { sort = it }
            HorizontalDivider(color = colors.softBorder)
            Text("Дополнительный фильтр", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Choice("", status, taskStatusOptions) { status = it }
            HorizontalDivider(color = colors.softBorder)
            Text("Группа: ${group.name}. " + if (group.defaultFilter == null) "Используется общий фильтр." else "Задан фильтр группы.")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                DiaryAction("Сохранить для этой группы", icon = DiarySymbol.CHECK, enabled = hasGroup && !controller.busy) { saveGroup(false) }
                DiaryAction("Использовать общий фильтр", icon = DiarySymbol.RESTART_ALT,
                    enabled = hasGroup && group.defaultFilter != null && !controller.busy) { saveGroup(true) }
            }
            Text("При открытии группы применяется её фильтр по умолчанию. Если он не задан, применяется общий фильтр.")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
