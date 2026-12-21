package ru.diary.compose

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import diary.app.generated.resources.Res
import diary.app.generated.resources.diary_material
import org.jetbrains.compose.resources.Font

internal enum class DiarySymbol(private val code: Int) {
    PERSON(0xF0071), DELETE(0xF697), INFO_OUTLINE(0xF815), LOGOUT(0xF88B),
    ARROW_BACK(0xF572), ADD(0xF537), EDIT(0xF6FB), TODAY(0xF023F), SETTINGS(0xF0164),
    REFRESH(0xF00E9), UNDO(0xF0261), MORE_VERT(0xF8DC), TUNE(0xF0258), CHECKLIST(0xF637),
    NOTES(0xF0023), SEARCH(0xF013D), CLOSE(0xF647), FILTER_ALT(0xF755), CHECK_CIRCLE(0xF635),
    RADIO_BUTTON_UNCHECKED(0xF00D8), FOLDER(0xF77E), FOLDER_OPEN(0xF77D), CHEVRON_LEFT(0xF63A),
    CHEVRON_RIGHT(0xF63B), EXPAND_MORE(0xF720), KEYBOARD_ARROW_UP(0xF82E), AUTO_AWESOME(0xF596),
    PALETTE(0xF0041), LOCK(0xF889), NOTIFICATIONS(0xF002A), STICKY_NOTE_2(0xF01DA),
    CALENDAR_MONTH(0xF06C8), EMOJI_EVENTS(0xF707), SPORTS_ESPORTS(0xF01BC), ATTACH_FILE(0xF58E),
    FLAG_OUTLINED(0xF07B), SCHEDULE(0xF012B), DOWNLOAD(0xF6DF), OPEN_IN_NEW(0xF0034),
    CONTENT_COPY(0xF66C), REPEAT(0xF00F7), VISIBILITY(0xF0293), VISIBILITY_OFF(0xF0292),
    ACCOUNT_CIRCLE(0xF522), LINK(0xF85A), PLAY_ARROW(0xF00A0), PAUSE(0xF0056), CHECK(0xF636),
    IMAGE(0xF80D), DELETE_OUTLINE(0xF696), WARNING_AMBER(0xF02A0), FORMAT_LIST_BULLETED(0xF792),
    VIEW_WEEK(0xF028F), CALENDAR_TODAY(0xF5FE), ADD_CIRCLE_OUTLINE(0xF52C), FONT_DOWNLOAD(0xF783),
    WALLPAPER(0xF029F), DASHBOARD_CUSTOMIZE(0xF68D), BATTERY_SAVER(0xF5B0), BACKUP(0xF5A3),
    RESTART_ALT(0xF0106), VOLUME_UP(0xF029A), FIRE(0xF86B), LOCK_OUTLINE(0xF888), STARS(0xF01D5), TASK_ALT(0xF021A),
    ZOOM_IN(0xF02CE), ZOOM_OUT(0xF02D0), ROTATE_LEFT(0xF0114), ROTATE_RIGHT(0xF0115);

    val glyph: String
        get() {
            if (code <= 0xffff) return code.toChar().toString()
            val supplementary = code - 0x10000
            return "${(0xd800 + (supplementary shr 10)).toChar()}${(0xdc00 + (supplementary and 0x3ff)).toChar()}"
        }
}

@Composable
internal fun MaterialGlyph(symbol: DiarySymbol, size: Dp = 24.dp, tint: Color = LocalDiaryColors.current.text) {
    val family = FontFamily(Font(Res.font.diary_material))
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Text(symbol.glyph, style = TextStyle(
            fontFamily = family, fontSize = size.value.sp, lineHeight = size.value.sp,
            letterSpacing = 0.sp,
        ), color = tint, maxLines = 1, softWrap = false, modifier = Modifier.clearAndSetSemantics {})
    }
}

