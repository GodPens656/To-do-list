package ru.diary.compose

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlin.math.PI
import kotlin.math.sin
import kotlin.time.Clock

private val weekdayAbbreviations = listOf("ПН", "ВТ", "СР", "ЧТ", "ПТ", "СБ", "ВС")

internal val LocalTaskCompletions = compositionLocalOf<Map<String, State<Float>>> { emptyMap() }

// Keep the clock outside lazy rows so scrolling a card off screen cannot strand it in place.
@Composable
internal fun rememberTaskCompletions(tasks: List<Entry>, motion: Boolean): Map<String, State<Float>> {
    if (!motion) return emptyMap()
    val unfinished = remember(tasks) { tasks.filterNot { it.status }.mapTo(mutableSetOf()) { it.id } }
    var waiting by remember { mutableStateOf<Set<String>>(unfinished) }
    val completing = remember(tasks, waiting) { tasks.filter { it.status && it.id in waiting }.map { it.id } }
    val next = remember(unfinished, completing) { if (completing.isEmpty()) unfinished else unfinished + completing }
    SideEffect { waiting = next }
    if (completing.isEmpty()) return emptyMap()

    val progress = mutableMapOf<String, State<Float>>()
    for (id in completing) key(id) {
        progress[id] = completionAnimation { waiting = waiting - id }
    }
    return progress
}

@Composable
internal fun completionAnimation(onFinished: () -> Unit): State<Float> {
    val animation = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        animation.animateTo(1f, tween(420, easing = LinearEasing))
        onFinished()
    }
    return animation.asState()
}

internal fun Modifier.completionHighlight(progress: State<Float>?, tint: Color): Modifier {
    if (progress == null) return this
    return drawBehind {
        val fraction = progress.value
        val peak = size.width * (fraction * 1.6f - .3f)
        val halfWidth = size.width * .6f
        drawRect(Brush.horizontalGradient(
            listOf(tint.copy(alpha = 0f), tint.copy(alpha = .18f * sin(PI * fraction).toFloat()), tint.copy(alpha = 0f)),
            startX = peak - halfWidth, endX = peak + halfWidth,
        ))
    }
}

@Composable
internal fun EntryCard(
    controller: DiaryController, entry: Entry, section: String, animate: Boolean,
    sourceGroup: String? = null, showCreatedDate: Boolean = true,
) {
    val mobile = controller.platform.mobile
    val isTask = section == "tasks"
    val completion = if (isTask && animate) LocalTaskCompletions.current[entry.id] else null
    var expanded by rememberSaveable(entry.id, entry.collapse) { mutableStateOf(!entry.collapse) }
    val card = when (section) {
        "repeat_tasks" -> Modifier.tutorialTarget(Tip.RepeatCard)
        "postponed" -> Modifier.tutorialTarget(Tip.PostponedCard)
        else -> Modifier
    }
    Row(card.fillMaxWidth()
        .diaryPanel(16, taskCard = isTask)
        .completionHighlight(completion, LocalDiaryColors.current.success)
        .then(if (animate && entry.collapse) Modifier.animateContentSize(tween(190)) else Modifier)
        .padding(horizontal = if (mobile) 4.dp else 12.dp, vertical = if (mobile) 4.dp else 8.dp),
        verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(if (mobile) 4.dp else 10.dp)) {
        val controlSize = if (mobile) 48.dp else 40.dp
        if (section != "notes") TaskIcon(entry, controlSize)
        if (isTask) {
            CompletionControl(entry.status, animate, controlSize, completion) {
                controller.completeTask(entry, it)
            }
        }
        if (entry.subtasks.isNotEmpty() || mobile && entry.attachments.isNotEmpty()) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    EntryWords(entry, section, sourceGroup, showCreatedDate, expanded, { expanded = !expanded },
                        Modifier.weight(1f), controlSize)
                    EntryMenu(controller, entry, section, size = controlSize)
                }
                if (entry.subtasks.isNotEmpty()) {
                    key(entry.id) {
                        val save: suspend (List<Subtask>) -> Unit = { items ->
                            controller.update("subtasks", "section" to section, "id" to entry.id, "subtasks" to items.toFields())
                        }
                        SubtaskList(controller, entry.subtasks, section == "repeat_tasks", reorder = save) { items ->
                            controller.work { save(items) }
                        }
                    }
                }
                if (entry.attachments.isNotEmpty()) EntryAttachments(controller, section, entry)
            }
        } else {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                EntryWords(entry, section, sourceGroup, showCreatedDate, expanded, { expanded = !expanded }, Modifier, controlSize)
                if (entry.attachments.isNotEmpty()) EntryAttachments(controller, section, entry)
            }
            EntryMenu(controller, entry, section, size = controlSize)
        }
    }
}

