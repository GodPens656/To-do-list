package ru.diary.compose

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import diary.app.generated.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import org.jetbrains.compose.resources.Font
import org.jetbrains.compose.resources.decodeToImageBitmap
import org.jetbrains.compose.resources.painterResource
import kotlin.io.encoding.Base64

internal data class DiaryColors(
    val dark: Boolean, val background: Color, val surface: Color, val text: Color,
    val button: Color, val border: Color, val accent: Color, val warning: Color, val glass: String,
    val mobile: Boolean = false,
    val success: Color = Color(0xff9bc5a5),
    val danger: Color = Color(0xfff28b82),
    val progressTrack: Color = Color(0xff424242),
    val warningSurface: Color = Color(0xff3a3424),
    val warningBorder: Color = Color(0xff7a6936),
    val primary: Color = accent,
    val categoryIcon: Color = text,
    val categoryBackground: Color = button,
    val loading: Color = surface,
    val dialog: Color = surface,
    val inputSurface: Color = button,
    val sync: Color = accent,
) {
    val muted get() = text.copy(alpha = .72f)
    val softBorder get() = border.copy(alpha = .56f)
    val onPrimary get() = contrastInk(primary)
    val onAccent get() = contrastInk(accent)
    val inputFocusOutline: Color
        get() {
            val fill = inputSurface.compositeOver(background)
            val fillLuminance = fill.luminance() + .05f
            val outlineLuminance = accent.compositeOver(fill).luminance() + .05f
            val contrast = maxOf(fillLuminance, outlineLuminance) / minOf(fillLuminance, outlineLuminance)
            return if (contrast >= 3f) accent else contrastInk(fill)
        }
}

internal fun contrastInk(fill: Color): Color {
    val darkInk = Color(0xff171717)
    val luminance = fill.luminance()
    val darkContrast = (luminance + .05f) / (darkInk.luminance() + .05f)
    return when {
        darkContrast >= 4.5f -> darkInk
        1.05f / (luminance + .05f) >= 4.5f -> Color.White
        else -> Color.Black
    }
}

internal val LocalDiaryColors = staticCompositionLocalOf {
    DiaryColors(true, Color(0xff212121), Color(0xff2f2f2f), Color(0xffececec), Color(0xff3a3a3a),
        Color(0xff4a4a4a), Color(0xffa6a6a6), Color(0xfff5c451), "none")
}
internal val LocalIconPack = staticCompositionLocalOf { "minimalistic" }
internal val LocalCustomIcons = staticCompositionLocalOf<Map<String, String>> { emptyMap() }
internal val LocalDiaryMotion = staticCompositionLocalOf { true }

internal fun parseColor(value: String, fallback: Color): Color {
    val hex = value.removePrefix("#")
    val numeric = hex.toLongOrNull(16) ?: return fallback
    return when (hex.length) {
        6 -> Color((0xff000000L or numeric).toInt())
        8 -> Color(numeric.toInt())
        else -> fallback
    }
}

@Composable
internal fun diaryFontFamily(name: String): FontFamily = when (name) {
    "Monocraft" -> FontFamily(Font(Res.font.Monocraft))
    "PT Sans" -> FontFamily(Font(Res.font.PTSans_Regular))
    "PT Serif" -> FontFamily(Font(Res.font.PTSerif_Regular))
    "Ubuntu" -> FontFamily(Font(Res.font.Ubuntu_Regular))
    "MonoSpace" -> FontFamily(Font(Res.font.RobotoMono_Regular))
    else -> FontFamily.Default
}

