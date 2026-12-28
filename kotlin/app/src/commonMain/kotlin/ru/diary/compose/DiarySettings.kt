package ru.diary.compose

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.datetime.LocalDate
import kotlinx.datetime.isoDayNumber
import kotlinx.serialization.json.*

private val titles = mapOf(
    "settings" to "Настройки", "general" to "Общие настройки", "customize" to "Кастомизация",
    "notifications" to "Уведомления", "security" to "Безопасность", "account" to "Авторизация",
    "info" to "Примечания", "achievements" to "Достижения",
    "leaderboard" to "Таблица лидеров",
    "groups" to "Группы", "group_new" to "Новая группа", "group_join" to "Подключиться к общей группе",
    "special" to "Особые дела", "schedules" to "Расписания",
)

@Composable
internal fun SettingsPage(controller: DiaryController, state: DiaryState, page: String) {
    val title = titles[page] ?: if (page.startsWith("share:")) "Сделать группу общей" else "Редактирование группы"
    val mobile = controller.platform.mobile
    DiaryScreen(title, controller::back, mobile) {
        if (page == "leaderboard") {
            Leaderboard(controller, state, Modifier.weight(1f))
            return@DiaryScreen
        }
        if (page == "groups") {
            GroupsSettings(controller, state, Modifier.weight(1f))
            return@DiaryScreen
        }
        val categories = page == "settings"
        val inset = if (mobile) 10.dp else 15.dp
        Column(Modifier.weight(1f).fillMaxWidth().diaryPanel(16)
            .verticalScroll(rememberScrollState()).padding(inset),
            verticalArrangement = Arrangement.spacedBy(if (categories) 10.dp else 14.dp)) {
            when (page) {
                "settings" -> SettingsCategories(controller, state)
                "general" -> GeneralSettings(controller, state)
                "schedules" -> {
                    CategoryRow("Расписание на день", DiarySymbol.TODAY) { controller.open("calendar") }
                    CategoryRow("Расписание на месяц", DiarySymbol.CALENDAR_MONTH) { controller.open("calendar_month") }
                }
                "customize" -> Customize(controller, state)
                "notifications" -> Notifications(controller, state)
                "special" -> SpecialTasksSettings(controller, state)
                "security" -> PasswordSettings(controller, state)
                "account" -> AccountSettings(controller, state)
                "info" -> Text(state.usageNotes, Modifier.padding(8.dp))
                "achievements" -> Achievements(controller, state)
                "group_new", "group_join" -> GroupForm(controller, page == "group_join")
                else -> state.groups.firstOrNull { it.id == page.substringAfter(':') }?.let { group ->
                    if (page.startsWith("share:")) ShareGroupSetting(controller, group)
                    else GroupSettings(controller, group)
                }
            }
            if (page != "settings" && page !in setOf("group_new", "group_join")) {
                DiaryAction("Назад", onClick = controller::back)
            }
        }
    }
}

