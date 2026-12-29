package ru.diary.compose

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

internal val diaryJson = Json { ignoreUnknownKeys = true; coerceInputValues = true }

@Serializable
internal data class Attachment(
    val id: String,
    val name: String,
    val size: Int = 0,
    @SerialName("is_image") val isImage: Boolean = false,
)

@Serializable
internal data class Subtask(
    val name: String,
    val id: String = "",
    val completed: Boolean = false,
)

internal fun List<Subtask>.toFields() = map {
    jsonObject("id" to it.id, "name" to it.name, "completed" to it.completed)
}

@Serializable
internal data class RepeatExecution(val days: Int, val start: String, val end: String)

@Serializable
internal data class Entry(
    val id: String,
    val name: String = "",
    val text: String = "",
    val status: Boolean = false,
    val group: String = "default",
    @SerialName("created_date") val created: String = "",
    val deadline: String = "",
    val priority: String = "Неважно",
    val reminder: Boolean = false,
    val collapse: Boolean = false,
    @SerialName("appearance_time") val appearanceTime: String = "",
    @SerialName("execution_start") val starts: String = "",
    @SerialName("execution_end") val ends: String = "",
    @SerialName("repeat_template_id") val repeatTemplateId: String = "",
    @SerialName("repeat_execution") val repeatExecution: RepeatExecution? = null,
    @SerialName("info_type") val infoType: String = "created_date",
    @SerialName("repeat_type") val repeatType: String = "day",
    @SerialName("repeat_value") val repeatValue: JsonElement = JsonPrimitive(1),
    @SerialName("deadline_days") val deadlineDays: String = "",
    val disabled: Boolean = false,
    @SerialName("paused_until") val pausedUntil: String = "",
    val date: String = "",
    val attachments: List<Attachment> = emptyList(),
    val subtasks: List<Subtask> = emptyList(),
    @SerialName("task_icon") val taskIcon: String = "",
    @SerialName("task_icon_color") val taskIconColor: String = "",
) {
    val title get() = name.ifBlank { text.replace("{N}", "\n") }
}

@Serializable
internal data class Group(
    val id: String,
    val name: String,
    val type: String = "tasks",
    val color: String = "",
    @SerialName("default_filter") val defaultFilter: JsonObject? = null,
    @SerialName("is_shared") val isShared: Boolean = false,
    @SerialName("shared_name") val sharedName: String = "",
    @SerialName("split_by_dates") val splitByDates: Boolean = true,
    @SerialName("show_created_date") val showCreatedDate: Boolean = true,
    @SerialName("show_completion_counter") val showCompletionCounter: Boolean = true,
    @SerialName("show_group_title") val showTitle: Boolean = true,
    @SerialName("group_icon") val icon: String = "",
    @SerialName("group_icon_color") val iconColor: String = "",
)

@Serializable
internal data class DiaryState(
    val version: String = "",
    val locked: Boolean = false,
    val groups: List<Group> = emptyList(),
    val tasks: List<Entry> = emptyList(),
    val notes: Map<String, List<Entry>> = emptyMap(),
    @SerialName("repeat_tasks") val repeats: List<Entry> = emptyList(),
    val postponed: List<Entry> = emptyList(),
    val settings: JsonObject = JsonObject(emptyMap()),
    val appearance: JsonObject = JsonObject(emptyMap()),
    val achievements: JsonObject = JsonObject(emptyMap()),
    @SerialName("usage_notes") val usageNotes: String = "",
    val account: String = "",
    @SerialName("account_encryption") val accountEncryption: Boolean? = null,
    @SerialName("cloud_configured") val cloudConfigured: Boolean = false,
    @SerialName("cloud_connected") val cloudConnected: Boolean? = null,
    @SerialName("upload_pending") val uploadPending: Boolean = false,
    @SerialName("upload_succeeded") val uploadSucceeded: Boolean = false,
    @SerialName("upload_blocked") val uploadBlocked: Boolean = false,
    @SerialName("can_undo") val canUndo: Boolean = false,
    @SerialName("icon_revision") val iconRevision: Int = 0,
) {
    val cloudOffline get() = !locked && cloudConfigured && cloudConnected == false
}