internal val DiaryDialogShape = RoundedCornerShape(22.dp)
internal val DiaryMenuShape = RoundedCornerShape(16.dp)
internal val DiaryMenuItemModifier = Modifier.padding(horizontal = 4.dp).clip(RoundedCornerShape(12.dp))

@Composable
internal fun DiaryDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
) {
    val colors = LocalDiaryColors.current
    AlertDialog(
        onDismissRequest = onDismissRequest,
        modifier = Modifier.border(1.dp, colors.softBorder, DiaryDialogShape),
        title = title,
        text = text,
        confirmButton = confirmButton,
        dismissButton = dismissButton,
        shape = DiaryDialogShape,
        containerColor = colors.dialog,
        titleContentColor = colors.text,
        textContentColor = colors.text,
    )
}

@Composable
internal fun LoadingRing(
    modifier: Modifier = Modifier,
    size: Dp = 22.dp,
    strokeWidth: Dp = 2.5.dp,
    color: Color = LocalDiaryColors.current.text,
) {
    CircularProgressIndicator(
        modifier = modifier.size(size),
        color = color,
        strokeWidth = strokeWidth,
        trackColor = LocalDiaryColors.current.text.copy(alpha = .32f),
        gapSize = 0.dp,
    )
}

@Composable
internal fun DiaryOperationIndicator(
    uploading: Boolean,
    modifier: Modifier = Modifier,
    color: Color = LocalDiaryColors.current.primary,
    uploadHeight: Dp? = null,
    uploadSucceeded: Boolean = false,
) {
    val labelled = modifier.semantics {
        contentDescription = when {
            uploading -> "Синхронизация с Dropbox"
            uploadSucceeded -> "Синхронизация с Dropbox завершена"
            else -> "Загрузка"
        }
    }
    when {
        uploading -> CloudUploadIndicator(labelled, color, uploadHeight)
        uploadSucceeded -> UploadSuccessIndicator(labelled, uploadHeight)
        else -> LoadingRing(labelled, color = color)
    }
}

internal const val UploadSuccessDurationMs = 1_200

