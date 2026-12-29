package ru.diary.compose

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.daysUntil
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*
import kotlin.time.Clock
import kotlin.time.Instant

internal data class EditorData(
    val section: String, val group: String, val entry: Entry? = null, val seedText: String = "",
    val initialDate: String = "", val initialHour: Int? = null,
    val repeatSeed: Entry? = null,
)

internal fun Entry.repeatEditor(onDate: LocalDate): EditorData {
    fun offset(date: LocalDate) = onDate.daysUntil(date).coerceAtLeast(0)
    val days = legacyDate(deadline)?.let { offset(it).toString() }.orEmpty()
    val period = if (infoType == "execution_period") {
        val date = runCatching { LocalDate.parse(starts.take(10)) }.getOrNull()
        date?.let { RepeatExecution(offset(it), starts.drop(11).take(5), ends.drop(11).take(5)) }
    } else null
    return EditorData("repeat_tasks", group, repeatSeed = copy(
        status = false, subtasks = subtasks.map { Subtask(it.name) },
        deadline = "", deadlineDays = days, repeatExecution = period,
        starts = "", ends = "", repeatTemplateId = "",
    ))
}

private data class DraftAttachment(val file: LocalFile, val link: AttachmentLink)
private data class DraftCrop(val id: String, val attachment: AttachmentLink, val preview: LocalFile)
private data class DraftPhotoEdit(val name: String, val edit: PhotoEdit)

