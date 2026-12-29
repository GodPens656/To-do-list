package ru.diary.compose

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.plus
import kotlin.math.roundToInt

internal enum class Tip(val page: String, val title: String, val text: String) {
    OpenAccount("home", "Откройте авторизацию", "Нажмите на выделенную кнопку аккаунта. Здесь можно войти в дневник с другого устройства."),
    Credentials("account", "Логин и пароль", "Для синхронизации нужны логин и пароль от аккаунта дневника. Во время обучения поля останутся пустыми."),
    Login("account", "Вход и регистрация", "Если у вас уже есть аккаунт дневника, нажмите «Войти». Для нового аккаунта выберите «Зарегистрироваться»."),
    Accounts("account", "Сохранённые аккаунты", "Раскройте список, чтобы переключиться на другой аккаунт или убрать его с этого устройства."),
    Shared("account", "Общие группы", "Здесь видны подключённые группы. Чтобы работать вместе, узнайте у владельца название группы и пароль."),
    Profile("account", "Текущий аккаунт", "После входа здесь появятся ваше имя и кнопка выхода. Дневником можно пользоваться и локально."),
    Archive("account", "Копия дневника", "Сохраните ZIP перед переносом данных. При восстановлении записи из архива заменят текущие."),
    Update("account", "Обновление приложения", "Здесь можно проверить, вышла ли новая версия дневника. Теперь перейдём к списку дел."),

    Groups("home", "Группы и вкладки", "Переключайтесь между вкладками или листайте список вбок. Слева — управление группами, справа — создание новой."),
    GroupActions("groups", "Управление группами", "Нажмите на группу для редактирования или удерживайте, чтобы переместить. Внизу можно создать группу или подключить общую."),
    GroupType("group_new", "Дела или заметки", "Дайте группе имя и выберите тип. У дел есть отметка выполнения. Заметки подходят для идей и длинных текстов."),
    Add("home", "Добавление записи", "Плюс создаёт запись в выбранной группе. Давайте разберём пример дела. Он не сохранится в дневнике."),
    Title("editor", "Название дела", "Напишите, что хотите сделать. Кнопка «Иконка» добавит значок перед флажком дела. Длинное описание можно свернуть с помощью флажка под полем."),
    TaskGroup("editor", "Куда добавить дело", "Выберите группу из списка. Если оставить «Без группы», дело будет видно во вкладке «Все дела»."),
    Dates("editor", "Срок или важность", "Укажите дедлайн кнопками «Сегодня» и «Завтра» или откройте поле срока кнопкой «Дата». Для интервала выберите «Время», для приоритета — «Важно»."),
    Subtasks("editor", "Подзадачи", "Разбейте дело на шаги. Например, для поездки можно отдельно отметить покупку билетов и сбор вещей."),
    Details("editor", "Напоминание и время", "Раскройте раздел, чтобы включить напоминание, уточнить важность или задать начало и конец дела."),
    Files("editor", "Вложения", "Выберите файлы на устройстве или вставьте их из буфера обмена. Прикреплённые файлы появятся в карточке."),
    Save("editor", "Сохранение", "«Добавить дело» сохраняет запись, «Отмена» закрывает редактор. Посмотрим, как пример выглядит в списке."),
    Card("home", "Карточка дела", "Кружок слева отмечает выполнение. В меню справа можно изменить, скопировать, повторить или удалить дело. Для перемещения удерживайте текст."),
    Progress("home", "Прогресс группы", "Счётчик показывает, сколько дел выполнено и сколько осталось. Полоса заполняется по мере выполнения."),
    Search("home", "Поиск и фильтр", "Введите часть названия для поиска в текущей вкладке. Кнопка справа открывает настройки сортировки."),
    Sort("filter", "Порядок дел", "Сортируйте по важности, дедлайну или времени выполнения. Второй список позволяет поставить невыполненные дела первыми."),
    DefaultSort("filter", "Запомнить порядок", "«Применить» меняет текущий список. Сохраните общий фильтр, чтобы использовать его при запуске. У отдельной группы может быть свой фильтр."),
    Undo("home", "Отмена действия", "Нажмите стрелку, чтобы отменить последнее изменение. Кнопка станет активной, когда появится действие для отмены."),
    Refresh("home", "Обновление дел", "Нажмите, чтобы перечитать список и получить изменения из облака, если оно подключено."),
    Today("home", "Планы на сегодня", "Откройте расписание, чтобы увидеть дела со сроками и временем выполнения."),
    CalendarMode("calendar", "День или месяц", "Выберите вид расписания. Стрелки переключают даты, а кнопка «Сегодня» возвращает к текущей дате."),
    CalendarGroup("calendar", "Расписание группы", "Покажите дела одной группы или всех сразу. Круговая стрелка обновляет расписание."),
    Agenda("calendar", "Список и таблица", "Список показывает сроки и просроченные дела. В таблице видна занятость по часам. Фильтр меняет порядок по статусу."),

