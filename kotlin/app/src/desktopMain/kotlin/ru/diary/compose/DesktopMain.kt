package ru.diary.compose

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg
import com.sun.jna.platform.win32.COM.COMException
import diary.app.generated.resources.Res
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import org.jetbrains.compose.resources.decodeToImageBitmap
import java.awt.Desktop
import java.awt.EventQueue
import java.awt.FileDialog
import java.awt.Frame
import java.awt.SystemTray
import java.awt.Toolkit
import java.awt.TrayIcon
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.awt.image.BufferedImage
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import kotlin.time.Clock

fun main() = application {
    val platform = remember { DesktopDiary() }
    val controller = rememberDiaryController(platform)
    val icon by produceState<BitmapPainter?>(null) {
        value = BitmapPainter(Res.readBytes("files/dnevnik.png").decodeToImageBitmap())
    }
    var windowReady by remember { mutableStateOf(false) }
    DisposableEffect(platform) { onDispose(platform::close) }
    if (controller.firstFrameReady) SideEffect { windowReady = true }
    if (windowReady) {
        Window(onCloseRequest = ::exitApplication, title = "Дневник",
            icon = icon,
            state = rememberWindowState(width = 1050.dp, height = 750.dp),
            onPreviewKeyEvent = { event ->
                val back = platform.back
                if (event.key == Key.Escape && event.type == KeyEventType.KeyUp && back != null) { back(); true } else false
            }) {
            DisposableEffect(window) {
                platform.attachWindow(window)
                onDispose { platform.detachWindow() }
            }
            DiaryApp(controller, windowAppearance = { DiaryWindowAppearance(window) })
        }
    }
}

@Composable
internal actual fun DiaryBackHandler(platform: DiaryPlatform, enabled: Boolean, onBack: () -> Unit) {
    val desktop = platform as DesktopDiary
    val callback by rememberUpdatedState(onBack)
    DisposableEffect(desktop, enabled) {
        desktop.back = if (enabled) { { callback() } } else null
        onDispose { desktop.back = null }
    }
}

internal fun desktopProfileRoot(source: File?, overridePath: String?, installedPath: () -> String? = {
    val key = "Software\\Diary"
    if (Platform.isWindows() && Advapi32Util.registryValueExists(WinReg.HKEY_CURRENT_USER, key, "DataDir"))
        Advapi32Util.registryGetStringValue(WinReg.HKEY_CURRENT_USER, key, "DataDir")
    else null
}): File = overridePath?.takeIf { it.isNotBlank() }?.let(::File) ?: source
    ?: installedPath()?.let(::File)?.takeIf { it.isAbsolute }
    ?: File(System.getenv("LOCALAPPDATA") ?: System.getProperty("user.home"), "Diary")

