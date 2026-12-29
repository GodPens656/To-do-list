package ru.diary.compose

import androidx.compose.animation.core.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize

internal class ActionLens(count: Int) {
    private val slots = arrayOfNulls<Rect>(count)
    private var panel: LayoutCoordinates? = null
    var target by mutableStateOf<Rect?>(null)
        private set
    var visible by mutableStateOf(false)
        private set

    fun slot(index: Int) = Modifier.onPlaced {
        val origin = panel?.localPositionOf(it, Offset.Zero) ?: return@onPlaced
        slots[index] = Rect(origin, it.size.toSize())
    }

    // Observe before the buttons consume presses. Clicks and scrolling stay with Compose.
    fun track(vertical: Boolean) = Modifier.onPlaced { panel = it }.pointerInput(this, vertical) {
        try {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val pointer = event.changes.first()
                    val p = pointer.position
                    // Bridge the 4 dp gaps so the highlight stays continuous between buttons.
                    val gap = 2.dp.toPx()
                    val over = slots.firstOrNull { it?.inflate(gap)?.contains(p) == true }
                    visible = event.type != PointerEventType.Exit && over != null &&
                        (pointer.pressed || pointer.type == PointerType.Mouse)
                    if (visible && over != null) {
                        val shift = if (!pointer.pressed) Offset.Zero
                            else if (vertical) Offset(0f, (p.y - over.center.y) * .55f)
                            else Offset((p.x - over.center.x) * .55f, 0f)
                        target = over.translate(shift)
                    }
                }
            }
        } finally {
            visible = false
        }
    }
}

@Composable
internal fun Modifier.actionLens(lens: ActionLens?, vertical: Boolean): Modifier {
    if (lens == null) return this
    val motion = LocalDiaryMotion.current
    val target = lens.target
    val tracked = then(lens.track(vertical))
    if (target == null) return tracked
    val bounds = animateRectAsState(target, if (motion) spring(dampingRatio = .82f, stiffness = 650f) else snap())
    val opacity = remember { Animatable(1f) }
    LaunchedEffect(lens.visible, motion) {
        if (lens.visible || !motion) opacity.snapTo(if (lens.visible) 1f else 0f)
        else opacity.animateTo(0f, tween(240))
    }
    return tracked.glassLens(bounds, opacity.asState())
}

@Composable
internal fun Modifier.glassLens(bounds: State<Rect>?, opacity: State<Float>? = null): Modifier {
    val colors = LocalDiaryColors.current
    if (bounds == null || colors.glass == "none") return this
    val layer = rememberGraphicsLayer()
    val strength = if (colors.glass == "liquid_glass_half") .65f else 1f
    return drawWithContent {
        val alpha = opacity?.value ?: 1f
        if (alpha <= 0f) {
            drawContent()
            return@drawWithContent
        }
        val rect = bounds.value
        val radius = CornerRadius(rect.minDimension / 2f)
        val path = Path().apply { addRoundRect(RoundRect(rect, radius)) }
        layer.record { this@drawWithContent.drawContent() }
        clipPath(path, ClipOp.Difference) { drawLayer(layer) }
        clipPath(path) {
            drawRect(colors.accent.copy(alpha = .18f * alpha * strength))
            scale(1f + .115f * strength * alpha, pivot = rect.center) { drawLayer(layer) }
            drawRect(Brush.verticalGradient(
                0f to Color.White.copy(alpha = .32f), .38f to Color.Transparent,
                .8f to Color.Transparent, 1f to colors.accent.copy(alpha = .2f),
                startY = rect.top, endY = rect.bottom), alpha = alpha * strength)
        }
        drawPath(path, Brush.linearGradient(listOf(Color.White, colors.accent.copy(alpha = .28f), Color.White),
            rect.topLeft, rect.bottomRight), alpha = .84f * alpha, style = Stroke(1.3.dp.toPx()))
    }
}