    Settings("home", "Настройки", "Здесь собраны инструменты планирования, оформление и параметры дневника."),
    Special("settings", "Особые дела", "Разберём два примера. Отчёт нужно отправлять каждую неделю, а отель забронировать один раз, завтра. Учебные дела не сохранятся."),
    RepeatStart("special", "Повторяющиеся дела", "Создайте шаблон для отчёта. По расписанию дневник будет добавлять новое дело в выбранную группу."),
    RepeatRule("repeat_editor", "Как часто повторять", "«Дни» — интервал, например каждые 3 дня. «Месяц» — число месяца, «Год» — дата в формате ДД-ММ. Для отчёта выберите «Неделя»."),
    RepeatWeekdays("repeat_editor", "Дни недели", "Выберите один или несколько дней. Здесь отмечены понедельник и четверг. В каждый из этих дней в списке появится отдельное дело."),
    RepeatDeadline("repeat_editor", "Срок для каждого повтора", "Нажмите «Дата» и укажите число дней до дедлайна. «Сегодня» установит срок в день появления, «Завтра» — на следующий день."),
    RepeatCard("special", "Как приостановить повтор", "В меню ⋮ выберите «Отключить повтор». Уже созданные дела останутся в списке. Чтобы возобновить расписание, выберите «Включить повтор»."),
    PostponedStart("special", "Отложенные дела", "Запланируйте бронирование отеля на завтра. Сегодня оно останется в отложенных и не попадёт в основной список."),
    PostponedDate("postponed_editor", "Дата появления", "Выберите в календаре день, когда дело должно попасть в список. В примере это завтра. Срок выполнения можно задать отдельно."),
    PostponedTime("postponed_editor", "Время появления", "В примере дело появится завтра в 09:30. Оставьте поле пустым, если дело нужно с начала дня. Время указывайте в формате ЧЧ:ММ."),
    PostponedCard("special", "Как перенести дело", "Чтобы изменить дату или время, выберите «Редактировать» в меню ⋮. В назначенное время дело перейдёт из отложенных в группу «Поездки»."),
    Appearance("settings", "Внешний вид", "Выберите тему, обои, шрифт, значки и удобное расположение панелей."),
    Management("settings", "Данные и настройки", "В управлении делами можно сделать копию или удалить несколько дел. В общих настройках меняются параметры загрузки и отображения."),
    MobileRefresh("settings", "Обновление дел", "Нажмите, чтобы перечитать список и получить изменения из облака, если оно подключено."),
    Schedules("settings", "Расписания", "Отсюда можно сразу открыть нужный вид календаря — на день или на месяц."),
    Protection("settings", "Пароль и уведомления", "В разделе безопасности задайте пароль на вход в приложение. В уведомлениях выберите частоту напоминаний и тихие часы."),
    Notes("settings", "Примечания", "Здесь собраны пояснения о работе дневника. К ним можно вернуться в любой момент."),
    Awards("settings", "Достижения и игра", "Следите за сериями выполненных дел, сравнивайте результаты в таблице лидеров или откройте игру с экрана загрузки."),
    Replay("settings", "Вы готовы", "Здесь можно повторить обучение. Чтобы добавить первое дело, вернитесь к списку и нажмите плюс."),
}