@Composable
private fun UploadSuccessIndicator(modifier: Modifier, height: Dp?) {
    val motion = LocalDiaryMotion.current
    val success = LocalDiaryColors.current.success
    val elapsed = remember(motion) { Animatable(if (motion) 0f else 800f) }
    LaunchedEffect(elapsed) {
        if (motion) elapsed.animateTo(UploadSuccessDurationMs.toFloat(), tween(UploadSuccessDurationMs, easing = LinearEasing))
    }
    Spacer(modifier.then(cloudIndicatorSize(height)).drawWithCache {
        val radius = size.minDimension * .4f
        val check = Path().apply {
            moveTo(-.52f * radius, -.01f * radius)
            lineTo(-.15f * radius, .36f * radius)
            lineTo(.55f * radius, -.37f * radius)
        }
        val measure = PathMeasure().apply { setPath(check, false) }
        val segment = Path()
        val stroke = Stroke(radius * .2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val ring = Stroke(radius * .07f)
        onDrawBehind {
            val ms = elapsed.value
            fun phase(start: Int, duration: Int) =
                FastOutSlowInEasing.transform(((ms - start) / duration).coerceIn(0f, 1f))
            val enter = phase(0, 240)
            val exit = phase(UploadSuccessDurationMs - 180, 180)
            val opacity = enter * (1f - exit)
            val scale = .65f + .42f * enter - .07f * phase(240, 200) - .1f * exit
            val pulse = phase(200, 520)
            if (pulse < 1f) {
                drawCircle(success, radius * (.86f + .34f * pulse), alpha = .32f * opacity * (1f - pulse), style = ring)
            }
            withTransform({
                translate(center.x, center.y)
                scale(scale, scale, pivot = Offset.Zero)
            }) {
                drawCircle(success, radius, Offset.Zero, alpha = .16f * opacity)
                val drawn = phase(105, 380)
                if (drawn > 0f) {
                    segment.reset()
                    measure.getSegment(0f, measure.length * drawn, segment)
                    drawPath(segment, success, alpha = opacity, style = stroke)
                }
            }
        }
    })
}

// The cloud outline spans 62.6 by 40.6 units with its stroke.
private fun cloudIndicatorSize(height: Dp?): Modifier =
    if (height == null) Modifier.size(24.dp) else Modifier.size(height * (62.6f / 40.6f), height)

@Composable
private fun CloudUploadIndicator(modifier: Modifier, color: Color, height: Dp?) {
    val colors = LocalDiaryColors.current
    val fill = if (LocalDiaryMotion.current) {
        rememberInfiniteTransition(label = "Синхронизация с Dropbox").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(keyframes {
                durationMillis = 1_750
                0f at 120 using LinearEasing
                1f at 1_450
            }),
            label = "Заполнение стрелки",
        )
    } else null

    Spacer(modifier.then(cloudIndicatorSize(height)).semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate }
        .drawWithCache {
            val cloud = Path().apply {
                moveTo(16f, 50f)
                cubicTo(8f, 50f, 3f, 44f, 3f, 37f)
                cubicTo(3f, 30f, 9f, 24f, 16f, 24f)
                cubicTo(19f, 17f, 25f, 13f, 32f, 13f)
                cubicTo(41f, 13f, 48f, 19f, 50f, 27f)
                cubicTo(57f, 27f, 62f, 32f, 62f, 39f)
                cubicTo(62f, 45f, 57f, 50f, 51f, 50f)
                close()
            }
            val arrow = Path().apply {
                moveTo(32f, 43f)
                lineTo(32f, 28.5f)
                moveTo(24f, 36.5f)
                lineTo(32f, 28.5f)
                lineTo(40f, 36.5f)
            }
            val cloudStroke = Stroke(3.6f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val arrowStroke = Stroke(4.3f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val cloudBounds = cloud.getBounds().inflate(cloudStroke.width / 2f)
            val arrowBounds = arrow.getBounds().inflate(arrowStroke.width / 2f)
            val iconScale = minOf(size.width / cloudBounds.width, size.height / cloudBounds.height)
            val iconOffset = Offset(size.width / 2f, size.height / 2f) - cloudBounds.center * iconScale

            onDrawBehind {
                withTransform({
                    translate(iconOffset.x, iconOffset.y)
                    scale(iconScale, iconScale, pivot = Offset.Zero)
                }) {
                    drawPath(cloud, colors.muted, style = cloudStroke)
                    drawPath(arrow, colors.text.copy(alpha = .38f), style = arrowStroke)
                    val progress = fill?.value ?: 1f
                    if (progress > 0f) {
                        val fillTop = arrowBounds.bottom - progress * arrowBounds.height
                        clipRect(top = fillTop, right = cloudBounds.right, bottom = cloudBounds.bottom) {
                            drawPath(arrow, color, style = arrowStroke)
                        }
                    }
                }
            }
        })
}

@Composable
internal fun SymbolButton(
    symbol: DiarySymbol,
    description: String,
    modifier: Modifier = Modifier,
    asset: String? = null,
    size: Dp = 40.dp,
    iconSize: Dp = 22.dp,
    radius: Dp = 13.dp,
    fill: Color = LocalDiaryColors.current.button,
    tint: Color = LocalDiaryColors.current.text,
    enabled: Boolean = true,
    click: () -> Unit,
) {
    val shape = if (radius >= size / 2) CircleShape else RoundedCornerShape(radius)
    Box(modifier.size(size).alpha(if (enabled) 1f else .38f)
        .clip(shape).background(fill).clickable(enabled = enabled, role = Role.Button, onClick = click)
        .semantics { contentDescription = description }, contentAlignment = Alignment.Center) {
        if (asset == null) MaterialGlyph(symbol, iconSize, tint)
        else DiaryGlyph(asset, symbol, iconSize, tint)
    }
}

@Composable
internal fun DiaryAction(
    text: String,
    modifier: Modifier = Modifier,
    icon: DiarySymbol? = null,
    primary: Boolean = false,
    enabled: Boolean = true,
    minHeight: Dp = 40.dp,
    contentAlignment: Alignment.Horizontal = Alignment.CenterHorizontally,
    onClick: () -> Unit,
) {
    val colors = LocalDiaryColors.current
    val fill = if (primary) colors.primary else colors.button
    val ink = if (primary) colors.onPrimary else colors.buttonText
    Row(modifier.heightIn(min = minHeight).alpha(if (enabled) 1f else .45f)
        .clip(CircleShape).background(fill).border(1.dp, colors.softBorder, CircleShape)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, contentAlignment),
        verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) MaterialGlyph(icon, 20.dp, ink)
        Text(text, style = MaterialTheme.typography.labelLarge, color = ink)
    }
}

