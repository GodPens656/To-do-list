package ru.diary.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.jsonObject
import java.awt.Canvas
import java.awt.event.KeyEvent as AwtKeyEvent
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class)
class DiaryScreenTest {
    @Test
    @OptIn(InternalComposeUiApi::class)
    fun clockFieldKeepsCaretAfterFirstMinuteDigit() {
        var text by mutableStateOf("")
        val scene = ImageComposeScene(440, 150, coroutineContext = Dispatchers.Unconfined) {
            DiaryField(text, { text = it }, "ЧЧ:ММ", autofocus = true, clock = true)
        }
        try {
            scene.render(0).close()
            val component = Canvas()
            fun typeDigit(key: Key, digit: Char) {
                val nativeEvent = AwtKeyEvent(component, AwtKeyEvent.KEY_TYPED, 0L, 0, AwtKeyEvent.VK_UNDEFINED, digit)
                scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown, codePoint = digit.code, nativeEvent = nativeEvent))
            }
            val digits = listOf(Key.One to '1', Key.Six to '6', Key.Three to '3', Key.Five to '5')
            val expected = listOf("1", "16", "16:3", "16:35")
            digits.forEachIndexed { index, (key, digit) ->
                typeDigit(key, digit)
                scene.render((index + 1) * 10_000_000L).close()
                assertEquals(expected[index], text)
            }
            scene.sendKeyEvent(KeyEvent(Key.Backspace, KeyEventType.KeyDown))
            scene.render(50_000_000L).close()
            assertEquals("16:3", text)
            typeDigit(Key.Zero, '0')
            assertEquals("16:30", text)
        } finally {
            scene.close()
        }
    }

    @Test
    @OptIn(InternalComposeUiApi::class)
    fun shiftEnterReplacesSelectionWithLineBreakAndMovesCaret() {
        var text by mutableStateOf("Первая_Вторая")
        val scene = ImageComposeScene(440, 150, coroutineContext = Dispatchers.Unconfined) {
            DiaryField(text, { text = it }, "Текст заметки",
                multiline = true, autofocus = true, shiftEnterLineBreak = true)
        }
        try {
            scene.render(0).close()
            repeat("Первая".length) { index ->
                scene.sendKeyEvent(KeyEvent(Key.DirectionRight, KeyEventType.KeyDown))
                scene.render((index + 1) * 10_000_000L).close()
            }
            scene.sendKeyEvent(KeyEvent(Key.DirectionRight, KeyEventType.KeyDown, isShiftPressed = true))
            scene.render(70_000_000L).close()
            assertTrue(scene.sendKeyEvent(KeyEvent(Key.Enter, KeyEventType.KeyDown, isShiftPressed = true)))
            assertEquals("Первая\nВторая", text)
            scene.render(80_000_000L).close()
            assertTrue(scene.sendKeyEvent(KeyEvent(Key.NumPadEnter, KeyEventType.KeyDown, isShiftPressed = true)))
            assertEquals("Первая\n\nВторая", text)
        } finally {
            scene.close()
        }
    }

    @Test
    fun desktopMouseDragSlidesBetweenGroupsBeforeRelease() = runBlocking {
        val groups = listOf(Group("first", "Первая"), Group("second", "Вторая"))
        var selection by mutableStateOf(groups.first().id)
        val scene = ImageComposeScene(320, 140, coroutineContext = Dispatchers.Unconfined) {
            HomeGroupPager(groups, selection, { selection = it }) { group ->
                Box(Modifier.fillMaxSize().background(if (group.id == "first") Color.Red else Color.Blue))
            }
        }
        try {
            scene.render(0).close()
            scene.mouse(PointerEventType.Press, 265f, 65f)
            scene.mouse(PointerEventType.Move, 110f, 65f)
            val dragged = scene.render(50_000_000L).use { image ->
                image.encodeToData()!!.use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
            }
            assertEquals("first", selection)
            assertEquals(Color.Red.toArgb(), dragged.getRGB(25, 65))
            assertEquals(Color.Blue.toArgb(), dragged.getRGB(270, 65))
            scene.mouse(PointerEventType.Release, 110f, 65f)
            assertEquals("second", selection)
            for (frame in 2L..10L) scene.render(frame * 50_000_000L).close()
            scene.mouse(PointerEventType.Press, 45f, 65f)
            scene.mouse(PointerEventType.Move, 200f, 65f)
            scene.mouse(PointerEventType.Release, 200f, 65f)
            assertEquals("first", selection)
            for (frame in 11L..18L) scene.render(frame * 50_000_000L).close()
            scene.sendPointerEvent(PointerEventType.Scroll, Offset(160f, 65f), scrollDelta = Offset(2f, .4f), type = PointerType.Mouse)
            withTimeout(1_000) {
                while (selection != "second") delay(20)
            }
        } finally {
            scene.close()
        }
    }

    @Test
    fun addImmediatelyAfterSwipeUsesCurrentGroup() {
        val state = fixture(true)
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val controller = DiaryController(PreviewPlatform(true), scope)
        controller.activeGroup = "work"
        val scene = ImageComposeScene(390, 844, coroutineContext = Dispatchers.Unconfined) {
            DiaryTheme(state, true) { DiaryBackdrop(state.settings) { HomePage(controller, state) } }
        }
        try {
            for (frame in 0L..4L) scene.render(frame * 50_000_000L).close()
            scene.mouse(PointerEventType.Press, 300f, 90f)
            scene.mouse(PointerEventType.Move, 100f, 90f)
            scene.mouse(PointerEventType.Release, 100f, 90f)
            assertEquals("personal", controller.activeGroup)

            // Tap the floating add button before the next frame.
            scene.mouse(PointerEventType.Press, 346f, 732f)
            scene.mouse(PointerEventType.Release, 346f, 732f)
            assertEquals(EditorData("tasks", "personal"), controller.editor)
        } finally {
            scene.close()
            scope.cancel()
        }
    }

    @Test
    fun selectedGroupLensTravelsBetweenTabsWhenClicked() {
        val group = Group("work", "Работа и планы")
        val later = Group("later", "Позже")
        val state = DiaryState(groups = listOf(group, later),
            tasks = List(12) { index -> Entry("$index", name = "Дело $index", group = later.id) },
            settings = jsonObject("theme_mode" to "light", "theme_effect" to "none"),
            appearance = jsonObject("accent" to "#007050"))
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val controller = DiaryController(PreviewPlatform(false), scope)
        val scene = ImageComposeScene(620, 420, coroutineContext = Dispatchers.Unconfined) {
            DiaryTheme(state, false) { DiaryBackdrop(state.settings) { HomePage(controller, state) } }
        }
        try {
            fun lensLeft(millis: Long): Int = scene.render(millis * 1_000_000L).use { image ->
                val pixels = image.encodeToData()!!.use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
                (55..380).first { x ->
                    val pixel = java.awt.Color(pixels.getRGB(x, 22))
                    pixel.green > pixel.red + 50 && pixel.green > pixel.blue + 20
                }
            }
            for (frame in 0L..4L) scene.render(frame * 50_000_000L).close()
            val initial = lensLeft(250)
            scene.mouse(PointerEventType.Press, initial + 120f, 32f)
            scene.mouse(PointerEventType.Release, initial + 120f, 32f)
            assertEquals(group.id, controller.activeGroup)
            val positions = (275L..650L step 25L).map(::lensLeft)
            assertTrue(positions.any { it in (initial + 1) until positions.last() }, "Lens positions: $initial, $positions")

            fun swipeHeader(from: Float, to: Float) {
                scene.mouse(PointerEventType.Press, from, 90f)
                scene.mouse(PointerEventType.Move, to, 91f)
                scene.mouse(PointerEventType.Release, to, 91f)
            }
            swipeHeader(215f, 251f)
            assertEquals(ALL_TASKS, controller.activeGroup)
            for (frame in 27L..40L) scene.render(frame * 25_000_000L).close()
            assertEquals(initial, lensLeft(1_025))

            swipeHeader(251f, 215f)
            assertEquals(group.id, controller.activeGroup)
            for (frame in 42L..53L) scene.render(frame * 25_000_000L).close()
            swipeHeader(251f, 215f)
            assertEquals(later.id, controller.activeGroup)
        } finally {
            scene.close()
            scope.cancel()
        }
    }

    @Test
    fun draggingSubtaskDoesNotMoveTheParentCard() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val controller = DiaryController(PreviewPlatform(false), scope)
        val steps = listOf(Subtask("Шаг", completed = true).withRowId(), Subtask("Шаг").withRowId())
        val changes = mutableListOf<List<Subtask>>()
        var movedParent = false
        val scene = ImageComposeScene(420, 500, coroutineContext = Dispatchers.Unconfined) {
            DiaryTheme(DiaryState(settings = jsonObject("dialog_animations" to false)), false) {
                ReorderableCardList(controller, listOf("first", "second"), { it }, "tasks",
                    Modifier.fillMaxSize(), onReorder = { movedParent = true }, empty = {}) { _, id ->
                    if (id == "first") SubtaskList(controller, steps, false) { changes.add(it) }
                    else Box(Modifier.fillMaxWidth().height(80.dp))
                }
            }
        }
        try {
            scene.render(0).close()
            scene.mouse(PointerEventType.Press, 120f, 20f)
            scene.mouse(PointerEventType.Release, 120f, 20f)
            for (frame in 1L..16L) scene.render(frame * 20_000_000L).close()
            scene.mouse(PointerEventType.Press, 120f, 60f)
            delay(650)
            scene.mouse(PointerEventType.Move, 120f, 270f)
            scene.render(360_000_000L).close()
            scene.mouse(PointerEventType.Release, 120f, 270f)
            scene.render(400_000_000L).close()
            assertEquals(listOf(steps.reversed()), changes)
            assertFalse(movedParent)
        } finally {
            scene.close()
            scope.cancel()
        }
    }

    @Test
    fun draggingRepeatCardSavesTemplateOrder() = checkScheduledDrag("repeat_tasks")

    @Test
    fun draggingPostponedCardSavesTemplateOrder() = checkScheduledDrag("postponed")

    private fun checkScheduledDrag(section: String) = runBlocking {
        val entries = listOf(Entry("a", name = "Первое"), Entry("b", name = "Второе"))
        val state = if (section == "postponed") DiaryState(postponed = entries) else DiaryState(repeats = entries)
        val requests = Channel<String>(Channel.UNLIMITED)
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val controller = DiaryController(PreviewPlatform(false) { request ->
            requests.send(request)
            """{"data":{}}"""
        }, scope)
        val scene = ImageComposeScene(480, 520, coroutineContext = Dispatchers.Unconfined) {
            DiaryTheme(state, false) { SpecialTasksPage(controller, state, section) }
        }
        try {
            scene.render(0).close()
            scene.render(30_000_000L).close()
            scene.mouse(PointerEventType.Press, 120f, 160f)
            delay(650)
            scene.mouse(PointerEventType.Move, 120f, 350f)
            scene.render(60_000_000L).close()
            scene.mouse(PointerEventType.Release, 120f, 350f)
            val request = diaryJson.parseToJsonElement(withTimeout(5_000) { requests.receive() }).jsonObject
            assertEquals("reorder", request.value("action"))
            assertEquals(jsonObject("section" to section, "group" to null, "ids" to listOf("b", "a")),
                request["args"])
        } finally {
            scene.close()
            scope.cancel()
        }
    }

    @Test
    fun draggingTaskFollowsMouseAndSavesOneReorderOnRelease() = runBlocking {
        val group = Group("work", "Работа", splitByDates = false)
        val tasks = List(3) { Entry("${it + 1}", name = "Дело ${it + 1}", group = group.id) }
        val state = DiaryState(groups = listOf(group), tasks = tasks,
            settings = jsonObject("theme_mode" to "light", "theme_effect" to "none"))
        val requests = Channel<String>(Channel.UNLIMITED)
        val controllerScope = CoroutineScope(Dispatchers.Unconfined)
        val controller = DiaryController(PreviewPlatform(false) { request ->
            requests.send(request)
            """{"data":{}}"""
        }, controllerScope)
        val scene = ImageComposeScene(300, 240, coroutineContext = Dispatchers.Unconfined) {
            DiaryTheme(state, false) {
                Box(Modifier.fillMaxSize().background(LocalDiaryColors.current.background)) {
                    val filter = TaskFilter("disabled", "disabled")
                    HomeEntryList(controller, group, mapOf(group.id to group), rememberHomeEntries(state, group, filter, ""),
                        searched = false, active = true, padding = PaddingValues(12.dp)) {}
                }
            }
        }
        try {
            fun topCardPixel(timeNanos: Long): Int = scene.render(timeNanos).use { image ->
                image.encodeToData()!!.use { ImageIO.read(ByteArrayInputStream(it.bytes)).getRGB(54, 12) }
            }
            scene.render(0).close()
            val before = topCardPixel(30_000_000L)
            scene.mouse(PointerEventType.Press, 120f, 32f)
            delay(650)
            scene.mouse(PointerEventType.Move, 120f, 111f)
            scene.render(50_000_000L).close()
            assertTrue(before != topCardPixel(70_000_000L), "The card should leave its original position during the drag.")
            for (frame in 4L..16L) scene.render(frame * 20_000_000L).close()
            assertEquals(before, topCardPixel(340_000_000L), "The next card should slide into the gap before release.")
            scene.mouse(PointerEventType.Move, 120f, 35f)
            scene.mouse(PointerEventType.Move, 120f, 166f)
            scene.render(360_000_000L).close()
            scene.mouse(PointerEventType.Move, 120f, 100f)
            scene.render(380_000_000L).close()
            assertTrue(requests.tryReceive().isFailure)
            scene.mouse(PointerEventType.Release, 120f, 100f)
            val request = diaryJson.parseToJsonElement(withTimeout(5_000) { requests.receive() }).jsonObject
            assertEquals("reorder", request.value("action"))
            assertEquals(jsonObject("ids" to listOf("2", "1", "3"))["ids"], request["args"]?.jsonObject?.get("ids"))
            assertTrue(requests.tryReceive().isFailure)
        } finally {
            scene.close()
            controllerScope.cancel()
        }
    }

    @Test
    fun draggingAtEdgeScrollsPastInitialViewportAndRespectsDateBoundary() = runBlocking {
        val group = Group("work", "Работа", splitByDates = true)
        val tasks = List(16) {
            Entry("$it", name = if (it == 2) "Длинное дело\nВторая строка\nТретья строка" else "Дело $it",
                group = group.id, created = if (it < 9) "12.12.2026" else "11.12.2026")
        }
        val state = DiaryState(groups = listOf(group), tasks = tasks,
            settings = jsonObject("dialog_animations" to false))
        val requests = Channel<String>(Channel.UNLIMITED)
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val controller = DiaryController(PreviewPlatform(false) { request ->
            requests.send(request)
            """{"data":{}}"""
        }, scope)
        val scene = ImageComposeScene(320, 260, coroutineContext = Dispatchers.Unconfined) {
            DiaryTheme(state, false) {
                val data = rememberHomeEntries(state, group, TaskFilter("disabled", "disabled"), "")
                HomeEntryList(controller, group, mapOf(group.id to group), data,
                    searched = false, active = true, padding = PaddingValues(12.dp)) {}
            }
        }
        try {
            scene.render(0).close()
            scene.mouse(PointerEventType.Press, 120f, 32f)
            delay(650)
            scene.mouse(PointerEventType.Move, 120f, 241f)
            for (frame in 1L..60L) scene.render(frame * 25_000_000L).use { image ->
                // The card's top border must stay at the same height as rows scroll underneath.
                val pixels = image.encodeToData()!!.use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
                assertTrue(pixels.getRGB(60, 221) ushr 24 > 100, "Lost the lifted card on frame $frame")
            }
            assertTrue(requests.tryReceive().isFailure)
            scene.mouse(PointerEventType.Release, 120f, 241f)
            val request = diaryJson.parseToJsonElement(withTimeout(5_000) { requests.receive() }).jsonObject
            val expected = (1..8).map(Int::toString) + "0"
            assertEquals(jsonObject("ids" to expected)["ids"], request["args"]?.jsonObject?.get("ids"))
            assertTrue(requests.tryReceive().isFailure)
        } finally {
            scene.close()
            scope.cancel()
        }
    }

    @Test
    fun draggingSearchResultsOnlySavesChangedOrderWithinSortGroup() = runBlocking {
        val group = Group("work", "Работа", splitByDates = false)
        val tasks = listOf("Дело 1", "Скрыто", "Дело 2", "Дело 3").mapIndexed { i, title ->
            Entry("$i", name = title, group = group.id, status = i == 3)
        }
        val state = DiaryState(groups = listOf(group), tasks = tasks)
        val requests = Channel<String>(Channel.UNLIMITED)
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val pending = CompletableDeferred<String>()
        val controller = DiaryController(PreviewPlatform(false) { request ->
            requests.send(request)
            pending.await()
        }, scope)
        val scene = ImageComposeScene(320, 300, coroutineContext = Dispatchers.Unconfined) {
            DiaryTheme(state, false) {
                val filter = TaskFilter("disabled", "incomplete_first")
                val data = rememberHomeEntries(state, group, filter, "Дело")
                HomeEntryList(controller, group, mapOf(group.id to group), data,
                    searched = true, active = true, padding = PaddingValues(12.dp)) {}
            }
        }
        try {
            scene.render(0).close()
            scene.mouse(PointerEventType.Press, 120f, 32f)
            delay(650)
            scene.mouse(PointerEventType.Move, 120f, 165f)
            scene.render(20_000_000L).close()
            scene.mouse(PointerEventType.Move, 120f, 32f)
            scene.mouse(PointerEventType.Release, 120f, 32f)
            for (frame in 2L..24L) scene.render(frame * 25_000_000L).close()
            assertFalse(controller.busy)
            assertTrue(requests.tryReceive().isFailure)

            scene.mouse(PointerEventType.Press, 120f, 96f)
            delay(650)
            scene.mouse(PointerEventType.Move, 120f, 24f)
            scene.render(625_000_000L).close()
            scene.mouse(PointerEventType.Release, 120f, 24f)
            val request = diaryJson.parseToJsonElement(withTimeout(5_000) { requests.receive() }).jsonObject
            assertEquals(jsonObject("ids" to listOf("2", "0"))["ids"], request["args"]?.jsonObject?.get("ids"))
            for (frame in 26L..50L) scene.render(frame * 25_000_000L).close()
            assertTrue(requests.tryReceive().isFailure)
        } finally {
            scope.cancel()
            scene.close()
        }
    }

    @Test
    fun completingFirstVisibleTaskKeepsScrollPosition() = runBlocking {
        val group = Group("work", "Работа")
        val tasks = List(30) { index ->
            Entry("$index", name = "Дело $index", group = group.id, status = index < 18)
        }
        val state = DiaryState(groups = listOf(group), tasks = tasks)
        val target = tasks[21]
        val updated = state.copy(tasks = tasks.map { if (it.id == target.id) it.copy(status = true) else it })
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val controller = DiaryController(PreviewPlatform(false) {
            """{"data":${diaryJson.encodeToString(updated)}}"""
        }, scope)
        val list = LazyListState(firstVisibleItemIndex = 3, firstVisibleItemScrollOffset = 13)
        val scene = ImageComposeScene(320, 260, coroutineContext = Dispatchers.Unconfined) {
            val current = controller.state ?: state
            DiaryTheme(current, false) {
                val data = rememberHomeEntries(current, group, TaskFilter("disabled", "incomplete_first"), "")
                HomeEntryList(controller, group, mapOf(group.id to group), data,
                    searched = false, active = true, padding = PaddingValues(12.dp), list = list) {}
            }
        }
        try {
            scene.render(0).close()
            assertEquals(target.id, list.layoutInfo.visibleItemsInfo.first().key)
            scene.mouse(PointerEventType.Press, 44f, 27f)
            scene.mouse(PointerEventType.Release, 44f, 27f)
            withTimeout(5_000) {
                while (controller.state?.tasks?.any { it.id == target.id && it.status } != true) delay(10)
            }
            for (frame in 1L..40L) {
                scene.render(frame * 20_000_000L).close()
                assertEquals(3, list.firstVisibleItemIndex)
                assertEquals(13, list.firstVisibleItemScrollOffset)
                if (frame <= 20L) assertEquals(target.id, list.layoutInfo.visibleItemsInfo.first().key)
            }
            assertEquals(tasks[22].id, list.layoutInfo.visibleItemsInfo.first().key)
        } finally {
            scene.close()
            scope.cancel()
        }
    }

    @Test
    fun repeatEditorUsesClickDateAndKeepsTaskDetails() {
        val click = LocalDate(2026, 12, 30)
        val task = Entry("original", name = "Отчёт", group = "work", created = "12-12-2026",
            infoType = "deadline", deadline = "02-01-2027", reminder = true, taskIcon = "home",
            subtasks = listOf(Subtask("Проверить", "one", true)))
        val editor = task.repeatEditor(click)
        assertEquals(null, editor.entry)
        val seed = checkNotNull(editor.repeatSeed)
        assertEquals("3", seed.deadlineDays)
        assertEquals("", seed.deadline)
        assertEquals("home", seed.taskIcon)
        assertTrue(seed.reminder)
        assertEquals(listOf(Subtask("Проверить")), seed.subtasks)
        assertEquals("0", task.copy(deadline = "29-12-2026").repeatEditor(click).repeatSeed?.deadlineDays)
        val period = task.copy(infoType = "execution_period", starts = "2026-12-31T23:15", ends = "2027-01-01T01:00")
        assertEquals(RepeatExecution(1, "23:15", "01:00"), period.repeatEditor(click).repeatSeed?.repeatExecution)
    }

    @Test
    fun completionAnimationsRespectUndoAndMotionSettings() {
        val group = Group("work", "Работа")
        val tasks = listOf("Подготовить отчёт", "Проверить почту", "Назначить встречу", "Купить билеты")
            .mapIndexed { index, name -> Entry("$index", name = name, group = group.id, status = index == 3) }
        var state by mutableStateOf(DiaryState(groups = listOf(group), tasks = tasks))
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val controller = DiaryController(PreviewPlatform(true), scope)
        val list = LazyListState()
        var animating = emptyMap<String, State<Float>>()
        val scene = ImageComposeScene(380, 330, coroutineContext = Dispatchers.Unconfined) {
            DiaryTheme(state, true) {
                val data = rememberHomeEntries(state, group, TaskFilter("disabled", "incomplete_first"), "")
                animating = LocalTaskCompletions.current
                HomeEntryList(controller, group, mapOf(group.id to group), data,
                    searched = false, active = true, padding = PaddingValues(12.dp), list = list) {}
            }
        }
        fun renderAt(ms: Long) = scene.render(ms * 1_000_000L).close()
        fun complete(vararg ids: String) {
            state = state.copy(tasks = tasks.map { it.copy(status = it.id in ids || it.status) })
        }
        fun order() = list.layoutInfo.visibleItemsInfo.map { it.key }
        try {
            renderAt(0)
            assertTrue(animating.isEmpty())
            complete("0")
            for (ms in 20L..220L step 20) renderAt(ms)
            assertTrue(animating.getValue("0").value in 0.3f..0.6f)
            complete("0", "1")
            for (ms in 240L..380L step 20) renderAt(ms)
            assertEquals(setOf("0", "1"), animating.keys)
            assertEquals(listOf("0", "1", "2", "3"), order())
            complete("1")
            for (ms in 400L..580L step 20) renderAt(ms)
            assertEquals(setOf("1"), animating.keys)
            assertEquals(listOf("0", "1", "2", "3"), order())
            for (ms in 600L..920L step 20) renderAt(ms)
            assertTrue(animating.isEmpty())
            assertEquals(listOf("0", "2", "1", "3"), order())
            state = state.copy(settings = jsonObject("dialog_animations" to false))
            renderAt(940)
            complete("0", "1")
            renderAt(960)
            assertTrue(animating.isEmpty())
            assertEquals(listOf("2", "0", "1", "3"), order())
        } finally {
            scene.close()
            scope.cancel()
        }
    }

    private fun ImageComposeScene.mouse(event: PointerEventType, x: Float, y: Float) {
        sendPointerEvent(event, Offset(x, y), type = PointerType.Mouse,
            buttons = PointerButtons(isPrimaryPressed = event != PointerEventType.Release),
            button = if (event == PointerEventType.Move) null else PointerButton.Primary)
    }

    @Test
    fun bundledSecretInitializesOnlyFreshDesktopProfiles() {
        val directory = Files.createTempDirectory("diary-test-secret-").toFile()
        val bundled = directory.resolve("bundled.py")
        val profile = directory.resolve("profile")
        val installed = profile.resolve("secret.py")
        val localKey = profile.resolve(".diary-key")
        try {
            bundled.writeText("ENCRYPTION_KEYWORD = 'test key'\n")
            installBundledDesktopSecret(bundled, profile)
            assertEquals(bundled.readText(), installed.readText())

            installed.writeText("ENCRYPTION_KEYWORD = 'profile key'\n")
            installBundledDesktopSecret(bundled, profile)
            assertEquals("ENCRYPTION_KEYWORD = 'profile key'\n", installed.readText())

            Files.delete(installed.toPath())
            localKey.writeText("existing local key")
            installBundledDesktopSecret(bundled, profile)
            assertFalse(installed.exists())
            assertEquals("existing local key", localKey.readText())
        } finally {
            for (file in listOf(installed, localKey, profile, bundled, directory)) Files.deleteIfExists(file.toPath())
        }
    }

    @Test
    fun enablingReminderInNewTaskSchedulesTheSavedText() = runBlocking {
        val settings = jsonObject("notifications_enabled" to true, "notification_interval" to 15)
        val state = fixture(true).copy(settings = settings)
        val scheduled = CompletableDeferred<ReminderPlan>()
        val platform = object : DiaryPlatform by PreviewPlatform(true) {
            override val needsExactAlarmPermission = true
            override suspend fun exchange(request: String): String {
                val args = diaryJson.parseToJsonElement(request).jsonObject.obj("args")
                val task = Entry("new", name = args.value("text"), reminder = args.flag("reminder"))
                return jsonObject("data" to diaryJson.encodeToJsonElement(DiaryState.serializer(),
                    state.copy(tasks = listOf(task)))).toString()
            }
            override suspend fun applyReminders(plan: ReminderPlan) {
                scheduled.complete(plan)
            }
        }
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val controller = DiaryController(platform, scope)
        val editor = EditorData("tasks", "default", seedText = "Позвонить")
        val scene = ImageComposeScene(390, 844, coroutineContext = Dispatchers.Unconfined) {
            DiaryTheme(state, true) { DiaryBackdrop(settings) { EditEntryScreen(controller, state, editor) } }
        }
        try {
            var time = 0L
            fun click(y: Float) {
                scene.mouse(PointerEventType.Press, 92f, y)
                scene.mouse(PointerEventType.Release, 92f, y)
                repeat(6) { time += 50_000_000L; scene.render(time).close() }
            }
            scene.render(time).close()
            click(501f) // Детали дела
            click(558f) // Напоминать о деле
            click(501f)
            click(625f) // Добавить дело
            val plan = withTimeout(5_000) { scheduled.await() }
            assertTrue(plan.enabled)
            assertEquals(15, plan.interval)
            assertEquals(listOf("Не забывайте:\nПозвонить"), plan.messages(kotlin.time.Clock.System.now(), kotlinx.datetime.TimeZone.UTC))
        } finally {
            scene.close()
            scope.cancel()
        }
    }

    @Test
    @OptIn(InternalComposeUiApi::class)
    fun postponedTaskForTodayRequiresConfirmationBeforeSaving() = runBlocking {
        val state = fixture(false)
        val request = CompletableDeferred<String>()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val controller = DiaryController(PreviewPlatform(false) {
            request.complete(it)
            """{"data":{}}"""
        }, scope)
        val editor = EditorData("postponed", "default", seedText = "Позвонить")
        controller.editor = editor
        val scene = ImageComposeScene(800, 900, coroutineContext = Dispatchers.Unconfined) {
            DiaryTheme(state, false) { DiaryBackdrop(state.settings) { EditEntryScreen(controller, state, editor) } }
        }
        try {
            scene.render(0).close()
            assertTrue(scene.sendKeyEvent(KeyEvent(Key.Enter, KeyEventType.KeyDown)))
            assertEquals("Дата появления — сегодня", controller.alert?.title)
            assertFalse(request.isCompleted)

            controller.back()
            assertNull(controller.alert)
            assertEquals(editor, controller.editor)
            assertFalse(request.isCompleted)
            scene.render(50_000_000L).close()

            scene.mouse(PointerEventType.Press, 250f, 528f)
            scene.mouse(PointerEventType.Release, 250f, 528f)
            scene.render(60_000_000L).close()
            val component = Canvas()
            repeat(4) { index ->
                val digit = '0'
                val nativeEvent = AwtKeyEvent(component, AwtKeyEvent.KEY_TYPED, 0L, 0, AwtKeyEvent.VK_UNDEFINED, digit)
                scene.sendKeyEvent(KeyEvent(Key.Zero, KeyEventType.KeyDown, codePoint = digit.code, nativeEvent = nativeEvent))
                scene.render((index + 7) * 10_000_000L).close()
            }
            assertTrue(scene.sendKeyEvent(KeyEvent(Key.Enter, KeyEventType.KeyDown)))
            val warning = checkNotNull(controller.alert)
            assertEquals("Время появления уже наступило", warning.title)
            assertTrue("00:00" in warning.text)
            assertFalse(request.isCompleted)
            controller.alert = null
            warning.accept()

            val saved = diaryJson.parseToJsonElement(withTimeout(5_000) { request.await() }).jsonObject
            assertEquals("save", saved.value("action"))
            val args = saved.obj("args")
            assertEquals("postponed", args.value("section"))
            assertEquals(today().legacyText(), args.value("planned"))
            assertEquals("00:00", args.value("appearance_time"))
            assertEquals("Позвонить", args.value("text"))
            assertNull(controller.alert)
        } finally {
            scene.close()
            scope.cancel()
        }
    }

    @Test
    @OptIn(InternalComposeUiApi::class)
    fun postponedTaskForLaterTodaySavesWithoutConfirmation() = runBlocking {
        val state = fixture(false)
        val now = LocalDateTime.parse("2030-05-01T12:00")
        val request = CompletableDeferred<String>()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val controller = DiaryController(PreviewPlatform(false) {
            request.complete(it)
            """{"data":{}}"""
        }, scope)
        val editor = EditorData("postponed", "default", seedText = "Позвонить")
        controller.editor = editor
        val scene = ImageComposeScene(800, 900, coroutineContext = Dispatchers.Unconfined) {
            DiaryTheme(state, false) {
                DiaryBackdrop(state.settings) { EditEntryScreen(controller, state, editor) { now } }
            }
        }
        try {
            scene.render(0).close()
            scene.mouse(PointerEventType.Press, 250f, 528f)
            scene.mouse(PointerEventType.Release, 250f, 528f)
            scene.render(10_000_000L).close()
            val component = Canvas()
            val digits = listOf(Key.One to '1', Key.Two to '2', Key.Three to '3', Key.Zero to '0')
            digits.forEachIndexed { index, (key, digit) ->
                val nativeEvent = AwtKeyEvent(component, AwtKeyEvent.KEY_TYPED, 0L, 0, AwtKeyEvent.VK_UNDEFINED, digit)
                scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown, codePoint = digit.code, nativeEvent = nativeEvent))
                scene.render((index + 2) * 10_000_000L).close()
            }
            assertTrue(scene.sendKeyEvent(KeyEvent(Key.Enter, KeyEventType.KeyDown)))
            assertNull(controller.alert)
            val saved = diaryJson.parseToJsonElement(withTimeout(5_000) { request.await() }).jsonObject
            assertEquals("save", saved.value("action"))
            assertEquals(now.date.legacyText(), saved.obj("args").value("planned"))
            assertEquals("12:30", saved.obj("args").value("appearance_time"))
        } finally {
            scene.close()
            scope.cancel()
        }
    }

    @Test
    @OptIn(InternalComposeUiApi::class)
    fun editingPostponedTasksAppliesTheSameDateAndTimeChecks() = runBlocking {
        data class Case(val date: String, val time: String, val warning: String? = null, val blocked: Boolean = false)
        val now = LocalDateTime.parse("2030-05-01T12:00")
        val cases = listOf(
            Case("30-04-2030", "13:00", blocked = true),
            Case("01-05-2030", "24:00", blocked = true),
            Case("01-05-2030", "", "Дата появления — сегодня"),
            Case("01-05-2030", "11:59", "Время появления уже наступило"),
            Case("01-05-2030", "12:00", "Время появления уже наступило"),
            Case("01-05-2030", "12:01"),
            Case("02-05-2030", "00:00"),
        )
        for (case in cases) {
            val entry = Entry("saved", name = "Позвонить", date = case.date, appearanceTime = case.time)
            val state = fixture(false).copy(postponed = listOf(entry))
            val request = CompletableDeferred<String>()
            val scope = CoroutineScope(Dispatchers.Unconfined)
            val controller = DiaryController(PreviewPlatform(false) {
                request.complete(it)
                """{"data":{}}"""
            }, scope)
            val editor = EditorData("postponed", "default", entry)
            controller.editor = editor
            val scene = ImageComposeScene(800, 900, coroutineContext = Dispatchers.Unconfined) {
                DiaryTheme(state, false) {
                    DiaryBackdrop(state.settings) { EditEntryScreen(controller, state, editor) { now } }
                }
            }
            try {
                scene.render(0).close()
                assertTrue(scene.sendKeyEvent(KeyEvent(Key.Enter, KeyEventType.KeyDown)), "$case")
                assertEquals(case.warning, controller.alert?.title, "$case")
                if (case.blocked) {
                    assertFalse(controller.busy, "$case")
                    assertFalse(request.isCompleted, "$case")
                    assertEquals(editor, controller.editor)
                    continue
                }
                if (case.warning != null) {
                    assertFalse(request.isCompleted)
                    val warning = checkNotNull(controller.alert)
                    assertTrue(warning.text.endsWith("Сохранить изменения?"))
                    controller.alert = null
                    warning.accept()
                }
                val saved = diaryJson.parseToJsonElement(withTimeout(5_000) { request.await() }).jsonObject
                val args = saved.obj("args")
                assertEquals("save", saved.value("action"))
                assertEquals(entry.id, args.value("id"))
                assertEquals(case.date, args.value("planned"))
                assertEquals(case.time, args.value("appearance_time"))
            } finally {
                scene.close()
                scope.cancel()
            }
        }
    }

    @Test
    @OptIn(InternalComposeUiApi::class)
    fun specialTaskShortcutsUseCalendarDeadlinesOrDaysFromAppearance() = runBlocking {
        data class Case(val section: String, val editing: Boolean, val buttonX: Float?,
                        val deadline: String = "", val days: String = "", val manualInput: String = "",
                        val priority: String = "Неважно", val initialDeadline: String = "", val initialDays: String = "")
        val now = LocalDateTime.parse("2030-05-01T12:00")
        val cases = listOf(
            Case("repeat_tasks", false, 170f, days = "0"),
            Case("repeat_tasks", true, 170f, days = "0", initialDays = "1"),
            Case("repeat_tasks", true, null, days = "0", initialDays = "0"),
            Case("repeat_tasks", false, 260f, days = "1"),
            Case("repeat_tasks", true, 335f, days = "3", manualInput = "3"),
            Case("repeat_tasks", true, 335f, days = "0", manualInput = "0"),
            Case("postponed", false, 260f, deadline = "02-05-2030"),
            Case("postponed", true, 335f, deadline = "04-05-2030", manualInput = "04-05-2030"),
            Case("repeat_tasks", true, 485f, priority = "Важно"),
            Case("postponed", false, 485f, priority = "Важно"),
            Case("repeat_tasks", true, null, deadline = "10-05-2030", initialDeadline = "10-05-2030"),
            Case("postponed", true, null, days = "2", initialDays = "2"),
            Case("postponed", true, 260f, deadline = "02-05-2030", initialDays = "2"),
            Case("repeat_tasks", true, 260f, days = "1", initialDeadline = "10-05-2030"),
        )
        for (case in cases) {
            val state = fixture(false)
            val entry = if (case.editing) Entry("saved", name = "Позвонить", date = "02-05-2030",
                deadline = case.initialDeadline, deadlineDays = case.initialDays,
                infoType = if (case.initialDeadline.isNotEmpty() || case.initialDays.isNotEmpty()) "deadline" else "created_date") else null
            val editor = EditorData(case.section, "default", entry, seedText = "Позвонить")
            val request = CompletableDeferred<String>()
            val scope = CoroutineScope(Dispatchers.Unconfined)
            val controller = DiaryController(PreviewPlatform(false) {
                request.complete(it)
                """{"data":{}}"""
            }, scope)
            controller.editor = editor
            val scene = ImageComposeScene(800, 900, coroutineContext = Dispatchers.Unconfined) {
                DiaryTheme(state, false) {
                    DiaryBackdrop(state.settings) { EditEntryScreen(controller, state, editor) { now } }
                }
            }
            try {
                scene.render(0).close()
                case.buttonX?.let { x ->
                    scene.mouse(PointerEventType.Press, x, 373f)
                    scene.mouse(PointerEventType.Release, x, 373f)
                    scene.render(10_000_000L).close()
                }
                if (case.manualInput.isNotEmpty()) {
                    val inputY = if (case.section == "repeat_tasks") 606f else 470f
                    scene.mouse(PointerEventType.Press, 250f, inputY)
                    scene.mouse(PointerEventType.Release, 250f, inputY)
                    scene.render(20_000_000L).close()
                    val component = Canvas()
                    case.manualInput.forEachIndexed { index, char ->
                        val event = AwtKeyEvent(component, AwtKeyEvent.KEY_TYPED, 0L, 0, AwtKeyEvent.VK_UNDEFINED, char)
                        scene.sendKeyEvent(KeyEvent(Key.Unknown, KeyEventType.KeyDown, codePoint = char.code, nativeEvent = event))
                        scene.render((index + 3) * 10_000_000L).close()
                    }
                }
                assertTrue(scene.sendKeyEvent(KeyEvent(Key.Enter, KeyEventType.KeyDown)), "$case")
                controller.alert?.let { warning ->
                    assertEquals("Дата появления — сегодня", warning.title)
                    controller.alert = null
                    warning.accept()
                }
                val saved = diaryJson.parseToJsonElement(withTimeout(5_000) { request.await() }).jsonObject
                val args = saved.obj("args")
                assertEquals("save", saved.value("action"), "$case")
                assertEquals(case.section, args.value("section"), "$case")
                assertEquals(if (case.priority == "Важно") "priority" else "deadline", args.value("info_type"), "$case")
                assertEquals(case.deadline, args.value("deadline"), "$case")
                assertEquals(case.days, args.value("deadline_days"), "$case")
                assertEquals(case.priority, args.value("priority"), "$case")
            } finally {
                scene.close()
                scope.cancel()
            }
        }
    }

    @Test
    fun importantShortcutSavesPriorityFromPhoneEditor() = runBlocking {
        val state = fixture(true)
        val request = CompletableDeferred<String>()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val controller = DiaryController(PreviewPlatform(true) {
            request.complete(it)
            """{"data":{}}"""
        }, scope)
        val editor = EditorData("tasks", "default", seedText = "Отправить отчёт")
        val scene = ImageComposeScene(390, 844, coroutineContext = Dispatchers.Unconfined) {
            DiaryTheme(state, true) { DiaryBackdrop(state.settings) { EditEntryScreen(controller, state, editor) } }
        }
        try {
            scene.render(0).close()
            // At 390 dp the time shortcut ends the first row and «Важно» starts the second.
            scene.mouse(PointerEventType.Press, 70f, 400f)
            scene.mouse(PointerEventType.Release, 70f, 400f)
            scene.render(50_000_000L).close()
            scene.mouse(PointerEventType.Press, 90f, 625f)
            scene.mouse(PointerEventType.Release, 90f, 625f)
            val saved = diaryJson.parseToJsonElement(withTimeout(5_000) { request.await() }).jsonObject
            assertEquals("save", saved.value("action"))
            val args = saved.getValue("args").jsonObject
            assertEquals("priority", args.value("info_type"))
            assertEquals("Важно", args.value("priority"))
        } finally {
            scene.close()
            scope.cancel()
        }
    }

    @Test
    fun rendersMainScreenAndFullPageEditorAtDesktopAndPhoneWidths() = runBlocking {
        for ((phone, width, height) in listOf(Triple(false, 1050, 750), Triple(true, 390, 844))) {
            val controller = DiaryController(PreviewPlatform(phone), CoroutineScope(Dispatchers.Unconfined))
            val state = fixture(phone)
            val prefix = if (phone) "phone" else "desktop"
            val home = render(width, height, "$prefix-home") {
                DiaryTheme(state, phone) { DiaryBackdrop(state.settings) { HomePage(controller, state) } }
            }
            if (phone) {
                val syncing = DiaryController(PreviewPlatform(true) { """{"data":{"upload_pending":true}}""" }, this)
                syncing.update()
                render(260, height, "narrow-phone-home-upload") {
                    DiaryTheme(state, true) { DiaryBackdrop(state.settings) { HomePage(syncing, state) } }
                }
                render(width, height, "phone-home-upload") {
                    DiaryTheme(state, true) { DiaryBackdrop(state.settings) { HomePage(syncing, state) } }
                }
                val offline = DiaryController(PreviewPlatform(true) {
                    """{"data":{"cloud_configured":true,"cloud_connected":false}}"""
                }, this)
                offline.update()
                offline.dismissOfflineDialog()
                render(width, height, "phone-home-offline") {
                    DiaryTheme(state, true) { DiaryBackdrop(state.settings) { HomePage(offline, state) } }
                }
            }
            val editor = render(width, height, "$prefix-editor") {
                DiaryTheme(state, phone) { DiaryBackdrop(state.settings) { EditEntryScreen(controller, state, EditorData("tasks", "default")) } }
            }
            assertFalse(home.contentEquals(editor))
            render(width, height, "$prefix-settings") {
                DiaryTheme(state, phone) { DiaryBackdrop(state.settings) { SettingsPage(controller, state, "settings") } }
            }
            render(width, height, "$prefix-calendar") {
                DiaryTheme(state, phone) { DiaryBackdrop(state.settings) { CalendarPage(controller, state) } }
            }
        }
    }

    @Test
    fun textFieldOutlineFollowsFocusAndTheme() {
        val palettes = listOf(
            Triple("light", "", 0xff666666.toInt()),
            Triple("dark", "", 0xffa6a6a6.toInt()),
            Triple("light", "#007050", 0xff007050.toInt()),
            Triple("light", "#F3F4F7", 0xff171717.toInt()),
        )
        for ((theme, accent, expectedOutline) in palettes) {
            val state = DiaryState(
                settings = jsonObject("theme_mode" to theme, "theme_effect" to "none", "animated_wallpaper" to "none"),
                appearance = jsonObject("accent" to accent),
            )
            val scene = ImageComposeScene(260, 140, coroutineContext = Dispatchers.Unconfined) {
                DiaryTheme(state, false) {
                    DiaryBackdrop(state.settings) {
                        Column(Modifier.fillMaxSize().padding(12.dp)) {
                            DiaryField("", {}, "Первое поле")
                            Spacer(Modifier.height(8.dp))
                            DiaryField("", {}, "Второе поле")
                        }
                    }
                }
            }
            try {
                fun click(y: Float) {
                    val position = Offset(80f, y)
                    scene.sendPointerEvent(PointerEventType.Press, position)
                    scene.sendPointerEvent(PointerEventType.Release, position)
                }
                fun snapshot(millis: Long) = scene.render(millis * 1_000_000L).use { image ->
                    image.encodeToData()!!.use { data -> ImageIO.read(ByteArrayInputStream(data.bytes)) }
                }
                scene.render(0).close()
                val initial = snapshot(50)
                click(34f)
                scene.render(70_000_000L).close()
                scene.render(90_000_000L).close()
                val first = snapshot(250)
                assertEquals(expectedOutline, first.getRGB(130, 13), "Первое поле, $theme $accent")
                assertEquals(initial.getRGB(130, 69), first.getRGB(130, 69))
                click(90f)
                scene.render(270_000_000L).close()
                scene.render(290_000_000L).close()
                val second = snapshot(450)
                assertEquals(initial.getRGB(130, 13), second.getRGB(130, 13))
                assertEquals(expectedOutline, second.getRGB(130, 69), "Второе поле, $theme $accent")
            } finally {
                scene.close()
            }
        }
    }

    @Test
    fun groupListTransitionUsesMotionOnlyWhenEnabled() {
        for (motion in listOf(true, false)) {
            val scope = CoroutineScope(Dispatchers.Unconfined)
            val controller = DiaryController(PreviewPlatform(true), scope)
            val fixture = fixture(true)
            val state = fixture.copy(
                tasks = fixture.tasks + Entry("work-task", name = "Проверить новую группу", group = "work"),
                settings = jsonObject("theme_mode" to "light", "theme_effect" to "none",
                    "animated_wallpaper" to "none", "dialog_animations" to motion),
            )
            val scene = ImageComposeScene(320, 700, coroutineContext = Dispatchers.Unconfined) {
                DiaryTheme(state, true) { DiaryBackdrop(state.settings) { HomePage(controller, state) } }
            }
            try {
                fun snapshot(millis: Long) = scene.render(millis * 1_000_000L).use { image ->
                    image.encodeToData()!!.use { data ->
                        val frame = ImageIO.read(ByteArrayInputStream(data.bytes))
                        frame.getRGB(0, 160, 320, 240, null, 0, 320)
                    }
                }
                scene.render(0).close()
                val initial = snapshot(50)
                controller.activeGroup = "work"
                scene.render(60_000_000L).close()
                scene.render(75_000_000L).close()
                val midway = snapshot(100)
                scene.render(350_000_000L).close()
                val settled = snapshot(400)
                assertFalse(initial.contentEquals(settled))
                assertEquals(!motion, midway.contentEquals(settled), "Анимации интерфейса: $motion")
            } finally {
                scene.close()
                scope.cancel()
            }
        }
    }

    @Test
    fun rendersHourlyTableAndOpensEditorFromAnEmptyCell() {
        val day = LocalDate(2080, 12, 5)
        val entries = (1..4).map { index ->
            jsonObject("task_id" to index.toString(), "name" to "Дело $index", "group" to "default",
                "start" to "2080-12-05 03:00:00", "end" to "2080-12-05 04:00:00", "completed" to (index == 2))
        }
        val hours = jsonObject("3" to entries)
        assertEquals("2", hours.cellEntries(ScheduleHour(3, "default"), "complete_first").first().value("task_id"))
        assertEquals(LocalDate(2080, 12, 6), executionEndDate(day, "23:00", "00:00"))
        assertNull(executionEndDate(day, "23:00", "22:00"))

        for ((phone, width, height) in listOf(Triple(false, 1050, 750), Triple(true, 390, 844))) {
            val controller = DiaryController(PreviewPlatform(phone), CoroutineScope(Dispatchers.Unconfined))
            val state = fixture(phone).copy(tasks = entries.map { event ->
                Entry(event.value("task_id"), name = event.value("name"), status = event.flag("completed"))
            })
            var opened: ScheduleHour? = null
            val content: @Composable () -> Unit = {
                DiaryTheme(state, phone) {
                    DiaryBackdrop(state.settings) {
                        Box(Modifier.fillMaxSize().padding(20.dp)) {
                            DayScheduleTable(controller, state, state.groups.filter { it.type == "tasks" }, hours,
                                "complete_first", day, add = { hour, group -> opened = ScheduleHour(hour, group) },
                                showHour = {}, showDetails = {})
                        }
                    }
                }
            }
            val scene = ImageComposeScene(width, height, coroutineContext = Dispatchers.Unconfined, content = content)
            try {
                scene.render(0).close()
                scene.render(50_000_000L).close()
                val emptyCell = Offset(160f, 64f)
                scene.sendPointerEvent(PointerEventType.Press, emptyCell)
                scene.sendPointerEvent(PointerEventType.Release, emptyCell)
                scene.render(100_000_000L).close()
                assertEquals(ScheduleHour(0, "default"), opened)
            } finally {
                scene.close()
            }
            render(width, height, "${if (phone) "phone" else "desktop"}-schedule-table", content)
        }
    }

    @Test
    fun rendersPriorityInTheDailyListUsingTheTaskCardColor() {
        val task = Entry("priority", name = "Запланированное дело", infoType = "priority", priority = "Очень важно")
        val entry = jsonObject("task_id" to task.id, "name" to task.name, "group" to task.group, "kind" to "repeat")
        val response = jsonObject("data" to jsonObject("due" to listOf(entry))).toString()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        try {
            val controller = DiaryController(PreviewPlatform(true) { response }, scope)
            val state = fixture(true).copy(tasks = listOf(task))
            var badgeInk = 0
            val preview = render(390, 844, "phone-schedule-priority") {
                DiaryTheme(state, true) {
                    badgeInk = LocalDiaryColors.current.danger.toArgb()
                    CalendarPage(controller, state)
                }
            }
            val image = ImageIO.read(preview.inputStream())
            assertTrue(badgeInk in image.getRGB(0, 0, image.width, image.height, null, 0, image.width))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun readsSavedAppearanceBeforeWaitingForDiaryData() = runBlocking {
        val settings = jsonObject("load_screen" to true, "font_family" to "PT Serif", "animated_wallpaper" to "none")
        val appearance = jsonObject("accent" to "#123456")
        val preferences = CompletableDeferred<String>()
        val snapshot = CompletableDeferred<String>()
        val snapshotRequested = CompletableDeferred<Unit>()
        val platform = PreviewPlatform(false) { request ->
            when (diaryJson.parseToJsonElement(request).jsonObject.value("action")) {
                "startup_preferences" -> preferences.await()
                "snapshot" -> {
                    snapshotRequested.complete(Unit)
                    snapshot.await()
                }
                else -> error("Unexpected bridge call")
            }
        }
        val scope = CoroutineScope(Dispatchers.Unconfined)
        try {
            val controller = DiaryController(platform, scope)
            controller.start()
            assertNull(controller.startupAppearance)
            assertFalse(controller.loadingPage)
            assertFalse(controller.firstFrameReady)
            preferences.complete(jsonObject("data" to jsonObject("settings" to settings, "appearance" to appearance)).toString())
            withTimeout(5_000) { snapshotRequested.await() }
            assertEquals(settings, controller.startupAppearance?.settings)
            assertEquals(appearance, controller.startupAppearance?.appearance)
            assertTrue(controller.loadingPage)
            assertTrue(controller.firstFrameReady)
            assertNull(controller.state)
            val startup = scope.coroutineContext[Job]!!.children.single()
            snapshot.complete(jsonObject("data" to jsonObject("version" to "test", "settings" to settings, "appearance" to appearance)).toString())
            withTimeout(5_000) { startup.join() }
            assertEquals(settings, controller.state?.settings)
            assertFalse(controller.loadingPage)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun previewImageFitsViewportWithoutUpscaling() {
        val source = BufferedImage(1200, 800, BufferedImage.TYPE_INT_ARGB)
        val encoded = ByteArrayOutputStream().also { ImageIO.write(source, "png", it) }.toByteArray()
        for ((bounds, expected) in listOf(
            IntSize(300, 300) to IntSize(300, 200),
            IntSize(500, 100) to IntSize(150, 100),
            IntSize(1600, 900) to IntSize(1200, 800),
        )) {
            val preview = decodePreviewImage(encoded, bounds)
            assertEquals(expected, IntSize(preview.width, preview.height))
        }
    }

    @Test
    fun backgroundRefreshKeepsTheEditorAvailableAndSerializesWrites() = runBlocking {
        withTimeout(5_000) {
            val backgroundStarted = CompletableDeferred<Unit>()
            val cloudResponse = CompletableDeferred<String>()
            val saved = CompletableDeferred<Unit>()
            val platform = PreviewPlatform(false) { request ->
                when (diaryJson.parseToJsonElement(request).jsonObject.value("action")) {
                    "background_refresh" -> {
                        backgroundStarted.complete(Unit)
                        cloudResponse.await()
                    }
                    "save" -> jsonObject("data" to jsonObject("version" to "saved")).toString()
                    else -> error("Unexpected bridge call")
                }
            }
            val controller = DiaryController(platform, this)
            val editor = EditorData("tasks", "default")
            controller.editor = editor
            launch { controller.refreshInBackground() }
            backgroundStarted.await()
            assertFalse(controller.busy)
            assertFalse(controller.loadingPage)
            assertEquals(editor, controller.editor)

            controller.work {
                controller.update("save")
                saved.complete(Unit)
            }
            assertFalse(saved.isCompleted)
            cloudResponse.complete(jsonObject("data" to jsonObject("version" to "synced")).toString())
            saved.await()
            assertEquals("saved", controller.state?.version)
        }
    }

    @Test
    fun actionLensFollowsPressAcrossButtonsAndHidesOnRelease() {
        val lens = ActionLens(2)
        val scene = ImageComposeScene(100, 140, coroutineContext = Dispatchers.Unconfined) {
            DiaryTheme(DiaryState(settings = jsonObject("theme_effect" to "liquid_glass_half")), true) {
                Column(Modifier.fillMaxSize().padding(10.dp).actionLens(lens, vertical = true)) {
                    repeat(2) { Box(lens.slot(it).fillMaxSize().weight(1f)) }
                }
            }
        }
        try {
            scene.render(0L).close()
            scene.sendPointerEvent(PointerEventType.Press, Offset(50f, 40f), type = PointerType.Touch)
            assertTrue(lens.visible)
            assertEquals(30f, lens.target?.center?.y)
            scene.render(100_000_000L).close()
            scene.sendPointerEvent(PointerEventType.Move, Offset(50f, 100f), type = PointerType.Touch)
            assertEquals(90f, lens.target?.center?.y)
            scene.render(200_000_000L).close()
            scene.render(300_000_000L).close()
            scene.sendPointerEvent(PointerEventType.Release, Offset(50f, 100f), type = PointerType.Touch)
            assertFalse(lens.visible)
        } finally {
            scene.close()
        }
    }

    @Test
    fun firstLaunchNoticePrecedesAccountAndTutorial() = runBlocking {
        val platform = PreviewPlatform(true) { """{"data":{"cloud_configured":true}}""" }
        val first = DiaryController(object : DiaryPlatform by platform {
            override val firstLaunch = true
        }, this)
        first.update()
        first.startupDialogs()
        assertTrue(first.showLoginNotice)
        assertFalse(first.offerTutorial)
        assertEquals("home", first.page)
        first.dismissLoginNotice()
        first.startupDialogs()
        assertFalse(first.showLoginNotice)
        assertEquals("account", first.page)
        assertFalse(DiaryController(platform, this).showLoginNotice)
    }

    @Test
    fun tutorialRepeatsUntilCompletedOrRemindersDisabled() = runBlocking {
        for ((start, dontRemind, finish) in listOf(
            Triple(false, false, false), Triple(true, false, false), Triple(true, false, true),
            Triple(false, true, false), Triple(true, true, false),
        )) {
            var completed = false
            var step = ""
            val platform = PreviewPlatform(false) { request ->
                val command = diaryJson.parseToJsonElement(request).jsonObject
                when (command.value("action")) {
                    "app_update" -> return@PreviewPlatform """{"data":{"version":"new"}}"""
                    "tutorial_step" -> step = command.obj("args").value("step")
                    "setting" -> {
                        assertEquals("tutorial_completed", command.obj("args").value("name"))
                        completed = command.obj("args").flag("value")
                        step = ""
                    }
                }
                jsonObject("data" to jsonObject("cloud_configured" to true, "cloud_connected" to false,
                    "settings" to jsonObject("tutorial_completed" to completed, "tutorial_step" to step))).toString()
            }
            val controller = DiaryController(platform, this)
            controller.update()
            assertFalse(controller.offerTutorial)
            controller.startupDialogs()
            assertEquals("account", controller.page)
            assertFalse(controller.offerTutorial)
            controller.dismissOfflineDialog()
            assertFalse(controller.offerTutorial)
            controller.availableUpdate = null
            assertTrue(controller.offerTutorial)
            controller.answerTutorial(start, dontRemind)
            assertFalse(controller.offerTutorial)
            assertEquals(if (start) Tip.Credentials else null, controller.tutorial?.current)
            assertEquals("account", controller.page)
            val jobs = coroutineContext[Job]!!
            suspend fun awaitSettings() {
                val writes = jobs.children.toList()
                withTimeout(5_000) { writes.forEach { it.join() } }
            }
            awaitSettings()
            assertEquals(dontRemind, completed)
            assertEquals(if (start && !dontRemind) "Credentials" else "", step)
            if (start) {
                val tour = checkNotNull(controller.tutorial)
                repeat(tour.steps.lastIndex) { controller.advanceTutorial() }
                assertTrue(tour.last)
                if (finish) controller.advanceTutorial() else controller.back()
                awaitSettings()
            }
            assertNull(controller.tutorial)
            assertFalse(controller.offerTutorial)
            assertEquals(finish || dontRemind, completed)
            val reopened = DiaryController(platform, this)
            reopened.update()
            reopened.startupDialogs()
            reopened.dismissOfflineDialog()
            reopened.availableUpdate = null
            assertEquals(if (completed) "home" else "account", reopened.page)
            assertEquals(!completed, reopened.offerTutorial)
            assertEquals(if (start && !completed) Tip.Replay else null, reopened.tutorialStep)
        }
    }

    @Test
    fun tutorialResumesExactStepAfterMovingBackOrDeferring() = runBlocking {
        var saved = ""
        val platform = PreviewPlatform(true) { request ->
            val command = diaryJson.parseToJsonElement(request).jsonObject
            when (command.value("action")) {
                "tutorial_step" -> saved = command.obj("args").value("step")
                "app_update" -> return@PreviewPlatform """{"data":null}"""
            }
            jsonObject("data" to jsonObject("settings" to jsonObject("tutorial_step" to saved))).toString()
        }
        val jobs = coroutineContext[Job]!!
        suspend fun launchDiary(): DiaryController {
            val writes = jobs.children.toList()
            withTimeout(5_000) { writes.forEach { it.join() } }
            val controller = DiaryController(platform, this)
            controller.update()
            controller.startupDialogs()
            assertTrue(controller.offerTutorial)
            return controller
        }
        val first = launchDiary()
        first.answerTutorial(true)
        val tour = checkNotNull(first.tutorial)
        repeat(tour.steps.indexOf(Tip.Files) + 1) { first.advanceTutorial() }
        tour.previous()
        assertEquals(Tip.Files, tour.current)
        val deferred = launchDiary()
        assertEquals(Tip.Files, deferred.tutorialStep)
        deferred.answerTutorial(false)
        assertFalse(deferred.offerTutorial)
        val resumed = launchDiary()
        resumed.answerTutorial(true)
        assertEquals(Tip.Files, resumed.tutorial?.current)
        resumed.advanceTutorial()
        resumed.back()
        val restarted = launchDiary()
        assertEquals(Tip.Save, restarted.tutorialStep)
        restarted.answerTutorial(true, restart = true)
        assertEquals(Tip.OpenAccount, launchDiary().tutorialStep)
        assertNull(savedTutorialTip("RemovedStep", mobile = false))
        assertEquals(Tip.Refresh, savedTutorialTip("MobileRefresh", mobile = false))
    }

    @Test
    fun tutorialFromSettingsOffersResumeOrRestartOnlyWithProgress() = runBlocking {
        val controller = DiaryController(PreviewPlatform(false) { """{"data":{"settings":{"tutorial_step":"Files"}}}""" }, this)
        controller.update()
        controller.answerTutorial(start = false)
        controller.open("settings")
        assertFalse(controller.offerTutorial)
        controller.requestTutorialFromSettings()
        assertTrue(controller.offerTutorial)
        assertNull(controller.tutorial)
        controller.answerTutorial(start = false)
        assertFalse(controller.offerTutorial)
        assertEquals("settings", controller.page)
        assertEquals(Tip.Files, controller.tutorialStep)

        controller.requestTutorialFromSettings()
        controller.answerTutorial(start = true)
        assertEquals(Tip.Files, controller.tutorial?.current)
        controller.advanceTutorial()
        controller.back()
        controller.requestTutorialFromSettings()
        assertTrue(controller.offerTutorial)
        assertEquals(Tip.Save, controller.tutorialStep)
        controller.answerTutorial(start = true, restart = true)
        assertEquals(Tip.OpenAccount, controller.tutorial?.current)
        assertEquals(Tip.OpenAccount, controller.tutorialStep)
        assertFalse(controller.offerTutorial)
    }

    @Test
    fun tutorialHighlightsEveryStepWithoutEditingTheDiary() {
        for ((w, h) in listOf(360 to 640, 740 to 360, 1100 to 730)) {
            val phone = w < 800
            val state = if (h < 400) DiaryState(settings = jsonObject("action_panel_position" to "right",
                "group_panel_position" to "bottom", "theme_effect" to "none",
                "special_tasks_separate_dialogs" to true)) else fixture(phone)
            val scope = CoroutineScope(Dispatchers.Unconfined)
            val controller = DiaryController(PreviewPlatform(phone), scope)
            controller.open("settings")
            controller.requestTutorialFromSettings()
            val tour = checkNotNull(controller.tutorial)
            val scene = ImageComposeScene(w, h, coroutineContext = Dispatchers.Unconfined) {
                DiaryTheme(state, phone) { DiaryBackdrop(state.settings) { TutorialScreen(controller, state, tour) } }
            }
            try {
                var frame = 0L
                for (tip in tour.steps) {
                    assertEquals(tip, tour.current)
                    repeat(10) { scene.render(frame++ * 80_000_000L).close() }
                    val rect = checkNotNull(tour.highlight) { "Нет подсветки $tip ($w)" }
                    if (tip == Tip.RepeatRule) {
                        assertTrue(rect.height >= 48f, "Обрезан выбор типа повторения ($w): $rect")
                    }
                    assertTrue(rect.width > 20 && rect.height > 20 && rect.top >= 0 && rect.bottom <= h,
                        "Подсветка $tip ($w) за пределами экрана: $rect")
                    val panel = tour.panel
                    assertFalse(panel.overlaps(rect), "Подсказка закрывает $tip ($w): $panel, $rect")
                    System.getenv("DIARY_RENDER_DIR")?.let { output ->
                        File(output).apply { mkdirs() }.resolve("tour-$w-$tip.png").writeBytes(
                            scene.render(frame++ * 80_000_000L).use { it.encodeToData()!!.use { data -> data.bytes } })
                    }
                    scene.mouse(PointerEventType.Press, rect.center.x, rect.center.y)
                    scene.mouse(PointerEventType.Release, rect.center.x, rect.center.y)
                    if (tip != Tip.OpenAccount) {
                        assertEquals(tip, tour.current)
                        scene.mouse(PointerEventType.Press, panel.right - 49f, panel.bottom - 34f)
                        scene.mouse(PointerEventType.Release, panel.right - 49f, panel.bottom - 34f)
                    }
                }
                assertTrue(tour.last)
                assertNull(controller.tutorial)
                assertNull(controller.editor)
                controller.answerTutorial(true)
                controller.back()
                assertNull(controller.tutorial)
                assertEquals(listOf("home", "settings"), controller.routes.toList())
            } finally {
                scene.close()
                scope.cancel()
            }
        }
    }

    @Test
    fun dropboxRetryShowsTheResultAndDoesNotReopenAfterDismissal() = runBlocking {
        val requests = Channel<Unit>(Channel.UNLIMITED)
        val responses = Channel<String>()
        val controller = DiaryController(PreviewPlatform(false) { request ->
            when (diaryJson.parseToJsonElement(request).jsonObject.value("action")) {
                "snapshot" -> """{"data":{"cloud_configured":true,"cloud_connected":false}}"""
                "check_dropbox" -> {
                    requests.send(Unit)
                    responses.receive()
                }
                else -> error("Unexpected bridge call")
            }
        }, this)
        controller.update()
        assertEquals(DropboxCheck.Idle, controller.offlineDialog)
        suspend fun check(response: String, dismiss: Boolean = false) {
            controller.retryDropbox()
            controller.retryDropbox()
            assertEquals(DropboxCheck.Checking, controller.offlineDialog)
            val job = coroutineContext[Job]!!.children.single()
            withTimeout(5_000) {
                requests.receive()
                if (dismiss) controller.dismissOfflineDialog()
                responses.send(response)
                job.join()
            }
        }
        check("""{"data":{"connected":false,"message":"Ошибка соединения с Dropbox."}}""")
        assertEquals(DropboxCheck.Failed("Ошибка соединения с Dropbox."), controller.offlineDialog)
        assertTrue(controller.state!!.cloudOffline)
        check("""{"data":{"connected":true}}""")
        assertEquals(DropboxCheck.Connected, controller.offlineDialog)
        assertTrue(controller.state!!.cloudConnected == true)
        controller.dismissOfflineDialog()
        controller.update()
        check("""{"data":{"connected":true}}""", dismiss = true)
        assertFalse(controller.showOfflineDialog)
        assertTrue(controller.state!!.cloudConnected == true)
    }

    @Test
    fun rendersDropboxRetryAtPhoneWidth() {
        val states = listOf(DropboxCheck.Idle, DropboxCheck.Checking,
            DropboxCheck.Failed("Ошибка соединения с Dropbox."), DropboxCheck.Connected)
        val images = states.mapIndexed { index, status ->
            render(320, 620, "dropbox-retry-$index") {
                DiaryTheme(fixture(true), true) {
                    DropboxOfflineDialog(status, retry = {}, dismiss = {})
                }
            }
        }
        assertTrue(images.zipWithNext().all { (before, after) -> !before.contentEquals(after) })
    }

    @Test
    fun offlineDialogFollowsDropboxConnectionAndCanBeDismissed() = runBlocking {
        var configured = false
        var connected = false
        var showWarning = true
        val controller = DiaryController(PreviewPlatform(false) { request ->
            val command = diaryJson.parseToJsonElement(request).jsonObject
            val action = command.value("action")
            if (action == "setting") {
                assertEquals(SHOW_DROPBOX_OFFLINE_WARNING, command.obj("args").value("name"))
                showWarning = command.obj("args").flag("value")
            }
            jsonObject("data" to jsonObject(
                "cloud_configured" to configured,
                "cloud_connected" to connected,
                "upload_blocked" to (action == "save" && !connected),
                "settings" to jsonObject(SHOW_DROPBOX_OFFLINE_WARNING to showWarning),
            )).toString()
        }, this)

        controller.update()
        assertFalse(controller.showOfflineDialog)
        assertNull(controller.operation)

        configured = true
        controller.update()
        assertTrue(controller.showOfflineDialog)
        controller.dismissOfflineDialog()
        assertEquals(DiaryOperation.Offline, controller.operation)
        controller.refreshInBackground()
        assertFalse(controller.showOfflineDialog)
        controller.update("sync")
        assertTrue(controller.showOfflineDialog)

        connected = true
        controller.refreshInBackground()
        assertFalse(controller.showOfflineDialog)
        connected = false
        controller.refreshInBackground()
        assertTrue(controller.showOfflineDialog)

        controller.dismissOfflineDialog()
        controller.update("save")
        assertTrue(controller.showOfflineDialog)
        controller.dismissOfflineDialog(hideFutureWarnings = true)
        coroutineContext[Job]!!.children.single().join()
        assertFalse(showWarning)
        controller.update("save")
        controller.update("sync")
        assertFalse(controller.showOfflineDialog)

        controller.settings(SHOW_DROPBOX_OFFLINE_WARNING, true)
        coroutineContext[Job]!!.children.single().join()
        assertTrue(showWarning)
        assertFalse(controller.showOfflineDialog)
        controller.update("save")
        assertTrue(controller.showOfflineDialog)
    }

    @Test
    fun uploadIndicatorStaysActiveAfterTheEditorCloses() = runBlocking {
        withTimeout(5_000) {
            var uploading = false
            val controller = DiaryController(PreviewPlatform(false) { request ->
                val data = when (diaryJson.parseToJsonElement(request).jsonObject.value("action")) {
                    "save" -> {
                        uploading = true
                        jsonObject("upload_pending" to true)
                    }
                    "upload_status" -> jsonObject("upload_pending" to uploading, "upload_succeeded" to !uploading)
                    else -> error("Unexpected bridge call")
                }
                jsonObject("data" to data).toString()
            }, this)
            controller.editor = EditorData("tasks", "default")

            controller.work {
                controller.update("save")
                controller.editor = null
            }
            coroutineContext[Job]!!.children.single().join()
            assertNull(controller.editor)
            assertFalse(controller.busy)
            assertTrue(controller.uploadPending)

            controller.refreshUploadStatus()
            assertTrue(controller.uploadPending)
            uploading = false
            controller.refreshUploadStatus()
            assertFalse(controller.uploadPending)
            assertTrue(controller.showUploadSuccess)
        }
    }

    private fun animationFrames(scene: ImageComposeScene): (Long) -> BufferedImage {
        var frameTime = 0L
        scene.render(0).close()
        return { milliseconds ->
            while (frameTime + 16 < milliseconds) {
                frameTime += 16
                scene.render(frameTime * 1_000_000L).close()
            }
            frameTime = milliseconds
            scene.render(frameTime * 1_000_000L).use { image ->
                image.encodeToData()!!.use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
            }
        }
    }

    @Test
    fun syncCloudStaysInsideTheSearchFieldWhileEditing() = runBlocking {
        val state = fixture(true)
        val controller = DiaryController(PreviewPlatform(true) { """{"data":{"upload_pending":true}}""" }, this)
        controller.update()
        val scene = ImageComposeScene(320, 680, coroutineContext = Dispatchers.Unconfined) {
            DiaryTheme(state, true) { DiaryBackdrop(state.settings) { HomePage(controller, state) } }
        }
        try {
            val frame = animationFrames(scene)
            val before = frame(250)
            scene.mouse(PointerEventType.Press, 82f, 160f)
            scene.mouse(PointerEventType.Release, 82f, 160f)
            val editing = frame(550)
            System.getenv("DIARY_RENDER_DIR")?.let { output ->
                ImageIO.write(editing, "png", File(output).apply { mkdirs() }.resolve("search-sync.png"))
            }
            fun cloudPixels(image: BufferedImage, x: Int) =
                image.getRGB(x, 145, 28, 28, null, 0, 28).count { Color(it).blue - Color(it).red > .35f }
            assertTrue(cloudPixels(before, 209) > 20)
            assertTrue(cloudPixels(editing, 153) > 20)
            assertEquals(0, cloudPixels(editing, 209))
        } finally {
            scene.close()
        }
    }

    @Test
    fun uploadCheckDrawsThenFadesAndRespectsReducedMotion() {
        var motion by mutableStateOf(true)
        val scene = ImageComposeScene(144, 144, density = Density(6f), coroutineContext = Dispatchers.Unconfined) {
            CompositionLocalProvider(LocalDiaryMotion provides motion) {
                Box(Modifier.fillMaxSize().background(Color.Black)) {
                    DiaryOperationIndicator(DiaryOperation.Success)
                }
            }
        }
        val frame = animationFrames(scene)
        fun checkPixels(ms: Long): Int {
            val image = frame(ms)
            System.getenv("DIARY_RENDER_DIR")?.let { output ->
                ImageIO.write(image, "png", File(output).apply { mkdirs() }.resolve("sync-$ms.png"))
            }
            // Count the check independently from the cloud outline.
            return image.getRGB(45, 57, 54, 43, null, 0, 54)
                .count { Color(it).green > .5f }
        }
        try {
            assertEquals(0, checkPixels(80))
            val partial = checkPixels(260)
            val full = checkPixels(800)
            assertTrue(partial in 1 until full, "Check pixels at 260 ms: $partial, at 800 ms: $full")
            assertEquals(0, checkPixels(1_200))
            motion = false
            assertEquals(full, checkPixels(1_250))
            assertEquals(full, checkPixels(2_500))
        } finally {
            scene.close()
        }
    }

    @Test
    fun syncDotsPulseInsideTheCloudAndStopWhenOfflineOrMotionIsDisabled() {
        var motion by mutableStateOf(true)
        var operation by mutableStateOf(DiaryOperation.Uploading)
        val scene = ImageComposeScene(120, 120, density = Density(5f), coroutineContext = Dispatchers.Unconfined) {
            CompositionLocalProvider(LocalDiaryMotion provides motion) {
                Box(Modifier.fillMaxSize().background(Color.Black)) {
                    DiaryOperationIndicator(operation)
                }
            }
        }
        val frame = animationFrames(scene)
        fun pixels(ms: Long): IntArray {
            val image = frame(ms)
            System.getenv("DIARY_RENDER_DIR")?.let { output ->
                ImageIO.write(image, "png", File(output).apply { mkdirs() }.resolve("indicator-$ms.png"))
            }
            return image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
        }
        try {
            val start = pixels(510)
            val shifted = pixels(850)
            val dots = listOf(41, 60, 79).map { 67 * 120 + it }
            assertTrue(Color(start[dots.first()]).red > Color(start[dots.last()]).red)
            assertTrue(Color(shifted[dots.last()]).red > Color(shifted[dots.first()]).red)
            assertTrue(start.indices.filter { start[it] != shifted[it] }.all {
                it % 120 in 34..86 && it / 120 in 60..75
            })
            motion = false
            val still = pixels(1800)
            assertTrue(still.contentEquals(pixels(2200)))
            assertTrue(dots.all { Color(still[it]).red > .5f })
            motion = true
            operation = DiaryOperation.Offline
            val transition = pixels(2280)
            val paused = pixels(2500)
            assertFalse(transition.contentEquals(paused))
            assertTrue(paused.contentEquals(pixels(3100)))
            assertTrue(paused.any { Color(it).red > .8f && Color(it).blue < .5f })
            assertTrue((20..100).all { Color(paused[it * 120 + it]).red > .8f })
            assertEquals(Color.Black.toArgb(), paused[dots.first()])
        } finally {
            scene.close()
        }
    }

    @Test
    fun lostConnectionDuringUploadPausesSyncUntilDropboxReturns() = runBlocking {
        val controller = DiaryController(PreviewPlatform(false) { request ->
            when (diaryJson.parseToJsonElement(request).jsonObject.value("action")) {
                "save" -> """{"data":{"cloud_configured":true,"cloud_connected":true,"upload_pending":true}}"""
                "upload_status" -> """{"data":{"upload_pending":false,"upload_succeeded":false,"cloud_connected":false}}"""
                "background_refresh" -> """{"data":{"cloud_configured":true,"cloud_connected":true}}"""
                else -> error("Unexpected bridge call")
            }
        }, this)
        controller.update("save")
        assertEquals(DiaryOperation.Uploading, controller.operation)
        controller.refreshUploadStatus()
        assertFalse(controller.uploadPending)
        assertFalse(controller.showUploadSuccess)
        assertEquals(DiaryOperation.Offline, controller.operation)
        controller.refreshInBackground()
        assertNull(controller.operation)
    }

    @Test
    fun rotatesTheCropFrameWithThePhoto() {
        val original = PhotoEdit(crop = Rect(0f, .25f, .5f, .75f))
        assertEquals(PhotoEdit(1, Rect(.25f, 0f, .75f, .5f)), original.rotate(true))
        assertEquals(original, original.rotate(true).rotate(false))
        assertNull(PhotoEdit().json())
    }

    @Test
    fun dragsThePhotoCropCornerFromTheInitialContactPoint() {
        val bitmap = ImageBitmap(160, 90)
        var edit by mutableStateOf(PhotoEdit())
        val scene = ImageComposeScene(320, 230, coroutineContext = Dispatchers.Unconfined) {
            CropPhotoCanvas(bitmap, edit, Modifier.fillMaxSize(), enabled = true) { edit = edit.copy(crop = it) }
        }
        try {
            scene.render(0).close()
            scene.sendPointerEvent(PointerEventType.Press, Offset(4f, 28f))
            scene.sendPointerEvent(PointerEventType.Move, Offset(84f, 64f))
            scene.sendPointerEvent(PointerEventType.Release, Offset(84f, 64f))
            scene.render(50_000_000L).close()
            assertEquals(Rect(.25f, .20f, 1f, 1f), edit.crop)
        } finally {
            scene.close()
        }
    }

    @Test
    fun rendersLeaderboardAndGroupControlsAtPhoneWidths() = runBlocking {
        val people = listOf("Алиса", "Марк", "Саша", "Елизавета", "Александр").mapIndexed { i, name ->
            jsonObject("name" to name, "me" to (i == 4), "awards" to (14 - i),
                "points" to if (i == 0) null else 5370 - 10 * i,
                "hints" to jsonObject("awards" to "До 4-го места — ещё 1 награда"),
                "current_streak" to i, "rank" to jsonObject("awards" to i + 1,
                    "points" to i.takeIf { it > 0 }, "current_streak" to 5 - i))
        }
        val state = fixture(true).copy(cloudConfigured = true)
        for (width in listOf(320, 390)) {
            for (page in listOf("leaderboard", "groups")) {
                val response = CompletableDeferred<Unit>()
                val controller = DiaryController(PreviewPlatform(true) {
                    response.complete(Unit)
                    jsonObject("data" to jsonObject("name" to "Александр", "participants" to people)).toString()
                }, CoroutineScope(Dispatchers.Unconfined))
                val scene = ImageComposeScene(width, 810, coroutineContext = Dispatchers.Unconfined) {
                    DiaryTheme(state, true) { DiaryBackdrop(state.settings) { SettingsPage(controller, state, page) } }
                }
                try {
                    scene.render(0).close()
                    if (page == "leaderboard") {
                        withTimeout(5000) {
                            response.await()
                            while (controller.busy) delay(5)
                        }
                    } else {
                        scene.mouse(PointerEventType.Press, 105f, 230f)
                        scene.mouse(PointerEventType.Release, 105f, 230f)
                    }
                    for (frame in 1..6) scene.render(frame * 60_000_000L).close()
                    val pixels = scene.render(440_000_000L).use { it.encodeToData()!!.use { data -> data.bytes } }
                    assertTrue(pixels.size > 4000)
                    System.getenv("DIARY_RENDER_DIR")?.let { output ->
                        File(output).apply { mkdirs() }.resolve("$page-$width.png").writeBytes(pixels)
                    }
                    if (page == "leaderboard") {
                        scene.mouse(PointerEventType.Press, width / 2f, 150f)
                        scene.mouse(PointerEventType.Release, width / 2f, 150f)
                        val points = scene.render(540_000_000L).use { it.encodeToData()!!.use { data -> data.bytes } }
                        assertFalse(points.contentEquals(pixels))
                        System.getenv("DIARY_RENDER_DIR")?.let { output ->
                            File(output).resolve("leaderboard-points-$width.png").writeBytes(points)
                        }
                        scene.mouse(PointerEventType.Press, width * .75f, 150f)
                        scene.mouse(PointerEventType.Release, width * .75f, 150f)
                        val streak = scene.render(740_000_000L).use { it.encodeToData()!!.use { data -> data.bytes } }
                        assertFalse(streak.contentEquals(points))
                        System.getenv("DIARY_RENDER_DIR")?.let { output ->
                            File(output).resolve("leaderboard-streak-$width.png").writeBytes(streak)
                        }
                    }
                } finally {
                    scene.close()
                }
            }
        }
    }

    @Test
    fun rendersSubtasksAndConfirmsCompletion() {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val controller = DiaryController(PreviewPlatform(true), scope)
        val task = Entry("report", name = "Подготовить отчёт", deadline = "15-12-2026", infoType = "deadline",
            subtasks = listOf(Subtask("Собрать материалы", "a", true), Subtask("Проверить цифры", "b"),
                Subtask("Отправить команде", "c")))
        val state = fixture(true).copy(
            appearance = jsonObject("accent" to "#337BDC"),
            tasks = listOf(task, Entry("call", name = "Позвонить в сервис")),
        )
        try {
            render(390, 844, "phone-subtasks") {
                DiaryTheme(state, true) { DiaryBackdrop(state.settings) { HomePage(controller, state) } }
            }
            render(390, 844, "phone-groups") {
                DiaryTheme(state, true) { DiaryBackdrop(state.settings) { SettingsPage(controller, state, "groups") } }
            }
            controller.completeTask(task, true)
            assertEquals("Завершить дело?", controller.alert?.title)
            assertEquals("Собрать материалы", task.subtasks.toFields().first().value("name"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun specialTaskFiltersCombineSearchGroupAndSchedule() {
        val report = Entry("report", name = "Проверить отчёт", group = "work", repeatType = "week")
        val repeats = listOf(report, report.copy(id = "paused", disabled = true),
            report.copy(id = "monthly", repeatType = "month"), report.copy(id = "other", group = "personal"),
            report.copy(id = "call", name = "Позвонить"))
        val filter = SpecialTaskFilter(group = "work", repeatType = "week", repeatState = "active")
        assertEquals(listOf(report), filter.applyTo(repeats, "  ОТЧЁТ "))
        assertEquals(listOf(repeats[1]), filter.copy(repeatState = "paused").applyTo(repeats, "отчёт"))
        assertTrue(filter.applyTo(repeats, "закупить").isEmpty())
        assertEquals(repeats, SpecialTaskFilter().applyTo(repeats, ""))

        val first = report.copy(date = "31-12-2026")
        val next = report.copy(id = "next", date = "01-01-2027", appearanceTime = "10:00")
        val later = next.copy(id = "later", appearanceTime = "18:00")
        val postponed = listOf(later, first, next)
        val upcoming = SpecialTaskFilter(sort = "appearance_asc")
        assertEquals(listOf(first, next, later), upcoming.applyTo(postponed, ""))
        assertEquals(listOf(later, next), upcoming.copy(date = "01-01-2027", sort = "appearance_desc")
            .applyTo(postponed, "ОТЧЁТ"))
    }

    @Test
    fun rendersSpecialTaskSearchOnPhoneAndDesktop() {
        for (mobile in listOf(true, false)) {
            val scope = CoroutineScope(Dispatchers.Unconfined)
            val controller = DiaryController(PreviewPlatform(mobile), scope)
            val state = fixture(mobile).copy(
                repeats = listOf(Entry("1", name = "Проверить почту", group = "work"),
                    Entry("2", name = "Полить цветы", disabled = true),
                    Entry("4", name = "Проверить отчёт", disabled = true, pausedUntil = "02-01-2027")),
                postponed = listOf(Entry("3", name = "Подготовить отчёт", group = "work",
                    date = "18-12-2026", appearanceTime = "10:00")),
            )
            try {
                val width = if (mobile) 360 else 900
                render(width, 720, "repeat-pause-$width") {
                    DiaryTheme(state, mobile) {
                        DateSelection("02-01-2027", {}, earliest = LocalDate(2027, 1, 1),
                            title = "Дата возобновления повторов") {}
                    }
                }
                for (section in listOf("repeat_tasks", "postponed")) {
                    render(width, 720, "$section-$width") {
                        DiaryTheme(state, mobile) { DiaryBackdrop(state.settings) { SpecialTasksPage(controller, state, section) } }
                    }
                    if (mobile) render(width, 720, "$section-filter") {
                        DiaryTheme(state, mobile) {
                            SpecialTaskFilterDialog(SpecialTaskFilter(group = "work"), state.groups.filter { it.type == "tasks" },
                                repeating = section == "repeat_tasks", dismiss = {}, apply = {})
                        }
                    }
                }
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun rendersGroupIconsOnTabsAndInSettings() {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        try {
            for (width in listOf(320, 900)) {
                val mobile = width == 320
                val controller = DiaryController(PreviewPlatform(mobile), scope)
                val state = fixture(mobile).copy(groups = listOf(
                    Group("work", "Работа", icon = "work", iconColor = "#3572DF"),
                    Group("ideas", "Идеи", "notes", icon = "lightbulb", iconColor = "#E67124"),
                    Group("family", "Семья", isShared = true, icon = "home", iconColor = "#20995A"),
                ))
                controller.activeGroup = "work"
                for (page in listOf("home", "groups", "group:ideas", "group:family", "group_new")) {
                    render(width, 720, "icons-$width-${page.replace(':', '-')}") {
                        DiaryTheme(state, mobile) { DiaryBackdrop(state.settings) {
                            if (page == "home") HomePage(controller, state) else SettingsPage(controller, state, page)
                        } }
                    }
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun taskIconSearchMatchesNamesAndCategories() {
        val groups = matchingTaskIconGroups("")
        val symbols = groups.flatMap { it.second }
        assertEquals(120, symbols.size)
        assertEquals(symbols.size, symbols.distinctBy { it.key }.size)
        assertEquals(symbols.size, symbols.distinctBy { it.image }.size)
        assertEquals("local_laundry_service", matchingTaskIconGroups(" СТИРКА ").single().second.single().key)
        assertEquals("star", matchingTaskIconGroups("звезда").single().second.single().key)
        assertTrue(matchingTaskIconGroups("учеба").single().second.any { it.key == "school" })
        assertTrue(matchingTaskIconGroups("несуществующая").isEmpty())
    }

    @Test
    fun selectingAnIconInTheEditorSavesItsStableName() = runBlocking {
        val state = fixture(true)
        val request = CompletableDeferred<String>()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val controller = DiaryController(PreviewPlatform(true) {
            request.complete(it)
            """{"data":{}}"""
        }, scope)
        val editor = EditorData("tasks", "default", seedText = "Сделать уборку")
        val scene = ImageComposeScene(390, 844, coroutineContext = Dispatchers.Unconfined) {
            DiaryTheme(state, true) { DiaryBackdrop(state.settings) { EditEntryScreen(controller, state, editor) } }
        }
        try {
            var time = 0L
            fun click(x: Float, y: Float) {
                scene.mouse(PointerEventType.Press, x, y)
                scene.mouse(PointerEventType.Release, x, y)
                repeat(6) { time += 50_000_000L; scene.render(time).close() }
            }
            scene.render(time).close()
            click(310f, 101f)
            System.getenv("DIARY_RENDER_DIR")?.let { output ->
                File(output).apply { mkdirs() }.resolve("phone-icon-picker.png").writeBytes(
                    scene.render(time).use { it.encodeToData()!!.use { data -> data.bytes } })
            }
            click(99f, 288f) // Дом
            click(310f, 101f)
            click(195f, 288f) // Стирка
            click(245f, 101f) // Цвет
            System.getenv("DIARY_RENDER_DIR")?.let { output ->
                File(output).apply { mkdirs() }.resolve("phone-icon-colors.png").writeBytes(
                    scene.render(time).use { it.encodeToData()!!.use { data -> data.bytes } })
            }
            click(99f, 335f) // Красный
            click(90f, 625f)
            val saved = diaryJson.parseToJsonElement(withTimeout(5_000) { request.await() }).jsonObject
            assertEquals("local_laundry_service", saved.obj("args").value("task_icon"))
            assertEquals("#DC3545", saved.obj("args").value("task_icon_color"))
        } finally {
            scene.close()
            scope.cancel()
        }
    }

    @Test
    fun newYearFollowsLocalWinterUnlessOverridden() {
        assertFalse(newYearEnabled("auto", LocalDate(2026, 11, 30)))
        assertTrue(newYearEnabled("auto", LocalDate(2026, 12, 1)))
        assertTrue(newYearEnabled("auto", LocalDate(2027, 1, 1)))
        assertTrue(newYearEnabled("auto", LocalDate(2027, 2, 28)))
        assertTrue(newYearEnabled("auto", LocalDate(2028, 2, 29)))
        assertFalse(newYearEnabled("auto", LocalDate(2028, 3, 1)))
        assertTrue(newYearEnabled("on", LocalDate(2027, 7, 1)))
        assertFalse(newYearEnabled("off", LocalDate(2026, 12, 31)))
    }

    @Test
    fun rendersWinterWithTaskIconsAndMonocraft() {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        try {
            for (width in listOf(320, 390, 1024)) {
                val mobile = width < 600
                val controller = DiaryController(PreviewPlatform(mobile), scope)
                val base = fixture(mobile)
                val icons = listOf("event", "menu_book", "palette", "shopping_cart", "")
                val state = base.copy(
                    settings = jsonObject("new_year" to "on", "animated_wallpaper" to "none",
                        "theme_mode" to if (mobile) "light" else "dark",
                        "font_family" to if (width == 390) "default" else "Monocraft",
                        "action_panel_position" to if (mobile) "bottom" else "left"),
                    tasks = base.tasks.mapIndexed { i, entry -> entry.copy(taskIcon = icons[i],
                        taskIconColor = listOf("#DC3545", "#20995A", "#3572DF", "#F5BC27", "")[i]) },
                )
                render(width, 800, "winter-$width") {
                    DiaryTheme(state, mobile) { DiaryBackdrop(state.settings) { HomePage(controller, state) } }
                }
                render(width, 800, "winter-editor-$width") {
                    DiaryTheme(state, mobile) { DiaryBackdrop(state.settings) {
                        EditEntryScreen(controller, state, EditorData("tasks", "default", state.tasks[2]))
                    } }
                }
                render(width, 800, "winter-settings-$width") {
                    DiaryTheme(state, mobile) { DiaryBackdrop(state.settings) {
                        SettingsPage(controller, state, "customize")
                    } }
                }
            }
        } finally {
            scope.cancel()
        }
    }

    private fun fixture(mobile: Boolean): DiaryState = DiaryState(
        version = "3.15.0",
        groups = listOf(Group("default", "Мои дела"), Group("work", "Работа"),
            Group("personal", "Личное"), Group("ideas", "Идеи", "notes")),
        tasks = listOf(
            Entry("1", name = "Подготовить план на неделю", status = true, infoType = "priority"),
            Entry("2", name = "Прочитать главу книги", status = true, infoType = "priority"),
            Entry("3", name = "Закончить макет проекта", infoType = "priority"),
            Entry("4", name = "Купить продукты", infoType = "priority"),
            Entry("5", name = "Прогуляться перед сном", infoType = "priority"),
        ),
        settings = jsonObject("theme_mode" to if (mobile) "light" else "dark", "animated_wallpaper" to "none",
            "action_panel_position" to if (mobile) "bottom" else "left", "theme_effect" to "liquid_glass_half"),
        canUndo = true,
    )

    private fun render(width: Int, height: Int, name: String, content: @Composable () -> Unit): ByteArray {
        val scene = ImageComposeScene(width, height, coroutineContext = Dispatchers.Unconfined, content = content)
        try {
            for (frame in 0..4) scene.render(frame * 50_000_000L).close()
            val pixels = scene.render(250_000_000L).use { image -> image.encodeToData()!!.use { it.bytes } }
            assertTrue(pixels.size > 2_000, "Пустой экран $name.")
            System.getenv("DIARY_RENDER_DIR")?.let { output ->
                val directory = File(output).apply { mkdirs() }
                directory.resolve("$name.png").writeBytes(pixels)
            }
            return pixels
        } finally {
            scene.close()
        }
    }
}

private class PreviewPlatform(
    override val mobile: Boolean,
    private val response: suspend (String) -> String = { """{"data":{"entries":[],"overdue":[],"hours":{}}}""" },
) : DiaryPlatform {
    override val needsSetup = false
    override suspend fun exchange(request: String) = response(request)
    override suspend fun applyReminders(plan: ReminderPlan) = Unit
    override fun testReminder() = Unit
    override fun requestNotificationPermission() = Unit
    override suspend fun pickFile(mime: String): LocalFile? = null
    override suspend fun saveFile(mime: String, name: String, from: LocalFile) = Unit
    override suspend fun temporaryFile(name: String) = LocalFile(name, name)
    override suspend fun readFile(file: LocalFile) = ByteArray(0)
    override suspend fun clipboardFiles(): List<LocalFile> = emptyList()
    override suspend fun clipboardText() = ""
    override suspend fun copyText(value: String) = Unit
    override suspend fun copyFile(file: LocalFile, picture: LocalFile?) = Unit
    override suspend fun openFile(file: LocalFile) = Unit
    override suspend fun configureDropbox(file: LocalFile?) = Unit
}
