package ru.diary.compose

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.pow
import kotlin.random.Random
import kotlin.time.TimeSource

@Composable
internal fun LoadingPage(onCatch: (Int) -> Unit, exit: (() -> Unit)? = null, error: String = "", retry: (() -> Unit)? = null) {
    val colors = LocalDiaryColors.current
    var reveal by remember { mutableStateOf(exit != null) }
    LaunchedEffect(error) {
        if (error.isEmpty() && !reveal) {
            delay(2_000)
            reveal = true
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        val shape = RoundedCornerShape(10.dp)
        Column(Modifier.widthIn(max = 336.dp).fillMaxWidth().background(colors.loading, shape)
            .border(.5.dp, colors.border, shape).padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (error.isEmpty()) CircularProgressIndicator(Modifier.size(36.dp), color = colors.text, strokeWidth = 3.dp)
            Text("Загрузка", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            if (error.isNotEmpty()) {
                Text(error, textAlign = TextAlign.Center)
                if (retry != null) DiaryAction("Повторить", onClick = retry)
            } else if (reveal) LoadingGame(onCatch)
            if (exit != null) DiaryAction("Выйти", onClick = exit)
        }
    }
}

private data class GameCard(val id: Int, val expires: Long, val caught: Boolean = false)

@Composable
private fun LoadingGame(onCatch: (Int) -> Unit) {
    val colors = LocalDiaryColors.current
    val started = remember { TimeSource.Monotonic.markNow() }
    val cards = remember { mutableStateMapOf<Int, GameCard>() }
    val wake = remember { Channel<Unit>(Channel.CONFLATED) }
    var nextId by remember { mutableIntStateOf(0) }
    var score by remember { mutableIntStateOf(0) }
    var streak by remember { mutableIntStateOf(0) }
    var misses by remember { mutableIntStateOf(0) }
    val catchCallback by rememberUpdatedState(onCatch)

    fun recordErrors(count: Int) {
        misses += count
        if (misses >= 3) {
            score = 0
            streak = 0
            misses = 0
            cards.clear()
        }
    }
    fun replaceExpired(now: Long) {
        val expired = cards.filterValues { it.expires <= now }
        expired.keys.forEach(cards::remove)
        val missed = expired.count { !it.value.caught }
        if (missed > 0) {
            streak = 0
            recordErrors(missed)
        }
        val free = (0..5).filterNot(cards::containsKey).shuffled()
        for (slot in free.take(3 - cards.size)) {
            val lifetime = (Random.nextLong(3_200, 5_001) * 0.5.pow(score / 50)).toLong().coerceAtLeast(1)
            cards[slot] = GameCard(nextId++, now + lifetime)
        }
    }
    fun catch(slot: Int, id: Int) {
        val now = started.elapsedNow().inWholeMilliseconds
        replaceExpired(now)
        val card = cards[slot]?.takeIf { it.id == id && !it.caught }
        if (card != null) {
            score++
            streak++
            cards[slot] = card.copy(expires = now + 180, caught = true)
            if (score % 50 == 0) cards.toMap().forEach { (key, value) ->
                if (!value.caught) cards[key] = value.copy(expires = now + (value.expires - now) / 2)
            }
            catchCallback(streak)
        }
        wake.trySend(Unit)
    }
    LaunchedEffect(Unit) {
        while (true) {
            val now = started.elapsedNow().inWholeMilliseconds
            replaceExpired(now)
            withTimeoutOrNull(cards.values.minOf { it.expires } - now) { wake.receive() }
        }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Поймай галочку", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Text("Пропуск обнуляет серию. За пропуск карточки или нажатие мимо начисляется ошибка. " +
            "После трёх ошибок игра начинается заново. Каждые 50 пойманных карточек сокращают время на нажатие вдвое.",
            color = colors.muted, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
        Text(buildAnnotatedString {
            append("Подряд: $streak · ")
            withStyle(SpanStyle(color = if (colors.dark) androidx.compose.ui.graphics.Color(0xffffab66)
                else androidx.compose.ui.graphics.Color(0xffad4500))) { append("Ошибок: $misses") }
        }, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        val shape = RoundedCornerShape(12.dp)
        Column(Modifier.fillMaxWidth().clip(shape).background(colors.background).border(1.dp, colors.softBorder, shape)
            .clickable {
                recordErrors(1)
                replaceExpired(started.elapsedNow().inWholeMilliseconds)
                wake.trySend(Unit)
            }.padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (row in 0..2) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (column in 0..1) {
                    val slot = row * 2 + column
                    val card = cards[slot]
                    Box(Modifier.weight(1f).height(54.dp)) {
                        if (card != null) key(card.id) {
                            val fade by animateFloatAsState(if (card.caught) .25f else 1f, tween(180))
                            val scale by animateFloatAsState(if (card.caught) .9f else 1f, tween(180))
                            Row(Modifier.fillMaxSize().graphicsLayer { alpha = fade; scaleX = scale; scaleY = scale }
                                .clip(shape).background(colors.surface).border(1.dp, colors.softBorder, shape)
                                .clickable(role = Role.Checkbox) { catch(slot, card.id) }
                                .semantics { contentDescription = "Поймать галочку" }.padding(10.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                val checkShape = RoundedCornerShape(3.dp)
                                Box(Modifier.size(19.dp).background(if (card.caught) colors.accent else colors.surface, checkShape)
                                    .border(2.dp, colors.accent, checkShape), contentAlignment = Alignment.Center) {
                                    if (card.caught) MaterialGlyph(DiarySymbol.CHECK, 16.dp, colors.background)
                                }
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Spacer(Modifier.fillMaxWidth().height(4.dp).background(colors.muted, RoundedCornerShape(2.dp)))
                                    Spacer(Modifier.width(24.dp).height(4.dp).background(colors.softBorder, RoundedCornerShape(2.dp)))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