internal fun today(): LocalDate = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EditEntryScreen(controller: DiaryController, state: DiaryState, editor: EditorData,
                            currentTime: () -> LocalDateTime = ::localCalendarTime) {
    val entry = editor.entry
    val initial = entry ?: editor.repeatSeed
    val note = editor.section == "notes"
    val repeating = editor.section == "repeat_tasks"
    val postponed = editor.section == "postponed"
    val colors = LocalDiaryColors.current
    val groups = state.groups.filter { it.type == if (note) "notes" else "tasks" }
    var group by remember(editor) { mutableStateOf(editor.group) }
    var text by remember(editor) { mutableStateOf(initial?.title ?: editor.seedText) }
    var subtasks by remember(editor) { mutableStateOf(initial?.subtasks.orEmpty().map { it.withRowId() }) }
    var taskIcon by remember(editor) { mutableStateOf(initial?.taskIcon ?: "") }
    var taskIconColor by remember(editor) { mutableStateOf(initial?.taskIconColor ?: "") }
    var priority by remember(editor) { mutableStateOf(initial?.priority ?: "Неважно") }
    var reminder by remember(editor) { mutableStateOf(initial?.reminder ?: false) }
    var collapsed by remember(editor) { mutableStateOf(initial?.collapse ?: false) }
    var mode by remember(editor) {
        mutableStateOf(initial?.infoType ?: if (editor.initialDate.isNotEmpty()) "execution_period" else "created_date")
    }
    var deadline by remember(editor) { mutableStateOf(initial?.deadline.orEmpty()) }
    var planned by remember(editor) { mutableStateOf(initial?.date ?: currentTime().date.legacyText()) }
    var appearanceTime by remember(editor) { mutableStateOf(initial?.appearanceTime.orEmpty()) }
    var repeatMode by remember(editor) { mutableStateOf(initial?.repeatType ?: "day") }
    var days by remember(editor) { mutableStateOf(initial?.deadlineDays.orEmpty()) }
    var relativeDeadline by remember(editor) {
        val savedRelative = initial?.deadlineDays?.trim()?.toIntOrNull()?.let { it in 0..3650 } == true
        mutableStateOf((repeating || postponed) && (savedRelative || repeating && initial?.deadline.isNullOrBlank()))
    }
    var repeatValue by remember(editor) { mutableStateOf(when (val value = initial?.repeatValue) {
        is JsonArray -> value.joinToString(", ") { it.jsonPrimitive.content }
        is JsonPrimitive -> value.content
        else -> "1"
    }) }
    var relativePeriod by remember(editor) {
        mutableStateOf(repeating && (initial?.repeatExecution != null || initial?.starts.isNullOrBlank()))
    }
    var executionDays by remember(editor) { mutableStateOf((initial?.repeatExecution?.days ?: 0).toString()) }
    var startDate by remember(editor) {
        mutableStateOf(initial?.starts?.replace(' ', 'T')?.substringBefore('T')?.takeIf(String::isNotBlank)?.let {
            runCatching { LocalDate.parse(it).legacyText() }.getOrNull()
        } ?: editor.initialDate)
    }
    var startTime by remember(editor) {
        mutableStateOf(initial?.repeatExecution?.start ?: initial?.starts?.drop(11)?.take(5)?.takeIf(String::isNotBlank)
            ?: editor.initialHour?.let { "${it.toString().padStart(2, '0')}:00" }.orEmpty())
    }
    var endTime by remember(editor) {
        mutableStateOf(initial?.repeatExecution?.end ?: initial?.ends?.drop(11)?.take(5)?.takeIf(String::isNotBlank)
            ?: editor.initialHour?.let { "${((it + 1) % 24).toString().padStart(2, '0')}:00" }.orEmpty())
    }
    var infoOpen by remember(editor) { mutableStateOf(editor.initialDate.isNotBlank() || repeating && controller.tutorial != null) }
    var attachmentsOpen by remember(editor) { mutableStateOf(false) }
    var validation by remember(editor) { mutableStateOf("") }
    val kept = remember(editor) { mutableStateListOf<Attachment>().apply { addAll(initial?.attachments.orEmpty()) } }
    val added = remember(editor) { mutableStateListOf<DraftAttachment>() }
    val edits = remember(editor) { mutableStateMapOf<String, DraftPhotoEdit>() }
    var crop by remember(editor) { mutableStateOf<DraftCrop?>(null) }
    suspend fun addFiles(files: List<LocalFile>) {
        added.addAll(files.map { file -> DraftAttachment(file, controller.platform.localAttachment(file)) })
    }
    fun pasteAttachments() = controller.work {
        val files = controller.platform.clipboardFiles()
        if (files.isEmpty()) controller.notify("В буфере обмена нет файлов.")
        else {
            addFiles(files)
            attachmentsOpen = true
        }
    }
    fun openCrop(id: String, attachment: AttachmentLink) = controller.work {
        crop = DraftCrop(id, attachment, controller.platform.attachmentFile(attachment, "preview"))
    }
    val length = remember(text) { text.count { it !in '\uDC00'..'\uDFFF' } }
    val title = when (editor.section) {
        "notes" -> if (entry == null) "Новая заметка" else "Редактирование заметки"
        "repeat_tasks" -> if (entry == null) "Новое повторяющееся дело" else "Редактирование повторяющегося дела"
        "postponed" -> if (entry == null) "Новое отложенное дело" else "Редактирование отложенного дела"
        else -> if (entry == null) "Новое дело" else "Редактирование дела"
    }
    val close = { controller.editor = null }
    fun save(confirmedToday: Boolean = false) {
        if (controller.busy || text.isBlank() || length > 1000) return
        val now = currentTime()
        val currentDate = now.date
        val plannedDate = if (postponed) legacyDate(planned) else null
        val hasPeriod = mode == "execution_period"
        val appearance = if (hasPeriod && relativePeriod) currentDate else null
        val offset = appearance?.let { date ->
            executionDays.toIntOrNull()?.takeIf { it in 0..date.daysUntil(LocalDate(9999, 12, 31)) }
        }
        val period = when {
            !hasPeriod -> null
            appearance != null -> offset?.let { appearance.plus(it, DateTimeUnit.DAY) }
            else -> legacyDate(startDate)
        }
        val periodEnd = period?.let { date ->
            val savedEnd = entry?.ends?.takeIf { end ->
                !relativePeriod && entry.starts.take(10) == date.toString() && end.drop(11).take(5) == endTime
            }?.take(10)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            executionEndDate(date, startTime, endTime, savedEnd)
        }
        validation = when {
            hasPeriod && relativePeriod && offset == null -> "Укажите число дней от появления дела (0 или больше)."
            hasPeriod && relativePeriod && periodEnd == null -> "Укажите время начала и конца выполнения."
            hasPeriod && periodEnd == null ->
                "Выберите дату и укажите время начала и конца выполнения."
            mode == "deadline" && relativeDeadline && days.trim().toIntOrNull()?.let { it in 0..3650 } != true ->
                "Введите число дней до дедлайна от 0 до 3650."
            mode == "deadline" && !relativeDeadline && legacyDate(deadline) == null -> "Выберите дедлайн."
            postponed && plannedDate == null -> "Выберите дату появления дела."
            postponed && plannedDate != null && plannedDate < currentDate ->
                "Дата появления не может быть раньше сегодняшней."
            postponed && appearanceTime.isNotEmpty() && !timeFormat.matches(appearanceTime) ->
                "Введите время появления от 00:00 до 23:59."
            else -> ""
        }
        if (validation.isNotEmpty()) return
        if (postponed && !confirmedToday && plannedDate == currentDate &&
            (appearanceTime.isEmpty() || LocalTime.parse(appearanceTime) <= now.time)) {
            val timeReached = appearanceTime.isNotEmpty()
            val warningTitle = if (timeReached) "Время появления уже наступило" else "Дата появления — сегодня"
            val action = if (entry == null) "Добавить дело?" else "Сохранить изменения?"
            val warningText = if (timeReached) {
                "Указанное время ($appearanceTime) на сегодня уже наступило. Дело появится в списке сразу. $action"
            } else {
                "Вы указали сегодняшнюю дату без времени. Дело появится в списке сразу. $action"
            }
            controller.alert = Confirmation(warningTitle, warningText) {
                save(confirmedToday = true)
            }
            return
        }
        controller.work {
            val fields = arrayOf("section" to editor.section, "group" to group,
                "copy_attachments_from" to editor.repeatSeed?.id,
                "id" to entry?.id, "text" to text, "kept" to kept.map(Attachment::id),
                "priority" to if (mode == "priority") priority else "Неважно",
                "task_icon" to taskIcon,
                "task_icon_color" to taskIconColor,
                "reminder" to reminder, "collapse" to collapsed, "subtasks" to subtasks.toFields(),
                "info_type" to mode, "deadline" to if (mode == "deadline" && !relativeDeadline) deadline else "",
                "execution_start" to if (!relativePeriod && period != null) "${period}T$startTime" else "",
                "execution_end" to if (!relativePeriod && periodEnd != null) "${periodEnd}T$endTime" else "",
                "repeat_execution" to offset?.let { jsonObject("days" to it, "start" to startTime, "end" to endTime) },
                "planned" to planned, "repeat_type" to repeatMode, "repeat_value" to repeatValue,
                "appearance_time" to appearanceTime,
                "deadline_days" to if (mode == "deadline" && relativeDeadline) days else "",
            )
            val files = added.map { it.file }
            val photoEdits = edits.toMap()
            val (addedFiles, encodedEdits) = withContext(Dispatchers.Default) {
                files.map { jsonObject("name" to it.name, "path" to it.path) } to
                    JsonObject(photoEdits.mapNotNull { (id, value) -> value.edit.json()?.let { id to it } }.toMap())
            }
            controller.update("save", *fields, "added" to addedFiles, "edits" to encodedEdits)
            close()
        }
    }

    val desktop = !controller.platform.mobile
    val shortcuts = if (desktop) Modifier.onPreviewKeyEvent { event ->
        if (controller.editor !== editor || controller.alert != null || crop != null ||
            event.isShiftPressed || event.isAltPressed || event.isMetaPressed
        ) return@onPreviewKeyEvent false

        when {
            !event.isCtrlPressed && (event.key == Key.Enter || event.key == Key.NumPadEnter) -> {
                if (event.type == KeyEventType.KeyDown) save()
                true
            }
            event.type == KeyEventType.KeyDown && event.isCtrlPressed && event.key == Key.V &&
                controller.platform.hasClipboardAttachment() -> {
                pasteAttachments()
                true
            }
            else -> false
        }
    } else Modifier
    DiaryScreen(title, close, controller.platform.mobile, modifier = shortcuts) {
        Column(Modifier.fillMaxWidth().weight(1f).diaryPanel(22).editorVerticalScroll().padding(11.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (note) Text("Введите текст заметки", style = MaterialTheme.typography.bodyLarge)
            else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (taskIcon.isEmpty()) "Введите название дела" else "Название дела",
                    Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                IconPicker(taskIcon, taskIconColor, changeColor = { taskIconColor = it }) {
                    taskIcon = it
                    if (it.isEmpty()) taskIconColor = ""
                }
            }
            DiaryField(text, { text = it; validation = "" }, if (note) "Текст заметки" else "Название дела",
                modifier = Modifier.fillMaxWidth().tutorialTarget(Tip.Title),
                multiline = true, autofocus = desktop && controller.tutorial == null, shiftEnterLineBreak = desktop)
            Text("$length/1000 символов", Modifier.padding(start = 16.dp), style = MaterialTheme.typography.bodySmall,
                color = if (length > 1000) colors.danger else colors.muted)
            EditorCheckbox(if (note) "Сворачивать заметку" else "Сворачивать дело", collapsed || length > 500, length <= 500) {
                collapsed = it
            }
            if (!note || entry == null && groups.size > 1) Choice(if (note) "Группа заметок" else "Группа дел",
                group, groups.map { it.id to it.name }, Modifier.tutorialTarget(Tip.TaskGroup)) { group = it }
            if (!note) {
                FlowRow(Modifier.tutorialTarget(Tip.Dates), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    DiaryAction("Сегодня", minHeight = 34.dp) {
                        mode = "deadline"
                        relativeDeadline = repeating
                        if (repeating) {
                            days = "0"
                            deadline = ""
                        } else {
                            deadline = currentTime().date.legacyText()
                            days = ""
                        }
                        validation = ""
                    }
                    DiaryAction("Завтра", minHeight = 34.dp) {
                        mode = "deadline"
                        relativeDeadline = repeating
                        if (repeating) {
                            days = "1"
                            deadline = ""
                        } else {
                            deadline = currentTime().date.plus(1, DateTimeUnit.DAY).legacyText()
                            days = ""
                        }
                        validation = ""
                    }
                    DiaryAction("Дата", minHeight = 34.dp) {
                        mode = "deadline"
                        relativeDeadline = repeating
                        if (repeating) deadline = "" else days = ""
                        validation = ""
                    }
                    DiaryAction("Время", minHeight = 34.dp) {
                        if (!relativePeriod && startDate.isBlank()) {
                            startDate = (if (relativeDeadline) "" else deadline).ifBlank { editor.initialDate.ifBlank {
                                if (postponed) planned else currentTime().date.legacyText()
                            } }
                        }
                        mode = "execution_period"
                        infoOpen = true
                        validation = ""
                    }
                    if (mode == "deadline" || mode == "execution_period") {
                        SymbolButton(DiarySymbol.CLOSE, "Убрать дату и время", size = 34.dp, radius = 17.dp) {
                            mode = "created_date"
                            deadline = ""
                            days = ""
                            relativeDeadline = repeating
                            startDate = ""
                            startTime = ""
                            endTime = ""
                            executionDays = "0"
                            relativePeriod = repeating
                            infoOpen = false
                            validation = ""
                        }
                    }
                    val important = mode == "priority" && priority == "Важно"
                    DiaryAction("Важно", Modifier.semantics { selected = important }, primary = important, minHeight = 34.dp) {
                        mode = if (important) "created_date" else "priority"
                        priority = if (important) "Неважно" else "Важно"
                        validation = ""
                    }
                }
            }
            if (!note) SubtaskList(controller, subtasks, repeating, editing = true) { subtasks = it }
            if (mode == "deadline" && !relativeDeadline && !note) {
                DiaryDate(deadline, { deadline = it; days = ""; validation = "" }, "Дедлайн дела")
            }
            if (repeating) {
                Choice("Тип повторения", repeatMode, listOf("day" to "Дни", "week" to "Неделя", "month" to "Месяц", "year" to "Год"),
                    Modifier.tutorialTarget(Tip.RepeatRule)) {
                    repeatMode = it
                    repeatValue = if (it == "year") "01-01" else "1"
                }
                if (repeatMode == "week") {
                    val selected = repeatValue.split(',').mapNotNull { it.trim().toIntOrNull() }.toSet()
                    FlowRow(Modifier.tutorialTarget(Tip.RepeatWeekdays), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс").forEachIndexed { index, day ->
                            val number = index + 1
                            FilterChip(selected = number in selected, onClick = {
                                val next = if (number in selected) selected - number else selected + number
                                repeatValue = next.sorted().joinToString(", ")
                            }, label = { Text(day) })
                        }
                    }
                } else DiaryField(repeatValue, { repeatValue = it }, when (repeatMode) {
                    "year" -> "День и месяц · ДД-ММ"
                    "month" -> "Число месяца"
                    else -> "Интервал в днях"
                }, numeric = repeatMode != "year")
            }
            if (mode == "deadline" && relativeDeadline && !note) {
                DiaryField(days, { days = it; validation = "" }, "Дней до дедлайна",
                    Modifier.fillMaxWidth().tutorialTarget(Tip.RepeatDeadline), numeric = true)
                Text("0 — в день появления, 1 — на следующий день",
                    style = MaterialTheme.typography.bodySmall, color = colors.muted)
            }
            if (postponed) {
                DiaryDate(planned, { planned = it; validation = "" }, "Дата появления",
                    Modifier.tutorialTarget(Tip.PostponedDate), earliest = currentTime().date)
                DiaryField(appearanceTime, {
                    appearanceTime = it
                    validation = ""
                }, "Время появления · ЧЧ:ММ (необязательно)", Modifier.fillMaxWidth().tutorialTarget(Tip.PostponedTime), clock = true)
            }
            if (!note) ControlledCategory("Детали дела", DiarySymbol.INFO_OUTLINE, infoOpen, { infoOpen = it },
                Modifier.tutorialTarget(Tip.Details)) {
                EditorCheckbox("Напоминать о деле", reminder) { reminder = it }
                if (reminder) {
                    if (!state.settings.flag("notifications_enabled")) {
                        Text("Уведомления выключены в настройках Дневника.", style = MaterialTheme.typography.bodySmall, color = colors.muted)
                    } else {
                        Text("Интервал напоминаний — ${state.reminderInterval} мин.", style = MaterialTheme.typography.bodySmall, color = colors.muted)
                        if (controller.platform.needsExactAlarmPermission) {
                            Text("Без разрешения Android может задерживать напоминания.", style = MaterialTheme.typography.bodySmall, color = colors.muted)
                            DiaryAction("Разрешить точные напоминания") { controller.platform.requestExactAlarmPermission() }
                        }
                    }
                }
                Text("Выберите дополнительную информацию о деле", style = MaterialTheme.typography.bodyLarge)
                Choice("", mode, listOf("created_date" to "Дата создания дела", "deadline" to "Дедлайн дела",
                    "priority" to "Важность дела", "execution_period" to "Период выполнения")) { mode = it; validation = "" }
                if (mode == "priority") Choice("Важность дела", priority, listOf("Неважно", "Важно", "Очень важно").map { it to it }) {
                    priority = it
                }
                if (mode == "execution_period") {
                    if (relativePeriod) {
                        DiaryField(executionDays, { executionDays = it; validation = "" }, "Дней от появления дела", numeric = true)
                        Text("0 — в день появления, 1 — на следующий день",
                            style = MaterialTheme.typography.bodySmall, color = colors.muted)
                    } else {
                        DiaryDate(startDate, { startDate = it }, "Дата выполнения")
                        if (repeating) DiaryAction("Указать в днях от появления") {
                            relativePeriod = true
                            validation = ""
                        }
                    }
                    Text("Начало выполнения")
                    DiaryField(startTime, { startTime = it; validation = "" }, "ЧЧ:ММ", clock = true)
                    Text("Конец выполнения")
                    DiaryField(endTime, { endTime = it; validation = "" }, "ЧЧ:ММ", clock = true)
                }
            }
            ControlledCategory("Вложения", DiarySymbol.ATTACH_FILE, attachmentsOpen, { attachmentsOpen = it },
                Modifier.tutorialTarget(Tip.Files)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    DiaryAction(if (controller.platform.mobile) "Прикрепить файл" else "Прикрепить файлы", icon = DiarySymbol.ATTACH_FILE) {
                        controller.work { addFiles(controller.platform.pickAttachments()) }
                    }
                    DiaryAction("Вставить из буфера", icon = DiarySymbol.CONTENT_COPY, onClick = ::pasteAttachments)
                }
                kept.forEach { file ->
                    val attachment = file.link(if (editor.repeatSeed != null) "tasks" else editor.section, checkNotNull(initial))
                    val changed = edits[file.id]
                    AttachmentRow(controller, attachment, changed?.edit?.json(), changed?.name ?: file.name,
                        openEditor = { openCrop(file.id, attachment) },
                        remove = { kept.remove(file); edits.remove(file.id) })
                }
                added.forEach { draft ->
                    val id = draft.file.path
                    val changed = edits[id]
                    AttachmentRow(controller, draft.link, changed?.edit?.json(), changed?.name ?: draft.link.name,
                        openEditor = { openCrop(id, draft.link) },
                        remove = { added.remove(draft); edits.remove(id) })
                }
            }
            if (validation.isNotEmpty()) Text(validation, color = colors.danger)
            Row(Modifier.tutorialTarget(Tip.Save), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                DiaryAction(if (entry != null) "Сохранить" else if (note) "Добавить заметку" else "Добавить дело",
                    primary = true, enabled = !controller.busy && length <= 1000) { save() }
                DiaryAction("Отмена", onClick = close)
            }
        }
    }
    crop?.let { (id, attachment, file) ->
        ImageCropDialog(controller.platform, file, edits[id]?.edit ?: PhotoEdit(), dismiss = { crop = null }) { edit ->
            val change = withContext(Dispatchers.Default) { edit.json() }
            if (change == null) edits.remove(id)
            else {
                val edited = controller.platform.attachmentFile(attachment, edit = change)
                edits[id] = DraftPhotoEdit(edited.name, edit)
            }
            crop = null
        }
    }
}

