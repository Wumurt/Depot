package ru.depot.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import ru.depot.core.Feed
import ru.depot.core.MonthlyPortfolioPoint
import ru.depot.core.canUseTiingo
import ru.depot.core.changeFrom
import ru.depot.data.DepotData
import ru.depot.data.PortfolioHistory
import java.math.MathContext
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

@Composable
internal fun PortfolioValueChart(data: DepotData, portfolioId: String, model: DepotViewModel) {
    val fx = data.settings.currency
    val today = LocalDate.now()
    var attempt by remember(portfolioId) { mutableIntStateOf(0) }
    var completedAttempt by remember(portfolioId) { mutableIntStateOf(0) }
    var loading by remember(portfolioId, fx) { mutableStateOf(true) }
    var failed by remember(portfolioId, fx) { mutableStateOf(false) }
    var history by remember(portfolioId, fx) { mutableStateOf<PortfolioHistory?>(null) }
    var selectedDate by rememberSaveable(portfolioId, fx) { mutableStateOf<String?>(null) }
    var visibleMonths by rememberSaveable(portfolioId) { mutableIntStateOf(12) }
    LaunchedEffect(data.book, data.market, data.settings.marketKey, data.settings.tiingoKey, fx, today, portfolioId, attempt) {
        val requested = attempt
        loading = true
        failed = false
        try {
            history = model.portfolioHistory(portfolioId, fx, refresh = requested != completedAttempt)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            failed = true
        } finally {
            loading = false
        }
        completedAttempt = requested
    }
    val current = history
    val historyPoints = current?.points.orEmpty()
    val points = historyPoints.takeLast(visibleMonths)
    val valued = points.count { it.value != null }
    Panel(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Copy("Стоимость портфеля", 18, bold = true, modifier = Modifier.weight(1f))
            if (current != null) Tag(current.currency.name)
            if (!loading && (failed || historyPoints.any { it.value == null })) {
                IconPress(IconId.REFRESH, "Обновить историю") { attempt++ }
            }
        }
        if (historyPoints.size > 3) {
            Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (months in listOf(3, 6, 12)) {
                    val active = months == visibleMonths
                    Box(Modifier.weight(1f).heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp))
                        .background(if (active) Tint else Paper)
                        .selectable(selected = active, role = Role.Tab) { visibleMonths = months },
                        contentAlignment = Alignment.Center) {
                        Copy("$months мес.", 13, if (active) Ink else Muted, bold = active)
                    }
                }
            }
        }
        if (valued > 0 && current != null) {
            val known = points.mapNotNull(MonthlyPortfolioPoint::value)
            val selected = points.indexOfFirst { it.date.toString() == selectedDate }.takeIf { it >= 0 }
                ?: points.indexOfLast { it.value != null }
            val period = points[selected]
            KeyValue(period.date.label(), period.value?.let { amount(it, current.currency) } ?: "Нет данных")
            val previous = historyPoints.getOrNull(historyPoints.size - points.size + selected - 1)
            period.changeFrom(previous)?.let { change ->
                val value = listOfNotNull(signed(change.amount, current.currency), change.percent?.let(::signedPercent))
                KeyValue("К предыдущему месяцу", value.joinToString(" · "), changeColor(change.amount))
            }
            MonthlyPlot(points, selected) { selectedDate = points[it].date.toString() }
            val monthLabel = DateTimeFormatter.ofPattern("MMM yyyy", Russian)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Copy(points.first().date.format(monthLabel), 12, Muted)
                if (points.size > 1) Copy(points.last().date.format(monthLabel), 12, Muted)
            }
            if (known.size > 1) KeyValue("Диапазон", "${amount(known.min(), current.currency)} – ${amount(known.max(), current.currency)}")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                IconPress(IconId.BACK, "Предыдущий месяц", enabled = selected > 0) { selectedDate = points[selected - 1].date.toString() }
                Spacer(Modifier.width(8.dp))
                IconPress(IconId.RIGHT, "Следующий месяц", enabled = selected < points.lastIndex) { selectedDate = points[selected + 1].date.toString() }
            }
        }
        when {
            loading -> Copy("Загружаем месячные оценки…", 13, Muted)
            failed -> Copy("История сейчас недоступна.", 13, Rust)
            points.isEmpty() -> Copy("История появится после добавления покупок.", 13, Muted)
            valued == 0 -> Copy("За выбранный период пока нет месячных оценок.", 13, Muted)
            else -> Copy("Точки на конец месяца, текущий месяц — на сегодня. Оценка учитывает покупки и продажи.", 12, Muted)
        }
        if (!loading && valued < points.size) {
            Copy("Доступно $valued из ${points.size} месячных оценок.", 12, Muted)
            val needsKey = data.book.activeLots.any { lot ->
                lot.portfolioId == portfolioId && when (lot.listing.feed) {
                    Feed.TIINGO -> data.settings.tiingoKey.isBlank()
                    Feed.TWELVE -> !lot.listing.isMoexAlias && data.settings.marketKey.isBlank() &&
                        (!lot.listing.canUseTiingo || data.settings.tiingoKey.isBlank())
                    else -> false
                }
            }
            if (needsKey) Copy("Подключите источник истории в разделе «Зарубежные котировки».", 12, Muted)
        }
    }
}