@Composable
internal fun CompletionControl(
    checked: Boolean, motion: Boolean, size: Dp, completion: State<Float>? = null,
    description: String = "Отметить выполнение", change: (Boolean) -> Unit,
) {
    val colors = LocalDiaryColors.current
    val progress by animateFloatAsState(if (checked) 1f else 0f, if (motion) tween(150) else snap(), label = "Отметка дела")
    Box(Modifier.size(size).clip(CircleShape).toggleable(checked, role = Role.Checkbox, onValueChange = change)
        .semantics { contentDescription = description }
        .drawBehind {
            if (completion != null) {
                val t = completion.value
                drawCircle(colors.success.copy(alpha = .6f * (1f - t)), radius = (10 + 10 * t).dp.toPx(),
                    style = Stroke(1.5.dp.toPx()))
            }
        }, contentAlignment = Alignment.Center) {
        val pulse = if (completion == null) Modifier else Modifier.graphicsLayer {
            scaleX = 1f + .22f * sin(PI * (completion.value * 1.6f).coerceAtMost(1f)).toFloat()
            scaleY = scaleX
        }
        Box(Modifier.size(21.dp).then(pulse).drawBehind {
            val stroke = 1.5.dp.toPx()
            drawCircle(colors.muted, radius = (this.size.minDimension - stroke) / 2, style = Stroke(stroke))
            drawCircle(colors.success.copy(alpha = progress), radius = this.size.minDimension / 2)
        }, contentAlignment = Alignment.Center) {
            MaterialGlyph(DiarySymbol.CHECK, 15.dp, colors.surface.copy(alpha = progress))
        }
    }
}