@Composable
internal fun DiaryTheme(state: DiaryState, mobile: Boolean, content: @Composable () -> Unit) {
    val settings = state.settings
    val systemDark = isSystemInDarkTheme()
    val dark = when (settings.value("theme_mode")) {
        "light" -> false
        "dark" -> true
        else -> systemDark
    }
    val fallback = LocalDiaryColors.current
    val palette = state.appearance.obj(if (dark) "dark" else "light")
    val accent = state.appearance.value("accent")
    val minimal = settings.value("theme_style", "chatgpt") == "chatgpt"
    val effect = settings.value("theme_effect", "liquid_glass_half").let {
        if (mobile && it == "liquid_glass") "liquid_glass_half" else it
    }
    val background = parseColor(palette.value("BgColor"), if (dark) fallback.background else Color.White)
    val text = parseColor(palette.value("TxtColor"), if (dark) fallback.text else Color(0xff0d0d0d))
    val inputSurface = parseColor(palette.value("BtnColor"), if (dark) fallback.button else Color(0xfff3f4f7))
    val progress = parseColor(accent, parseColor(palette.value("ProgressColor"), if (dark) fallback.accent else Color(0xff666666)))
    val primary = if (minimal && accent.isEmpty()) lerp(text, background, .08f) else progress
    val colors = DiaryColors(
        dark,
        background,
        parseColor(palette.value("ContBgColor"), if (dark) fallback.surface else Color(0xfff9fafc)),
        text,
        if (accent.isEmpty()) inputSurface else lerp(inputSurface, progress, .09f),
        parseColor(palette.value("BorderColor"), if (dark) fallback.border else Color(0xffd9d9e3)),
        progress,
        parseColor(palette.value("WarnTextColor"), if (dark) fallback.warning else Color(0xff8a6116)),
        effect,
        mobile = mobile,
        success = if (minimal) if (dark) Color(0xff9bc5a5) else Color(0xff28734a) else Color(0xff2e9e5b),
        danger = if (dark) Color(0xfff28b82) else if (minimal) Color(0xffb42318) else Color(0xffd64545),
        progressTrack = parseColor(palette.value("ProgressBgColor"), if (dark) Color(0xff424242) else Color(0xffe5e5e5)),
        warningSurface = parseColor(palette.value("WarnBgColor"), if (dark) Color(0xff3a3424) else Color(0xfffff7df)),
        warningBorder = parseColor(palette.value("WarnBorderColor"), if (dark) Color(0xff7a6936) else Color(0xffe5c66b)),
        primary = primary,
        categoryIcon = lerp(primary, text, .36f),
        categoryBackground = lerp(background, primary, if (dark) .13f else .08f),
        loading = parseColor(palette.value("LoadColor"), if (dark) fallback.loading else Color(0xfff7f7f8)),
        dialog = parseColor(palette.value("DialogOverlayColor"), if (dark) fallback.dialog else Color(0xfff7f7f8)),
        inputSurface = inputSurface,
        sync = if (accent.isNotEmpty()) progress else if (dark) Color(0xff95b5ff) else Color(0xff3769d7),
    )
    val scheme = if (dark) darkColorScheme(primary = colors.accent, onPrimary = colors.onAccent,
        surface = colors.surface, onSurface = colors.text, background = colors.background, onBackground = colors.text,
        surfaceVariant = colors.button, onSurfaceVariant = colors.text, outline = colors.border,
        secondaryContainer = colors.button, onSecondaryContainer = colors.text)
    else lightColorScheme(primary = colors.accent, onPrimary = colors.onAccent,
        surface = colors.surface, onSurface = colors.text, background = colors.background, onBackground = colors.text,
        surfaceVariant = colors.button, onSurfaceVariant = colors.text, outline = colors.border,
        secondaryContainer = colors.button, onSecondaryContainer = colors.text)
    val family = diaryFontFamily(settings.value("font_family"))
    val scale = when (settings.value("font_size")) { "small" -> .85f; "large" -> 1.2f; else -> 1f }
    val base = Typography()
    fun androidx.compose.ui.text.TextStyle.adjust(tracking: Float = 0f) = copy(
        letterSpacing = (tracking * scale).sp,
        fontFamily = family, fontSize = (fontSize.value * scale).sp, lineHeight = (lineHeight.value * scale).sp,
    )
    val typography = base.copy(bodyLarge = base.bodyLarge.adjust(), bodyMedium = base.bodyMedium.adjust(),
        bodySmall = base.bodySmall.adjust(), labelLarge = base.labelLarge.adjust(),
        labelMedium = base.labelMedium.adjust(), labelSmall = base.labelSmall.adjust(), titleLarge = base.titleLarge.adjust(-.3f),
        titleSmall = base.titleSmall.adjust(), titleMedium = base.titleMedium.adjust(-.15f),
        headlineSmall = base.headlineSmall.adjust(-.5f), headlineMedium = base.headlineMedium.adjust(-.65f),
        headlineLarge = base.headlineLarge.adjust(), displaySmall = base.displaySmall.adjust(),
        displayMedium = base.displayMedium.adjust(), displayLarge = base.displayLarge.adjust())
    val motion = settings.flag("dialog_animations", true)
    CompositionLocalProvider(LocalDiaryColors provides colors,
        LocalDiaryMotion provides motion,
        LocalTaskCompletions provides rememberTaskCompletions(state.tasks, motion),
        LocalIconPack provides settings.value("icon_pack", "minimalistic")) {
        MaterialTheme(scheme, typography = typography) {
            CompositionLocalProvider(LocalContentColor provides colors.text, content = content)
        }
    }
}

