package ru.diary.compose

import androidx.compose.animation.*
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

private const val TUTORIAL_COMPLETED = "tutorial_completed"

internal sealed interface DropboxCheck {
    data object Idle : DropboxCheck
    data object Checking : DropboxCheck
    data object Connected : DropboxCheck
    data class Failed(val message: String) : DropboxCheck
}

internal class DiaryController(
    val platform: DiaryPlatform,
    private val scope: CoroutineScope,
) {
    val messages = SnackbarHostState()
    var showLoginNotice by mutableStateOf(platform.firstLaunch)
        private set
    fun dismissLoginNotice() { showLoginNotice = false }
    var state by mutableStateOf<DiaryState?>(null)
        private set
    var ready by mutableStateOf(!platform.needsSetup)
        private set
    var startupAppearance by mutableStateOf<DiaryState?>(null)
        private set
    var loadingPage by mutableStateOf(false)
        private set
    private var pendingWork by mutableIntStateOf(0)
    val busy get() = pendingWork > 0
    var uploadPending by mutableStateOf(false)
        private set
    var showUploadSuccess by mutableStateOf(false)
        private set
    val operation: DiaryOperation?
        get() = when {
            state?.cloudOffline == true && page == "home" && editor == null -> DiaryOperation.Offline
            uploadPending -> DiaryOperation.Uploading
            showUploadSuccess -> DiaryOperation.Success
            busy -> DiaryOperation.Loading
            else -> null
        }
    private var uploadSuccessTimer: Job? = null
    var offlineDialog by mutableStateOf<DropboxCheck?>(null)
        private set
    val showOfflineDialog get() = offlineDialog != null
    var failure by mutableStateOf("")
        private set
    val firstFrameReady get() = !ready || state != null || loadingPage || failure.isNotEmpty()
    var editor by mutableStateOf<EditorData?>(null)
    var alert by mutableStateOf<Confirmation?>(null)
    var image by mutableStateOf<AttachmentPreview?>(null)
    var availableUpdate by mutableStateOf<JsonObject?>(null)
    var tutorial by mutableStateOf<DiaryTutorial?>(null)
        private set
    var tutorialStep by mutableStateOf<Tip?>(null)
        private set
    private var startupChecked by mutableStateOf(false)
    private var tutorialAnswered by mutableStateOf(false)
    private var tutorialRequested by mutableStateOf(false)
    val offerTutorial get() = state?.locked == false && !loadingPage && !busy &&
        editor == null && alert == null && image == null && !showOfflineDialog &&
        availableUpdate == null && tutorial == null && when (page) {
            "settings" -> tutorialRequested && tutorialStep != null
            "home", "account" -> startupChecked && !tutorialAnswered && state?.settings?.flag(TUTORIAL_COMPLETED) == false
            else -> false
        }

    fun requestTutorialFromSettings() {
        if (tutorialStep == null) answerTutorial(start = true)
        else tutorialRequested = true
    }

    fun answerTutorial(start: Boolean, dontRemind: Boolean = false, restart: Boolean = false) {
        tutorialRequested = false
        tutorialAnswered = true
        val resume = tutorialStep.takeUnless { restart }
        if (dontRemind) markTutorialCompleted()
        if (!start) return
        val rememberProgress = !dontRemind && state?.settings?.flag(TUTORIAL_COMPLETED) == false
        val tour = DiaryTutorial(page == "account", platform.mobile, resume) { step ->
            if (rememberProgress) saveTutorialStep(step)
        }
        tutorial = tour
        if (rememberProgress) saveTutorialStep(tour.current)
    }

    private fun saveTutorialStep(step: Tip) {
        if (tutorialStep == step) return
        tutorialStep = step
        work(showBusy = false) {
            // Skip superseded writes if several steps were passed while the bridge was busy.
            if (tutorialStep == step) platform.call("tutorial_step", "step" to step.name)
        }
    }

    private fun markTutorialCompleted() {
        tutorialStep = null
        if (state?.settings?.flag(TUTORIAL_COMPLETED) == false) settings(TUTORIAL_COMPLETED, true)
    }

    fun advanceTutorial() {
        val tour = tutorial ?: return
        if (!tour.last) return tour.next()
        tutorial = null
        markTutorialCompleted()
    }

    suspend fun startupDialogs() {
        val current = state ?: return
        if (current.locked || startupChecked || showLoginNotice) return
        if (!current.settings.flag(TUTORIAL_COMPLETED) && current.cloudConfigured &&
            current.account.isBlank() && page == "home" && editor == null) open("account")
        if (current.settings.flag("notifications_enabled")) platform.requestInitialNotificationPermission()
        checkUpdate()
        startupChecked = true
    }
    var customIcons by mutableStateOf<Map<String, String>>(emptyMap())
    var activeGroup by mutableStateOf(ALL_TASKS)
    val filters = mutableStateMapOf<String, TaskFilter>()
    private val awardQueue = mutableStateListOf<AchievementFeedback>()
    val award get() = awardQueue.firstOrNull()
    var wallpaperPreview by mutableStateOf<Int?>(null)
    private val serial = Mutex()
    private var loadingGameRecord = 0
    val routes = mutableStateListOf("home")
    val page get() = routes.last()

    fun open(page: String) { routes.add(page) }
    fun back() {
        when {
            image != null -> image = null
            alert != null -> alert = null
            tutorialRequested -> tutorialRequested = false
            tutorial != null -> tutorial = null
            editor != null -> editor = null
            routes.size > 1 -> routes.removeAt(routes.lastIndex)
        }
    }

    fun notify(message: String) { scope.launch { messages.showSnackbar(message) } }

    fun work(showLoading: Boolean = false, showBusy: Boolean = true, action: suspend () -> Unit) {
        scope.launch {
            if (showBusy) pendingWork++
            try {
                serial.withLock {
                    loadingPage = showLoading && state?.settings?.flag("load_screen", true) == true
                    try {
                        action()
                        failure = ""
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        val reason = error.message ?: "Не удалось выполнить операцию."
                        if (state == null) failure = reason else notify(reason)
                    } finally {
                        loadingPage = false
                    }
                }
            } finally {
                if (showBusy) pendingWork--
            }
        }
    }

    suspend fun refreshInBackground(command: String = "background_refresh") {
        // A shared refresh can coincide with the regular ten-minute sync.
        if (command == "refresh_shared") serial.lock()
        else if (busy || !serial.tryLock()) return
        try {
            update(command)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            println("Не удалось выполнить фоновое обновление: ${error::class.simpleName}")
        } finally {
            serial.unlock()
        }
    }

    suspend fun refreshUploadStatus() {
        if (busy || !serial.tryLock()) return
        try {
            when (val status = platform.call("upload_status", "include_result" to true)) {
                is JsonObject -> {
                    val connected = status["cloud_connected"]?.jsonPrimitive?.booleanOrNull
                    if (connected != null && state?.cloudConnected != connected) {
                        state = state?.copy(cloudConnected = connected)
                    }
                    updateUploadStatus(status.flag("upload_pending"), status.flag("upload_succeeded"))
                }
                else -> updateUploadStatus(status.jsonPrimitive.boolean)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            updateUploadStatus(false)
            println("Не удалось узнать состояние выгрузки: ${error::class.simpleName}")
        } finally {
            serial.unlock()
        }
    }

    private fun updateUploadStatus(pending: Boolean, succeeded: Boolean = false) {
        val completed = uploadPending && !pending && succeeded
        uploadPending = pending
        if (pending || state?.cloudOffline == true) {
            uploadSuccessTimer?.cancel()
            showUploadSuccess = false
        } else if (completed) {
            showUploadSuccess = true
            uploadSuccessTimer = scope.launch {
                delay(UploadSuccessDurationMs.toLong())
                showUploadSuccess = false
            }
        }
    }

    private suspend fun readState(action: String, vararg fields: Pair<String, Any?>): DiaryState =
        withContext(Dispatchers.Default) { diaryJson.decodeFromJsonElement(platform.call(action, *fields)) }

    suspend fun update(action: String = "snapshot", vararg fields: Pair<String, Any?>) {
        applyState(readState(action, *fields), action)
    }

    private suspend fun applyState(result: DiaryState, action: String) {
        val old = state
        state = result
        if (!result.locked && old?.locked != false && !result.settings.flag(TUTORIAL_COMPLETED)) {
            tutorialStep = savedTutorialTip(result.settings.value("tutorial_step"), platform.mobile)
        }
        updateUploadStatus(result.uploadPending, result.uploadSucceeded)
        offlineDialog = when {
            result.locked || !result.cloudConfigured || !result.settings.flag(SHOW_DROPBOX_OFFLINE_WARNING, true) -> null
            result.cloudConnected == true && offlineDialog == DropboxCheck.Connected -> DropboxCheck.Connected
            !result.cloudOffline -> null
            result.uploadBlocked || old?.cloudOffline != true || action == "sync" -> DropboxCheck.Idle
            else -> offlineDialog
        }
        if (!result.locked) {
            val reminders = result.reminders()
            if (old?.reminders() != reminders) platform.applyReminders(reminders)
            if (result.settings.value("icon_pack") == "custom" &&
                (old?.settings?.value("icon_pack") != "custom" || result.iconRevision != old.iconRevision)) {
                customIcons = withContext(Dispatchers.Default) {
                    platform.call("icons").jsonObject.mapValues { (_, value) -> value.jsonPrimitive.content }
                }
            }
            if (old != null && !old.locked && action == "toggle") {
                val oldAwards = (old.achievements["awards"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                    .filter { it.flag("unlocked") }.map { it.value("id") }.toSet()
                val unlocked = (result.achievements["awards"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                    .filter { it.flag("unlocked") && it.value("id") !in oldAwards }
                val oldPoints = old.achievements.value("points").toIntOrNull() ?: 0
                val points = result.achievements.value("points").toIntOrNull() ?: 0
                if (points != oldPoints || unlocked.isNotEmpty()) {
                    awardQueue.add(AchievementFeedback(unlocked.map { it.value("title") }, points - oldPoints, points))
                }
            }
            if (action == "achievement_reset") awardQueue.clear()
            if (loadingGameRecord > 0) {
                val record = loadingGameRecord
                loadingGameRecord = 0
                if (record > (result.achievements.value("best_card_streak").toIntOrNull() ?: 0)) {
                    update("game_record", "streak" to record)
                }
            }
        }
    }

    fun perform(action: String, vararg fields: Pair<String, Any?>) = work { update(action, *fields) }
    fun refresh() = work(showLoading = true) {
        update(if (state?.cloudConfigured == true) "sync" else "snapshot")
    }
    fun retryDropbox() {
        if (offlineDialog != DropboxCheck.Idle && offlineDialog !is DropboxCheck.Failed) return
        offlineDialog = DropboxCheck.Checking
        work(showBusy = false) {
            val fallback = "Не удалось проверить подключение к Dropbox. Попробуйте ещё раз."
            val result = try {
                val response = platform.call("check_dropbox").jsonObject
                if (response.flag("connected")) DropboxCheck.Connected
                else DropboxCheck.Failed(response.value("message", fallback))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                DropboxCheck.Failed(fallback)
            }
            state = state?.copy(cloudConnected = result == DropboxCheck.Connected)
            // Closing the dialog while the request runs must not reopen it.
            if (offlineDialog == DropboxCheck.Checking) offlineDialog = result
        }
    }

    fun dismissOfflineDialog(hideFutureWarnings: Boolean = false) {
        offlineDialog = null
        if (hideFutureWarnings) settings(SHOW_DROPBOX_OFFLINE_WARNING, false)
    }
    fun dismissAward() { if (awardQueue.isNotEmpty()) awardQueue.removeAt(0) }
    fun start() = work {
        startupAppearance = readState("startup_preferences")
        loadingPage = startupAppearance?.settings?.flag("load_screen", true) == true
        update()
    }
    fun settings(name: String, value: Any) = perform("setting", "name" to name, "value" to value)
    fun checkUpdateManually() = scope.launch { checkUpdate(manual = true) }
    private suspend fun checkUpdate(manual: Boolean = false) {
        runCatching { platform.call("app_update") as? JsonObject }.onSuccess {
            availableUpdate = it
            if (manual && it == null) notify("Установлена последняя версия.")
        }.onFailure {
            if (it is CancellationException) throw it
            if (manual) notify(it.message ?: "Не удалось проверить обновления.")
        }
    }
    fun recordGame(streak: Int) {
        val saved = state?.achievements?.value("best_card_streak")?.toIntOrNull() ?: 0
        if (state == null || loadingPage) loadingGameRecord = maxOf(loadingGameRecord, streak)
        else if (streak > saved) perform("game_record", "streak" to streak)
    }
    fun setup(local: Boolean) = work {
        if (local) platform.configureDropbox(null)
        else platform.configureDropbox(platform.pickFile("application/json") ?: return@work)
        ready = true
    }

    fun archive(write: Boolean) = work {
        if (write) {
            val file = platform.temporaryFile("Дневник.zip")
            update("file", "operation" to "export", "path" to file.path)
            platform.saveFile("application/zip", file.name, file)
        } else {
            val file = platform.pickFile("application/zip") ?: return@work
            alert = Confirmation("Восстановить из ZIP?", "Текущие записи будут заменены данными из выбранного архива.") {
                perform("file", "operation" to "import", "path" to file.path)
            }
        }
    }
    fun previewAttachment(attachment: AttachmentLink) = work {
        image = AttachmentPreview(attachment, platform.attachmentFile(attachment, "preview"))
    }

    fun useAttachment(attachment: AttachmentLink, action: AttachmentAction, edit: JsonObject? = null,
                      copied: (() -> Unit)? = null) = work {
        val file = platform.attachmentFile(attachment, edit = edit)
        when (action) {
            AttachmentAction.SAVE -> platform.saveFile("*/*", file.name, file)
            AttachmentAction.OPEN -> platform.openFile(file)
            AttachmentAction.COPY -> {
                val picture = if (attachment.isImage) platform.attachmentFile(attachment, "clipboard_image", edit) else null
                platform.copyFile(file, picture)
                if (copied != null) copied() else notify("Файл скопирован в буфер обмена")
            }
        }
    }
}

internal data class Confirmation(val title: String, val text: String, val accept: () -> Unit)
internal data class AchievementFeedback(val titles: List<String>, val delta: Int, val total: Int)
private data class DiaryRoute(val page: String, val depth: Int, val editor: EditorData?)

@Composable
internal fun rememberDiaryController(platform: DiaryPlatform): DiaryController {
    val scope = rememberCoroutineScope()
    val controller = remember(platform, scope) { DiaryController(platform, scope) }
    LaunchedEffect(controller.ready) {
        if (controller.ready && controller.state == null) controller.start()
    }
    return controller
}

@Composable
internal fun DiaryApp(
    controller: DiaryController,
    windowAppearance: @Composable () -> Unit = {},
    onFirstFrameReady: () -> Unit = {},
) {
    val platform = controller.platform
    val state = controller.state ?: controller.startupAppearance ?: DiaryState()
    val saveable = rememberSaveableStateHolder()
    val feedback = controller.award
    LaunchedEffect(feedback) {
        if (feedback != null) {
            delay(if (feedback.titles.isEmpty()) 3_500 else 6_000)
            controller.dismissAward()
        }
    }
    LaunchedEffect(controller, state.locked, state.version, controller.showLoginNotice) {
        if (state.version.isNotEmpty() && !state.locked) controller.startupDialogs()
    }
    LaunchedEffect(state.locked, state.version) {
        if (state.version.isEmpty() || state.locked) return@LaunchedEffect
        while (true) {
            delay(10 * 60_000L)
            controller.refreshInBackground()
        }
    }
    val sharedMinutes = state.settings.value("shared_refresh_minutes", "10").toIntOrNull() ?: 10
    val refreshShared = state.version.isNotEmpty() && !state.locked && state.cloudConfigured && state.groups.any(Group::isShared)
    LaunchedEffect(controller, refreshShared, sharedMinutes) {
        if (!refreshShared || sharedMinutes <= 0) return@LaunchedEffect
        while (true) {
            delay(sharedMinutes * 60_000L)
            controller.refreshInBackground("refresh_shared")
        }
    }
    LaunchedEffect(state.locked, state.postponed) {
        if (state.locked || state.postponed.isEmpty()) return@LaunchedEffect
        while (true) {
            val now = localCalendarTime()
            val clock = now.time.toString().take(5)
            if (state.postponed.any { entry ->
                legacyDate(entry.date)?.let { it < now.date || (it == now.date && entry.appearanceTime <= clock) } == true
            }) {
                controller.refreshInBackground("snapshot")
            }
            delay((60 - now.second) * 1000L - now.nanosecond / 1_000_000)
        }
    }
    LaunchedEffect(controller, controller.uploadPending) {
        while (controller.uploadPending) {
            delay(250)
            controller.refreshUploadStatus()
        }
    }
    DiaryBackHandler(platform, !controller.loadingPage &&
        (controller.tutorial != null || controller.routes.size > 1 || controller.editor != null || controller.alert != null || controller.image != null)) {
        controller.back()
    }
    if (!controller.firstFrameReady) return
    SideEffect(onFirstFrameReady)
    DiaryTheme(state, platform.mobile) {
        windowAppearance()
        val motion = LocalDiaryMotion.current
        val screenShift = with(LocalDensity.current) { (if (platform.mobile) 24.dp else 16.dp).roundToPx() }
        CompositionLocalProvider(LocalCustomIcons provides controller.customIcons) {
            DiaryBackdrop(state.settings, controller.wallpaperPreview) {
                Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                    when {
                        !controller.ready -> Startup(controller)
                        controller.loadingPage -> LoadingPage(onCatch = controller::recordGame)
                        controller.state == null -> if (controller.failure.isNotEmpty()) LoadingPage(
                            error = controller.failure, retry = controller::start, onCatch = controller::recordGame)
                        state.locked -> Unlock(controller)
                        controller.tutorial != null -> TutorialScreen(controller, state, checkNotNull(controller.tutorial))
                        else -> {
                            val route = DiaryRoute(controller.page, controller.routes.size + if (controller.editor == null) 0 else 1, controller.editor)
                            AnimatedContent(route, modifier = Modifier.fillMaxSize(), transitionSpec = {
                                val direction = if (targetState.depth < initialState.depth) -1 else 1
                                if (motion) (fadeIn(tween(160)) + slideInHorizontally(tween(210, easing = LinearOutSlowInEasing)) {
                                    direction * screenShift
                                }).togetherWith(fadeOut(tween(120)) + slideOutHorizontally(tween(150)) { -direction * screenShift / 2 })
                                    .using(SizeTransform(clip = false))
                                else EnterTransition.None togetherWith ExitTransition.None
                            }, label = "Экраны Дневника") { screen ->
                                if (screen.editor != null) EditEntryScreen(controller, state, screen.editor)
                                else {
                                    saveable.SaveableStateProvider(screen.page) {
                                        when (screen.page) {
                                            "home" -> HomePage(controller, state)
                                            "filter" -> TaskFilterScreen(controller, state)
                                            "calendar", "calendar_month" -> CalendarPage(controller, state, screen.page == "calendar_month")
                                            "repeat_tasks", "postponed" -> SpecialTasksPage(controller, state, screen.page)
                                            "game" -> LoadingPage(exit = controller::back, onCatch = controller::recordGame)
                                            else -> SettingsPage(controller, state, screen.page)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (!controller.loadingPage && controller.state != null && !state.locked &&
                        (controller.page != "home" || controller.editor != null)) {
                        DiaryOperationIndicator(controller.operation, Modifier.align(Alignment.TopEnd).padding(10.dp))
                    }
                    SnackbarHost(controller.messages, Modifier.align(Alignment.BottomCenter).padding(12.dp))
                    controller.award?.let { award ->
                        AchievementNotice(award, Modifier.align(Alignment.BottomCenter).padding(12.dp), controller::dismissAward)
                    }
                }
                if (controller.showLoginNotice) {
                    DiaryDialog(onDismissRequest = controller::dismissLoginNotice,
                        title = { Text("Вход в дневник") },
                        text = { Text("Если вы раньше использовали дневник, то вам нужно заново авторизоваться уже здесь, т.к. в новой версии данные приложений отличаются") },
                        confirmButton = { DiaryAction("Понятно", primary = true, onClick = controller::dismissLoginNotice) })
                    return@DiaryBackdrop
                }
                controller.image?.let { ImagePreviewDialog(controller, it) }
                if (controller.offerTutorial) TutorialInvitation(controller)
                controller.alert?.let { alert ->
                    DiaryDialog(onDismissRequest = { controller.alert = null }, title = { Text(alert.title) },
                        text = { Text(alert.text) },
                        confirmButton = { DiaryAction("Подтвердить", primary = true) { controller.alert = null; alert.accept() } },
                        dismissButton = { DiaryAction("Отмена") { controller.alert = null } })
                }
                if (controller.alert == null && controller.image == null) {
                    controller.offlineDialog?.let { status ->
                        DropboxOfflineDialog(status, controller::retryDropbox, controller::dismissOfflineDialog)
                    }
                }
                controller.availableUpdate?.takeUnless { controller.showOfflineDialog }?.let { update ->
                    val uri = LocalUriHandler.current
                    DiaryDialog(onDismissRequest = { controller.availableUpdate = null },
                        title = { Text("Доступна новая версия") },
                        text = { Text("Дневник ${update.value("version")}") },
                        confirmButton = { DiaryAction("Скачать", primary = true) {
                            controller.availableUpdate = null
                            uri.openUri(update.value("download_url"))
                        } },
                        dismissButton = { DiaryAction("Позже") { controller.availableUpdate = null } })
                }
            }
        }
    }
}

@Composable
private fun TutorialInvitation(controller: DiaryController) {
    val step = controller.tutorialStep
    val fromSettings = controller.page == "settings"
    var dontRemind by remember { mutableStateOf(false) }
    val decline = { controller.answerTutorial(start = false, dontRemind = dontRemind) }
    DiaryDialog(
        onDismissRequest = decline,
        title = { Text(if (step == null) "Начать обучение?" else "Продолжить обучение?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (step == null) {
                    Text("Покажем, как войти в аккаунт, добавить дело и настроить дневник. Обучение можно пройти позже в настройках.")
                } else {
                    Text("Вы остановились на шаге «${step.title}».")
                    DiaryAction("Начать заново", icon = DiarySymbol.RESTART_ALT) {
                        controller.answerTutorial(start = true, dontRemind = dontRemind, restart = true)
                    }
                }
                if (!fromSettings) DialogCheckbox("Не напоминать", dontRemind) { dontRemind = it }
            }
        },
        confirmButton = {
            DiaryAction(if (step == null) "Да" else "Продолжить", primary = true) {
                controller.answerTutorial(start = true, dontRemind = dontRemind)
            }
        },
        dismissButton = {
            DiaryAction(when {
                fromSettings -> "Отмена"
                step == null -> "Нет"
                else -> "Позже"
            }, onClick = decline)
        },
    )
}

@Composable
private fun DialogCheckbox(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(checked, role = Role.Checkbox, onValueChange = change),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked, onCheckedChange = null)
        Text(label)
    }
}

@Composable
internal fun DropboxOfflineDialog(status: DropboxCheck, retry: () -> Unit, dismiss: (Boolean) -> Unit) {
    val colors = LocalDiaryColors.current
    var hideFutureWarnings by remember { mutableStateOf(false) }
    val close = { dismiss(hideFutureWarnings) }
    DiaryDialog(
        onDismissRequest = close,
        title = { Text(if (status == DropboxCheck.Connected) "Подключение восстановлено" else "Нет подключения к Dropbox") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val message = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                when (status) {
                    DropboxCheck.Idle -> Text("Изменения сохраняются на этом устройстве.")
                    DropboxCheck.Checking -> Row(message, verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        LoadingRing(size = 18.dp)
                        Text("Проверяем подключение…")
                    }
                    DropboxCheck.Connected -> Text("Dropbox доступен. Для синхронизации обновите дела.", message)
                    is DropboxCheck.Failed -> Text(status.message, message, color = colors.danger)
                }
                if (status != DropboxCheck.Connected) {
                    DiaryAction("Попробовать подключиться", Modifier.fillMaxWidth(), primary = true,
                        enabled = status != DropboxCheck.Checking, onClick = retry)
                }
                DialogCheckbox("Больше не показывать", hideFutureWarnings) { hideFutureWarnings = it }
            }
        },
        confirmButton = { DiaryAction("Закрыть", primary = status == DropboxCheck.Connected, onClick = close) },
    )
}

@Composable
internal expect fun DiaryBackHandler(platform: DiaryPlatform, enabled: Boolean, onBack: () -> Unit)

@Composable
private fun AchievementNotice(award: AchievementFeedback, modifier: Modifier, close: () -> Unit) {
    val colors = LocalDiaryColors.current
    Surface(modifier.widthIn(max = 520.dp).fillMaxWidth(), shape = RoundedCornerShape(16.dp),
        color = colors.surface, shadowElevation = 6.dp, border = androidx.compose.foundation.BorderStroke(1.dp, colors.softBorder)) {
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            MaterialGlyph(if (award.titles.isEmpty()) DiarySymbol.STARS else DiarySymbol.EMOJI_EVENTS, 26.dp,
                if (award.titles.isEmpty()) colors.text else colors.warning)
            Column(Modifier.weight(1f)) {
                if (award.titles.isNotEmpty()) Text(award.titles.joinToString("\n") { "Достижение получено: «$it»" },
                    fontWeight = FontWeight.SemiBold)
                val delta = if (award.delta > 0) "+${award.delta}" else award.delta.toString()
                Text("$delta баллов · Всего: ${award.total}", style = MaterialTheme.typography.bodyMedium)
            }
            SymbolButton(DiarySymbol.CLOSE, "Закрыть уведомление", click = close)
        }
    }
}

@Composable
private fun Startup(controller: DiaryController) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 440.dp).padding(20.dp).diaryPanel(22).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Дневник", style = MaterialTheme.typography.headlineSmall)
            DiaryButton("Подключить Dropbox из файла", enabled = !controller.busy) { controller.setup(false) }
            DiaryButton("Продолжить локально", enabled = !controller.busy) { controller.setup(true) }
            if (controller.failure.isNotEmpty()) Text(controller.failure, color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun Unlock(controller: DiaryController) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 400.dp).padding(20.dp).diaryPanel(22).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            var password by remember { mutableStateOf("") }
            Text("Введите пароль", style = MaterialTheme.typography.headlineSmall)
            DiaryField(password, { password = it }, "Пароль", password = true,
                submit = { controller.perform("unlock", "password" to password) })
            DiaryButton("Войти", enabled = password.isNotEmpty() && !controller.busy) {
                controller.perform("unlock", "password" to password)
            }
        }
    }
}

@Composable
internal fun PageTitle(title: String, back: () -> Unit, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        SymbolButton(DiarySymbol.ARROW_BACK, "Назад", size = 48.dp, radius = 16.dp, click = back)
        Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold)
        trailing()
    }
}