@Composable
internal fun CategoryRow(
    title: String, icon: DiarySymbol, modifier: Modifier = Modifier,
    trailing: DiarySymbol = DiarySymbol.CHEVRON_RIGHT, expanded: Boolean? = null, onClick: () -> Unit,
) {
    val colors = LocalDiaryColors.current
    val shape = RoundedCornerShape(12.dp)
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp).clip(shape).background(colors.button)
        .border(1.dp, colors.softBorder, shape).clickable(role = Role.Button, onClick = onClick)
        .semantics { if (expanded != null) stateDescription = if (expanded) "Развёрнуто" else "Свёрнуто" }
        .padding(start = 4.dp, end = 14.dp, top = 4.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        val badge = RoundedCornerShape(12.dp)
        Box(Modifier.size(40.dp).clip(badge).background(colors.categoryBackground)
            .then(if (colors.glass != "none") Modifier.border(1.dp, colors.categoryIcon.copy(alpha = .35f), badge) else Modifier),
            contentAlignment = Alignment.Center) {
            MaterialGlyph(icon, 24.dp, colors.categoryIcon)
        }
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
        if (expanded == null) {
            MaterialGlyph(trailing, 20.dp, colors.muted)
        } else {
            val rotation by animateFloatAsState(if (expanded) 180f else 0f,
                if (LocalDiaryMotion.current) tween(160) else snap(), label = "Стрелка раздела")
            Box(Modifier.graphicsLayer { rotationZ = rotation }) {
                MaterialGlyph(DiarySymbol.EXPAND_MORE, 20.dp, colors.muted)
            }
        }
    }
}

@Composable
internal fun CategoryExpansion(
    title: String, icon: DiarySymbol, modifier: Modifier = Modifier, initiallyExpanded: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(initiallyExpanded) }
    ControlledCategory(title, icon, expanded, { expanded = it }, modifier, content)
}

@Composable
internal fun ControlledCategory(
    title: String, icon: DiarySymbol, expanded: Boolean, change: (Boolean) -> Unit, modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalDiaryColors.current
    val shape = RoundedCornerShape(12.dp)
    val motion = LocalDiaryMotion.current
    Column(modifier.clip(shape).background(colors.surface).border(1.dp, colors.softBorder, shape)) {
        CategoryRow(title, icon, expanded = expanded) { change(!expanded) }
        AnimatedVisibility(expanded,
            enter = if (motion) expandVertically(tween(190), expandFrom = Alignment.Top) else EnterTransition.None,
            exit = if (motion) shrinkVertically(tween(140), shrinkTowards = Alignment.Top) else ExitTransition.None) {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
        }
    }
}

@Composable
internal fun DiaryScreen(
    title: String,
    back: () -> Unit,
    mobile: Boolean,
    modifier: Modifier = Modifier,
    width: Dp = 550.dp,
    trailing: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(modifier.fillMaxSize().padding(horizontal = if (mobile) 20.dp else 10.dp), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = width).fillMaxWidth().fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            PageTitle(title, back, trailing)
            content()
        }
    }
}
