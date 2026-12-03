package ru.depot.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import ru.depot.core.CapitalDistribution
import ru.depot.core.Fx
import java.math.BigDecimal

private data class ChartSlice(val title: String, val amount: BigDecimal, val percent: BigDecimal, val color: Color) {
    val fraction get() = percent.movePointLeft(2).toFloat()
    val shareLabel get() = if (percent < BigDecimal("0.05")) "< 0,1%" else "${decimal(percent, 1)}%"
}

private val chartPalette = listOf(
    Color(0xFF237760), Color(0xFF7854A8), Color(0xFFAA591F), Color(0xFF356F9E),
    Color(0xFF8A6B18), Color(0xFFAB4D72), Color(0xFF667C34), Color(0xFF407780),
)

@Composable
internal fun <K> DistributionCard(
    title: String,
    distribution: CapitalDistribution<K>,
    fx: Fx,
    label: (K) -> String,
    color: (@Composable (K) -> Color?)? = null,
    previewSize: Int = 3,
) {
    var showChart by rememberSaveable { mutableStateOf(false) }
    val dark = DepotThemeMode.isDark
    val slices = distribution.slices.mapIndexed { index, row ->
        val paletteColor = chartPalette[index % chartPalette.size]
        ChartSlice(label(row.key), row.amount, checkNotNull(weight(row.amount, distribution.total)),
            color?.invoke(row.key) ?: if (dark) lerp(paletteColor, Color.White, .33f) else paletteColor)
    }
    Panel(Modifier.fillMaxWidth()) {
        if (slices.isEmpty()) {
            Copy(title, 18, bold = true)
            Copy(if (distribution.missing > 0) "Для диаграммы нужны оценки в ${fx.name}." else "Пока нет сумм для распределения.", 13, Muted)
        } else {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                .clickable(role = Role.Button, onClickLabel = "Открыть круговую диаграмму") { showChart = true }
                .padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Copy(title, 18, bold = true, modifier = Modifier.weight(1f))
                    Tag(fx.name)
                    Mark(IconId.RIGHT, Moss, 16)
                }
                Canvas(Modifier.fillMaxWidth().height(12.dp).clip(RoundedCornerShape(8.dp)).background(Tint)) {
                    var left = 0f
                    for ((index, slice) in slices.withIndex()) {
                        val right = if (index == slices.lastIndex) size.width else left + size.width * slice.fraction
                        drawRect(slice.color, Offset(left, 0f), Size((right - left).coerceAtLeast(0f), size.height))
                        left = right
                    }
                }
                Copy("Круговая диаграмма", 12, Moss, bold = true)
            }
            for (slice in slices.take(previewSize)) ChartLegendRow(slice, fx)
            if (previewSize > 0 && slices.size > previewSize) Copy("Ещё ${slices.size - previewSize} на диаграмме", 12, Muted)
            if (distribution.missing > 0) Copy("Позиций вне расчёта · ${distribution.missing}", 12, Muted)
        }
    }
    if (showChart && slices.isNotEmpty()) {
        Dialog(onDismissRequest = { showChart = false }) {
            Panel(Modifier.fillMaxWidth()) {
                Copy("Круговая диаграмма", 13, Moss, bold = true)
                Copy(title, 20, bold = true)
                LazyColumn(Modifier.weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                            Donut(slices)
                            Column(Modifier.width(122.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Copy("Всего", 12, Muted)
                                Copy(amount(distribution.total, fx), 16, bold = true, mono = true)
                            }
                        }
                    }
                    items(slices) { ChartLegendRow(it, fx) }
                    if (distribution.missing > 0) item { Copy("Позиций вне расчёта · ${distribution.missing}", 12, Muted) }
                }
                Press("Закрыть", Modifier.fillMaxWidth(), secondary = true) { showChart = false }
            }
        }
    }
}

@Composable
private fun Donut(slices: List<ChartSlice>) {
    Canvas(Modifier.size(174.dp).semantics { contentDescription = "Сектора по долям в списке" }) {
        val thickness = 20.dp.toPx()
        val inset = Offset(thickness / 2, thickness / 2)
        val arcSize = Size(size.width - thickness, size.height - thickness)
        var angle = -90f
        for ((index, slice) in slices.withIndex()) {
            val sweep = (if (index == slices.lastIndex) 270f - angle else slice.fraction * 360f).coerceAtLeast(0f)
            drawArc(slice.color, angle, sweep, useCenter = false, topLeft = inset, size = arcSize, style = Stroke(thickness))
            angle += sweep
        }
    }
}

@Composable
private fun ChartLegendRow(slice: ChartSlice, fx: Fx) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
        Box(Modifier.padding(top = 5.dp).size(10.dp).clip(CircleShape).background(slice.color))
        Copy(slice.title, 13, modifier = Modifier.weight(1f))
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
            Copy(amount(slice.amount, fx), 13, bold = true, mono = true)
            Copy(slice.shareLabel, 12, Muted)
        }
    }
}
