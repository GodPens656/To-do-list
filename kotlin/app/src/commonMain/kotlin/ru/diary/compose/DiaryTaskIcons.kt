package ru.diary.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import diary.app.generated.resources.*
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource

internal data class TaskSymbol(val key: String, val label: String, val image: DrawableResource)

// Persist stable Material Symbols names, independent of order and translated labels.
private val taskGroups = listOf(
    "Дом и быт" to listOf(
        TaskSymbol("home", "Дом", Res.drawable.task_home),
        TaskSymbol("cleaning_services", "Уборка", Res.drawable.task_cleaning_services),
        TaskSymbol("local_laundry_service", "Стирка", Res.drawable.task_local_laundry_service),
        TaskSymbol("delete", "Мусор", Res.drawable.task_delete),
        TaskSymbol("build", "Ремонт", Res.drawable.task_build),
        TaskSymbol("pets", "Питомцы", Res.drawable.task_pets),
        TaskSymbol("local_florist", "Растения", Res.drawable.task_local_florist),
        TaskSymbol("bed", "Сон", Res.drawable.task_bed),
        TaskSymbol("shower", "Душ", Res.drawable.task_shower),
        TaskSymbol("chair", "Мебель", Res.drawable.task_chair),
        TaskSymbol("key", "Ключи", Res.drawable.task_key),
        TaskSymbol("iron", "Глажка", Res.drawable.task_iron),
        TaskSymbol("family_restroom", "Семья", Res.drawable.task_family_restroom),
        TaskSymbol("child_care", "Дети", Res.drawable.task_child_care),
        TaskSymbol("handyman", "Инструменты", Res.drawable.task_handyman),
    ),
    "Работа и учёба" to listOf(
        TaskSymbol("work", "Работа", Res.drawable.task_work),
        TaskSymbol("school", "Учёба", Res.drawable.task_school),
        TaskSymbol("menu_book", "Чтение", Res.drawable.task_menu_book),
        TaskSymbol("code", "Код", Res.drawable.task_code),
        TaskSymbol("laptop_mac", "Ноутбук", Res.drawable.task_laptop_mac),
        TaskSymbol("edit", "Письмо", Res.drawable.task_edit),
        TaskSymbol("description", "Документ", Res.drawable.task_description),
        TaskSymbol("folder", "Папка", Res.drawable.task_folder),
        TaskSymbol("print", "Печать", Res.drawable.task_print),
        TaskSymbol("calculate", "Математика", Res.drawable.task_calculate),
        TaskSymbol("science", "Наука", Res.drawable.task_science),
        TaskSymbol("translate", "Языки", Res.drawable.task_translate),
        TaskSymbol("bar_chart", "Статистика", Res.drawable.task_bar_chart),
        TaskSymbol("assignment", "Задание", Res.drawable.task_assignment),
        TaskSymbol("lightbulb", "Идея", Res.drawable.task_lightbulb),
    ),
    "Планы и общение" to listOf(
        TaskSymbol("event", "Событие", Res.drawable.task_event),
        TaskSymbol("alarm", "Будильник", Res.drawable.task_alarm),
        TaskSymbol("groups", "Встреча", Res.drawable.task_groups),
        TaskSymbol("call", "Звонок", Res.drawable.task_call),
        TaskSymbol("mail", "Почта", Res.drawable.task_mail),
        TaskSymbol("chat", "Чат", Res.drawable.task_chat),
        TaskSymbol("videocam", "Видеозвонок", Res.drawable.task_videocam),
        TaskSymbol("notifications", "Напоминание", Res.drawable.task_notifications),
        TaskSymbol("schedule", "Время", Res.drawable.task_schedule),
        TaskSymbol("timer", "Таймер", Res.drawable.task_timer),
        TaskSymbol("checklist", "Список", Res.drawable.task_checklist),
        TaskSymbol("flag", "Цель", Res.drawable.task_flag),
        TaskSymbol("star", "Звезда", Res.drawable.task_star),
        TaskSymbol("priority_high", "Важно", Res.drawable.task_priority_high),
        TaskSymbol("repeat", "Повтор", Res.drawable.task_repeat),
    ),
    "Здоровье и спорт" to listOf(
        TaskSymbol("favorite", "Здоровье", Res.drawable.task_favorite),
        TaskSymbol("medication", "Лекарства", Res.drawable.task_medication),
        TaskSymbol("local_hospital", "Больница", Res.drawable.task_local_hospital),
        TaskSymbol("dentistry", "Стоматолог", Res.drawable.task_dentistry),
        TaskSymbol("water_drop", "Вода", Res.drawable.task_water_drop),
        TaskSymbol("self_improvement", "Медитация", Res.drawable.task_self_improvement),
        TaskSymbol("fitness_center", "Спорт", Res.drawable.task_fitness_center),
        TaskSymbol("directions_run", "Бег", Res.drawable.task_directions_run),
        TaskSymbol("directions_walk", "Прогулка", Res.drawable.task_directions_walk),
        TaskSymbol("directions_bike", "Велосипед", Res.drawable.task_directions_bike),
        TaskSymbol("pool", "Плавание", Res.drawable.task_pool),
        TaskSymbol("sports_soccer", "Футбол", Res.drawable.task_sports_soccer),
        TaskSymbol("sports_basketball", "Баскетбол", Res.drawable.task_sports_basketball),
        TaskSymbol("sports_tennis", "Теннис", Res.drawable.task_sports_tennis),
        TaskSymbol("monitor_weight", "Вес", Res.drawable.task_monitor_weight),
    ),
    "Еда и покупки" to listOf(
        TaskSymbol("shopping_cart", "Покупки", Res.drawable.task_shopping_cart),
        TaskSymbol("restaurant", "Еда", Res.drawable.task_restaurant),
        TaskSymbol("local_cafe", "Кофе", Res.drawable.task_local_cafe),
        TaskSymbol("grocery", "Фрукты", Res.drawable.task_grocery),
        TaskSymbol("bakery_dining", "Выпечка", Res.drawable.task_bakery_dining),
        TaskSymbol("local_pizza", "Пицца", Res.drawable.task_local_pizza),
        TaskSymbol("cake", "Торт", Res.drawable.task_cake),
        TaskSymbol("cooking", "Готовка", Res.drawable.task_cooking),
        TaskSymbol("storefront", "Магазин", Res.drawable.task_storefront),
        TaskSymbol("checkroom", "Одежда", Res.drawable.task_checkroom),
        TaskSymbol("payments", "Финансы", Res.drawable.task_payments),
        TaskSymbol("credit_card", "Банковская карта", Res.drawable.task_credit_card),
        TaskSymbol("savings", "Накопления", Res.drawable.task_savings),
        TaskSymbol("receipt_long", "Счета", Res.drawable.task_receipt_long),
        TaskSymbol("local_shipping", "Доставка", Res.drawable.task_local_shipping),
    ),
    "Поездки" to listOf(
        TaskSymbol("directions_car", "Автомобиль", Res.drawable.task_directions_car),
        TaskSymbol("flight", "Поездка", Res.drawable.task_flight),
        TaskSymbol("train", "Поезд", Res.drawable.task_train),
        TaskSymbol("directions_bus", "Автобус", Res.drawable.task_directions_bus),
        TaskSymbol("subway", "Метро", Res.drawable.task_subway),
        TaskSymbol("local_taxi", "Такси", Res.drawable.task_local_taxi),
        TaskSymbol("two_wheeler", "Мотоцикл", Res.drawable.task_two_wheeler),
        TaskSymbol("sailing", "Парусник", Res.drawable.task_sailing),
        TaskSymbol("local_gas_station", "Заправка", Res.drawable.task_local_gas_station),
        TaskSymbol("local_parking", "Парковка", Res.drawable.task_local_parking),
        TaskSymbol("map", "Карта", Res.drawable.task_map),
        TaskSymbol("location_on", "Место", Res.drawable.task_location_on),
        TaskSymbol("luggage", "Багаж", Res.drawable.task_luggage),
        TaskSymbol("hotel", "Отель", Res.drawable.task_hotel),
        TaskSymbol("confirmation_number", "Билет", Res.drawable.task_confirmation_number),
    ),
    "Увлечения и праздники" to listOf(
        TaskSymbol("palette", "Творчество", Res.drawable.task_palette),
        TaskSymbol("music_note", "Музыка", Res.drawable.task_music_note),
        TaskSymbol("sports_esports", "Игры", Res.drawable.task_sports_esports),
        TaskSymbol("photo_camera", "Фото", Res.drawable.task_photo_camera),
        TaskSymbol("movie", "Кино", Res.drawable.task_movie),
        TaskSymbol("headphones", "Наушники", Res.drawable.task_headphones),
        TaskSymbol("mic", "Микрофон", Res.drawable.task_mic),
        TaskSymbol("piano", "Пианино", Res.drawable.task_piano),
        TaskSymbol("theater_comedy", "Театр", Res.drawable.task_theater_comedy),
        TaskSymbol("extension", "Головоломка", Res.drawable.task_extension),
        TaskSymbol("brush", "Рисование", Res.drawable.task_brush),
        TaskSymbol("emoji_events", "Награда", Res.drawable.task_emoji_events),
        TaskSymbol("redeem", "Подарок", Res.drawable.task_redeem),
        TaskSymbol("celebration", "Праздник", Res.drawable.task_celebration),
        TaskSymbol("attractions", "Аттракционы", Res.drawable.task_attractions),
    ),
    "Природа и отдых" to listOf(
        TaskSymbol("forest", "Природа", Res.drawable.task_forest),
        TaskSymbol("ac_unit", "Снег", Res.drawable.task_ac_unit),
        TaskSymbol("sunny", "Солнце", Res.drawable.task_sunny),
        TaskSymbol("dark_mode", "Луна", Res.drawable.task_dark_mode),
        TaskSymbol("cloud", "Облака", Res.drawable.task_cloud),
        TaskSymbol("umbrella", "Дождь", Res.drawable.task_umbrella),
        TaskSymbol("thunderstorm", "Гроза", Res.drawable.task_thunderstorm),
        TaskSymbol("air", "Ветер", Res.drawable.task_air),
        TaskSymbol("local_fire_department", "Огонь", Res.drawable.task_local_fire_department),
        TaskSymbol("eco", "Экология", Res.drawable.task_eco),
        TaskSymbol("park", "Дерево", Res.drawable.task_park),
        TaskSymbol("landscape", "Горы", Res.drawable.task_landscape),
        TaskSymbol("camping", "Кемпинг", Res.drawable.task_camping),
        TaskSymbol("hiking", "Поход", Res.drawable.task_hiking),
        TaskSymbol("beach_access", "Пляж", Res.drawable.task_beach_access),
    ),
)
private val taskSymbols = taskGroups.flatMap { it.second }.associateBy { it.key }