internal fun savedTutorialTip(name: String, mobile: Boolean): Tip? =
    when (val tip = Tip.entries.firstOrNull { it.name == name }) {
        Tip.Refresh, Tip.MobileRefresh -> if (mobile) Tip.MobileRefresh else Tip.Refresh
        else -> tip
    }

internal class DiaryTutorial(
    accountOpen: Boolean, mobile: Boolean, resume: Tip? = null,
    private val onStep: (Tip) -> Unit = {},
) {
    val steps = Tip.entries.filterNot {
        it == Tip.OpenAccount && accountOpen && resume != Tip.OpenAccount ||
            it == Tip.Refresh && mobile || it == Tip.MobileRefresh && !mobile
    }
    var index by mutableIntStateOf(steps.indexOfFirst { it == resume }.coerceAtLeast(0))
        private set
    val current get() = steps[index]
    val last get() = index == steps.lastIndex
    fun next() = moveTo(index + 1)
    fun previous() = moveTo(index - 1)
    private fun moveTo(destination: Int) {
        if (destination !in steps.indices) return
        index = destination
        onStep(current)
    }
    var highlight: Rect? = null
    var panel by mutableStateOf(Rect.Zero)
}

private class TutorialTarget(val tip: Tip) {
    var bounds by mutableStateOf<Rect?>(null)
    var editorViewport: LayoutCoordinates? = null
    var editorScroll: ScrollState? = null
    var field: LayoutCoordinates? = null

    suspend fun revealEditorField(): Boolean {
        val scroll = editorScroll ?: return false
        val viewport = editorViewport?.takeIf { it.isAttached } ?: return false
        val item = field?.takeIf { it.isAttached } ?: return false
        // Measure the whole field, even when it is outside the scrollable area.
        val rect = viewport.localBoundingBoxOf(item, clipBounds = false)
        val height = viewport.size.height
        if (rect.top < 0f || rect.bottom > height) {
            scroll.scrollBy(if (rect.height >= height) rect.top else rect.center.y - height / 2f)
        }
        return true
    }
}

private val LocalTarget = compositionLocalOf<TutorialTarget?> { null }

@Composable
internal fun Modifier.editorVerticalScroll(): Modifier {
    val scroll = rememberScrollState()
    val target = LocalTarget.current ?: return verticalScroll(scroll)
    return onPlaced {
        target.editorViewport = it
        target.editorScroll = scroll
    }.verticalScroll(scroll)
}

internal fun Modifier.tutorialTarget(tip: Tip): Modifier = composed {
    val target = LocalTarget.current
    if (target == null || target.tip != tip) return@composed this
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(target) {
        withFrameNanos { }
        if (target.revealEditorField()) return@LaunchedEffect
        requester.bringIntoView()
        withFrameNanos { }
        requester.bringIntoView()
    }
    bringIntoViewRequester(requester).onGloballyPositioned {
        target.bounds = it.boundsInRoot().takeUnless(Rect::isEmpty)
        target.field = it
    }
}