@Composable
internal fun Modifier.diaryPanel(radius: Int = 14, toolbar: Boolean = false, taskCard: Boolean = false): Modifier {
    val palette = LocalDiaryColors.current
    val shape = RoundedCornerShape(radius.dp)
    if (palette.glass == "none") {
        val panel = this.clip(shape).background(palette.surface)
        return panel.border(1.dp, palette.softBorder, shape)
    }
    val dark = palette.dark
    val half = palette.glass == "liquid_glass_half"
    if (palette.mobile && toolbar && half) return mobileGlassToolbar(palette, radius)
    val brush = when {
        taskCard && !dark && half -> Brush.linearGradient(
            0f to Color.White.copy(alpha = .9f), .42f to palette.surface.copy(alpha = .78f),
            1f to lerp(palette.surface, palette.accent, .1f).copy(alpha = .86f),
        )
        palette.mobile -> Brush.linearGradient(listOf(Color.White.copy(alpha = if (dark) .14f else .48f),
            palette.surface.copy(alpha = .38f)))
        else -> Brush.linearGradient(
            0f to Color.White.copy(alpha = if (dark) .18f else .68f), .18f to palette.surface.copy(alpha = .25f),
            .72f to palette.accent.copy(alpha = .10f), 1f to palette.surface.copy(alpha = if (dark) .14f else .45f),
        )
    }
    val edge = if (half) palette.softBorder else Color.White.copy(alpha = if (dark) .30f else .85f)
    return this.clip(shape).background(brush).border(1.dp, edge, shape)
}

internal const val mobileGlassToolbarRadius = 32

private fun Modifier.mobileGlassToolbar(palette: DiaryColors, radius: Int): Modifier {
    val shape = RoundedCornerShape(radius.dp)
    val dark = palette.dark
    val tint = lerp(palette.accent, if (dark) Color(0xff9fbbdf) else Color(0xff93adc9), .65f)
    // Android's elevation shadow can show through the translucent toolbar as a rectangular band.
    return clip(shape).drawWithCache {
        val crossAxis = if (size.width >= size.height) Offset(0f, size.height) else Offset(size.width, 0f)
        val glass = Brush.linearGradient(
            0f to lerp(palette.surface, tint, .26f).copy(alpha = if (dark) .65f else .68f),
            .46f to lerp(palette.surface, tint, .12f).copy(alpha = if (dark) .56f else .46f),
            1f to lerp(palette.surface, tint, .32f).copy(alpha = if (dark) .72f else .68f),
            start = Offset.Zero, end = crossAxis,
        )
        val sheen = Brush.radialGradient(
            listOf(Color.White.copy(alpha = if (dark) .31f else .54f), Color.Transparent),
            center = Offset(size.width * .25f, -size.height * .4f), radius = size.maxDimension * .65f,
        )
        val edge = Brush.linearGradient(
            0f to Color.White.copy(alpha = if (dark) .75f else .96f),
            .47f to tint.copy(alpha = if (dark) .38f else .52f),
            1f to Color.White.copy(alpha = if (dark) .51f else .87f),
            start = Offset.Zero, end = crossAxis,
        )
        val corner = radius.dp.toPx().coerceAtMost(size.minDimension / 2f)
        val outerStroke = Stroke(1.25.dp.toPx())
        val outerInset = outerStroke.width / 2f
        val innerInset = 2.dp.toPx()
        onDrawBehind {
            drawRect(glass)
            drawRect(sheen)
            if (innerInset < corner) {
                drawRoundRect(edge, Offset(outerInset, outerInset),
                    Size(size.width - 2f * outerInset, size.height - 2f * outerInset),
                    CornerRadius(corner - outerInset), style = outerStroke)
                drawRoundRect(tint.copy(alpha = if (dark) .26f else .33f), Offset(innerInset, innerInset),
                    Size(size.width - 2f * innerInset, size.height - 2f * innerInset),
                    CornerRadius(corner - innerInset), style = Stroke(.5.dp.toPx()))
            }
        }
    }
}