@Composable
private fun MonthlyPlot(points: List<MonthlyPortfolioPoint>, selected: Int, select: (Int) -> Unit) {
    val currentSelect by rememberUpdatedState(select)
    val axis = Line
    val trace = Moss
    val rise = PositiveChange
    val fall = Rust
    val emptyPoint = Muted
    val backdrop = Surface
    val values = points.mapNotNull(MonthlyPortfolioPoint::value)
    val low = values.min()
    val spread = values.max() - low
    val margin = 8.dp
    Canvas(Modifier.fillMaxWidth().height(138.dp)
        .semantics { contentDescription = "Месячный график стоимости портфеля" }
        .pointerInput(points.size) {
            detectTapGestures { tap ->
                val inset = margin.toPx()
                val fraction = ((tap.x - inset) / (size.width - 2 * inset).coerceAtLeast(1f)).coerceIn(0f, 1f)
                currentSelect((fraction * points.lastIndex).roundToInt())
            }
        }) {
        val inset = margin.toPx()
        val width = (size.width - 2 * inset).coerceAtLeast(1f)
        val height = (size.height - 2 * inset).coerceAtLeast(1f)
        val x = points.indices.map { index -> inset + if (points.size == 1) width / 2 else width * index / points.lastIndex }
        val dots = points.mapIndexed { index, point ->
            point.value?.let { value ->
                val fraction = if (spread.signum() == 0) .5f else (value - low).divide(spread, MathContext.DECIMAL64).toFloat()
                Offset(x[index], inset + (1f - fraction) * height)
            }
        }
        for (step in 0..3) {
            val lineY = inset + height * step / 3
            drawLine(axis, Offset(inset, lineY), Offset(size.width - inset, lineY), 1.dp.toPx())
        }
        drawLine(axis, Offset(x[selected], inset), Offset(x[selected], inset + height), 1.dp.toPx())
        for ((a, b) in dots.zipWithNext()) if (a != null && b != null) {
            val color = when {
                b.y < a.y -> rise
                b.y > a.y -> fall
                else -> trace
            }
            drawLine(color, a, b, 2.dp.toPx())
        }
        for ((index, dot) in dots.withIndex()) {
            if (dot == null) drawCircle(emptyPoint, 2.dp.toPx(), Offset(x[index], inset + height))
            else if (index == selected) {
                drawCircle(trace, 5.dp.toPx(), dot)
                drawCircle(backdrop, 2.dp.toPx(), dot)
            } else drawCircle(trace, 3.dp.toPx(), dot)
        }
    }
}