private fun String.searchText() = lowercase().replace('ё', 'е')

internal fun matchingTaskIconGroups(query: String): List<Pair<String, List<TaskSymbol>>> {
    val term = query.trim().searchText()
    if (term.isEmpty()) return taskGroups
    return taskGroups.mapNotNull { (title, icons) ->
        val matches = if (term in title.searchText()) icons else icons.filter {
            term in it.label.searchText() || term in it.key
        }
        if (matches.isEmpty()) null else title to matches
    }
}

@Composable
internal fun TaskIcon(entry: Entry, rowHeight: Dp) {
    val symbol = taskSymbols[entry.taskIcon] ?: return
    Box(Modifier.height(rowHeight).width(26.dp), contentAlignment = Alignment.Center) {
        TintedTaskIcon(symbol, entry.taskIconColor, LocalDiaryColors.current.surface)
    }
}

@Composable
internal fun GroupIcon(group: Group, ink: Color, surface: Color, tab: Boolean = false) {
    val symbol = taskSymbols[group.icon]
    val size = if (tab) 16.dp else 21.dp
    if (symbol == null) {
        val fallback = when {
            group.type == "notes" -> DiarySymbol.NOTES
            tab -> DiarySymbol.CHECKLIST
            else -> DiarySymbol.FOLDER_OPEN
        }
        MaterialGlyph(fallback, size, ink)
    } else {
        TintedTaskIcon(symbol, group.iconColor, surface, defaultTint = ink, size = size, tab = tab)
    }
}