private class DesktopDiary : DiaryPlatform {
    override val mobile = false
    private val source = System.getenv("DIARY_SOURCE_DIR")?.let(::File)
    private val profileRoot = desktopProfileRoot(source, System.getenv("DIARY_DATA_DIR"))
    private var dataRoot = profileRoot
    override val needsSetup = false
    override val firstLaunch = !profileRoot.resolve("settings/settings.txt").isFile &&
        !profileRoot.resolve("dropbox-profile/settings/settings.txt").isFile &&
        runCatching {
            profileRoot.mkdirs()
            profileRoot.resolve(".diary-launched").createNewFile()
        }.getOrDefault(false)
    var back: (() -> Unit)? = null
    private var child: Process? = null
    private var reader: BufferedReader? = null
    private var writer: BufferedWriter? = null
    private val reminderExecutor = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "diary-reminders").apply { isDaemon = true }
    }
    private val reminderTimer by lazy { DesktopReminderTimer(dataRoot.resolve("settings/reminder-deadline.json")) }
    private var reminderFuture: ScheduledFuture<*>? = null
    private var trayIcon: TrayIcon? = null
    private var mainWindow: Frame? = null
    private var waitingForWindow: List<String>? = null
    private var windowsNotifications: WindowsReminderNotifications? = null

    @Synchronized
    private fun startBridge() {
        if (child?.isAlive == true) return
        val command = if (source != null) {
            val python = System.getenv("DIARY_PYTHON")?.takeIf { it.isNotBlank() } ?: "python"
            listOf(python, source.resolve("diary_bridge.py").absolutePath)
        } else {
            val resources = File(System.getProperty("compose.application.resources.dir"))
            val backend = resources.resolve("backend/DiaryBackend/DiaryBackend.exe")
            dataRoot = prepareBundledProfile(resources.resolve("defaults/secret.py"), profileRoot, backend)
            listOf(backend.absolutePath)
        }
        dataRoot.mkdirs()
        val process = ProcessBuilder(command + dataRoot.absolutePath).directory(dataRoot)
            .redirectError(ProcessBuilder.Redirect.INHERIT).start()
        child = process
        reader = process.inputStream.bufferedReader(Charsets.UTF_8)
        writer = process.outputStream.bufferedWriter(Charsets.UTF_8)
    }

    override suspend fun exchange(request: String): String = withContext(Dispatchers.IO) {
        synchronized(this@DesktopDiary) {
            startBridge()
            writer!!.apply { write(request); newLine(); flush() }
            reader!!.readLine() ?: error("Бэкенд Дневника завершил работу.")
        }
    }

    override suspend fun applyReminders(plan: ReminderPlan) {
        reminderExecutor.execute { schedule(plan) }
    }

    private fun schedule(plan: ReminderPlan) {
        val now = Clock.System.now()
        val zone = TimeZone.currentSystemDefault()
        val result = reminderTimer.update(plan, now, zone)
        reminderFuture?.cancel(false)
        reminderFuture = result.next?.let { target ->
            // Relative timers can pause during sleep. Recheck wall time after waking.
            val delay = (target - now).inWholeNanoseconds.coerceIn(0, TimeUnit.SECONDS.toNanos(30))
            reminderExecutor.schedule({ schedule(plan) }, delay, TimeUnit.NANOSECONDS)
        }
        if (result.deliver) showReminders(plan.messages(now, zone))
    }

    private fun showReminders(messages: List<String>) = EventQueue.invokeLater {
        val title = "To-do · ${LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))}"
        val body = messages.joinToString("\n")
        val window = mainWindow ?: run {
            waitingForWindow = messages
            return@invokeLater
        }
        val windows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
        if (windows) {
            val shown = runCatching {
                val notifications = windowsNotifications ?: WindowsReminderNotifications(window).also {
                    windowsNotifications = it
                }
                notifications.show(title, body)
            }.onFailure { error ->
                System.err.println("Не удалось показать уведомление Windows: ${error.message}")
            }.getOrDefault(false)
            if (shown) {
                trayIcon?.let { SystemTray.getSystemTray().remove(it) }
                trayIcon = null
                return@invokeLater
            }
            windowsNotifications?.close()
            windowsNotifications = null
        }
        if (!SystemTray.isSupported()) return@invokeLater
        val icon = trayIcon ?: TrayIcon(BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB).apply {
            createGraphics().useGraphics { graphics ->
                graphics.color = java.awt.Color(76, 110, 211)
                graphics.fillRoundRect(0, 0, 32, 32, 8, 8)
                graphics.color = java.awt.Color.WHITE
                graphics.drawString("✓", 10, 20)
            }
        }, "Дневник").also { SystemTray.getSystemTray().add(it); trayIcon = it }
        val messageType = if (windows) TrayIcon.MessageType.NONE else TrayIcon.MessageType.INFO
        icon.displayMessage(title, body, messageType)
    }

    override fun testReminder() = showReminders(listOf("Не забывайте о своих делах"))
    override fun requestNotificationPermission() = Unit
    override fun requestExactAlarmPermission() = Unit

    private suspend fun select(mime: String, name: String? = null, multiple: Boolean = false): List<File> =
        withContext(Dispatchers.Swing) {
            val owner = mainWindow ?: return@withContext emptyList()
            val title = when {
                name != null -> "Сохранить файл"
                multiple -> "Выберите файлы"
                else -> "Выберите файл"
            }
            if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) {
                val handle = Native.getWindowPointer(owner)
                try {
                    return@withContext withContext(Dispatchers.IO) {
                        WindowsFileDialog.select(handle, title, mime, name, multiple)
                    }
                } catch (error: COMException) {
                    System.err.println("Не удалось открыть диалог Windows: ${error.message}")
                }
            }
            val dialog = FileDialog(owner, title, if (name == null) FileDialog.LOAD else FileDialog.SAVE)
            try {
                dialog.isMultipleMode = multiple
                dialog.file = name
                dialog.isVisible = true
                dialog.files.toList()
            } finally { dialog.dispose() }
        }

    override suspend fun pickFile(mime: String): LocalFile? =
        select(mime).singleOrNull()?.let { LocalFile(it.name, it.absolutePath) }

    override suspend fun pickAttachments(): List<LocalFile> =
        select("*/*", multiple = true).map { LocalFile(it.name, it.absolutePath) }

    override suspend fun saveFile(mime: String, name: String, from: LocalFile) {
        val target = select(mime, name).singleOrNull() ?: return
        withContext(Dispatchers.IO) { File(from.path).copyTo(target, overwrite = true) }
    }

    override suspend fun temporaryFile(name: String): LocalFile = withContext(Dispatchers.IO) {
        val root = Files.createTempDirectory("diary-files-").toFile()
        val safeName = name.substringAfterLast('/').substringAfterLast('\\').takeIf { it.isNotBlank() && it !in setOf(".", "..") } ?: "attachment"
        root.deleteOnExit()
        val file = root.resolve(safeName).also(File::deleteOnExit)
        LocalFile(file.name, file.absolutePath)
    }

    override suspend fun readFile(file: LocalFile) = withContext(Dispatchers.IO) { File(file.path).readBytes() }

    override suspend fun copyFile(file: LocalFile, picture: LocalFile?) {
        val source = File(file.path)
        val bitmap = picture?.let {
            val data = readFile(it)
            withContext(Dispatchers.Default) { data.inputStream().use(ImageIO::read) }
        }
        val clipboardData = object : Transferable {
            override fun getTransferDataFlavors() = if (bitmap == null) arrayOf(DataFlavor.javaFileListFlavor)
                else arrayOf(DataFlavor.javaFileListFlavor, DataFlavor.imageFlavor)

            override fun isDataFlavorSupported(flavor: DataFlavor) = flavor in transferDataFlavors

            override fun getTransferData(flavor: DataFlavor): Any = when {
                flavor == DataFlavor.javaFileListFlavor -> listOf(source)
                flavor == DataFlavor.imageFlavor && bitmap != null -> bitmap
                else -> throw UnsupportedFlavorException(flavor)
            }
        }
        withContext(Dispatchers.Swing) { Toolkit.getDefaultToolkit().systemClipboard.setContents(clipboardData, null) }
    }

    override fun hasClipboardAttachment(): Boolean = try {
        val clipboard = Toolkit.getDefaultToolkit().systemClipboard
        clipboard.isDataFlavorAvailable(DataFlavor.javaFileListFlavor) ||
            clipboard.isDataFlavorAvailable(DataFlavor.imageFlavor)
    } catch (_: IllegalStateException) {
        false
    }

    override suspend fun clipboardFiles(): List<LocalFile> = withContext(Dispatchers.Swing) {
        val content = Toolkit.getDefaultToolkit().systemClipboard.getContents(null) ?: return@withContext emptyList()
        if (content.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
            return@withContext (content.getTransferData(DataFlavor.javaFileListFlavor) as List<*>)
                .filterIsInstance<File>().filter(File::isFile).map { LocalFile(it.name, it.absolutePath) }
        }
        if (!content.isDataFlavorSupported(DataFlavor.imageFlavor)) return@withContext emptyList()
        val image = content.getTransferData(DataFlavor.imageFlavor) as java.awt.Image
        val file = temporaryFile("clipboard.png")
        val rendered = BufferedImage(image.getWidth(null), image.getHeight(null), BufferedImage.TYPE_INT_ARGB)
        rendered.createGraphics().useGraphics { it.drawImage(image, 0, 0, null) }
        withContext(Dispatchers.IO) { ImageIO.write(rendered, "png", File(file.path)) }
        listOf(file)
    }

    override suspend fun clipboardText(): String = withContext(Dispatchers.Swing) {
        val content = Toolkit.getDefaultToolkit().systemClipboard.getContents(null) ?: return@withContext ""
        if (content.isDataFlavorSupported(DataFlavor.stringFlavor)) content.getTransferData(DataFlavor.stringFlavor).toString() else ""
    }

    override suspend fun copyText(value: String) = withContext(Dispatchers.Swing) {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(java.awt.datatransfer.StringSelection(value), null)
    }

    override suspend fun openFile(file: LocalFile) {
        if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) {
            call("open_attachment", "path" to file.path)
        } else withContext(Dispatchers.IO) {
            Desktop.getDesktop().open(File(file.path))
        }
    }

    override suspend fun configureDropbox(file: LocalFile?) = withContext(Dispatchers.IO) {
        if (file != null) {
            val source = File(file.path)
            require(source.length() in 1..16_384) { "Некорректный файл конфигурации Dropbox." }
            val content = source.readText()
            withContext(Dispatchers.Default) { validateDropboxConfig(diaryJson.parseToJsonElement(content.trimStart('\uFEFF'))) }
            dataRoot.mkdirs()
            source.copyTo(dataRoot.resolve("diary-config.json"), overwrite = true)
        }
        Unit
    }

    fun attachWindow(window: Frame) {
        mainWindow = window
        waitingForWindow?.let { showReminders(it) }
        waitingForWindow = null
    }

    fun detachWindow() {
        mainWindow = null
        windowsNotifications?.close()
        windowsNotifications = null
        trayIcon?.let { SystemTray.getSystemTray().remove(it) }
        trayIcon = null
    }

    fun close() {
        reminderExecutor.shutdownNow()
        detachWindow()
        child?.destroy()
    }
}

