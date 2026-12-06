package ru.diary.compose

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonObject

private const val CELL_PREVIEW_COUNT = 3
private const val HOUR_PAGE_SIZE = 40

internal data class ScheduleHour(val hour: Int, val group: String)

internal fun JsonObject.cellEntries(hour: ScheduleHour, status: String): List<JsonObject> {
    val entries = scheduleEntries(hour.hour.toString()).filter { it.value("group") == hour.group }
    return when (status) {
        "complete_first" -> entries.sortedByDescending { it.flag("completed") }
        "incomplete_first" -> entries.sortedBy { it.flag("completed") }
        else -> entries
    }
}

@Composable
internal fun DayScheduleTable(
    controller: DiaryController, state: DiaryState, groups: List<Group>, hours: JsonObject, status: String,
    day: LocalDate, add: (Int, String) -> Unit, showHour: (ScheduleHour) -> Unit, showDetails: (JsonObject) -> Unit,
) {
    if (groups.isEmpty()) return
    val colors = LocalDiaryColors.current
    val scroll = rememberScrollState()
    val occupiedGroups = remember(hours) {
        (0..23).flatMap { hours.scheduleEntries(it.toString()) }.map { it.value("group") }.toSet()
    }
    val measure = rememberTextMeasurer()
    val density = LocalDensity.current
    val heading = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val timeWidth = (maxWidth - 200.dp).coerceIn(84.dp, 104.dp)
        val groupSpace = maxWidth - timeWidth
        val minGroupWidth = groupSpace.coerceIn(180.dp, 200.dp)
        val fullWidth = (groupSpace / groups.size).coerceAtLeast(minGroupWidth)
        val widths = remember(groups, occupiedGroups, fullWidth, measure, heading, density) {
            groups.map { group ->
                if (group.id in occupiedGroups) fullWidth
                else {
                    val text = group.name.lineSequence().maxOf { measure.measure(it, heading, softWrap = false).size.width }
                    with(density) { (text * 1.1f).toDp() + 17.dp }.coerceIn(40.dp, fullWidth)
                }
            }
        }
        Column {
            Column(Modifier.horizontalScroll(scroll)) {
                Row(Modifier.height(IntrinsicSize.Min)) {
                    ScheduleCell(timeWidth, heading = true) { Text("Время", style = heading, color = colors.muted) }
                    groups.forEachIndexed { index, group ->
                        ScheduleCell(widths[index], heading = true) { Text(group.name, style = heading, color = colors.muted) }
                    }
                }
                for (hour in 0..23) {
                    val occupied = hours.scheduleEntries(hour.toString()).isNotEmpty()
                    Row(Modifier.height(IntrinsicSize.Min)) {
                        ScheduleCell(timeWidth, heading = true, dense = !occupied) {
                            Text(hourRange(hour, if (occupied) "\n" else "–"), style = heading, color = colors.muted)
                        }
                        for ((index, group) in groups.withIndex()) {
                            val slot = ScheduleHour(hour, group.id)
                            val items = hours.cellEntries(slot, status)
                            ScheduleCell(widths[index], dense = !occupied, label = "Добавить дело · ${group.name} · ${hourRange(hour)}",
                                click = { add(hour, group.id) }) {
                                for (event in items.take(CELL_PREVIEW_COUNT)) key(event.value("task_id")) {
                                    CalendarEntry(controller, state, event, compactCell = true, day = day, showDetails = { showDetails(event) })
                                }
                                if (items.size > CELL_PREVIEW_COUNT) {
                                    TextButton(onClick = { showHour(slot) }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                                        Text("Ещё ${items.size - CELL_PREVIEW_COUNT}", color = colors.text)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (!colors.mobile && scroll.maxValue in 1 until Int.MAX_VALUE) ScheduleHorizontalScrollbar(scroll)
        }
    }
}

@Composable
private fun ScheduleCell(
    width: Dp, heading: Boolean = false, dense: Boolean = false, label: String? = null,
    click: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalDiaryColors.current
    val fill = when {
        colors.glass == "none" -> if (heading) colors.background else colors.surface
        heading -> colors.background.copy(alpha = .56f)
        else -> colors.surface.copy(alpha = .42f)
    }
    val clickable = if (click == null) Modifier else Modifier.clickable(onClickLabel = label, onClick = click)
    Column(Modifier.width(width).fillMaxHeight().background(fill).border(.5.dp, colors.softBorder)
        .then(clickable).padding(horizontal = if (dense) 6.dp else 8.dp, vertical = if (dense) 4.dp else 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
}

@Composable
private fun ScheduleHorizontalScrollbar(scroll: ScrollState) {
    val colors = LocalDiaryColors.current
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 4.dp).height(10.dp)) {
        val fraction = scroll.viewportSize.toFloat() / (scroll.viewportSize + scroll.maxValue.toFloat())
        val thumbWidth = (maxWidth * fraction).coerceIn(minOf(28.dp, maxWidth), maxWidth)
        val travel = maxWidth - thumbWidth
        val offset = travel * (scroll.value.toFloat() / scroll.maxValue)
        val travelPx = with(LocalDensity.current) { travel.toPx() }
        val drag = rememberDraggableState { delta ->
            if (travelPx > 0) scroll.dispatchRawDelta(delta * scroll.maxValue / travelPx)
        }
        Spacer(Modifier.fillMaxWidth().height(5.dp).align(Alignment.Center).background(colors.softBorder, CircleShape))
        Spacer(Modifier.offset(x = offset).width(thumbWidth).fillMaxHeight()
            .background(colors.muted, CircleShape).draggable(drag, Orientation.Horizontal))
    }
}

@Composable
internal fun ScheduleHourDialog(
    controller: DiaryController, state: DiaryState, day: LocalDate, hour: ScheduleHour, group: String,
    events: List<JsonObject>, dismiss: () -> Unit, showDetails: (JsonObject) -> Unit,
) {
    val colors = LocalDiaryColors.current
    var page by remember(hour, day) { mutableIntStateOf(0) }
    val lastPage = ((events.size - 1) / HOUR_PAGE_SIZE).coerceAtLeast(0)
    LaunchedEffect(lastPage) { page = page.coerceAtMost(lastPage) }
    val first = page.coerceAtMost(lastPage) * HOUR_PAGE_SIZE
    val visible = events.drop(first).take(HOUR_PAGE_SIZE)
    AlertDialog(
        onDismissRequest = dismiss, containerColor = colors.surface,
        title = { Text("$group · ${hourRange(hour.hour)} · ${day.legacyText().replace('-', '.')}") },
        text = {
            Column(Modifier.heightIn(max = 470.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                key(first) {
                    LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(visible, key = { it.value("task_id") }) { event ->
                            CalendarEntry(controller, state, event, day = day, showDetails = { showDetails(event) }, openParent = dismiss)
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    SymbolButton(DiarySymbol.CHEVRON_LEFT, "Предыдущие дела", enabled = page > 0) { page-- }
                    Text(if (visible.isEmpty()) "Нет дел" else "${first + 1}–${first + visible.size} из ${events.size}",
                        Modifier.padding(horizontal = 10.dp), style = MaterialTheme.typography.bodySmall, color = colors.muted)
                    SymbolButton(DiarySymbol.CHEVRON_RIGHT, "Следующие дела", enabled = page < lastPage) { page++ }
                }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("Закрыть") } },
    )
}

private fun hourRange(hour: Int, separator: String = "–"): String =
    "${hour.toString().padStart(2, '0')}:00$separator${(hour + 1).toString().padStart(2, '0')}:00"
