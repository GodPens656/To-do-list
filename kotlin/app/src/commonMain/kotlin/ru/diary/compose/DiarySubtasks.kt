package ru.diary.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

internal fun DiaryController.completeTask(entry: Entry, completed: Boolean) {
    fun save() = perform("toggle", "id" to entry.id, "completed" to completed)
    val left = entry.subtasks.count { !it.completed }
    if (completed && left > 0) {
        alert = Confirmation("Завершить дело?", "Оставшиеся подзадачи ($left) тоже будут выполнены.") { save() }
    } else save()
}

@Composable
internal fun SubtaskList(
    controller: DiaryController, items: List<Subtask>, repeating: Boolean,
    editing: Boolean = false, change: (List<Subtask>) -> Unit,
) {
    val colors = LocalDiaryColors.current
    val scope = rememberCoroutineScope()
    var expanded by rememberSaveable { mutableStateOf(true) }
    var editIndex by remember { mutableStateOf<Int?>(null) }
    var menuIndex by remember { mutableStateOf<Int?>(null) }
    val count = items.count { it.completed }
    val size = if (controller.platform.mobile) 44.dp else 36.dp
    fun update(action: MutableList<Subtask>.() -> Unit) {
        menuIndex = null
        change(items.toMutableList().apply(action))
    }
    Column(Modifier.fillMaxWidth()) {
        if (items.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically) {
                val caption = if (repeating) "Подзадачи · ${items.size}" else "Подзадачи · $count из ${items.size}"
                Text(caption, Modifier.weight(1f), color = colors.muted, style = MaterialTheme.typography.bodyMedium)
                MaterialGlyph(if (expanded) DiarySymbol.KEYBOARD_ARROW_UP else DiarySymbol.EXPAND_MORE, 20.dp)
            }
            if (!repeating) Box(Modifier.fillMaxWidth().height(4.dp).background(colors.softBorder, CircleShape)) {
                Box(Modifier.fillMaxWidth(count.toFloat() / items.size).fillMaxHeight().background(colors.primary, CircleShape))
            }
        }
        if (expanded) items.forEachIndexed { index, item ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (!repeating) CompletionControl(item.completed, LocalDiaryMotion.current, size) { checked ->
                    update { this[index] = item.copy(completed = checked) }
                }
                LinkedText(item.name, Modifier.weight(1f), strike = item.completed)
                Box {
                    SymbolButton(DiarySymbol.MORE_VERT, "Действия с подзадачей", size = size,
                        fill = Color.Transparent, tint = colors.muted) { menuIndex = index }
                    DropdownMenu(expanded = menuIndex == index, onDismissRequest = { menuIndex = null },
                        shape = DiaryMenuShape, containerColor = colors.surface) {
                        MenuAction("Редактировать", DiarySymbol.EDIT) { menuIndex = null; editIndex = index }
                        MenuAction("Скопировать", DiarySymbol.CONTENT_COPY) {
                            menuIndex = null
                            scope.launch { controller.platform.copyText(item.name) }
                        }
                        if (index > 0) MenuAction("Переместить выше", DiarySymbol.KEYBOARD_ARROW_UP) {
                            update { add(index - 1, removeAt(index)) }
                        }
                        if (index < items.lastIndex) MenuAction("Переместить ниже", DiarySymbol.EXPAND_MORE) {
                            update { add(index + 1, removeAt(index)) }
                        }
                        MenuAction("Удалить", DiarySymbol.DELETE) {
                            menuIndex = null
                            if (editing) update { removeAt(index) }
                            else controller.alert = Confirmation("Удалить подзадачу?", item.name) { update { removeAt(index) } }
                        }
                    }
                }
            }
        }
        if (expanded || items.isEmpty()) DiaryAction("Подзадача", icon = DiarySymbol.ADD, minHeight = 36.dp) {
            editIndex = -1
        }
    }
    editIndex?.let { index ->
        val original = items.getOrNull(index)
        var name by remember(index) { mutableStateOf(original?.name.orEmpty()) }
        val valid = name.isNotBlank() && name.length <= 1000
        fun save() {
            if (!valid) return
            update {
                if (original == null) add(Subtask(name.trim()))
                else this[index] = original.copy(name = name.trim())
            }
            editIndex = null
            expanded = true
        }
        DiaryDialog(onDismissRequest = { editIndex = null },
            title = { Text(if (original == null) "Новая подзадача" else "Изменить подзадачу") },
            text = {
                Column {
                    DiaryField(name, { name = it }, "Название подзадачи", submit = ::save, autofocus = true)
                    if (name.length > 1000) Text("Максимум 1000 символов", color = colors.danger)
                }
            },
            confirmButton = { DiaryAction("Сохранить", primary = true, enabled = valid, onClick = ::save) },
            dismissButton = { DiaryAction("Отмена") { editIndex = null } })
    }
}