private fun prepareBundledProfile(bundled: File, profile: File, backend: File): File {
    if (!profile.resolve(".diary-key").isFile) {
        installBundledDesktopSecret(bundled, profile)
        return profile
    }
    if (profile.resolve("secret.py").exists() || profile.resolve("diary-config.json").exists()) return profile

    val target = profile.resolve("dropbox-profile")
    if (target.resolve("secret.py").isFile) return target
    if (!bundled.isFile) return profile

    try {
        val staging = Files.createTempDirectory(profile.canonicalFile.toPath(), ".dropbox-profile-").toFile()
        try {
            installBundledDesktopSecret(bundled, staging)
            copyLocalProfile(backend, profile, staging)
            try {
                Files.move(staging.toPath(), target.toPath())
            } catch (error: FileAlreadyExistsException) {
                if (!target.resolve("secret.py").isFile) throw error
            }
        } finally {
            staging.deleteRecursively()
        }
        return target
    } catch (error: IOException) {
        System.err.println("Не удалось подготовить профиль Dropbox: ${error.javaClass.simpleName}. Открывается локальный профиль.")
        return profile
    }
}

private fun copyLocalProfile(backend: File, source: File, target: File) {
    val exporter = ProcessBuilder(backend.absolutePath, "--export-local-profile", source.absolutePath)
        .redirectError(ProcessBuilder.Redirect.INHERIT).start()
    try {
        val importer = ProcessBuilder(backend.absolutePath, "--import-local-profile", target.absolutePath)
            .redirectOutput(ProcessBuilder.Redirect.INHERIT)
            .redirectError(ProcessBuilder.Redirect.INHERIT).start()
        try {
            exporter.inputStream.use { input -> importer.outputStream.use { input.copyTo(it) } }
            val exportStatus = exporter.waitFor()
            val importStatus = importer.waitFor()
            if (exportStatus != 0 || importStatus != 0) throw IOException("Не удалось скопировать локальные дела в профиль Dropbox.")
        } finally {
            if (importer.isAlive) importer.destroyForcibly()
        }
    } finally {
        if (exporter.isAlive) exporter.destroyForcibly()
    }
}

internal fun installBundledDesktopSecret(bundled: File, dataRoot: File) {
    val target = dataRoot.resolve("secret.py")
    if (!bundled.isFile || target.exists() || dataRoot.resolve("diary-config.json").exists() ||
        dataRoot.resolve(".diary-key").exists() || dataRoot.resolve("saves").exists() ||
        dataRoot.resolve("settings").exists()
    ) return

    Files.createDirectories(dataRoot.toPath())
    val temporary = Files.createTempFile(dataRoot.toPath(), ".diary-secret-", ".tmp")
    try {
        Files.copy(bundled.toPath(), temporary, StandardCopyOption.REPLACE_EXISTING)
        Files.move(temporary, target.toPath())
    } catch (_: FileAlreadyExistsException) {
        // Another instance initialized this profile first.
    } finally {
        Files.deleteIfExists(temporary)
    }
}

private inline fun java.awt.Graphics2D.useGraphics(draw: (java.awt.Graphics2D) -> Unit) {
    try { draw(this) } finally { dispose() }
}