internal const val SHOW_DROPBOX_OFFLINE_WARNING = "show_dropbox_offline_warning"

internal fun JsonObject.value(key: String, fallback: String = "") =
    (get(key) as? JsonPrimitive)?.contentOrNull ?: fallback

internal fun JsonObject.flag(key: String, fallback: Boolean = false) =
    value(key, fallback.toString()).equals("true", ignoreCase = true)

internal fun JsonObject.obj(key: String) = get(key) as? JsonObject ?: JsonObject(emptyMap())

internal fun jsonValue(value: Any?): JsonElement = when (value) {
    null -> JsonNull
    is JsonElement -> value
    is Boolean -> JsonPrimitive(value)
    is Number -> JsonPrimitive(value)
    is String -> JsonPrimitive(value)
    is Iterable<*> -> JsonArray(value.map(::jsonValue))
    else -> error("Unsupported bridge argument: ${value::class}")
}

internal fun jsonObject(vararg fields: Pair<String, Any?>) =
    JsonObject(fields.associate { (key, value) -> key to jsonValue(value) })

internal fun validateDropboxConfig(config: JsonElement) {
    val allowed = setOf("ENCRYPTION_KEYWORD", "DROPBOX_APP_KEY", "DROPBOX_REFRESH_TOKEN",
        "DROPBOX_APP_SECRET", "DROPBOX_ACCESS_TOKEN")
    require(config is JsonObject && config.all { (key, value) -> key in allowed && value is JsonPrimitive && value.isString }
        && config.value("ENCRYPTION_KEYWORD").isNotBlank()
        && (config.value("DROPBOX_ACCESS_TOKEN").isNotBlank() ||
            (config.value("DROPBOX_APP_KEY").isNotBlank() && config.value("DROPBOX_REFRESH_TOKEN").isNotBlank()))) {
        "Некорректный файл конфигурации Dropbox."
    }
}

internal data class LocalFile(val name: String, val path: String)

internal interface DiaryPlatform {
    val mobile: Boolean
    val needsSetup: Boolean
    val firstLaunch: Boolean get() = false
    suspend fun exchange(request: String): String
    suspend fun applyReminders(plan: ReminderPlan)
    fun testReminder()
    fun requestNotificationPermission()
    suspend fun requestInitialNotificationPermission() = Unit
    val needsExactAlarmPermission: Boolean get() = false
    fun requestExactAlarmPermission() = Unit
    fun openBatterySettings() = Unit
    val openBackgroundAutostart: (() -> Unit)? get() = null
    suspend fun pickFile(mime: String): LocalFile?
    suspend fun pickAttachments(): List<LocalFile> = listOfNotNull(pickFile("*/*"))
    suspend fun saveFile(mime: String, name: String, from: LocalFile)
    suspend fun temporaryFile(name: String): LocalFile
    suspend fun readFile(file: LocalFile): ByteArray
    fun hasClipboardAttachment(): Boolean = false
    suspend fun clipboardFiles(): List<LocalFile>
    suspend fun clipboardText(): String
    suspend fun copyText(value: String)
    suspend fun copyFile(file: LocalFile, picture: LocalFile?)
    suspend fun openFile(file: LocalFile)
    suspend fun configureDropbox(file: LocalFile?)
}

internal suspend fun DiaryPlatform.call(action: String, vararg fields: Pair<String, Any?>): JsonElement =
    withContext(Dispatchers.Default) {
        val request = jsonObject("action" to action, "args" to jsonObject(*fields))
        val envelope = diaryJson.parseToJsonElement(exchange(request.toString())).jsonObject
        envelope.value("error").takeIf(String::isNotBlank)?.let { throw IllegalStateException(it) }
        envelope.getValue("data")
    }
