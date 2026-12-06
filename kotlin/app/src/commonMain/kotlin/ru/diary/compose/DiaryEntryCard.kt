package ru.diary.compose

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.toInstant
import kotlin.time.Clock

@Composable
internal fun EntryCard(
    controller: DiaryController, entry: Entry, section: String, animate: Boolean,
    sourceGroup: String? = null, showCreatedDate: Boolean = true, onReorder: ((Int) -> Unit)? = null,
) {
    val colors = LocalDiaryColors.current
    val mobile = controller.platform.mobile
    val isTask = section == "tasks"
    val alpha by animateFloatAsState(if (entry.status) .6f else 1f, tween(if (animate) 160 else 0), label = "Выполнение")
    var expanded by rememberSaveable(entry.id, entry.collapse) { mutableStateOf(!entry.collapse) }
    val reorder by rememberUpdatedState(onReorder)
    val drag = if (onReorder == null) Modifier else Modifier.pointerInput(entry.id) {
        var amount = 0f
        detectDragGesturesAfterLongPress(onDragStart = { amount = 0f }, onDragEnd = {
            val distance = dragSteps(amount, (if (mobile) 62 else 78).dp.toPx(), 24.dp.toPx())
            if (distance != 0) reorder?.invoke(distance)
        }) { change, delta -> change.consume(); amount += delta.y }
    }

    Row(Modifier.fillMaxWidth().alpha(alpha)
        .diaryPanel(if (colors.glass == "none") 14 else 26, taskCard = isTask)
        .then(if (animate && entry.collapse) Modifier.animateContentSize() else Modifier)
        .padding(if (mobile) 6.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (mobile) 4.dp else 10.dp)) {
        if (!mobile) EntryMenu(controller, entry, section)
        if (isTask) {
            Box(Modifier.size(40.dp).toggleable(entry.status, role = Role.Checkbox,
                onValueChange = { controller.perform("toggle", "id" to entry.id, "completed" to it) })
                .semantics { contentDescription = "Отметить выполнение" }, contentAlignment = Alignment.Center) {
                MaterialGlyph(if (entry.status) DiarySymbol.CHECK_CIRCLE else DiarySymbol.RADIO_BUTTON_UNCHECKED, 22.dp,
                    if (entry.status) colors.success else colors.muted)
            }
        }
        if (mobile && entry.attachments.isNotEmpty()) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    EntryWords(entry, section, sourceGroup, showCreatedDate, expanded, { expanded = !expanded }, Modifier.weight(1f).then(drag))
                    EntryMenu(controller, entry, section)
                }
                EntryAttachments(controller, section, entry)
            }
        } else {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                EntryWords(entry, section, sourceGroup, showCreatedDate, expanded, { expanded = !expanded }, Modifier.then(drag))
                if (entry.attachments.isNotEmpty()) EntryAttachments(controller, section, entry)
            }
            if (mobile) EntryMenu(controller, entry, section)
        }
    }
}

@Composable
private fun EntryWords(
    entry: Entry, section: String, sourceGroup: String?, showCreatedDate: Boolean,
    expanded: Boolean, toggleExpanded: () -> Unit, modifier: Modifier,
) {
    val colors = LocalDiaryColors.current
    Column(modifier.padding(vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(if (colors.mobile) 3.dp else 6.dp)) {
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
            "deadline" -> if (entry.deadline.isNotBlank()) {
                TaskBadge(DiarySymbol.SCHEDULE, "До ${entry.deadline}", deadlineColor(legacyDate(entry.deadline), colors))
            }
            "priority" -> PriorityBadge(entry.priority)
            "execution_period" -> ExecutionBadge(entry)
        }
        if (section == "repeat_tasks") {
            val repeat = when (entry.repeatType) {
                "week" -> "Дни недели: ${entry.repeatValue.toString().removePrefix("[").removeSuffix("]").replace(",", ", ")}"
                "month" -> "Каждый месяц, ${entry.repeatValue}-го числа"
                "year" -> "Каждый год, ${entry.repeatValue.toString().trim('"')}"
                else -> if (entry.repeatValue.toString() == "1") "Каждый день" else "Каждые ${entry.repeatValue} дн."
            }
            TaskBadge(DiarySymbol.REPEAT, repeat, colors.muted)
            if (entry.disabled) TaskBadge(DiarySymbol.PAUSE, "Повтор отключён", colors.warning)
        }
        if (section == "postponed" && entry.date.isNotBlank()) TaskBadge(DiarySymbol.TODAY, "Появится ${entry.date}", colors.muted)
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
    val scope = rememberCoroutineScope()
    Box(Modifier.padding(end = if (controller.platform.mobile) 6.dp else 0.dp)) {
        SymbolButton(DiarySymbol.MORE_VERT, if (section == "notes") "Действия с заметкой" else "Действия с делом",
            size = size) { open = true }
        DropdownMenu(open, { open = false }, containerColor = LocalDiaryColors.current.surface) {
            fun close(action: () -> Unit) { open = false; action() }
            MenuAction("Редактировать", DiarySymbol.EDIT) {
                close { beforeChange(); controller.editor = EditorData(section, entry.group, entry) }
            }
            MenuAction("Скопировать", DiarySymbol.CONTENT_COPY) { close { scope.launch { controller.platform.copyText(entry.title) } } }
            if (section == "tasks") MenuAction("Сделать повторяющимися", DiarySymbol.REPEAT) {
                close { beforeChange(); controller.editor = EditorData("repeat_tasks", entry.group, seedText = entry.title) }
            }
            if (section == "repeat_tasks") MenuAction(if (entry.disabled) "Включить повтор" else "Отключить повтор",
                if (entry.disabled) DiarySymbol.PLAY_ARROW else DiarySymbol.PAUSE) {
                close { controller.perform("repeat_disabled", "id" to entry.id, "disabled" to !entry.disabled) }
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
}

@Composable
internal fun MenuAction(label: String, icon: DiarySymbol, click: () -> Unit) {
    DropdownMenuItem(text = { Text(label) }, leadingIcon = { MaterialGlyph(icon, 18.dp) }, onClick = click)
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
        style = if (colors.mobile) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
        textDecoration = if (strike) TextDecoration.LineThrough else null)
}
