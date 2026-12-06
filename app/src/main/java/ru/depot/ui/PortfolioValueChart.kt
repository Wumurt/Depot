package ru.depot.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import ru.depot.core.Category
import ru.depot.core.Feed
import ru.depot.core.PortfolioPeriod
import ru.depot.core.PortfolioPoint
import ru.depot.core.canUseTiingo
import ru.depot.core.periodChange
import ru.depot.data.DepotData
import ru.depot.data.PortfolioHistory
import java.math.BigDecimal
import java.math.MathContext
import java.time.Duration
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.abs

private val chartHeight = 208.dp
private val graphInset = 12.dp
private val dateWithTime = DateTimeFormatter.ofPattern("d MMM · HH:mm", Russian)
private val hourLabel = DateTimeFormatter.ofPattern("HH:mm", Russian)
private val dayAndHourLabel = DateTimeFormatter.ofPattern("d MMM HH:mm", Russian)
private val dayLabel = DateTimeFormatter.ofPattern("d MMM", Russian)
private val monthLabel = DateTimeFormatter.ofPattern("MMM yy", Russian)

@Composable
internal fun PortfolioValueChart(data: DepotData, portfolioId: String, model: DepotViewModel) {
    val fx = data.settings.currency
    val today = LocalDate.now()
    var period by rememberSaveable(portfolioId) { mutableStateOf(PortfolioPeriod.YEAR) }
    var selected by rememberSaveable(portfolioId, period) { mutableStateOf<String?>(null) }
    val histories = remember(portfolioId, fx, data.book, data.settings.marketKey, data.settings.tiingoKey, today) {
        mutableStateMapOf<PortfolioPeriod, PortfolioHistory>()
    }
    var attempt by remember(portfolioId, period) { mutableIntStateOf(0) }
    var completedAttempt by remember(portfolioId, period) { mutableIntStateOf(0) }
    var loading by remember(portfolioId, period) { mutableStateOf(true) }
    var failed by remember(portfolioId, period) { mutableStateOf(false) }
    LaunchedEffect(histories, data.market, period, attempt) {
        val requested = attempt
        loading = true
        failed = false
        try {
            histories[period] = model.portfolioHistory(portfolioId, fx, period, refresh = requested != completedAttempt)
            completedAttempt = requested
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            failed = true
        } finally {
            loading = false
        }
    }

    val history = histories[period]
    val points = history?.points.orEmpty()
    val values = points.mapNotNull(PortfolioPoint::value)
    Panel(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Copy("Стоимость портфеля", 18, bold = true, modifier = Modifier.weight(1f))
            if (history != null) Tag(history.currency.name)
            IconPress(IconId.REFRESH, "Обновить график", enabled = !loading) { attempt++ }
        }
        PeriodSelector(period) { next ->
            if (next != period) {
                selected = null
                period = next
            }
        }

        if (history != null && values.isNotEmpty()) {
            val currency = history.currency
            val index = points.indexOfFirst { it.time.toInstant().toString() == selected }.takeIf { it >= 0 }
                ?: points.indexOfLast { it.value != null }
            val focus = points[index]
            val formatted = focus.value?.let { amount(it, currency) } ?: "Нет оценки"
            val fullChange = points.periodChange()
            val change = fullChange ?: points.filter { it.value != null }.periodChange()
            val tone = change?.amount?.let { changeColor(it) } ?: Moss
            val stamp = if (period == PortfolioPeriod.DAY) focus.time.format(dateWithTime) else focus.time.toLocalDate().label()
            val description = "$stamp, $formatted"
            Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Copy(stamp, 12, Muted)
                FittedAmount(formatted, preferredSize = 30)
                if (change != null) {
                    val delta = listOfNotNull(signed(change.amount, currency), change.percent?.let(::signedPercent))
                    val basis = if (fullChange == null) "между оценками" else "за период"
                    Copy("${delta.joinToString(" · ")} $basis", 13, tone, bold = true)
                }
            }

            PortfolioPlot(points, index, period, tone, description) { selected = points[it].time.toInstant().toString() }

            if (values.size > 1) {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ChartStat("Минимум", amount(values.min(), currency), Modifier.weight(1f))
                    ChartStat("Максимум", amount(values.max(), currency), Modifier.weight(1f))
                }
            }
        } else if (loading) {
            Box(Modifier.fillMaxWidth().height(116.dp), contentAlignment = Alignment.Center) {
                Copy("Загружаем оценки…", 13, Muted)
            }
        }

        when {
            failed -> Copy("История сейчас недоступна.", 13, Rust)
            loading && values.isNotEmpty() -> Copy("Обновляем оценки…", 12, Muted)
            loading -> Unit
            points.isEmpty() -> Copy("График появится после добавления покупок.", 13, Muted)
            values.isEmpty() -> Copy("За этот период нет оценок портфеля.", 13, Muted)
            values.size == 1 && period == PortfolioPeriod.DAY -> Copy("Доступна одна оценка за последние 24 часа.", 12, Muted)
            values.size < points.size -> Copy("Доступно оценок: ${values.size} из ${points.size}.", 12, Muted)
        }
        if (!loading && values.size < points.size) {
            if (needsHistoryKey(data, portfolioId)) {
                Copy("Подключите источник истории в разделе «Зарубежные котировки».", 12, Muted)
            }
            if (period == PortfolioPeriod.DAY && data.book.activeLots.any {
                    it.portfolioId == portfolioId && it.listing.category == Category.BOND
                }) {
                Copy("Для облигаций доступна история за месяц и год.", 12, Muted)
            }
        }
    }
}

