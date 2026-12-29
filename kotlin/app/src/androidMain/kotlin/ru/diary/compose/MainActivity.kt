package ru.diary.compose

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.provider.OpenableColumns
import android.util.AtomicFile
import android.view.ViewTreeObserver
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.lifecycleScope
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException

@Composable
internal actual fun DiaryBackHandler(platform: DiaryPlatform, enabled: Boolean, onBack: () -> Unit) {
    BackHandler(enabled, onBack)
}

class MainActivity : ComponentActivity() {
    private var openResult: CompletableDeferred<Uri?>? = null
    private var saveResult: CompletableDeferred<Uri?>? = null
    private val openDocument = registerForActivityResult(ActivityResultContracts.OpenDocument()) { openResult?.complete(it) }
    private val createDocument = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        saveResult?.complete(it.data?.data)
    }
    private var testAfterPermission = false
    private val exactAlarmPermissionMissing = mutableStateOf(false)
    private var initialPermission: CompletableDeferred<Unit>? = null
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        initialPermission?.complete(Unit)
        initialPermission = null
        if (granted && testAfterPermission) showTestReminder()
        testAfterPermission = false
    }

    private fun showTestReminder() = AndroidReminders.notify(this, listOf("Не забывайте о своих делах"), test = true)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val platform = createPlatform()
        var firstFrameReady = false
        val root = window.decorView
        root.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (firstFrameReady) root.viewTreeObserver.removeOnPreDrawListener(this)
                return firstFrameReady
            }
        })
        setContent { DiaryApp(rememberDiaryController(platform)) { firstFrameReady = true } }
    }

    override fun onStart() {
        super.onStart()
        lifecycleScope.launch(Dispatchers.IO) { AndroidReminders.checkOverdue(applicationContext) }
    }

    override fun onResume() {
        super.onResume()
        exactAlarmPermissionMissing.value = Build.VERSION.SDK_INT >= 31 &&
            !getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
    }

    private fun openSettings(intent: Intent): Boolean = try {
        startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private fun openXiaomiAutostart() {
        val intent = Intent("miui.intent.action.OP_AUTO_START").setPackage("com.miui.securitycenter")
        if (openSettings(intent)) return
        if (openSettings(intent.setClassName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"))) return
        Toast.makeText(this, "Откройте Настройки → Приложения → Фоновый автозапуск.", Toast.LENGTH_LONG).show()
    }

    private fun createPlatform() = object : DiaryPlatform {
        override val mobile = true
        private val xiaomi = listOf(Build.MANUFACTURER, Build.BRAND).any {
            it.lowercase() in setOf("xiaomi", "redmi", "poco")
        }
        private val dataRoot = filesDir.resolve("diary")
        private val setupMarker = dataRoot.resolve(".setup")
        override val firstLaunch = !dataRoot.resolve("settings/settings.txt").isFile &&
            runCatching { noBackupFilesDir.resolve("diary-launched").createNewFile() }.getOrDefault(false)
        private val dropboxConfig = dataRoot.resolve("diary-config.json")
        private val bundledSecret = dataRoot.resolve("secret.py")
        override val needsSetup get() = !setupMarker.isFile && !dropboxConfig.isFile && !bundledSecret.isFile

        init {
            if (needsSetup && !installBundledConfig(dropboxConfig)) installBundledConfig(bundledSecret)
        }

        override suspend fun exchange(request: String): String = withContext(Dispatchers.IO) {
            synchronized(pythonLock) {
                dataRoot.mkdirs()
                if (!Python.isStarted()) Python.start(AndroidPlatform(applicationContext))
                Python.getInstance().getModule("diary_bridge").callAttr("request", dataRoot.absolutePath, true, request).toString()
            }
        }

        override suspend fun applyReminders(plan: ReminderPlan) = AndroidReminders.apply(this@MainActivity, plan)

        override fun testReminder() = ensureNotifications(test = true)

        override fun requestNotificationPermission() = ensureNotifications()

        override suspend fun requestInitialNotificationPermission() {
            ensureNotifications(initial = true)
            initialPermission?.await()
        }

        private fun ensureNotifications(initial: Boolean = false, test: Boolean = false) {
            val preferences = getSharedPreferences("diary-permissions", MODE_PRIVATE)
            val requested = preferences.getBoolean("notifications-requested", false)
            if (initial && requested) return
            if (Build.VERSION.SDK_INT >= 33) {
                val permission = Manifest.permission.POST_NOTIFICATIONS
                if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED &&
                    (!requested || shouldShowRequestPermissionRationale(permission))) {
                    preferences.edit().putBoolean("notifications-requested", true).apply()
                    testAfterPermission = test
                    if (initial) initialPermission = CompletableDeferred()
                    notificationPermission.launch(permission)
                    return
                }
            }
            if (initial) return
            val manager = getSystemService(NotificationManager::class.java)
            if (!manager.areNotificationsEnabled()) {
                openSettings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
            } else if (manager.getNotificationChannel(AndroidReminders.CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) {
                openSettings(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName).putExtra(Settings.EXTRA_CHANNEL_ID, AndroidReminders.CHANNEL))
            } else if (test) {
                showTestReminder()
            }
        }

        override val needsExactAlarmPermission get() = exactAlarmPermissionMissing.value

        override fun requestExactAlarmPermission() {
            if (Build.VERSION.SDK_INT >= 31 && !getSystemService(AlarmManager::class.java).canScheduleExactAlarms()) {
                if (!openSettings(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))) {
                    Toast.makeText(this@MainActivity, "Откройте «Будильники и напоминания» в настройках телефона.", Toast.LENGTH_LONG).show()
                }
            }
        }

        override fun openBatterySettings() {
            if (xiaomi) {
                val battery = Intent("miui.intent.action.HIDDEN_APPS_CONFIG_ACTIVITY")
                    .setPackage("com.miui.powerkeeper")
                    .putExtra("package_name", packageName)
                    .putExtra("package_label", applicationInfo.loadLabel(packageManager).toString())
                if (openSettings(battery)) return
                if (openSettings(battery.setClassName("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"))) return
            }
            if (openSettings(Intent("android.settings.VIEW_ADVANCED_POWER_USAGE_DETAIL", Uri.parse("package:$packageName")))) return
            if (xiaomi && openSettings(Intent("miui.intent.action.POWER_HIDE_MODE_APP_LIST").setPackage("com.miui.powerkeeper"))) return
            if (openSettings(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))) return
            Toast.makeText(this@MainActivity, "В настройках батареи выберите Дневник и режим «Без ограничений».", Toast.LENGTH_LONG).show()
        }

        override val openBackgroundAutostart: (() -> Unit)? = if (xiaomi) ::openXiaomiAutostart else null

        override suspend fun pickFile(mime: String): LocalFile? {
            if (openResult != null) return null
            val result = CompletableDeferred<Uri?>()
            openResult = result
            return try {
                openDocument.launch(arrayOf(mime))
                result.await()?.let { importUri(it) }
            } finally { openResult = null }
        }

        override suspend fun saveFile(mime: String, name: String, from: LocalFile) {
            if (saveResult != null) return
            val result = CompletableDeferred<Uri?>()
            saveResult = result
            try {
                createDocument.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).setType(mime)
                    .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE, name))
                val target = result.await() ?: return
                withContext(Dispatchers.IO) {
                    contentResolver.openOutputStream(target)?.use { out -> File(from.path).inputStream().use { it.copyTo(out) } }
                        ?: error("Не удалось открыть выбранный файл.")
                }
            } finally { saveResult = null }
        }

        override suspend fun temporaryFile(name: String): LocalFile = withContext(Dispatchers.IO) {
            createTemporary(name)
        }
        override suspend fun readFile(file: LocalFile) = withContext(Dispatchers.IO) { File(file.path).readBytes() }

        override suspend fun copyFile(file: LocalFile, picture: LocalFile?) {
            val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.files", File((picture ?: file).path))
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newUri(contentResolver, file.name, uri))
        }

        override suspend fun clipboardFiles(): List<LocalFile> {
            val clipboard = getSystemService(ClipboardManager::class.java).primaryClip ?: return emptyList()
            return (0 until clipboard.itemCount).mapNotNull { index -> clipboard.getItemAt(index).uri?.let { importUri(it) } }
        }

        override suspend fun clipboardText(): String =
            getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString().orEmpty()

        override suspend fun copyText(value: String) {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("Дневник", value))
        }

        override suspend fun openFile(file: LocalFile) {
            val path = File(file.path)
            val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.files", path)
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(path.extension.lowercase()) ?: "*/*"
            val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(view, "Открыть в другом приложении"))
        }

        override suspend fun configureDropbox(file: LocalFile?) = withContext(Dispatchers.IO) {
            dataRoot.mkdirs()
            if (file != null) {
                require(File(file.path).length() in 1..16_384) { "Некорректный файл конфигурации Dropbox." }
                val content = File(file.path).readText()
                withContext(Dispatchers.Default) { validateDropboxConfig(diaryJson.parseToJsonElement(content.trimStart('\uFEFF'))) }
                File(file.path).copyTo(dropboxConfig, overwrite = true)
            }
            setupMarker.createNewFile()
            Unit
        }
    }

    private fun installBundledConfig(destination: File): Boolean {
        val bundled = try {
            assets.open(destination.name)
        } catch (_: FileNotFoundException) {
            return false
        }
        bundled.use { input ->
            val config = AtomicFile(destination)
            val output = config.startWrite()
            try {
                input.copyTo(output)
                config.finishWrite(output)
            } catch (error: Throwable) {
                config.failWrite(output)
                throw error
            }
        }
        return true
    }

    private fun createTemporary(name: String): LocalFile {
        val safeName = name.substringAfterLast('/').substringAfterLast('\\').takeIf { it.isNotBlank() && it !in setOf(".", "..") } ?: "attachment"
        val parent = cacheDir.resolve("diary-files").apply { mkdirs() }
        val folder = java.nio.file.Files.createTempDirectory(parent.toPath(), "file-").toFile()
        return LocalFile(safeName, folder.resolve(safeName).absolutePath)
    }

    private suspend fun importUri(uri: Uri): LocalFile = withContext(Dispatchers.IO) {
        val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null } ?: "attachment"
        val file = createTemporary(name)
        contentResolver.openInputStream(uri)?.use { input ->
            File(file.path).outputStream().use { output ->
                val buffer = ByteArray(8192)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    require(total <= 256L * 1024 * 1024) { "Файл слишком большой." }
                    output.write(buffer, 0, read)
                }
            }
        } ?: error("Не удалось прочитать выбранный файл.")
        file
    }

    private companion object {
        val pythonLock = Any()
    }
}