@Composable
internal fun DiaryBackdrop(settings: JsonObject, previewIntensity: Int? = null, content: @Composable () -> Unit) {
    val palette = LocalDiaryColors.current
    val mode = settings.value("animated_wallpaper", "waves")
    val strength = (previewIntensity ?: settings.value("wallpaper_intensity", "60").toIntOrNull() ?: 60).coerceIn(10, 100) / 100f
    val background = if (palette.glass != "liquid_glass") Brush.linearGradient(listOf(palette.background, palette.background))
    else Brush.linearGradient(0f to palette.background, .38f to lerp(palette.background, palette.accent, .20f),
        .72f to lerp(palette.background, palette.surface, .65f), 1f to lerp(palette.background, palette.accent, .09f))
    Box(Modifier.fillMaxSize().background(background)) {
        if (mode != "none") DiaryWallpaper(mode, strength, palette.accent, palette.dark)
        val festive = rememberNewYear(settings.value("new_year", "auto"))
        if (festive) WinterScenery(palette.dark)
        CompositionLocalProvider(LocalNewYear provides festive, content = content)
    }
}

@Composable
internal fun DiaryGlyph(name: String, fallback: DiarySymbol, size: androidx.compose.ui.unit.Dp = 22.dp,
                       tint: Color = LocalDiaryColors.current.text) {
    val current = LocalIconPack.current
    val dark = LocalDiaryColors.current.dark
    val mode = if (dark) "dark" else "light"
    val vector = when (name) {
        "plusS" -> Res.drawable.action_add
        "settings" -> Res.drawable.action_settings
        "auth" -> Res.drawable.action_account
        "update" -> Res.drawable.action_refresh
        else -> null
    }
    if (vector != null && (current == "minimalistic" || current == "minimalistic-blue")) {
        val ink = if (name == "plusS") tint else if (current == "minimalistic-blue") {
            if (dark) Color(0xff60a5fa) else Color(0xff2563eb)
        } else {
            if (dark) Color(0xfff8fafc) else Color(0xff1f2937)
        }
        Image(painterResource(vector), null, Modifier.size(size), colorFilter = ColorFilter.tint(ink))
        return
    }

    val custom = if (current == "custom") LocalCustomIcons.current else emptyMap()
    val icon = IconKey(current, mode, name)
    val encoded = custom["$mode/$name"] ?: custom[name]
    val image by key(icon, encoded) {
        produceState<ImageBitmap?>(null) {
            if (current != "flet") value = loadIcon(icon, encoded)
        }
    }
    val bitmap = image
    if (bitmap == null) {
        MaterialGlyph(fallback, size, tint)
    } else {
        val painter = remember(bitmap) { BitmapPainter(bitmap, filterQuality = FilterQuality.Medium) }
        Image(painter, null, Modifier.size(size))
    }
}

private data class IconKey(val pack: String, val theme: String, val name: String)
private data class CachedIcon(val encoded: String?, val bitmap: ImageBitmap?)
private val iconCache = LinkedHashMap<IconKey, CachedIcon>()
private val iconCacheLock = Mutex()

private suspend fun loadIcon(key: IconKey, encoded: String?): ImageBitmap? = withContext(Dispatchers.Default) {
    iconCacheLock.withLock {
        val cached = iconCache.remove(key)
        val entry = if (cached != null && cached.encoded == encoded) cached else {
            val bitmap = try {
                val pack = if (key.pack == "custom") "minimalistic" else key.pack
                val data = encoded?.let(Base64::decode) ?: Res.readBytes("files/$pack/${key.theme}/${key.name}.png")
                data.decodeToImageBitmap()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            CachedIcon(encoded, bitmap)
        }
        iconCache[key] = entry
        if (iconCache.size > 128) iconCache.remove(iconCache.keys.first())
        entry.bitmap
    }
}