@Composable
private fun TintedTaskIcon(symbol: TaskSymbol, hex: String, surface: Color, label: String = symbol.label,
                           defaultTint: Color = LocalDiaryColors.current.categoryIcon, size: Dp = 22.dp,
                           tab: Boolean = false) {
    val tint = parseColor(hex, defaultTint)
    // Keep the exact custom hue even when the user switches between light and dark themes.
    val ink = tint.luminance() + .05f
    val paper = surface.luminance() + .05f
    val contrast = maxOf(ink, paper) / minOf(ink, paper)
    val backing = when {
        hex.isBlank() -> Color.Transparent
        tab && contrast < 3f -> contrastInk(tint)
        contrast >= 1.65f -> Color.Transparent
        ink > .23f -> Color(0xff495363)
        else -> Color(0xffdce3ed)
    }
    Box(Modifier.size(size + 4.dp).background(backing, CircleShape), contentAlignment = Alignment.Center) {
        Icon(painterResource(symbol.image), label, Modifier.size(if (backing == Color.Transparent) size else size - 3.dp), tint = tint)
    }
}

@Composable
internal fun IconPicker(value: String, color: String, changeColor: (String) -> Unit,
                        group: Boolean = false, change: (String) -> Unit) {
    val title = if (group) "Иконка группы" else "Иконка дела"
    var open by remember { mutableStateOf(false) }
    val colors = LocalDiaryColors.current
    val current = taskSymbols[value]
    if (current != null) TaskIconColorPicker(current, color, changeColor)
    Row(Modifier.clip(RoundedCornerShape(12.dp)).background(colors.button)
        .clickable(role = Role.Button, onClickLabel = "Выбрать иконку") { open = true }
        .heightIn(min = 48.dp).padding(horizontal = if (current == null) 10.dp else 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (current == null) {
            MaterialGlyph(DiarySymbol.ADD_CIRCLE_OUTLINE, 20.dp)
            Text("Иконка", style = MaterialTheme.typography.labelLarge)
        } else {
            TintedTaskIcon(current, color, colors.button, "$title, ${current.label}")
            MaterialGlyph(DiarySymbol.EXPAND_MORE, 16.dp, colors.muted)
        }
    }
    if (open) DiaryDialog(
        onDismissRequest = { open = false },
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = { TaskIconGrid(value) { change(it); open = false } },
        dismissButton = {
            TextButton(onClick = { change(""); open = false }) {
                Text(if (group) "По умолчанию" else "Без иконки", color = colors.text)
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text("Отмена", color = colors.text) } },
    )
}

private val iconColors = listOf(
    "#DC3545" to "Красный", "#E67124" to "Оранжевый", "#F5BC27" to "Жёлтый",
    "#82B63D" to "Салатовый", "#20995A" to "Зелёный",
    "#00958A" to "Бирюзовый", "#119CC2" to "Голубой", "#3572DF" to "Синий",
    "#6454D9" to "Индиго", "#994DC7" to "Фиолетовый",
    "#D73586" to "Розовый", "#976442" to "Коричневый", "#78879A" to "Серый",
    "#171717" to "Чёрный", "#FFFFFF" to "Белый",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TaskIconColorPicker(symbol: TaskSymbol, value: String, change: (String) -> Unit) {
    val colors = LocalDiaryColors.current
    var palette by remember { mutableStateOf(false) }
    var custom by remember { mutableStateOf(false) }
    Row(Modifier.clip(RoundedCornerShape(12.dp)).background(colors.button)
        .clickable(role = Role.Button, onClickLabel = "Выбрать цвет иконки") { palette = true }
        .heightIn(min = 48.dp).padding(horizontal = 9.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        MaterialGlyph(DiarySymbol.PALETTE, 18.dp)
        Text("Цвет", style = MaterialTheme.typography.labelLarge)
    }
    if (custom) DiaryAccentPicker(value.ifBlank { colors.categoryIcon.hex() }, { custom = false }) {
        change(it)
        palette = false
    } else if (palette) DiaryDialog(
        onDismissRequest = { palette = false },
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TintedTaskIcon(symbol, value, colors.dialog)
                Text("Цвет иконки", style = MaterialTheme.typography.titleLarge)
            }
        },
        text = {
            Column(Modifier.widthIn(max = 240.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                FlowRow(Modifier.selectableGroup()) {
                    for ((hex, name) in iconColors) {
                        val selected = hex == value
                        val swatch = parseColor(hex, colors.button)
                        Box(Modifier.size(48.dp).clip(CircleShape)
                            .semantics { contentDescription = name }
                            .selectable(selected, role = Role.RadioButton) {
                                change(hex)
                                palette = false
                            }.padding(6.dp).background(swatch, CircleShape)
                            .border(1.dp, colors.text.copy(alpha = .14f), CircleShape),
                            contentAlignment = Alignment.Center) {
                            if (selected) MaterialGlyph(DiarySymbol.CHECK, 22.dp, contrastInk(swatch))
                        }
                    }
                }
                DiaryAction("Свой цвет", Modifier.fillMaxWidth(), icon = DiarySymbol.PALETTE) { custom = true }
            }
        },
        dismissButton = {
            TextButton(onClick = { change(""); palette = false }) { Text("Цвет темы", color = colors.text) }
        },
        confirmButton = { TextButton(onClick = { palette = false }) { Text("Отмена", color = colors.text) } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TaskIconGrid(value: String, choose: (String) -> Unit) {
    val colors = LocalDiaryColors.current
    var query by remember { mutableStateOf("") }
    val groups = remember(query) { matchingTaskIconGroups(query) }
    val selectedGroup = remember(value) {
        taskGroups.indexOfFirst { (_, icons) -> icons.any { it.key == value } }.coerceAtLeast(0)
    }
    val scroll = key(query) { rememberLazyListState(if (query.isBlank()) selectedGroup else 0) }
    Column(Modifier.widthIn(max = 240.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        DiaryField(query, { query = it }, "Найти иконку", leading = DiarySymbol.SEARCH,
            trailing = if (query.isEmpty()) null else ({
                SymbolButton(DiarySymbol.CLOSE, "Очистить поиск", size = 32.dp) { query = "" }
            }))
        LazyColumn(Modifier.fillMaxWidth().height(396.dp).selectableGroup(), state = scroll,
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (groups.isEmpty()) item { Text("Иконки не найдены", color = colors.muted) }
            items(groups, key = { it.first }) { (title, icons) ->
                Text(title, Modifier.padding(start = 3.dp, bottom = 4.dp).semantics { heading() },
                    style = MaterialTheme.typography.labelLarge, color = colors.muted)
                FlowRow {
                    icons.forEach { symbol ->
                        val selected = symbol.key == value
                        Box(Modifier.size(48.dp).selectable(selected, role = Role.RadioButton) { choose(symbol.key) }
                            .padding(3.dp).clip(RoundedCornerShape(12.dp))
                            .background(if (selected) colors.primary else colors.button),
                            contentAlignment = Alignment.Center) {
                            Icon(painterResource(symbol.image), symbol.label, Modifier.size(24.dp),
                                tint = if (selected) colors.onPrimary else colors.text)
                        }
                    }
                }
            }
        }
    }
}