@Composable
internal fun TutorialGroup(tip: Tip, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.tutorialTarget(tip), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

@Composable
internal fun TutorialScreen(controller: DiaryController, state: DiaryState, tour: DiaryTutorial) {
    val step = tour.current
    val example = remember { Entry("example", "Подготовиться к поездке", created = today().legacyText()) }
    val report = remember {
        Entry("demo-report", "Отправить отчёт", repeatType = "week", repeatValue = jsonValue(listOf(1, 4)),
            infoType = "deadline", deadlineDays = "1")
    }
    val booking = remember {
        Entry("demo-booking", "Забронировать отель", group = "travel",
            date = today().plus(1, DateTimeUnit.DAY).legacyText(), appearanceTime = "09:30")
    }
    val showExample = step.ordinal >= Tip.Card.ordinal
    val sample = remember(state, showExample) {
        state.copy(tasks = if (showExample) listOf(example) else emptyList(),
            repeats = listOf(report), postponed = listOf(booking),
            groups = listOf(Group("default", "Без группы"), Group("travel", "Поездки")))
    }
    val separate = state.settings.flag("special_tasks_separate_dialogs")
    var viewport by remember { mutableStateOf(Rect.Zero) }
    val target = remember(step, viewport.size) { TutorialTarget(step) }
    val highlight = target.bounds?.translate(-viewport.topLeft)
    SideEffect { tour.highlight = highlight }
    val focus = remember { FocusRequester() }
    LaunchedEffect(step) { focus.requestFocus() }
    Box(Modifier.fillMaxSize().onGloballyPositioned { viewport = it.boundsInRoot() }
        .onPreviewKeyEvent {
            if (it.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            when (it.key) {
                Key.DirectionLeft -> tour.previous()
                Key.DirectionRight -> controller.advanceTutorial()
                else -> return@onPreviewKeyEvent false
            }
            true
        }) {
        // Keep the user's navigation stack and saved scroll positions outside this walkthrough.
        val sideSpace = with(LocalDensity.current) {
            if (viewport.height < 460.dp.toPx() && viewport.width >= 640.dp.toPx()) 320.dp else 0.dp
        }
        Box(Modifier.fillMaxSize().padding(end = sideSpace).clearAndSetSemantics { }.onPreviewKeyEvent { true }) {
            CompositionLocalProvider(LocalTarget provides target) {
                key(step.page) {
                    when (step.page) {
                        "home" -> HomePage(controller, sample)
                        "editor" -> EditEntryScreen(controller, sample, EditorData("tasks", "default", seedText = example.title))
                        "repeat_editor" -> EditEntryScreen(controller, sample, EditorData("repeat_tasks", report.group, report))
                        "postponed_editor" -> EditEntryScreen(controller, sample, EditorData("postponed", booking.group, booking))
                        "special" -> when {
                            separate && step == Tip.RepeatCard -> SpecialTasksPage(controller, sample, "repeat_tasks")
                            separate && step == Tip.PostponedCard -> SpecialTasksPage(controller, sample, "postponed")
                            else -> SettingsPage(controller, sample, "special")
                        }
                        "filter" -> TaskFilterScreen(controller, sample)
                        "calendar" -> CalendarPage(controller, state)
                        "groups" -> SettingsPage(controller, sample, step.page)
                        else -> SettingsPage(controller, state, step.page)
                    }
                }
            }
        }
        val body = when {
            !state.cloudConfigured && step == Tip.Credentials -> "Сейчас дневник работает локально. Для входа нужен настроенный Dropbox. Чтобы пройти обучение, оставьте поля пустыми."
            !state.cloudConfigured && step == Tip.Login -> "После подключения Dropbox здесь можно войти или создать аккаунт дневника. Пока кнопки недоступны."
            step == Tip.RepeatStart || step == Tip.PostponedStart -> {
                val action = if (separate) "Откройте раздел и нажмите плюс вверху справа." else "Нажмите плюс справа."
                "$action ${step.text}"
            }
            else -> step.text
        }
        TutorialOverlay(tour, body, highlight, focus, controller::advanceTutorial, controller::back)
    }
}

@Composable
private fun TutorialOverlay(
    tour: DiaryTutorial, body: String, highlight: Rect?, focus: FocusRequester,
    advance: () -> Unit, close: () -> Unit,
) {
    val step = tour.current
    val colors = LocalDiaryColors.current
    val shape = RoundedCornerShape(20.dp)
    val line = Color.White
    Box(Modifier.fillMaxSize()) {
        Canvas(Modifier.matchParentSize().pointerInput(step, highlight) {
            detectTapGestures { point ->
                if (step == Tip.OpenAccount && highlight?.contains(point) == true) advance()
            }
        }) {
            val shade = Color.Black.copy(alpha = .68f)
            if (highlight == null) {
                drawRect(shade)
                return@Canvas
            }
            val hole = highlight.inflate(4.dp.toPx())
            val radius = CornerRadius(14.dp.toPx())
            val mask = Path().apply { addRoundRect(RoundRect(hole, radius)) }
            clipPath(mask, ClipOp.Difference) { drawRect(shade) }
            drawRoundRect(line, hole.topLeft, hole.size, radius, style = Stroke(2.dp.toPx()))
            val card = tour.panel
            if (!card.isEmpty) {
                val inset = 24.dp.toPx()
                fun clamp(x: Float, low: Float, high: Float) =
                    if (high - low < 2 * inset) (low + high) / 2 else x.coerceIn(low + inset, high - inset)
                val (from, to) = when {
                    card.left >= hole.right -> hole.centerRight to Offset(card.left, clamp(hole.center.y, card.top, card.bottom))
                    card.right <= hole.left -> hole.centerLeft to Offset(card.right, clamp(hole.center.y, card.top, card.bottom))
                    card.top >= hole.bottom -> hole.bottomCenter to Offset(clamp(hole.center.x, card.left, card.right), card.top)
                    else -> hole.topCenter to Offset(clamp(hole.center.x, card.left, card.right), card.bottom)
                }
                drawLine(line, from, to, strokeWidth = 2.dp.toPx())
                drawCircle(line, 4.dp.toPx(), from)
            }
        }
        Layout(modifier = Modifier.fillMaxSize(), content = {
            Column(Modifier.onPlaced { tour.panel = Rect(it.positionInParent(), it.size.toSize()) }
                .clip(shape).background(colors.dialog.copy(alpha = 1f)).border(1.dp, colors.softBorder, shape)
                .focusRequester(focus).focusable().semantics { liveRegion = LiveRegionMode.Polite }
                .verticalScroll(key(step) { rememberScrollState() }).padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Шаг ${tour.index + 1} из ${tour.steps.size}", Modifier.weight(1f),
                        style = MaterialTheme.typography.labelLarge, color = colors.muted)
                    SymbolButton(DiarySymbol.CLOSE, "Завершить обучение", size = 36.dp, iconSize = 20.dp,
                        fill = Color.Transparent, click = close)
                }
                Text(step.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = colors.text)
                Text(body, style = MaterialTheme.typography.bodyMedium, color = colors.text)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (tour.index > 0) SymbolButton(DiarySymbol.ARROW_BACK, "Предыдущий шаг", click = tour::previous)
                    Spacer(Modifier.weight(1f))
                    DiaryAction(when {
                        tour.last -> "Готово"
                        step == Tip.OpenAccount -> "Открыть"
                        else -> "Далее"
                    }, primary = true, onClick = advance)
                }
            }
        }) { children, constraints ->
            val w = constraints.maxWidth
            val h = constraints.maxHeight
            val margin = 12.dp.roundToPx()
            val gap = 34.dp.roundToPx()
            val area = highlight ?: Rect(w / 2f, h / 2f, w / 2f, h / 2f)
            val lateral = maxOf(area.left, w - area.right)
            val vertical = maxOf(area.top, h - area.bottom)
            val beside = lateral >= 260.dp.toPx() + gap + margin && (vertical < 320.dp.toPx() || area.width < 120.dp.toPx())
            val room = (if (beside) lateral else vertical).roundToInt() - gap - margin
            val width = minOf(372.dp.roundToPx(), if (beside) room else w - 2 * margin).coerceAtLeast(1)
            val height = if (beside || room < 110.dp.toPx()) h - 2 * margin else room
            val panel = children.single().measure(Constraints(minWidth = width, maxWidth = width, maxHeight = height.coerceAtLeast(1)))
            fun centered(center: Float, size: Int, limit: Int) =
                (center - size / 2f).roundToInt().coerceIn(margin, maxOf(margin, limit - size - margin))
            val x = when {
                !beside -> centered(area.center.x, width, w)
                area.center.x < w / 2f -> area.right.roundToInt() + gap
                else -> area.left.roundToInt() - gap - width
            }
            val y = when {
                beside || room < panel.height -> centered(area.center.y, panel.height, h)
                area.center.y < h / 2f -> area.bottom.roundToInt() + gap
                else -> area.top.roundToInt() - gap - panel.height
            }
            layout(w, h) { panel.place(x, y) }
        }
    }
}