@Composable
private fun SettingsCategories(controller: DiaryController, state: DiaryState) {
    SettingsHeading("Дневник")
    CategoryRow("Особые дела", DiarySymbol.AUTO_AWESOME, Modifier.tutorialTarget(Tip.Special)) { controller.open("special") }
    CategoryRow("Кастомизация", DiarySymbol.PALETTE, Modifier.tutorialTarget(Tip.Appearance)) { controller.open("customize") }
    TutorialGroup(Tip.Management) {
        CategoryExpansion("Управление делами", DiarySymbol.CHECKLIST) { ManageTasks(controller, state) }
        CategoryExpansion("Общие настройки", DiarySymbol.TUNE) { GeneralSettings(controller, state) }
    }
    if (controller.platform.mobile) CategoryRow("Обновить дела", DiarySymbol.REFRESH,
        Modifier.tutorialTarget(Tip.MobileRefresh), trailing = null) { controller.refresh() }
    CategoryRow("Расписания", DiarySymbol.CALENDAR_MONTH, Modifier.tutorialTarget(Tip.Schedules)) { controller.open("schedules") }
    SettingsHeading("Приложение")
    TutorialGroup(Tip.Protection) {
        CategoryRow("Безопасность", DiarySymbol.LOCK) { controller.open("security") }
        CategoryRow("Уведомления", DiarySymbol.NOTIFICATIONS) { controller.open("notifications") }
    }
    CategoryRow("Примечания", DiarySymbol.STICKY_NOTE_2, Modifier.tutorialTarget(Tip.Notes)) { controller.open("info") }
    SettingsHeading("Прогресс и обучение")
    TutorialGroup(Tip.Awards) {
        CategoryRow("Достижения", DiarySymbol.EMOJI_EVENTS) { controller.open("achievements") }
        LeaderboardLink(controller)
        CategoryRow("Игра при загрузке", DiarySymbol.SPORTS_ESPORTS) { controller.open("game") }
    }
    val resume = controller.tutorial == null && controller.tutorialStep != null
    CategoryRow(if (resume) "Продолжить обучение" else "Пройти обучение", DiarySymbol.PLAY_ARROW,
        Modifier.tutorialTarget(Tip.Replay), onClick = controller::requestTutorialFromSettings)
    if (state.version.isNotBlank()) Text("Версия ${state.version}", color = LocalDiaryColors.current.muted,
        style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun SettingsHeading(title: String) {
    Text(title, Modifier.padding(start = 4.dp, top = 6.dp), color = LocalDiaryColors.current.muted,
        style = MaterialTheme.typography.labelLarge)
}

@Composable
private fun GeneralSettings(controller: DiaryController, state: DiaryState) {
    val settings = state.settings
    SettingSwitch("Окно загрузки/обновления дел", settings.flag("load_screen", true)) { controller.settings("load_screen", it) }
    SettingSwitch("Открытие списка повторяющихся и отложенных как отдельные диалоги",
        settings.flag("special_tasks_separate_dialogs")) { controller.settings("special_tasks_separate_dialogs", it) }
    val group = controller.groupFor(state)
    if (group.id != ALL_TASKS) GroupDisplaySettings(controller, group)
    DiaryAction("Данные и Dropbox") { controller.open("account") }
}

@Composable
private fun GroupDisplaySettings(controller: DiaryController, group: Group) {
    fun save(key: String, value: Boolean) = controller.perform("group_preferences", "group_id" to group.id, key to value)
    val notes = group.type == "notes"
    SettingSwitch(if (notes) "Разделять заметки по датам" else "Разделять дела по датам", group.splitByDates) { save("split_by_dates", it) }
    SettingSwitch(if (notes) "Подписывать дату создания заметок" else "Подписывать дату создания дел", group.showCreatedDate) { save("show_created_date", it) }
    SettingSwitch("Название текущей группы", group.showTitle) { save("show_group_title", it) }
    SettingSwitch(if (notes) "Счётчик заметок" else "Счётчик выполненных дел", group.showCompletionCounter) { save("show_completion_counter", it) }
}

internal fun DiaryController.confirmTaskDeletion(label: String, group: Group?, completed: Boolean?) {
    alert = Confirmation(label, group?.let { "Группа: ${it.name}" } ?: "Удалить выбранные дела?") {
        perform("delete_tasks", "group" to group?.id, "status" to completed)
    }
}

@Composable
private fun ManageTasks(controller: DiaryController, state: DiaryState) {
    val group = controller.groupFor(state)
    val byGroup = group.id != ALL_TASKS && group.type == "tasks"
    var local by remember(group.id) { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(local, { local = it }, enabled = byGroup)
        Text("Только для этой группы")
    }
    for ((label, completed) in listOf("Удалить все дела" to null, "Удалить все невыполненные дела" to false,
        "Удалить все выполненные дела" to true)) {
        DiaryAction(label) {
            controller.confirmTaskDeletion(label, group.takeIf { local }, completed)
        }
    }
    DiaryAction("Создать резервную копию", icon = DiarySymbol.BACKUP, enabled = state.account.isNotBlank()) {
        controller.work {
            controller.update("backup")
            controller.notify("Бэкап отправлен")
        }
    }
    DiaryAction("Восстановить из ZIP") { controller.archive(false) }
    DiaryAction("Сохранить ZIP") { controller.archive(true) }
}

@Composable
private fun SpecialTasksSettings(controller: DiaryController, state: DiaryState) {
    val separate = state.settings.flag("special_tasks_separate_dialogs")
    for ((section, title, entries) in listOf(
        Triple("repeat_tasks", "Повторяющиеся дела", state.repeats),
        Triple("postponed", "Отложенные дела", state.postponed),
    )) {
        val repeating = section == "repeat_tasks"
        val icon = if (repeating) DiarySymbol.REPEAT else DiarySymbol.SCHEDULE
        val row = Modifier.fillMaxWidth().tutorialTarget(if (repeating) Tip.RepeatStart else Tip.PostponedStart)
        if (separate) DiaryAction(title, row, icon = icon) { controller.open(section) }
        else {
            var expanded by remember(section) { mutableStateOf(false) }
            Row(row, verticalAlignment = Alignment.CenterVertically) {
                DiaryAction(title, Modifier.weight(1f), icon = icon) { expanded = !expanded }
                DiaryIcon("plusS", "+", "Добавить дело") { controller.editor = EditorData(section, "default") }
            }
            val example = if (repeating) Tip.RepeatCard else Tip.PostponedCard
            if (expanded || controller.tutorial?.current == example) {
                if (entries.isEmpty()) Text("Нет дел", Modifier.padding(8.dp))
                else LazyColumn(Modifier.heightIn(max = 400.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(entries, key = Entry::id) { entry ->
                        EntryCard(controller, entry, section, state.settings.flag("dialog_animations", true))
                    }
                }
            }
        }
    }
}

@Composable
internal fun SettingSwitch(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(label, Modifier.weight(1f))
        Switch(checked, change)
    }
}

private val styles = listOf("chatgpt" to "Минималистичная (по умолчанию)", "improved" to "Минималистичная (синяя)",
    "improved_green" to "Минималистичная (зелёная)", "improved_purple" to "Минималистичная (фиолетовая)",
    "nord" to "Nord", "oled" to "OLED", "oled_green" to "OLED (зелёная)")
private val wallpapers = listOf("none" to "Без обоев", "aurora" to "Северное сияние", "bubbles" to "Пузыри",
    "stars" to "Звёзды", "waves" to "Волны", "gradient" to "Переливы")
private val panelPositions = listOf("top" to "Сверху", "bottom" to "Снизу", "left" to "Слева", "right" to "Справа")
private val iconPacks = listOf("flet" to "Flet (Material Icons)", "minimalistic" to "Минималистичный (по умолчанию)",
    "minimalistic-blue" to "Минималистичный (синий)", "old" to "Ранний", "custom" to "Свой вариант")
private val accentColors = listOf(
    "default" to "По умолчанию", "custom" to "Свой цвет", "red" to "Красный", "pink" to "Розовый",
    "purple" to "Фиолетовый", "deep_purple" to "Тёмно-фиолетовый", "indigo" to "Индиго", "blue" to "Синий",
    "light_blue" to "Голубой", "cyan" to "Циан", "teal" to "Бирюзовый", "green" to "Зелёный",
    "light_green" to "Светло-зелёный", "lime" to "Лайм", "yellow" to "Жёлтый", "amber" to "Янтарный",
    "orange" to "Оранжевый", "deep_orange" to "Тёмно-оранжевый", "brown" to "Коричневый",
    "blue_grey" to "Серо-синий", "grey" to "Серый", "black" to "Чёрный", "white" to "Белый")

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun Customize(controller: DiaryController, state: DiaryState) {
    val settings = state.settings
    val colors = LocalDiaryColors.current
    val preference = settings.value("button_bg_mode", "default")
    val pack = settings.value("icon_pack", "minimalistic")
    var offerIconUpload by remember { mutableStateOf(false) }
    var picker by remember { mutableStateOf(false) }
    Choice("Тема приложения", settings.value("theme_style", "chatgpt"), styles) { controller.settings("theme_style", it) }
    Text("Светлый или тёмный вариант выбирается по настройке устройства.", color = colors.muted, style = MaterialTheme.typography.bodySmall)
    Choice("Новогоднее оформление", settings.value("new_year", "auto"), listOf(
        "auto" to "Автоматически с декабря по февраль", "on" to "Всегда включено", "off" to "Выключено",
    )) { controller.settings("new_year", it) }
    HorizontalDivider(color = colors.softBorder)
    Text("Эффект:")
    val effects = listOf("none" to "Нет", "liquid_glass_half" to "Liquid glass 0,5x") +
        if (controller.platform.mobile) emptyList() else listOf("liquid_glass" to "Liquid glass")
    Choice("", settings.value("theme_effect", "liquid_glass_half"), effects) { controller.settings("theme_effect", it) }
    HorizontalDivider(color = colors.softBorder)
    val wallpaper = settings.value("animated_wallpaper", "waves")
    Choice("Анимированные обои", wallpaper, wallpapers) {
        controller.settings("animated_wallpaper", it)
    }
    var intensity by remember(settings.value("wallpaper_intensity")) {
        mutableStateOf(settings.value("wallpaper_intensity", "60").toFloatOrNull() ?: 60f)
    }
    DisposableEffect(Unit) { onDispose { controller.wallpaperPreview = null } }
    Text("Интенсивность обоев: ${intensity.toInt()}%")
    Slider(intensity, {
        intensity = it
        controller.wallpaperPreview = it.toInt()
    }, enabled = wallpaper != "none", valueRange = 10f..100f,
        onValueChangeFinished = {
            controller.work {
                try { controller.update("setting", "name" to "wallpaper_intensity", "value" to intensity.toInt()) }
                finally { controller.wallpaperPreview = null }
            }
        })
    Text("Цвета обоев подстраиваются под акцентный цвет темы.", color = colors.muted, style = MaterialTheme.typography.bodySmall)
    HorizontalDivider(color = colors.softBorder)
    SettingSwitch("Анимации интерфейса", settings.flag("dialog_animations", true)) { controller.settings("dialog_animations", it) }
    Text("Отключение анимации открытия окон улучшает производительность.", color = colors.muted, style = MaterialTheme.typography.bodySmall)
    SettingSwitch("Предупреждать, если Dropbox недоступен", settings.flag(SHOW_DROPBOX_OFFLINE_WARNING, true)) {
        controller.settings(SHOW_DROPBOX_OFFLINE_WARNING, it)
    }
    HorizontalDivider(color = colors.softBorder)
    Choice("Положение панели кнопок", settings.value("action_panel_position", "left"), panelPositions) {
        controller.settings("action_panel_position", it)
    }
    Choice("Положение панели групп", settings.value("group_panel_position", "top"), panelPositions.take(2)) {
        controller.settings("group_panel_position", it)
    }
    HorizontalDivider(color = colors.softBorder)
    Choice("Пак иконок", if (offerIconUpload) "custom" else pack, iconPacks) {
        offerIconUpload = it == "custom"
        if (it != "custom" || state.iconRevision > 0) controller.settings("icon_pack", it)
    }
    if (offerIconUpload || pack == "custom") {
        DiaryAction("Загрузить архив .zip", icon = DiarySymbol.ATTACH_FILE) {
            controller.work {
                val file = controller.platform.pickFile("application/zip") ?: return@work
                controller.update("file", "operation" to "icon_pack", "path" to file.path)
                offerIconUpload = false
            }
        }
    }
    Text("Для светлой и тёмной темы используются разные варианты иконок.", color = colors.muted, style = MaterialTheme.typography.bodySmall)
    HorizontalDivider(color = colors.softBorder)
    CategoryExpansion("Акцентный цвет", DiarySymbol.PALETTE) {
        val swatches = state.appearance.obj("accent_colors")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((code, title) in accentColors.filter { it.first != "custom" }) {
                val fill = parseColor(swatches.value(code), colors.button)
                val contrast = if (fill.luminance() > .36f) Color(0xff171717) else Color.White
                SymbolButton(if (preference == code) DiarySymbol.CHECK else DiarySymbol.PALETTE, title,
                    size = 38.dp, iconSize = 17.dp, fill = fill, tint = contrast, radius = 19.dp) {
                    controller.settings("button_bg_mode", code)
                }
            }
        }
        DiaryAction("Свой цвет", icon = DiarySymbol.PALETTE) { picker = true }
    }
    HorizontalDivider(color = colors.softBorder)
    Choice("Шрифт", settings.value("font_family", "default"), listOf(
        "default" to "Системный (по умолчанию)", "Monocraft" to "Minecraft (Monocraft)",
        "PT Sans" to "PT Sans", "PT Serif" to "PT Serif", "Ubuntu" to "Ubuntu", "MonoSpace" to "Roboto Mono",
    ), option = { key, title -> Text(title, fontFamily = diaryFontFamily(key)) }) {
        controller.settings("font_family", it)
    }
    Choice("Размер текста", settings.value("font_size", "medium"),
        listOf("small" to "Маленький", "medium" to "Средний", "large" to "Большой")) { controller.settings("font_size", it) }
    Column(Modifier.fillMaxWidth().diaryPanel(10).padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Пример текста", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text("Запланировать дела на сегодня.\nАа Бб Вв · Aa Bb Cc · 123", style = MaterialTheme.typography.bodyLarge)
    }
    if (picker) DiaryAccentPicker(settings.value("button_custom_color", "#5659F0"), { picker = false }) { color ->
        controller.perform("settings", "names" to listOf("button_bg_mode", "button_custom_color"), "values" to listOf("custom", color))
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun Notifications(controller: DiaryController, state: DiaryState) {
    val config = state.settings
    val quiet = config.flag("notification_quiet_enabled")
    var interval by remember(config.value("notification_interval")) { mutableStateOf(config.value("notification_interval", "15")) }
    var start by remember(config.value("notification_quiet_start")) { mutableStateOf(config.value("notification_quiet_start", "22:00")) }
    var end by remember(config.value("notification_quiet_end")) { mutableStateOf(config.value("notification_quiet_end", "08:00")) }
    var error by remember { mutableStateOf("") }
    SettingSwitch("Включить уведомления", config.flag("notifications_enabled")) {
        if (it) controller.platform.requestNotificationPermission()
        controller.settings("notifications_enabled", it)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Интервал:")
        DiaryField(interval, { interval = it.filter(Char::isDigit).take(3) }, "15", Modifier.width(64.dp), numeric = true)
        Text("мин.")
    }
    SettingSwitch("Уведомлять об очень важных делах", config.flag("notification_important_enabled")) { controller.settings("notification_important_enabled", it) }
    SettingSwitch("Уведомлять о дедлайнах на завтра", config.flag("notification_deadline_enabled")) { controller.settings("notification_deadline_enabled", it) }
    SettingSwitch("Режим тишины", quiet) { controller.settings("notification_quiet_enabled", it) }
    if (quiet) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.Center) {
        Text("Не беспокоить с", Modifier.padding(top = 13.dp))
        DiaryField(start, { start = it }, "22:00", Modifier.width(77.dp), clock = true)
        Text("до", Modifier.padding(top = 13.dp))
        DiaryField(end, { end = it }, "08:00", Modifier.width(77.dp), clock = true)
    }
    if (error.isNotEmpty()) Text(error, color = LocalDiaryColors.current.danger)
    DiaryAction("Сохранить изменения", primary = true, enabled = !controller.busy) {
        error = when {
            (interval.toIntOrNull() ?: 0) !in 1..60 -> "Интервал должен быть от 1 до 60 минут."
            quiet && listOf(start, end).any { value -> runCatching { kotlinx.datetime.LocalTime.parse(value) }.isFailure } ->
                "Введите время в формате ЧЧ:ММ, например 22:00."
            else -> ""
        }
        if (error.isEmpty()) controller.perform("settings",
            "names" to if (quiet) listOf("notification_interval", "notification_quiet_start", "notification_quiet_end") else listOf("notification_interval"),
            "values" to if (quiet) listOf(interval, start, end) else listOf(interval))
    }
    if (controller.platform.mobile) {
        HorizontalDivider()
        val autostart = controller.platform.openBackgroundAutostart
        Text(if (autostart != null) "Для напоминаний при закрытом приложении выберите «Без ограничений» и включите фоновый автозапуск Дневника."
            else "Разрешите приложению работать в фоне, чтобы уведомления приходили вовремя.")
        DiaryAction("Изменить ограничение батареи", icon = DiarySymbol.BATTERY_SAVER) { controller.platform.openBatterySettings() }
        if (autostart != null) DiaryAction("Фоновый автозапуск", onClick = autostart)
        DiaryAction("Разрешить уведомления") { controller.platform.requestNotificationPermission() }
        DiaryAction("Точные напоминания") { controller.platform.requestExactAlarmPermission() }
    }
    DiaryAction("Проверить уведомления", icon = DiarySymbol.VOLUME_UP) { controller.platform.testReminder() }
}

@Composable
private fun PasswordSettings(controller: DiaryController, state: DiaryState) {
    val enabled = state.settings.flag("password_enabled")
    var current by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    if (enabled) DiaryField(current, { current = it }, "Текущий пароль", password = true)
    DiaryField(password, { password = it }, if (enabled) "Новый пароль" else "Пароль приложения", password = true)
    DiaryButton(if (enabled) "Изменить пароль" else "Установить пароль", enabled = password.isNotBlank()) {
        controller.work {
            controller.update("password", "password" to password, "current" to current)
            current = ""
            password = ""
        }
    }
    if (enabled) DiaryButton("Отключить пароль", enabled = current.isNotBlank()) {
        controller.perform("password", "password" to "", "current" to current)
    }
    if (state.account.isNotBlank() && state.accountEncryption != null) {
        SettingSwitch("Шифрование аккаунта", state.accountEncryption) { enabled ->
            controller.alert = Confirmation("Шифрование аккаунта", "Применить изменение к облачным данным аккаунта?") {
                controller.perform("account_encryption", "enabled" to enabled)
            }
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun AccountSettings(controller: DiaryController, state: DiaryState) {
    var login by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var accounts by remember { mutableStateOf<List<JsonObject>>(emptyList()) }
    suspend fun loadAccounts() {
        accounts = controller.platform.call("accounts").jsonArray.filterIsInstance<JsonObject>()
    }
    LaunchedEffect(state.account) { if (controller.tutorial == null) controller.work { loadAccounts() } }
    val canLogin = state.cloudConfigured && login.isNotBlank() && password.isNotBlank() && !controller.busy
    fun authenticate(register: Boolean) = controller.work {
        controller.update("authenticate", "login" to login, "password" to password, "register" to register)
        login = ""
        password = ""
    }
    Text("Вход/Регистрация", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    TutorialGroup(Tip.Credentials) {
        Text("Введите логин:")
        DiaryField(login, { login = it }, "Логин", Modifier.widthIn(max = 300.dp).fillMaxWidth())
        Text("Введите пароль:")
        DiaryField(password, { password = it }, "Пароль", Modifier.widthIn(max = 300.dp).fillMaxWidth(), password = true,
            submit = { if (canLogin) authenticate(false) })
    }
    FlowRow(Modifier.tutorialTarget(Tip.Login), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        DiaryAction("Войти", primary = true, enabled = canLogin) { authenticate(false) }
        DiaryAction("Зарегистрироваться", enabled = canLogin) {
            controller.alert = Confirmation("Регистрация", "Данные аккаунта хранятся в Dropbox. Продолжить?") { authenticate(true) }
        }
    }
    if (!state.cloudConfigured) Text("Для подключения Dropbox используйте приватный файл конфигурации из secret.py.",
        color = LocalDiaryColors.current.muted, style = MaterialTheme.typography.bodySmall)
    CategoryExpansion("Авторизованные аккаунты", DiarySymbol.ACCOUNT_CIRCLE, Modifier.tutorialTarget(Tip.Accounts)) {
        for (account in accounts) {
            val name = account.value("login")
            val index = account.value("id").toIntOrNull() ?: continue
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                DiaryAction("Перейти в $name", Modifier.weight(1f), enabled = state.cloudConfigured && !controller.busy) {
                    controller.perform("saved_account", "index" to index, "login" to name)
                }
                SymbolButton(DiarySymbol.LOGOUT, "Выйти из $name", asset = "logout") {
                    controller.alert = Confirmation("Убрать сохранённый аккаунт?", name) {
                        controller.work {
                            controller.update("saved_account", "index" to index, "login" to name, "forget" to true)
                            loadAccounts()
                        }
                    }
                }
            }
        }
    }
    LeaderboardLink(controller)
    CategoryExpansion("Общие группы", DiarySymbol.LINK, Modifier.tutorialTarget(Tip.Shared)) {
        val shared = state.groups.filter(Group::isShared)
        Choice("Автообновление общих групп", state.settings.value("shared_refresh_minutes", "10"),
            listOf("0" to "Выключено", "1" to "Каждую минуту", "5" to "Каждые 5 минут",
                "10" to "Каждые 10 минут", "30" to "Каждые 30 минут", "60" to "Каждый час")) {
            controller.settings("shared_refresh_minutes", it.toInt())
        }
        if (shared.isEmpty()) Text("Вы пока не подключены к общим группам.")
        for (group in shared) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            MaterialGlyph(DiarySymbol.LINK, 20.dp)
            Text(group.sharedName.ifBlank { group.name })
        }
        DiaryAction("Подключиться к общей группе", primary = true, enabled = state.cloudConfigured) { controller.open("group_join") }
        Text("Подключайте общие группы дел и заметок по названию и паролю.", color = LocalDiaryColors.current.muted)
    }
    TutorialGroup(Tip.Profile) {
        Text("Управление аккаунтом", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        if (state.account.isBlank()) Text("Войдите для синхронизации между устройствами.")
        else {
            Text(state.account)
            DiaryAction("Выйти из аккаунта", icon = DiarySymbol.LOGOUT) {
                controller.alert = Confirmation("Выйти из аккаунта?", state.account) { controller.perform("logout") }
            }
        }
    }
    HorizontalDivider()
    TutorialGroup(Tip.Archive) {
        DiaryButton("Сохранить ZIP") { controller.archive(true) }
        DiaryButton("Восстановить из ZIP") { controller.archive(false) }
    }
    DiaryAction("Проверить обновления", Modifier.tutorialTarget(Tip.Update), icon = DiarySymbol.REFRESH) { controller.checkUpdateManually() }
}

@Composable
private fun GroupsSettings(controller: DiaryController, state: DiaryState, modifier: Modifier) {
    val groups = state.visibleGroups()
    val colors = LocalDiaryColors.current
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    val tasksByGroup = remember(state.tasks) { state.tasks.groupBy(Entry::group) }
    Column(modifier.fillMaxWidth().diaryPanel(16).padding(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (groups.size > 1) {
            Text("Групп: ${groups.size} · Удерживайте и перетаскивайте",
                Modifier.padding(start = 6.dp), color = colors.muted, style = MaterialTheme.typography.bodySmall)
        }
        ReorderableCardList(controller, groups, Group::id, "groups", Modifier.weight(1f).fillMaxWidth(),
            empty = {
                Text("Создайте группу дел или заметок либо подключите общую группу.", Modifier.padding(12.dp), color = colors.muted)
            },
        ) { _, group ->
            val tasks = tasksByGroup[group.id].orEmpty()
            val detail = if (group.type == "notes") "Заметок: ${state.notes[group.id].orEmpty().size}"
                else if (tasks.isEmpty()) "Пока нет дел" else "Выполнено ${tasks.count(Entry::status)} из ${tasks.size}"
            val open = expanded == group.id
            Column(Modifier.fillMaxWidth().diaryPanel(16)) {
                Row(Modifier.fillMaxWidth()
                    .clickable(role = Role.Button) {
                        expanded = if (open) null else group.id
                    }.padding(horizontal = 10.dp, vertical = 8.dp).heightIn(min = 46.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(36.dp).background(colors.categoryBackground, RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center) {
                        GroupIcon(group, colors.categoryIcon, colors.categoryBackground)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(group.name, fontWeight = FontWeight.SemiBold, maxLines = 2)
                        if (group.showCompletionCounter) Text(detail, color = colors.muted, style = MaterialTheme.typography.bodySmall)
                    }
                    if (group.isShared) MaterialGlyph(DiarySymbol.LINK, 18.dp, colors.muted)
                    MaterialGlyph(if (open) DiarySymbol.KEYBOARD_ARROW_UP else DiarySymbol.EXPAND_MORE, 22.dp, colors.muted)
                }
                AnimatedVisibility(open) { GroupQuickActions(controller, group) }
            }
        }
        Row(Modifier.align(Alignment.CenterHorizontally).tutorialTarget(Tip.GroupActions)
            .diaryPanel(mobileGlassToolbarRadius, toolbar = true).padding(5.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            SymbolButton(DiarySymbol.UNDO, "Отменить последнее действие", size = 44.dp, radius = 22.dp,
                fill = Color.Transparent, enabled = state.canUndo) { controller.perform("undo") }
            Row(Modifier.weight(1f, fill = false).heightIn(min = 46.dp).background(colors.primary, CircleShape)
                .clickable(role = Role.Button) { controller.open("group_new") }.padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                MaterialGlyph(DiarySymbol.ADD, 18.dp, colors.onPrimary)
                Text("Новая группа", color = colors.onPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            }
            SymbolButton(DiarySymbol.LINK, "Подключиться к общей группе", size = 44.dp, radius = 22.dp,
                fill = Color.Transparent, enabled = state.cloudConfigured) { controller.open("group_join") }
        }
    }
}

@Composable
private fun GroupQuickActions(controller: DiaryController, group: Group) {
    val colors = LocalDiaryColors.current
    Column(Modifier.padding(horizontal = 8.dp)) {
        HorizontalDivider(color = colors.softBorder)
        Row(Modifier.fillMaxWidth().padding(vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            GroupAction(if (group.isShared) "Иконка" else "Изменить", DiarySymbol.EDIT, Modifier.weight(1f)) {
                controller.open("group:${group.id}")
            }
            if (!group.isShared) {
                GroupAction("Поделиться", DiarySymbol.LINK, Modifier.weight(1.16f)) { controller.open("share:${group.id}") }
            }
            if (group.id != "default") {
                if (group.isShared) GroupAction("Отключить", DiarySymbol.LINK, Modifier.weight(1f)) { confirmGroupRemoval(controller, group) }
                else SymbolButton(DiarySymbol.DELETE_OUTLINE, "Удалить группу", tint = colors.danger,
                    fill = Color.Transparent) { confirmGroupRemoval(controller, group) }
            }
        }
    }
}

@Composable
private fun GroupAction(label: String, icon: DiarySymbol, modifier: Modifier, click: () -> Unit) {
    val colors = LocalDiaryColors.current
    Row(modifier.heightIn(min = 44.dp).background(colors.categoryBackground, RoundedCornerShape(13.dp))
        .clickable(role = Role.Button, onClick = click).padding(horizontal = 2.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically) {
        MaterialGlyph(icon, 17.dp)
        Text(label, fontWeight = FontWeight.Medium, fontSize = 13.sp)
    }
}

private fun confirmGroupRemoval(controller: DiaryController, group: Group) {
    controller.alert = Confirmation(if (group.isShared) "Отключить группу?" else "Удалить группу?", group.name) {
        controller.perform("group_delete", "id" to group.id)
    }
}

@Composable
internal fun GroupActionsMenu(controller: DiaryController, group: Group, open: Boolean, dismiss: () -> Unit) {
    DropdownMenu(open, dismiss, shape = DiaryMenuShape, containerColor = LocalDiaryColors.current.surface) {
        MenuAction(if (group.isShared) "Изменить иконку" else "Редактировать", DiarySymbol.EDIT) {
            dismiss(); controller.open("group:${group.id}")
        }
        if (group.id != "default") MenuAction(if (group.isShared) "Отключить" else "Удалить", DiarySymbol.DELETE) {
            dismiss()
            confirmGroupRemoval(controller, group)
        }
        if (!group.isShared) MenuAction("Сделать группу общей", DiarySymbol.LINK) {
            dismiss(); controller.open("share:${group.id}")
        }
    }
}

@Composable
private fun GroupIconRow(icon: String, color: String, change: (String, String) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Значок группы", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        IconPicker(icon, color, changeColor = { change(icon, it) }, group = true) {
            change(it, if (it.isEmpty()) "" else color)
        }
    }
}

@Composable
private fun GroupForm(controller: DiaryController, join: Boolean) {
    var name by remember { mutableStateOf("") }
    var icon by remember { mutableStateOf("") }
    var color by remember { mutableStateOf("") }
    var type by remember { mutableStateOf("tasks") }
    var password by remember { mutableStateOf("") }
    Text(if (join) "Название общей группы" else "Введите название группы")
    DiaryField(name, { name = it }, "Название группы")
    if (!join) Text("${name.length}/100 символов", style = MaterialTheme.typography.bodySmall, color = LocalDiaryColors.current.muted)
    if (join) DiaryField(password, { password = it }, "Пароль группы", password = true)
    else Choice("Тип", type, listOf("tasks" to "Дела", "notes" to "Заметки"), Modifier.tutorialTarget(Tip.GroupType)) { type = it }
    if (!join) GroupIconRow(icon, color) { key, tint -> icon = key; color = tint }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DiaryAction(if (join) "Подключиться" else "Создать группу", primary = true,
            enabled = name.isNotBlank() && name.length <= 100 && (!join || password.isNotBlank())) {
            controller.work {
                if (join) controller.update("group_join", "name" to name, "password" to password)
                else controller.update("group_create", "name" to name, "type" to type,
                    "group_icon" to icon, "group_icon_color" to color)
                controller.back()
            }
        }
        DiaryAction("Отмена", onClick = controller::back)
    }
}

@Composable
private fun GroupSettings(controller: DiaryController, group: Group) {
    var name by remember(group.id, group.name) { mutableStateOf(group.name) }
    var icon by remember(group.id, group.icon) { mutableStateOf(group.icon) }
    var color by remember(group.id, group.iconColor) { mutableStateOf(group.iconColor) }
    if (group.isShared) {
        Text(group.name, style = MaterialTheme.typography.titleMedium)
        Text("Иконка и цвет изменятся только у вас.", style = MaterialTheme.typography.bodySmall)
    } else {
        Text("Название группы", style = MaterialTheme.typography.bodyLarge)
        DiaryField(name, { name = it }, "Название")
        Text("${name.length}/100 символов", style = MaterialTheme.typography.bodySmall, color = LocalDiaryColors.current.muted)
    }
    GroupIconRow(icon, color) { key, tint -> icon = key; color = tint }
    val renamed = !group.isShared && name != group.name
    val changed = renamed || icon != group.icon || color != group.iconColor
    DiaryAction("Сохранить", primary = true, enabled = changed && (!renamed || name.isNotBlank() && name.length <= 100)) {
        controller.work {
            controller.update("group_edit", "group_id" to group.id, "name" to name.takeIf { renamed },
                "group_icon" to icon, "group_icon_color" to color)
            controller.back()
        }
    }
}

@Composable
private fun ShareGroupSetting(controller: DiaryController, group: Group) {
    var password by remember { mutableStateOf("") }
    val data = if (group.type == "notes") "заметки и их вложения" else "только обычные дела"
    Text("Общими станут $data. Для подключения нужны название группы и пароль.")
    Text("После создания общей группы её название изменить не получится.")
    DiaryAction(group.name, icon = DiarySymbol.CONTENT_COPY) { controller.work { controller.platform.copyText(group.name) } }
    DiaryField(password, { password = it }, "Пароль общей группы", password = true)
    DiaryAction("Сделать общей", primary = true, enabled = password.isNotBlank() && !controller.busy) {
        controller.work {
            controller.update("group_share", "id" to group.id, "password" to password)
            controller.back()
        }
    }
}

@Composable
private fun Achievements(controller: DiaryController, state: DiaryState) {
    val progress = state.achievements
    val colors = LocalDiaryColors.current
    val accent = if (colors.dark) Color(0xffffab66) else Color(0xffad4500)
    val streak = progress.value("current_streak", "0")
    val awards = (progress["awards"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    Column(Modifier.fillMaxWidth().diaryPanel(14).padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MaterialGlyph(DiarySymbol.FIRE, 40.dp, accent)
            Column {
                Text("Серия дней", fontWeight = FontWeight.SemiBold)
                Text(streak, fontSize = 34.sp, lineHeight = 38.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        Text(when {
            progress.flag("completed_today") -> "На сегодня готово! Возвращайтесь завтра."
            streak != "0" -> "Выполните дело сегодня, чтобы продолжить серию."
            else -> "Выполните первое дело сегодня и начните серию."
        }, fontWeight = if (progress.flag("completed_today")) FontWeight.SemiBold else FontWeight.Normal)
        Text("Рекорд: ${progress.value("best_streak", "0")} дн. · Дел сегодня: ${progress.value("today_count", "0")}",
            color = colors.muted, style = MaterialTheme.typography.bodySmall)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            (progress["week"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().forEach { item ->
                val date = runCatching { LocalDate.parse(item.value("date")) }.getOrNull() ?: return@forEach
                val shape = RoundedCornerShape(10.dp)
                val day = listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")[date.dayOfWeek.isoDayNumber - 1]
                Column(Modifier.weight(1f).then(if (item.flag("today")) Modifier.border(1.dp, accent, shape) else Modifier)
                    .padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(day, fontSize = 11.sp, color = colors.muted)
                    val done = item.flag("completed")
                    MaterialGlyph(if (done) DiarySymbol.CHECK_CIRCLE else DiarySymbol.RADIO_BUTTON_UNCHECKED, 22.dp,
                        if (done) accent else colors.muted)
                    Text(date.day.toString(), fontSize = 11.sp, fontWeight = if (item.flag("today")) FontWeight.Bold else FontWeight.Normal)
                }
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        AchievementStat(DiarySymbol.STARS, progress.value("points", "0"), "Баллы", accent, Modifier.weight(1f))
        AchievementStat(DiarySymbol.TASK_ALT, progress.value("completed_tasks", "0"), "Выполнено дел", accent, Modifier.weight(1f))
    }
    Text("Каждое выполненное дело — +10 баллов. Для серии выполните хотя бы одно дело за день.", color = colors.muted)
    Text("Награды · ${progress.value("unlocked_count", "0")} из ${awards.size}", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
    for ((kind, title) in listOf("tasks" to "За выполненные дела", "streak" to "За дни подряд", "cards" to "За карточки подряд в игре при загрузке")) {
        Text(title, fontWeight = FontWeight.SemiBold)
        if (kind == "cards") Text("Лучшая серия: ${progress.value("best_card_streak", "0")}", color = colors.muted)
        awards.filter { it.value("kind") == kind }.forEach { award ->
            val earned = award.flag("unlocked")
            Row(Modifier.fillMaxWidth().diaryPanel(14).padding(14.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                MaterialGlyph(if (earned) DiarySymbol.EMOJI_EVENTS else DiarySymbol.LOCK_OUTLINE, 28.dp,
                    if (earned) accent else colors.muted)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(award.value("title"), fontWeight = FontWeight.SemiBold)
                    Text(award.value("description"), color = colors.muted, style = MaterialTheme.typography.bodySmall)
                    val maximum = (award.value("target").toFloatOrNull() ?: 1f).coerceAtLeast(1f)
                    val current = (award.value("value").toFloatOrNull() ?: 0f) / maximum
                    LinearProgressIndicator({ current.coerceIn(0f, 1f) }, Modifier.fillMaxWidth().height(5.dp),
                        color = accent, trackColor = colors.softBorder)
                    Text(if (earned) "Получено" else award.value("progress_label"), style = MaterialTheme.typography.bodySmall,
                        color = if (earned) colors.text else colors.muted)
                }
            }
        }
    }
    Text("День засчитывается по вашему местному времени. Пропуск дня обнуляет текущую серию, а рекорд сохраняется. Снятие галочки отменяет начисление за это дело.",
        color = colors.muted, style = MaterialTheme.typography.bodySmall)
    DiaryAction("Сбросить достижения", icon = DiarySymbol.RESTART_ALT) {
        controller.alert = Confirmation("Сбросить достижения?",
            "Баллы, награды, серия дней и рекорды будут обнулены. Дела и отметки выполнения сохранятся. Сброс нельзя отменить.") {
            controller.perform("achievement_reset")
        }
    }
}

@Composable
private fun AchievementStat(icon: DiarySymbol, value: String, label: String, accent: Color, modifier: Modifier) {
    Column(modifier.diaryPanel(14).padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        MaterialGlyph(icon, 24.dp, accent)
        Text(value, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
        Text(label, color = LocalDiaryColors.current.muted, style = MaterialTheme.typography.bodySmall)
    }
}
