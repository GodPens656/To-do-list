package ru.diary.compose

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

private const val MAX_SUBTASK_TEXT_LENGTH = 300

@OptIn(kotlin.uuid.ExperimentalUuidApi::class)
internal fun Subtask.withRowId() = if (id.isEmpty()) copy(id = kotlin.uuid.Uuid.random().toHexString()) else this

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
    editing: Boolean = false, reorder: (suspend (List<Subtask>) -> Unit)? = null,
    change: (List<Subtask>) -> Unit,
) {
    val colors = LocalDiaryColors.current
    val scope = rememberCoroutineScope()
    val motion = LocalDiaryMotion.current
    var expanded by rememberSaveable { mutableStateOf(false) }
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
        AnimatedVisibility(expanded || items.isEmpty(),
            enter = if (motion) expandVertically(tween(190), expandFrom = Alignment.Top) else EnterTransition.None,
            exit = if (motion) shrinkVertically(tween(140), shrinkTowards = Alignment.Top) else ExitTransition.None,
        ) {
            Column(Modifier.fillMaxWidth()) {
                ReorderableCardList(controller, items, Subtask::id, "subtasks",
                    Modifier.fillMaxWidth().heightIn(max = 360.dp), spacing = 0.dp,
                    onReorder = reorder ?: { change(it) }, empty = {},
                ) { index, item ->
                    val completion = if (motion && !repeating) key(item.id.ifEmpty { "$index:${item.name}" }) {
                        var waiting by remember { mutableStateOf(!item.completed) }
                        if (!item.completed) SideEffect { waiting = true }
                        if (item.completed && waiting) completionAnimation { waiting = false } else null
                    } else null
                    Row(Modifier.fillMaxWidth().completionHighlight(completion, colors.success),
                        verticalAlignment = Alignment.CenterVertically) {
                        if (!repeating) CompletionControl(item.completed, motion, size, completion) { checked ->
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
                DiaryAction("Подзадача", Modifier.tutorialTarget(Tip.Subtasks), icon = DiarySymbol.ADD, minHeight = 36.dp) {
                    editIndex = -1
                }
            }
        }
    }
    editIndex?.let { index ->
        val original = items.getOrNull(index)
        var name by remember(index) { mutableStateOf(original?.name.orEmpty()) }
        val length = remember(name) { name.count { it !in '\uDC00'..'\uDFFF' } }
        val valid = name.isNotBlank() && length <= MAX_SUBTASK_TEXT_LENGTH
        val desktop = !controller.platform.mobile
        fun save() {
            if (!valid) return
            update {
                if (original == null) add(Subtask(name.trim()).withRowId())
                else this[index] = original.copy(name = name.trim())
            }
            editIndex = null
            expanded = true
        }
        DiaryDialog(onDismissRequest = { editIndex = null },
            title = { Text(if (original == null) "Новая подзадача" else "Изменить подзадачу") },
            text = {
                val shortcuts = if (desktop) Modifier.onPreviewKeyEvent { event ->
                    if ((event.key != Key.Enter && event.key != Key.NumPadEnter) ||
                        event.isShiftPressed || event.isCtrlPressed || event.isAltPressed || event.isMetaPressed
                    ) return@onPreviewKeyEvent false

                    if (event.type == KeyEventType.KeyDown) save()
                    true
                } else Modifier
                Column(shortcuts, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    DiaryField(name, { name = it }, "Название подзадачи", multiline = true, autofocus = true,
                        shiftEnterLineBreak = desktop)
                    Text("$length/$MAX_SUBTASK_TEXT_LENGTH символов",
                        color = if (length > MAX_SUBTASK_TEXT_LENGTH) colors.danger else colors.muted,
                        style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { DiaryAction("Сохранить", primary = true, enabled = valid, onClick = ::save) },
            dismissButton = { DiaryAction("Отмена") { editIndex = null } })
    }
}