@Composable
private fun EntryWords(
    entry: Entry, section: String, sourceGroup: String?, showCreatedDate: Boolean,
    expanded: Boolean, toggleExpanded: () -> Unit, modifier: Modifier, controlSize: Dp,
) {
    val colors = LocalDiaryColors.current
    Column(modifier.heightIn(min = controlSize).padding(start = if (section == "tasks") 0.dp else 12.dp, top = 7.dp, bottom = 7.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
        LinkedText(entry.title, maxLines = if (expanded) Int.MAX_VALUE else 3, strike = entry.status)
        if (entry.collapse) {
            Row(Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = toggleExpanded)
                .padding(horizontal = 6.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MaterialGlyph(if (expanded) DiarySymbol.KEYBOARD_ARROW_UP else DiarySymbol.EXPAND_MORE, 16.dp)
                Text(if (expanded) "Свернуть" else "Развернуть", style = MaterialTheme.typography.bodySmall)
            }
        }
        if (section != "notes" || entry.infoType == "created_date") when (entry.infoType) {
            "created_date" -> if (showCreatedDate && entry.created.isNotBlank()) {
                Text("Создано: ${entry.created}", style = MaterialTheme.typography.bodySmall, color = colors.muted)
            }
            "deadline" -> {
                val days = entry.deadlineDays.trim().toIntOrNull()?.takeIf {
                    (section == "repeat_tasks" || section == "postponed") && it in 0..3650
                }
                if (days != null) {
                    val label = when (days) {
                        0 -> "В день появления"
                        1 -> "На следующий день"
                        else -> "Через $days дн. после появления"
                    }
                    TaskBadge(DiarySymbol.SCHEDULE, label, colors.muted)
                } else if (entry.deadline.isNotBlank()) {
                    TaskBadge(DiarySymbol.SCHEDULE, "На ${entry.deadline}", deadlineColor(legacyDate(entry.deadline), colors))
                }
            }
            "priority" -> PriorityBadge(entry.priority)
            "execution_period" -> ExecutionBadge(entry)
        }
        if (section == "repeat_tasks") {
            val repeat = when (entry.repeatType) {
                "week" -> {
                    val value = entry.repeatValue
                    val days = (value as? JsonArray) ?: listOf(value)
                    val labels = days.mapNotNull { day ->
                        (day as? JsonPrimitive)?.intOrNull?.let { weekdayAbbreviations.getOrNull(it - 1) }
                    }
                    "Дни недели: ${labels.joinToString(", ")}"
                }
                "month" -> "Каждый месяц, ${entry.repeatValue}-го числа"
                "year" -> "Каждый год, ${entry.repeatValue.toString().trim('"')}"
                else -> if (entry.repeatValue.toString() == "1") "Каждый день" else "Каждые ${entry.repeatValue} дн."
            }
            TaskBadge(DiarySymbol.REPEAT, repeat, colors.muted)
            if (entry.disabled) {
                val label = if (entry.pausedUntil.isEmpty()) "Повтор отключён" else "Пауза до ${entry.pausedUntil}"
                TaskBadge(DiarySymbol.PAUSE, label, colors.warning)
            }
        }
        if (section == "postponed" && entry.date.isNotBlank()) {
            TaskBadge(DiarySymbol.TODAY, "Появится ${entry.date} ${entry.appearanceTime}".trimEnd(), colors.muted)
        }
        if (sourceGroup != null) TaskBadge(DiarySymbol.FOLDER, sourceGroup, colors.muted)
    }
}

internal fun deadlineColor(deadline: LocalDate?, colors: DiaryColors): Color {
    val days = deadline?.let { today().daysUntil(it) } ?: return colors.muted
    return when {
        days <= 1 -> colors.danger
        days == 2 -> colors.warning
        days == 3 -> colors.success
        else -> colors.muted
    }
}

@Composable
internal fun PriorityBadge(priority: String) {
    val colors = LocalDiaryColors.current
    val color = when (priority) {
        "Очень важно" -> colors.danger
        "Важно" -> colors.warning
        else -> colors.success
    }
    TaskBadge(DiarySymbol.FLAG_OUTLINED, priority, color)
}

@Composable
internal fun TaskBadge(icon: DiarySymbol, label: String, color: Color) {
    Row(Modifier.background(color.copy(alpha = .08f), RoundedCornerShape(6.dp))
        .padding(horizontal = 7.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        MaterialGlyph(icon, 13.dp, color)
        Text(label, style = MaterialTheme.typography.bodySmall, color = color)
    }
}

@Composable
private fun ExecutionBadge(entry: Entry) {
    entry.repeatExecution?.let { period ->
        val date = when (period.days) {
            0 -> "В день появления"
            1 -> "На следующий день"
            else -> "Через ${period.days} дн. после появления"
        }
        TaskBadge(DiarySymbol.CALENDAR_MONTH, "$date · ${period.start}–${period.end}", LocalDiaryColors.current.muted)
        return
    }
    val start = remember(entry.starts) { runCatching { LocalDateTime.parse(entry.starts.replace(' ', 'T')) }.getOrNull() }
    val end = remember(entry.ends) { runCatching { LocalDateTime.parse(entry.ends.replace(' ', 'T')) }.getOrNull() }
    if (start == null || end == null) return
    val tone = executionPeriodTone(start, end)
    val first = start.time.toString().take(5)
    val last = end.time.toString().take(5)
    val date = start.date.legacyText()
    TaskBadge(DiarySymbol.CALENDAR_MONTH, if (start.date == end.date) "$date · $first–$last"
        else "$date $first – ${end.date.legacyText()} $last", tone)
}

@Composable
internal fun executionPeriodTone(start: LocalDateTime, end: LocalDateTime): Color {
    val colors = LocalDiaryColors.current
    val tone by produceState(colors.muted, start, end, colors) {
        val zone = TimeZone.currentSystemDefault()
        val begin = start.toInstant(zone)
        val duration = end.toInstant(zone) - begin
        val transitions = listOf(begin to colors.success, begin + duration / 2 to colors.warning, begin + duration * .8 to colors.danger)
        for ((instant, color) in transitions) {
            val wait = instant - Clock.System.now()
            if (wait.isPositive()) delay(wait.inWholeMilliseconds.coerceAtLeast(1))
            value = color
        }
    }
    return tone
}

@Composable
internal fun EntryMenu(controller: DiaryController, entry: Entry, section: String, size: Dp = 40.dp,
                       beforeChange: () -> Unit = {}) {
    var open by remember { mutableStateOf(false) }
    var pickResumeDate by rememberSaveable(entry.id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Box {
        SymbolButton(DiarySymbol.MORE_VERT, if (section == "notes") "Действия с заметкой" else "Действия с делом",
            size = size, fill = Color.Transparent, tint = LocalDiaryColors.current.muted) { open = true }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            shape = DiaryMenuShape,
            containerColor = LocalDiaryColors.current.surface,
        ) {
            fun close(action: () -> Unit) { open = false; action() }
            MenuAction("Редактировать", DiarySymbol.EDIT) {
                close { beforeChange(); controller.editor = EditorData(section, entry.group, entry) }
            }
            MenuAction("Скопировать", DiarySymbol.CONTENT_COPY) { close { scope.launch { controller.platform.copyText(entry.title) } } }
            if (section == "tasks") {
                val template = controller.state?.repeats?.firstOrNull { it.id == entry.repeatTemplateId }
                val label = if (template == null) "Сделать повторяющимися" else "Изменить повторяющееся"
                MenuAction(label, DiarySymbol.REPEAT) {
                    close {
                        beforeChange()
                        controller.editor = if (template == null) entry.repeatEditor(today())
                            else EditorData("repeat_tasks", template.group, template)
                    }
                }
            }
            if (section == "repeat_tasks") {
                MenuAction("Повторить сегодня", DiarySymbol.REPEAT) {
                    close { controller.perform("repeat_today", "id" to entry.id) }
                }
                val pauseLabel = when {
                    entry.pausedUntil.isNotEmpty() -> "Изменить дату паузы"
                    entry.disabled -> "Возобновить с даты…"
                    else -> "Отключить до даты…"
                }
                MenuAction(pauseLabel, DiarySymbol.CALENDAR_MONTH) { close { pickResumeDate = true } }
                MenuAction(if (entry.disabled) "Включить повтор" else "Отключить повтор",
                    if (entry.disabled) DiarySymbol.PLAY_ARROW else DiarySymbol.PAUSE) {
                    close { controller.perform("repeat_disabled", "id" to entry.id, "disabled" to !entry.disabled) }
                }
            }
            if (section == "tasks") {
                controller.state?.groups?.firstOrNull { it.id == entry.group && it.type == "tasks" }?.let { group ->
                    MenuAction("Удалить выполненное", DiarySymbol.DELETE) {
                        close {
                            beforeChange()
                            controller.confirmTaskDeletion("Удалить все выполненные дела", group, true)
                        }
                    }
                }
            }
            MenuAction("Удалить", DiarySymbol.DELETE) {
                close {
                    beforeChange()
                    controller.alert = Confirmation("Удалить запись?", entry.title) {
                        controller.perform("delete", "section" to section, "group" to entry.group, "id" to entry.id)
                    }
                }
            }
        }
    }
    if (pickResumeDate) {
        val tomorrow = today().plus(1, DateTimeUnit.DAY)
        DateSelection(entry.pausedUntil.ifEmpty { tomorrow.legacyText() }, { pickResumeDate = false },
            earliest = tomorrow, title = "Дата возобновления повторов") { date ->
            controller.perform("repeat_disabled", "id" to entry.id, "disabled" to true, "until" to date)
        }
    }
}

@Composable
internal fun MenuAction(label: String, icon: DiarySymbol, click: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label) },
        leadingIcon = { MaterialGlyph(icon, 18.dp) },
        onClick = click,
        modifier = DiaryMenuItemModifier,
    )
}