@Composable
private fun PeriodSelector(period: PortfolioPeriod, select: (PortfolioPeriod) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Paper).padding(4.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (option in PortfolioPeriod.entries) {
            val active = period == option
            Box(
                Modifier.weight(1f).heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp))
                    .background(if (active) Tint else Color.Transparent)
                    .selectable(selected = active, role = Role.Tab) { select(option) },
                contentAlignment = Alignment.Center,
            ) { Copy(option.title, 14, if (active) Ink else Muted, bold = active) }
        }
    }
}

@Composable
private fun ChartStat(label: String, value: String, modifier: Modifier) {
    Column(modifier.clip(RoundedCornerShape(14.dp)).background(Paper).padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Copy(label, 11, Muted)
        Copy(value, 13, bold = true, mono = true)
    }
}

@Composable
private fun PortfolioPlot(
    points: List<PortfolioPoint>, selected: Int, period: PortfolioPeriod, tone: Color, description: String, select: (Int) -> Unit,
) {
    val onSelect by rememberUpdatedState(select)
    val scale = remember(points) { ChartScale(points.mapNotNull(PortfolioPoint::value)) }
    val positions = remember(points) {
        val first = points.first().time.toInstant()
        val length = Duration.between(first, points.last().time.toInstant()).toMillis().coerceAtLeast(1)
        points.map { if (points.size == 1) .5f else Duration.between(first, it.time.toInstant()).toMillis().toFloat() / length }
    }
    fun nearest(fraction: Float) = positions.indices.minBy { abs(positions[it] - fraction) }

    val grid = Line
    val surface = Surface
    val ticks = scale.ticks
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Column(Modifier.weight(1f)) {
            Canvas(
                Modifier.fillMaxWidth().height(chartHeight)
                    .semantics {
                        contentDescription = "График стоимости портфеля · ${period.title}"
                        stateDescription = description
                        customActions = buildList {
                            if (selected > 0) add(CustomAccessibilityAction("Предыдущая точка") { onSelect(selected - 1); true })
                            if (selected < points.lastIndex) add(CustomAccessibilityAction("Следующая точка") { onSelect(selected + 1); true })
                        }
                    }
                    .pointerInput(positions) {
                        detectTapGestures { point ->
                            val width = (size.width - 2 * graphInset.toPx()).coerceAtLeast(1f)
                            onSelect(nearest((point.x - graphInset.toPx()) / width))
                        }
                    }
                    .pointerInput(positions) {
                        fun selectAt(x: Float) {
                            val width = (size.width - 2 * graphInset.toPx()).coerceAtLeast(1f)
                            onSelect(nearest((x - graphInset.toPx()) / width))
                        }
                        detectHorizontalDragGestures(
                            onDragStart = { selectAt(it.x) },
                            onHorizontalDrag = { change, _ -> selectAt(change.position.x); change.consume() },
                        )
                    },
            ) {
                val inset = graphInset.toPx()
                val width = (size.width - 2 * inset).coerceAtLeast(1f)
                val height = (size.height - 2 * inset).coerceAtLeast(1f)
                val base = inset + height
                val x = positions.map { inset + it * width }
                val dots = points.mapIndexed { index, point ->
                    point.value?.let { Offset(x[index], inset + (1f - scale.fraction(it)) * height) }
                }
                for (i in ticks.indices) {
                    val y = inset + height * i / ticks.lastIndex
                    drawLine(grid, Offset(inset, y), Offset(size.width - inset, y), .75.dp.toPx())
                }
                val surfaceFade = Brush.verticalGradient(listOf(tone.copy(alpha = .23f), tone.copy(alpha = .02f)), startY = inset, endY = base)
                for (segment in splitTrace(dots)) {
                    if (segment.size == 1) {
                        drawCircle(tone, 2.5.dp.toPx(), segment.first())
                        continue
                    }
                    val trace = Path().apply {
                        moveTo(segment.first().x, segment.first().y)
                        for (point in segment.drop(1)) lineTo(point.x, point.y)
                    }
                    val fill = Path().apply {
                        addPath(trace)
                        lineTo(segment.last().x, base)
                        lineTo(segment.first().x, base)
                        close()
                    }
                    drawPath(fill, surfaceFade)
                    drawPath(trace, tone, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
                val dotted = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 4.dp.toPx()))
                drawLine(tone.copy(alpha = .52f), Offset(x[selected], inset), Offset(x[selected], base), 1.dp.toPx(), pathEffect = dotted)
                dots[selected]?.let {
                    drawCircle(tone.copy(alpha = .19f), 9.dp.toPx(), it)
                    drawCircle(surface, 5.dp.toPx(), it)
                    drawCircle(tone, 3.5.dp.toPx(), it)
                }
            }
            val formatter = when (period) {
                PortfolioPeriod.DAY -> hourLabel
                PortfolioPeriod.MONTH -> dayLabel
                PortfolioPeriod.YEAR -> monthLabel
            }
            val indices = when {
                points.size <= 2 -> points.indices.toList()
                else -> listOf(0, nearest(.5f), points.lastIndex).distinct()
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = graphInset), horizontalArrangement = Arrangement.SpaceBetween) {
                for (index in indices) {
                    val boundary = index == 0 || index == points.lastIndex
                    val crossesMidnight = points.first().time.toLocalDate() != points.last().time.toLocalDate()
                    val label = if (period == PortfolioPeriod.DAY && boundary && crossesMidnight) dayAndHourLabel else formatter
                    Copy(points[index].time.format(label), 10, Muted, maxLines = 1)
                }
            }
        }
        Column(
            Modifier.height(chartHeight).widthIn(min = 40.dp, max = 72.dp).padding(vertical = 4.dp),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.End,
        ) {
            for (tick in ticks) Copy(scale.label(tick), 10, Muted, mono = true, maxLines = 1)
        }
    }
}