@Composable
private fun EditorCheckbox(label: String, checked: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = androidx.compose.ui.semantics.Role.Checkbox,
        onValueChange = change), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, null, enabled = enabled, modifier = Modifier.padding(vertical = 6.dp, horizontal = 4.dp))
        Text(label, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium)
    }
}

private val timeFormat = Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]")
internal fun executionEndDate(date: LocalDate, start: String, end: String, savedEnd: LocalDate? = null): LocalDate? {
    if (!timeFormat.matches(start) || !timeFormat.matches(end)) return null
    if (savedEnd != null && savedEnd > date) return savedEnd
    if (start < end) return date
    return if (end == "00:00" && start != end && date < LocalDate(9999, 12, 31)) date.plus(1, DateTimeUnit.DAY) else null
}

internal fun formatClockInput(input: TextFieldValue, previous: TextFieldValue): TextFieldValue {
    fun allowed(char: Char) = char in '0'..'9' || char == ':'
    val filtered = input.text.filter(::allowed).take(5)
    val insertColon = filtered.length > 2 && ':' !in filtered
    val formatted = when {
        insertColon -> filtered.take(2) + ":" + filtered.drop(2).take(2)
        filtered.length <= 2 || Regex("[0-9]{0,2}:[0-9]{0,2}").matches(filtered) -> filtered
        else -> return previous
    }
    if (formatted == input.text) return input

    fun mappedOffset(offset: Int): Int {
        val kept = input.text.take(offset).count(::allowed).coerceAtMost(if (insertColon) 4 else filtered.length)
        return if (insertColon && kept > 2) kept + 1 else kept
    }
    return TextFieldValue(formatted, TextRange(mappedOffset(input.selection.start), mappedOffset(input.selection.end)))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DiaryDate(value: String, change: (String) -> Unit, label: String, modifier: Modifier = Modifier,
                       earliest: LocalDate? = null) {
    var show by remember { mutableStateOf(false) }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        DiaryField(value, change, "$label · ДД-ММ-ГГГГ", Modifier.weight(1f))
        SymbolButton(DiarySymbol.CALENDAR_MONTH, "Выбрать дату", size = 40.dp, radius = 20.dp) { show = true }
    }
    if (show) DateSelection(value, { show = false }, earliest = earliest, change = change)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DateSelection(
    value: String, dismiss: () -> Unit, earliest: LocalDate? = null, title: String? = null, change: (String) -> Unit,
) {
    val colors = LocalDiaryColors.current
    val pickerColors = DatePickerDefaults.colors(containerColor = colors.dialog)
    val dates = remember(earliest) {
        val minimum = earliest?.atStartOfDayIn(TimeZone.UTC)?.toEpochMilliseconds() ?: Long.MIN_VALUE
        object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis >= minimum
            override fun isSelectableYear(year: Int) = earliest == null || year >= earliest.year
        }
    }
    val picker = rememberDatePickerState(initialSelectedDateMillis = legacyDate(value)
        ?.atStartOfDayIn(TimeZone.UTC)?.toEpochMilliseconds(), selectableDates = dates)
    DatePickerDialog(onDismissRequest = dismiss,
        modifier = Modifier.border(1.dp, colors.softBorder, DiaryDialogShape),
        shape = DiaryDialogShape,
        colors = pickerColors,
        confirmButton = { DiaryAction("Выбрать", primary = true,
            enabled = picker.selectedDateMillis?.let(dates::isSelectableDate) == true) {
            picker.selectedDateMillis?.let { change(Instant.fromEpochMilliseconds(it).toLocalDateTime(TimeZone.UTC).date.legacyText()) }
            dismiss()
        } },
        dismissButton = { DiaryAction("Отмена", onClick = dismiss) }) {
        if (title == null) DatePicker(picker, colors = pickerColors)
        else DatePicker(picker, colors = pickerColors, title = {
            Text(title, Modifier.padding(start = 24.dp, top = 16.dp), style = MaterialTheme.typography.labelLarge)
        })
    }
}