@Composable
internal fun EntryAttachments(controller: DiaryController, section: String, entry: Entry) {
    for (file in entry.attachments) {
        val attachment = file.link(section, entry)
        AttachmentRow(controller, attachment)
    }
}

private val linkPattern = Regex("""(?<![\w@])(?:https?://|www\.)[^\s<>"'«»]+""", RegexOption.IGNORE_CASE)

@Composable
internal fun LinkedText(text: String, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE, strike: Boolean = false) {
    val colors = LocalDiaryColors.current
    val linkColor = if (colors.dark) Color(0xff60a5fa) else Color(0xff2563eb)
    val annotated = remember(text, linkColor) {
        buildAnnotatedString {
            var offset = 0
            for (match in linkPattern.findAll(text)) {
                var label = match.value.trimEnd('.', ',', ';', ':', '!', '?', '…')
                for ((close, open) in listOf(')' to '(', ']' to '[', '}' to '{')) {
                    while (label.endsWith(close) && label.count { it == close } > label.count { it == open }) label = label.dropLast(1)
                }
                append(text.substring(offset, match.range.first))
                val url = if (label.startsWith("www.", true)) "https://$label" else label
                withLink(LinkAnnotation.Url(url, TextLinkStyles(style = SpanStyle(color = linkColor)))) { append(label) }
                offset = match.range.first + label.length
            }
            append(text.substring(offset))
        }
    }
    Text(annotated, modifier, maxLines = maxLines, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium,
        color = if (strike) colors.muted else Color.Unspecified,
        style = if (colors.mobile) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
        textDecoration = if (strike) TextDecoration.LineThrough else null)
}