private fun splitTrace(points: List<Offset?>): List<List<Offset>> = buildList {
    var segment = mutableListOf<Offset>()
    for (point in points) {
        if (point != null) segment.add(point)
        else if (segment.isNotEmpty()) {
            add(segment)
            segment = mutableListOf()
        }
    }
    if (segment.isNotEmpty()) add(segment)
}

private class ChartScale(values: List<BigDecimal>) {
    private val floor = values.min()
    private val ceiling = values.max()
    private val padding = if (floor == ceiling) floor.abs().multiply(".015".toBigDecimal()).max(BigDecimal.ONE)
        else (ceiling - floor).multiply(".10".toBigDecimal())
    private val top = ceiling + padding
    private val bottom = (floor - padding).max(BigDecimal.ZERO)
    private val span = top - bottom
    private val step = span.divide(BigDecimal(3), MathContext.DECIMAL64)
    val ticks = listOf(top, top - step, bottom + step, bottom)

    fun fraction(value: BigDecimal) = (value - bottom).divide(span, MathContext.DECIMAL64).toFloat().coerceIn(0f, 1f)

    fun label(value: BigDecimal): String {
        if (value.signum() == 0) return "0"
        val magnitude = top.abs()
        val (divisor, suffix) = when {
            magnitude >= BigDecimal("1000000000") -> BigDecimal("1000000000") to " млрд"
            magnitude >= BigDecimal("1000000") -> BigDecimal("1000000") to " млн"
            magnitude >= BigDecimal("1000") -> BigDecimal("1000") to " тыс"
            else -> BigDecimal.ONE to ""
        }
        val scaledStep = step.divide(divisor, MathContext.DECIMAL64).stripTrailingZeros()
        val digits = (scaledStep.scale() - scaledStep.precision() + 2).coerceIn(0, 6)
        return decimal(value.divide(divisor, MathContext.DECIMAL64), digits) + suffix
    }
}

private fun needsHistoryKey(data: DepotData, portfolioId: String) = data.book.activeLots.any { lot ->
    lot.portfolioId == portfolioId && when (lot.listing.feed) {
        Feed.TIINGO -> data.settings.tiingoKey.isBlank()
        Feed.TWELVE -> !lot.listing.isMoexAlias && data.settings.marketKey.isBlank() &&
            (!lot.listing.canUseTiingo || data.settings.tiingoKey.isBlank())
        else -> false
    }
}
