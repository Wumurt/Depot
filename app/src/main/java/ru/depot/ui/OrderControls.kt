package ru.depot.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import ru.depot.core.OrderControl
import ru.depot.core.reorderOffset
import ru.depot.core.orderScrollStep

internal class OrderDrag {
    val centers = mutableMapOf<Int, Float>()
    var index by mutableIntStateOf(-1)
        private set
    var distance by mutableFloatStateOf(0f)
        private set
    private var origin = 0f
    private var scrolled by mutableFloatStateOf(0f)
    var viewport: ClosedFloatingPointRange<Float>? = null
    val translation get() = distance + scrolled

    fun scrollStep(edge: Float, limit: Float): Float =
        viewport?.let { orderScrollStep(origin + distance, it.start, it.endInclusive, edge, limit) } ?: 0f

    fun preserveTranslation(delta: Float) { scrolled += delta }

    fun start(row: Int) {
        origin = centers[row] ?: return
        index = row
        distance = 0f
        scrolled = 0f
    }

    fun move(row: Int, delta: Float) {
        if (index == row) distance += delta
    }

    fun finish(row: Int): Int {
        if (index != row) return 0
        val offset = reorderOffset(row, origin, distance, centers)
        cancel(row)
        return offset
    }

    fun cancel(row: Int) {
        if (index != row) return
        index = -1
        distance = 0f
    }
}

@Composable
internal fun Modifier.orderRow(drag: OrderDrag, index: Int, control: OrderControl): Modifier {
    if (control != OrderControl.DRAG) return this
    DisposableEffect(drag, index) {
        onDispose {
            drag.centers.remove(index)
            drag.cancel(index)
        }
    }
    return onGloballyPositioned { drag.centers[index] = it.positionInRoot().y + it.size.height / 2f }
        .zIndex(if (drag.index == index) 1f else 0f)
        .graphicsLayer { translationY = if (drag.index == index) drag.translation else 0f }
}

internal fun Modifier.orderViewport(drag: OrderDrag): Modifier = onGloballyPositioned {
    val top = it.positionInRoot().y
    drag.viewport = top..top + it.size.height
}

@Composable
internal fun ScrollWhileReordering(drag: OrderDrag, scroll: ScrollState) {
    val edge = with(LocalDensity.current) { 40.dp.toPx() }
    val step = with(LocalDensity.current) { 12.dp.toPx() }
    LaunchedEffect(drag, drag.index, scroll, edge, step) {
        while (drag.index >= 0) {
            withFrameNanos { }
            val delta = drag.scrollStep(edge, step)
            if (delta != 0f) drag.preserveTranslation(scroll.dispatchRawDelta(delta))
        }
    }
}

@Composable
internal fun OrderControls(
    title: String,
    index: Int,
    lastIndex: Int,
    working: Boolean,
    control: OrderControl,
    drag: OrderDrag,
    move: (Int) -> Unit,
) {
    if (control == OrderControl.BUTTONS) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            IconPress(IconId.UP, "Поднять $title", index > 0 && !working) { move(-1) }
            IconPress(IconId.DOWN, "Опустить $title", index < lastIndex && !working) { move(1) }
        }
    } else {
        val enabled = lastIndex > 0 && !working
        val currentMove by rememberUpdatedState(move)
        val shape = RoundedCornerShape(16.dp)
        Box(
            Modifier.size(48.dp).clip(shape).background(Surface).border(1.dp, Line, shape)
                .semantics {
                    contentDescription = "Перетащить $title"
                    customActions = if (!enabled) emptyList() else buildList {
                        if (index > 0) add(CustomAccessibilityAction("Поднять $title") { currentMove(-1); true })
                        if (index < lastIndex) add(CustomAccessibilityAction("Опустить $title") { currentMove(1); true })
                    }
                }.pointerInput(drag, index, enabled) {
                    if (enabled) detectDragGestures(
                        onDragStart = { drag.start(index) },
                        onDragCancel = { drag.cancel(index) },
                        onDragEnd = { drag.finish(index).takeIf { it != 0 }?.let(currentMove) },
                    ) { change, delta ->
                        change.consume()
                        drag.move(index, delta.y)
                    }
                },
            contentAlignment = Alignment.Center,
        ) { Mark(IconId.GRIP, if (enabled) Ink else Muted, 21) }
    }
}
