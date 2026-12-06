package ru.diary.compose

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.jsonObject
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class)
class DiaryScreenTest {
    @Test
    fun rendersMainScreenAndFullPageEditorAtDesktopAndPhoneWidths() {
        for ((phone, width, height) in listOf(Triple(false, 1050, 750), Triple(true, 390, 844))) {
            val controller = DiaryController(PreviewPlatform(phone), CoroutineScope(Dispatchers.Unconfined))
            val state = fixture(phone)
            val prefix = if (phone) "phone" else "desktop"
            val home = render(width, height, "$prefix-home") {
                DiaryTheme(state, phone) { DiaryBackdrop(state.settings) { HomePage(controller, state) } }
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
    fun readsSavedAppearanceBeforeWaitingForDiaryData() {
        val settings = jsonObject("load_screen" to true, "font_family" to "PT Serif", "animated_wallpaper" to "none")
        val appearance = jsonObject("accent" to "#123456")
        val preferences = CompletableDeferred<String>()
        val snapshot = CompletableDeferred<String>()
        val platform = PreviewPlatform(false) { request ->
            when (diaryJson.parseToJsonElement(request).jsonObject.value("action")) {
                "startup_preferences" -> preferences.await()
                "snapshot" -> snapshot.await()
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
            assertEquals(settings, controller.startupAppearance?.settings)
            assertEquals(appearance, controller.startupAppearance?.appearance)
            assertTrue(controller.loadingPage)
            assertTrue(controller.firstFrameReady)
            assertNull(controller.state)
            snapshot.complete(jsonObject("data" to jsonObject("version" to "test", "settings" to settings, "appearance" to appearance)).toString())
            assertEquals(settings, controller.state?.settings)
            assertFalse(controller.loadingPage)
        } finally {
            scope.cancel()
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
    override fun applyReminders(plan: ReminderPlan) = Unit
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
