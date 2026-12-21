package ru.diary.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

@Composable
internal fun LeaderboardLink(controller: DiaryController) {
    CategoryRow("Таблица лидеров", DiarySymbol.STARS) { controller.open("leaderboard") }
}

private enum class Ranking(val field: String, val label: String, val caption: String, val unit: String) {
    Awards("awards", "Награды", "Открыто наград", " / 16"),
    Points("points", "Баллы", "Баллы за всё время", " б."),
    Streak("current_streak", "Серия", "Текущая серия", " дн.");

    fun score(person: JsonObject) = person.value(field).let { if (it.isEmpty()) "ожидается синхронизация" else it + unit }
    fun place(person: JsonObject) = person.obj("rank").value(field)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Leaderboard(controller: DiaryController, state: DiaryState, modifier: Modifier) {
    val colors = LocalDiaryColors.current
    val accent = if (colors.dark) Color(0xffffab66) else Color(0xffad4500)
    var result by remember(state.account) { mutableStateOf<JsonObject?>(null) }
    var name by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var metric by remember { mutableStateOf(Ranking.Awards) }
    var selectedPerson by remember { mutableStateOf<JsonObject?>(null) }
    fun request(operation: String = "open") {
        if (loading) return
        val submitted = name.trim()
        loading = true
        error = ""
        controller.work {
            try {
                val response = controller.platform.call("leaderboard", "operation" to operation, "name" to submitted).jsonObject
                result = response
                name = response.value("name")
                editing = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.message ?: "Не удалось обновить таблицу."
            } finally {
                loading = false
            }
        }
    }
    LaunchedEffect(state.account) { request() }
    val data = result
    val participants = remember(data) {
        (data?.get("participants") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    }
    val people = remember(participants, metric) {
        participants.filter { metric.place(it).isNotEmpty() }
            .sortedWith(compareBy({ metric.place(it).toInt() }, { it.value("name").lowercase() }))
    }
    val me = people.firstOrNull { it.flag("me") }
    val openProfile: (JsonObject) -> Unit = { selectedPerson = it }
    LazyColumn(modifier.fillMaxWidth().diaryPanel(16), contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth(), color = accent) }
        if (error.isNotBlank()) item {
            Text(error, color = colors.danger)
            if (data == null) DiaryAction("Повторить", icon = DiarySymbol.REFRESH) { request() }
        }
        if (data == null) return@LazyColumn
        if (me == null || editing) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    MaterialGlyph(DiarySymbol.EMOJI_EVENTS, 40.dp, accent)
                    Text(if (editing) "Изменить имя" else "Как вас показывать в таблице?",
                        style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    if (!editing) Text(data.value("consent"), color = colors.muted)
                    val allowed = !loading && name.isNotBlank() && !data.flag("unconfigured")
                    val submit = { if (allowed) request(if (editing) "rename" else "join") }
                    DiaryField(name, { if (it.length <= 24) name = it }, "Имя в рейтинге", submit = submit)
                    if (data.flag("unconfigured")) Text("Для общей таблицы подключите Dropbox в настройках аккаунта.",
                        color = colors.muted)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DiaryAction(if (editing) "Сохранить" else "Участвовать", primary = true, enabled = allowed, onClick = submit)
                        if (editing) DiaryAction("Отмена", enabled = !loading) {
                            name = data.value("name")
                            editing = false
                            error = ""
                        }
                    }
                }
            }
            return@LazyColumn
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MaterialGlyph(DiarySymbol.EMOJI_EVENTS, 32.dp, accent)
                Column(Modifier.weight(1f)) {
                    Text("Участников: " + participants.size, fontWeight = FontWeight.SemiBold)
                    Text("Ваше место: " + metric.place(me) + " · " + metric.score(me),
                        color = colors.muted, style = MaterialTheme.typography.bodySmall)
                }
                SymbolButton(DiarySymbol.REFRESH, "Обновить таблицу", enabled = !loading) { request() }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().background(colors.categoryBackground, RoundedCornerShape(15.dp)).padding(3.dp)) {
                Ranking.entries.forEach { choice ->
                    val active = choice == metric
                    Box(Modifier.weight(1f).heightIn(min = 42.dp).clip(RoundedCornerShape(12.dp))
                        .background(if (active) colors.surface else Color.Transparent)
                        .semantics { selected = active }.clickable(role = Role.Tab) { metric = choice },
                        contentAlignment = Alignment.Center) {
                        Text(choice.label, fontWeight = FontWeight.SemiBold, fontSize = 13.sp,
                            color = if (active) accent else colors.text)
                    }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Лидеры", style = MaterialTheme.typography.bodySmall, color = colors.muted)
                Text(metric.caption, style = MaterialTheme.typography.bodySmall, color = colors.muted)
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.Bottom) {
                for (i in listOf(1, 0, 2)) {
                    val person = people.getOrNull(i) ?: continue
                    val place = metric.place(person)
                    val winner = place == "1"
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).clickable { openProfile(person) },
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (winner) MaterialGlyph(DiarySymbol.EMOJI_EVENTS, 22.dp, accent)
                        LeaderAvatar(person, accent, true)
                        Text(person.displayLabel(), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold, color = if (person.flag("me")) accent else colors.text)
                        Column(Modifier.fillMaxWidth().heightIn(min = when (place) {
                            "1" -> 84.dp; "2" -> 69.dp; else -> 56.dp
                        }).background(if (winner) accent.copy(alpha = .13f) else colors.categoryBackground,
                            RoundedCornerShape(14.dp)).padding(vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(metric.score(person), fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                            Text(place + " место", style = MaterialTheme.typography.bodySmall,
                                color = if (winner) accent else colors.muted)
                        }
                    }
                }
            }
        }
        items(people.drop(3)) { person ->
            val mine = person.flag("me")
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                .background(if (mine) accent.copy(alpha = .12f) else colors.surface)
                .clickable { openProfile(person) }.padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(metric.place(person), color = colors.muted)
                LeaderAvatar(person, accent, false)
                Text(person.displayLabel(), Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = if (mine) accent else colors.text, fontWeight = FontWeight.SemiBold)
                Text(metric.score(person), fontWeight = FontWeight.SemiBold)
            }
        }
        item {
            val hint = me.obj("hints").value(metric.field)
            Text(hint, Modifier.fillMaxWidth().padding(vertical = 8.dp), color = colors.muted,
                textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
            if (people.size < participants.size) {
                Text("Результаты остальных участников появятся после синхронизации в новой версии.",
                    color = colors.muted, style = MaterialTheme.typography.bodySmall)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DiaryAction("Изменить имя", icon = DiarySymbol.EDIT, enabled = !loading) { editing = true }
                DiaryAction("Выйти из рейтинга", enabled = !loading) {
                    controller.alert = Confirmation("Выйти из рейтинга?", "Ваша строка исчезнет из таблицы. Достижения сохранятся.") {
                        request("leave")
                    }
                }
            }
        }
    }
    selectedPerson?.let { person ->
        val breakdown = person.obj("breakdown")
        DiaryDialog({ selectedPerson = null }, title = { Text(person.displayLabel()) }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Награды · " + Ranking.Awards.score(person), fontWeight = FontWeight.SemiBold)
                Text("За дела · " + breakdown.value("tasks") + " / 6")
                Text("За дни подряд · " + breakdown.value("streak") + " / 6")
                Text("За карточки · " + breakdown.value("cards") + " / 4")
                HorizontalDivider()
                Text(Ranking.Points.caption + " · " + person.value("points", "ожидается синхронизация"))
                Text(Ranking.Streak.caption + " · " + Ranking.Streak.score(person))
            }
        }, confirmButton = { DiaryAction("Закрыть") { selectedPerson = null } })
    }
}

private fun JsonObject.displayLabel() = value("name") + if (flag("me")) " (вы)" else ""

@Composable
private fun LeaderAvatar(person: JsonObject, accent: Color, podium: Boolean) {
    val colors = LocalDiaryColors.current
    val tone = if (person.flag("me")) accent else colors.categoryIcon
    Box(Modifier.size(if (podium) 44.dp else 34.dp).background(tone.copy(alpha = .12f), CircleShape),
        contentAlignment = Alignment.Center) {
        val initials = person.value("name").split(' ').filter(String::isNotEmpty).take(2)
            .joinToString("") { it.take(if (it.first().isHighSurrogate()) 2 else 1) }
        Text(initials.uppercase(), color = tone, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, maxLines = 1)
    }
}