@Composable
internal fun DiaryIcon(asset: String, glyph: String, label: String, enabled: Boolean = true, click: () -> Unit) {
    val icon = when (asset) {
        "plusS" -> DiarySymbol.ADD
        "redact" -> DiarySymbol.EDIT
        "nazad" -> DiarySymbol.ARROW_BACK
        "auth" -> DiarySymbol.PERSON
        "settings" -> DiarySymbol.SETTINGS
        "update" -> DiarySymbol.REFRESH
        else -> when (glyph) {
            "×" -> DiarySymbol.CLOSE
            "+" -> DiarySymbol.ADD
            "‹" -> DiarySymbol.CHEVRON_LEFT
            "›" -> DiarySymbol.CHEVRON_RIGHT
            "▣" -> DiarySymbol.CALENDAR_MONTH
            "⋮" -> DiarySymbol.MORE_VERT
            "↓" -> DiarySymbol.DOWNLOAD
            "↗" -> DiarySymbol.OPEN_IN_NEW
            else -> null
        }
    }
    if (icon != null) SymbolButton(icon, label, asset = asset.takeIf(String::isNotEmpty), enabled = enabled, click = click)
    else IconButton(onClick = click, modifier = Modifier.size(40.dp), enabled = enabled) { Text(glyph) }
}

@Composable
internal fun DiaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    DiaryAction(text, modifier, enabled = enabled, onClick = onClick)
}

@Composable
internal fun DiaryField(
    value: String, change: (String) -> Unit, label: String,
    modifier: Modifier = Modifier.fillMaxWidth(), multiline: Boolean = false, password: Boolean = false,
    submit: (() -> Unit)? = null, leading: DiarySymbol? = null, autofocus: Boolean = false, numeric: Boolean = false,
    shiftEnterLineBreak: Boolean = false, clock: Boolean = false, trailing: (@Composable () -> Unit)? = null,
) {
    val colors = LocalDiaryColors.current
    val focus = remember { FocusRequester() }
    val motion = LocalDiaryMotion.current
    var revealing by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val outline by animateColorAsState(if (focused) colors.inputFocusOutline else colors.softBorder,
        if (motion) tween(120) else snap(), label = "Фокус поля")
    val outlineWidth = if (!focused) 1.dp else if (colors.glass == "none") 2.dp else 1.5.dp
    val shape = RoundedCornerShape(12.dp)
    LaunchedEffect(autofocus) { if (autofocus) focus.requestFocus() }
    var editingValue by remember { mutableStateOf(TextFieldValue(value)) }
    val fieldValue = editingValue.copy(text = value)
    SideEffect {
        if (editingValue.selection != fieldValue.selection || editingValue.composition != fieldValue.composition) {
            editingValue = fieldValue
        }
    }
    val shortcuts = if (shiftEnterLineBreak) Modifier.onPreviewKeyEvent { event ->
        if ((event.key != Key.Enter && event.key != Key.NumPadEnter) || !event.isShiftPressed ||
            event.isCtrlPressed || event.isAltPressed || event.isMetaPressed
        ) return@onPreviewKeyEvent false

        if (event.type == KeyEventType.KeyDown) {
            val selection = fieldValue.selection
            val next = value.replaceRange(selection.min, selection.max, "\n")
            editingValue = TextFieldValue(next, TextRange(selection.min + 1))
            if (next != value) change(next)
        }
        true
    } else Modifier
    BasicTextField(fieldValue, { next ->
        val edited = if (clock && next.text != value) formatClockInput(next, fieldValue) else next
        editingValue = edited
        if (edited.text != value) change(edited.text)
    }, modifier.then(shortcuts).heightIn(min = 48.dp).focusRequester(focus)
        .onFocusChanged { focused = it.isFocused },
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.text),
        cursorBrush = SolidColor(colors.text), singleLine = !multiline, minLines = 1, maxLines = if (multiline) 10 else 1,
        visualTransformation = if (password && !revealing) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else if (numeric || clock) KeyboardType.Number
            else KeyboardType.Text, imeAction = if (submit != null) ImeAction.Done else ImeAction.Default),
        keyboardActions = KeyboardActions(onDone = { submit?.invoke() }),
        decorationBox = { input ->
            Row(Modifier.heightIn(min = 48.dp).clip(shape).background(colors.inputSurface).border(outlineWidth, outline, shape)
                .padding(start = 15.dp, end = if (password) 4.dp else 15.dp, top = 7.dp, bottom = 7.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                if (leading != null) MaterialGlyph(leading, 22.dp, colors.muted)
                Box(Modifier.weight(1f)) {
                    if (value.isEmpty()) Text(label, style = MaterialTheme.typography.bodyLarge, color = colors.muted,
                        maxLines = if (trailing == null) Int.MAX_VALUE else 1,
                        overflow = if (trailing == null) TextOverflow.Clip else TextOverflow.Ellipsis)
                    input()
                }
                trailing?.invoke()
                if (password) SymbolButton(if (revealing) DiarySymbol.VISIBILITY_OFF else DiarySymbol.VISIBILITY,
                    if (revealing) "Скрыть пароль" else "Показать пароль", size = 33.dp, fill = Color.Transparent) {
                    revealing = !revealing
                }
            }
        })
}

@Composable
internal fun Choice(label: String, value: String, choices: List<Pair<String, String>>,
                    modifier: Modifier = Modifier,
                    option: @Composable (String, String) -> Unit = { _, title -> Text(title) },
                    change: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var width by remember { mutableIntStateOf(0) }
    val colors = LocalDiaryColors.current
    val density = LocalDensity.current
    val shape = RoundedCornerShape(12.dp)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        if (label.isNotEmpty()) Text(label, color = colors.muted, style = MaterialTheme.typography.bodySmall)
        Box {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).onSizeChanged { width = it.width }
                .clip(shape).background(colors.button).border(1.dp, colors.softBorder, shape)
                .clickable(role = Role.DropdownList) { open = true }.padding(horizontal = 14.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(choices.firstOrNull { it.first == value }?.second ?: value, Modifier.weight(1f),
                    color = colors.text, style = MaterialTheme.typography.bodyMedium)
                MaterialGlyph(DiarySymbol.EXPAND_MORE, 20.dp, colors.muted)
            }
            DropdownMenu(
                expanded = open,
                onDismissRequest = { open = false },
                modifier = Modifier.width(with(density) { width.toDp() }).heightIn(max = 340.dp),
                shape = DiaryMenuShape,
                containerColor = colors.surface,
            ) {
                choices.forEach { (key, title) ->
                    val selected = key == value
                    DropdownMenuItem(
                        text = { option(key, title) },
                        onClick = {
                            open = false
                            change(key)
                        },
                        modifier = DiaryMenuItemModifier.background(
                            if (selected) colors.inputSurface else Color.Transparent,
                        ),
                        trailingIcon = if (selected) ({ MaterialGlyph(DiarySymbol.CHECK, 18.dp) }) else null,
                    )
                }
            }
        }
    }
}
