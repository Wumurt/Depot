package ru.depot.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.depot.core.Category
import ru.depot.core.Fx
import ru.depot.core.Listing
import ru.depot.core.ThemeMode
import java.math.BigDecimal
import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

internal data class CapitalCardColors(val start: Color, val end: Color, val arcs: Color, val caption: Color)

private val greenCapitalCard = CapitalCardColors(Color(0xFF163B32), Color(0xFF214D40), Color(0xFFB8E398), Color(0xFFD7E4D7))

private data class DepotPalette(
    val mode: ThemeMode,
    val paper: Color,
    val surface: Color,
    val ink: Color,
    val muted: Color,
    val line: Color,
    val deep: Color,
    val moss: Color,
    val tint: Color,
    val lime: Color,
    val rust: Color,
    val sand: Color,
    val warmSurface: Color,
    val warmAccent: Color,
    val capitalCard: CapitalCardColors = greenCapitalCard,
    val positiveChange: Color = if (mode.isDark) Color(0xFF75E6A4) else Color(0xFF166645),
)

private val lightPalette = DepotPalette(
    mode = ThemeMode.LIGHT,
    paper = Color(0xFFF6F7F1),
    surface = Color(0xFFFFFFFF),
    ink = Color(0xFF162E27),
    muted = Color(0xFF52675E),
    line = Color(0xFFDFE7DE),
    deep = Color(0xFF173D33),
    moss = Color(0xFF246650),
    tint = Color(0xFFE4EEE2),
    lime = Color(0xFFD9EEA3),
    rust = Color(0xFF903D2B),
    sand = Color(0xFFF5EADD),
    warmSurface = Color(0xFFFCF9F3),
    warmAccent = Color(0xFF92643D),
)

private val darkPalette = DepotPalette(
    mode = ThemeMode.DARK,
    paper = Color(0xFF101813),
    surface = Color(0xFF1B2A22),
    ink = Color(0xFFECF5ED),
    muted = Color(0xFFB3C7B8),
    line = Color(0xFF3B5043),
    deep = Color(0xFF254F3C),
    moss = Color(0xFF9CD1AB),
    tint = Color(0xFF2A4435),
    lime = Color(0xFFD9EEA3),
    rust = Color(0xFFF3B195),
    sand = Color(0xFF3B2A23),
    warmSurface = Color(0xFF30251E),
    warmAccent = Color(0xFFDFB389),
)

private val violetPalette = DepotPalette(
    mode = ThemeMode.VIOLET,
    paper = Color(0xFF09070E),
    surface = Color(0xFF17121F),
    ink = Color(0xFFF6F2FC),
    muted = Color(0xFFBEB3CE),
    line = Color(0xFF3D314E),
    deep = Color(0xFF5A36A4),
    moss = Color(0xFFD0AFFF),
    tint = Color(0xFF2B1E3C),
    lime = Color(0xFFF3E7FF),
    rust = Color(0xFFF5ACB6),
    sand = Color(0xFF301D2B),
    warmSurface = Color(0xFF22192C),
    warmAccent = Color(0xFFE2AEF6),
    capitalCard = CapitalCardColors(Color(0xFF1B122A), Color(0xFF3A225C), Color(0xFFE6C8FF), Color(0xFFDBCCEC)),
)

private val LocalDepotPalette = staticCompositionLocalOf { lightPalette }

@Composable
internal fun DepotTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val palette = when (mode) {
        ThemeMode.VIOLET -> violetPalette
        ThemeMode.DARK -> darkPalette
        ThemeMode.LIGHT, ThemeMode.SYSTEM -> lightPalette
    }
    val selection = remember(palette) { TextSelectionColors(palette.moss, palette.moss.copy(alpha = .35f)) }
    CompositionLocalProvider(
        LocalDepotPalette provides palette,
        LocalTextSelectionColors provides selection,
        content = content,
    )
}

internal val DepotThemeMode: ThemeMode
    @Composable get() = LocalDepotPalette.current.mode
internal val capitalCardColors: CapitalCardColors
    @Composable get() = LocalDepotPalette.current.capitalCard
internal val Paper: Color
    @Composable get() = LocalDepotPalette.current.paper
internal val Surface: Color
    @Composable get() = LocalDepotPalette.current.surface
internal val Ink: Color
    @Composable get() = LocalDepotPalette.current.ink
internal val Muted: Color
    @Composable get() = LocalDepotPalette.current.muted
internal val Line: Color
    @Composable get() = LocalDepotPalette.current.line
internal val Deep: Color
    @Composable get() = LocalDepotPalette.current.deep
internal val Moss: Color
    @Composable get() = LocalDepotPalette.current.moss
internal val Tint: Color
    @Composable get() = LocalDepotPalette.current.tint
internal val Lime: Color
    @Composable get() = LocalDepotPalette.current.lime
internal val Rust: Color
    @Composable get() = LocalDepotPalette.current.rust
internal val Sand: Color
    @Composable get() = LocalDepotPalette.current.sand
internal val WarmSurface: Color
    @Composable get() = LocalDepotPalette.current.warmSurface
internal val WarmAccent: Color
    @Composable get() = LocalDepotPalette.current.warmAccent
internal val PositiveChange: Color
    @Composable get() = LocalDepotPalette.current.positiveChange

internal val Russian = Locale.forLanguageTag("ru-RU")
private val dateFormat = DateTimeFormatter.ofPattern("d MMM yyyy", Russian)

internal fun LocalDate.label(): String = format(dateFormat)
internal fun decimal(value: BigDecimal, maxDigits: Int = 2): String =
    NumberFormat.getNumberInstance(Russian).apply { maximumFractionDigits = maxDigits }.format(value)

internal fun BigDecimal.shareUnits(): String {
    val count = decimal(this, 12)
    return if (count == "0" && signum() > 0) "< 0,000000000001 шт." else "$count шт."
}

internal fun BigDecimal.unitsFor(listing: Listing): String =
    if (listing.category == Category.CRYPTO) "${decimal(this, 18)} ${listing.symbol}" else shareUnits()

internal fun amount(value: BigDecimal, currency: Fx): String = "${decimal(value)} ${currency.sign}"
internal fun signed(value: BigDecimal, currency: Fx): String =
    (if (value.signum() > 0) "+" else "") + amount(value, currency)

@Composable
internal fun Copy(
    text: String,
    size: Int = 14,
    color: Color = Ink,
    bold: Boolean = false,
    modifier: Modifier = Modifier,
    mono: Boolean = false,
    maxLines: Int = Int.MAX_VALUE,
) {
    BasicText(text, modifier, style = copyStyle(size, color, bold, mono), maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

private fun copyStyle(size: Int, color: Color, bold: Boolean, mono: Boolean) = TextStyle(
    color = color,
    fontSize = size.sp,
    lineHeight = (size * 1.32f).sp,
    fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal,
    fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default,
    letterSpacing = if (size >= 24) (-0.5).sp else 0.sp,
)

internal fun TextMeasurer.amountWidth(text: String, size: Int): Int =
    measure(text, copyStyle(size, Color.Unspecified, bold = true, mono = true), softWrap = false, maxLines = 1).size.width

@Composable
internal fun FittedAmount(text: String, preferredSize: Int, color: Color = Ink, minimumSize: Int = 14) {
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = constraints.maxWidth
        val size = remember(measurer, text, preferredSize, minimumSize, width) {
            fittingAmountSize(preferredSize, minimumSize, width) { measurer.amountWidth(text, it) }
        }
        // Keep the full amount readable even when its minimum size exceeds the viewport.
        val modifier = if (size == null) Modifier.horizontalScroll(rememberScrollState()) else Modifier
        BasicText(text, modifier, style = copyStyle(size ?: minimumSize, color, bold = true, mono = true),
            softWrap = false, maxLines = 1)
    }
}

internal val PanelPadding = 16.dp

@Composable
internal fun Panel(
    modifier: Modifier = Modifier,
    color: Color = Surface,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(24.dp)
    val action = if (onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onClick)
    Column(
        modifier.clip(shape).background(color).border(1.dp, Line, shape).then(action).padding(PanelPadding),
        verticalArrangement = Arrangement.spacedBy(8.dp), content = content,
    )
}

@Composable
internal fun Press(
    label: String,
    modifier: Modifier = Modifier,
    icon: IconId? = null,
    secondary: Boolean = false,
    enabled: Boolean = true,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val bg by animateColorAsState(
        if (!enabled) Line else if (secondary || danger) Surface else Deep, label = "button",
    )
    val fg = if (!enabled) Muted else if (danger) Rust else if (secondary) Ink else Lime
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier.heightIn(min = 52.dp).clip(shape).background(bg)
            .then(if (secondary || danger) Modifier.border(1.dp, Line, shape) else Modifier)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Mark(icon, fg, 19)
        Copy(label, 14, fg, bold = true)
    }
}

@Composable
internal fun IconPress(icon: IconId, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.size(48.dp).clip(RoundedCornerShape(16.dp)).background(Surface)
            .border(1.dp, Line, RoundedCornerShape(16.dp))
            .semantics { contentDescription = label }.clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Mark(icon, if (enabled) Ink else Muted.copy(alpha = .50f), 21) }
}

@Composable
internal fun Tag(text: String, color: Color = Moss, background: Color = Tint) {
    Box(Modifier.clip(RoundedCornerShape(40.dp)).background(background).padding(horizontal = 9.dp, vertical = 4.dp)) {
        Copy(text, 11, color, bold = true)
    }
}

@Composable
internal fun Tile(icon: IconId, color: Color = Moss, background: Color = Tint) {
    Box(Modifier.size(42.dp).clip(RoundedCornerShape(14.dp)).background(background), contentAlignment = Alignment.Center) {
        Mark(icon, color, 21)
    }
}

internal fun Category.icon() = when (this) {
    Category.HOME -> IconId.HOME
    Category.CAR -> IconId.CAR
    Category.CASH -> IconId.WALLET
    Category.DEPOSIT, Category.SAVINGS -> IconId.BANK
    Category.LOAN_GIVEN -> IconId.DOCUMENT
    Category.OTHER -> IconId.BOX
    Category.CRYPTO -> IconId.COIN
    Category.BOND -> IconId.DOCUMENT
    Category.FUND -> IconId.BOX
    else -> IconId.CHART
}

@Composable
internal fun Category.tone(): Color {
    val mode = DepotThemeMode
    if (mode == ThemeMode.VIOLET && this == Category.STOCK) return Moss
    val light = when (this) {
        Category.STOCK -> Color(0xFF297257)
        Category.BOND -> Color(0xFF447F92)
        Category.FUND -> Color(0xFF647A3F)
        Category.SECURITY -> Color(0xFF856D9B)
        Category.HOME -> Color(0xFFAD7438)
        Category.CAR -> Color(0xFF8277A5)
        Category.CASH -> Color(0xFF688C39)
        Category.OTHER -> Color(0xFF925E47)
        Category.CRYPTO -> Color(0xFF7950A2)
        Category.DEPOSIT -> Color(0xFF376F65)
        Category.SAVINGS -> Color(0xFF688C39)
        Category.LOAN_GIVEN -> Color(0xFF4C699B)
    }
    return if (mode.isDark) lerp(light, Color.White, .34f) else light
}

enum class IconId {
    LOGO, OVERVIEW, WALLET, BANK, HOME, SETTINGS, PLUS, DOWN, RIGHT, BACK, REFRESH, CAR, BOX, CHART,
    DOCUMENT, DATE, CLOUD, KEY, SEARCH, EDIT, UPLOAD, DOWNLOAD, CHECK, ALERT, UP, GROUP, GRIP, COIN,
}

@Composable
internal fun Mark(icon: IconId, tint: Color = Ink, size: Int = 24) {
    Canvas(Modifier.size(size.dp)) {
        withTransform({ scale(this@Canvas.size.width / 24f, this@Canvas.size.height / 24f, Offset.Zero) }) {
            val stroke = Stroke(1.65f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            fun lines(vararg points: Int) {
                val path = Path().apply {
                    moveTo(points[0].toFloat(), points[1].toFloat())
                    for (i in 2 until points.size step 2) lineTo(points[i].toFloat(), points[i + 1].toFloat())
                }
                drawPath(path, tint, style = stroke)
            }
            fun circle(x: Int, y: Int, r: Float) =
                drawCircle(tint, r, Offset(x.toFloat(), y.toFloat()), style = stroke)
            fun rect(x: Int, y: Int, w: Int, h: Int, r: Float = 2f) =
                drawRoundRect(tint, Offset(x.toFloat(), y.toFloat()), Size(w.toFloat(), h.toFloat()), CornerRadius(r), style = stroke)
            when (icon) {
                IconId.LOGO -> {
                    val rim = Path().apply {
                        moveTo(4f, 4f); lineTo(11f, 4f)
                        cubicTo(16.5f, 4f, 21f, 7f, 21f, 12f)
                        cubicTo(21f, 17f, 16.5f, 20f, 11f, 20f)
                        lineTo(4f, 20f); close()
                    }
                    drawPath(rim, tint, style = Stroke(2.3f, join = StrokeJoin.Round))
                    lines(8, 15, 8, 16)
                    lines(12, 13, 12, 16)
                    lines(16, 10, 16, 16)
                }
                IconId.OVERVIEW -> {
                    rect(3, 3, 7, 7)
                    rect(14, 3, 7, 7)
                    rect(3, 14, 7, 7)
                    rect(14, 14, 7, 7)
                }
                IconId.WALLET -> {
                    rect(3, 6, 18, 14)
                    lines(4, 6, 16, 3, 18, 6)
                    rect(15, 11, 6, 5)
                    drawCircle(tint, 0.85f, Offset(18f, 13.5f))
                }
                IconId.BANK -> {
                    lines(3, 8, 12, 3, 21, 8, 3, 8)
                    lines(6, 11, 6, 17)
                    lines(12, 11, 12, 17)
                    lines(18, 11, 18, 17)
                    lines(3, 21, 21, 21)
                }
                IconId.HOME -> {
                    lines(3, 10, 12, 3, 21, 10)
                    lines(5, 9, 5, 21, 19, 21, 19, 9)
                    lines(10, 20, 10, 14, 14, 14, 14, 20)
                }
                IconId.SETTINGS -> {
                    circle(12, 12, 6.5f)
                    circle(12, 12, 2.5f)
                    lines(12, 3, 12, 5)
                    lines(12, 19, 12, 21)
                    lines(3, 12, 5, 12)
                    lines(19, 12, 21, 12)
                    lines(6, 6, 7, 7)
                    lines(17, 17, 18, 18)
                    lines(6, 18, 7, 17)
                    lines(17, 7, 18, 6)
                }
                IconId.PLUS -> { lines(12, 5, 12, 19); lines(5, 12, 19, 12) }
                IconId.DOWN -> lines(6, 9, 12, 15, 18, 9)
                IconId.COIN -> {
                    circle(12, 12, 8.5f)
                    lines(9, 9, 14, 9, 16, 11, 14, 13, 9, 13, 9, 16)
                    lines(12, 7, 12, 9)
                    lines(12, 13, 12, 17)
                }
                IconId.GRIP -> {
                    for (x in listOf(9f, 15f)) for (y in listOf(5f, 12f, 19f)) {
                        drawCircle(tint, 1.65f, Offset(x, y))
                    }
                }
                IconId.UP -> lines(6, 15, 12, 9, 18, 15)
                IconId.GROUP -> lines(3, 19, 3, 5, 10, 5, 12, 8, 21, 8, 21, 19, 3, 19)
                IconId.RIGHT -> lines(9, 6, 15, 12, 9, 18)
                IconId.BACK -> { lines(13, 5, 6, 12, 13, 19); lines(6, 12, 21, 12) }
                IconId.REFRESH -> {
                    drawArc(tint, 40f, 270f, false, Offset(4f, 4f), Size(16f, 16f), style = stroke)
                    lines(20, 4, 20, 10, 14, 10)
                }
                IconId.CAR -> {
                    lines(5, 11, 7, 6, 17, 6, 19, 11)
                    rect(3, 11, 18, 7)
                    lines(5, 18, 5, 20)
                    lines(19, 18, 19, 20)
                    lines(6, 14, 8, 14)
                    lines(16, 14, 18, 14)
                }
                IconId.BOX -> { lines(12, 3, 21, 8, 21, 17, 12, 22, 3, 17, 3, 8, 12, 3); lines(3, 8, 12, 13, 21, 8); lines(12, 13, 12, 22) }
                IconId.CHART -> { lines(4, 4, 4, 20, 21, 20); lines(7, 15, 11, 10, 15, 12, 20, 6) }
                IconId.DOCUMENT -> { rect(5, 3, 14, 18); lines(8, 8, 16, 8); lines(8, 12, 16, 12); lines(8, 16, 13, 16) }
                IconId.DATE -> { rect(4, 5, 16, 16); lines(4, 10, 20, 10); lines(8, 3, 8, 7); lines(16, 3, 16, 7) }
                IconId.CLOUD -> {
                    val path = Path().apply {
                        moveTo(7f, 18f)
                        cubicTo(0f, 18f, 2f, 9f, 7f, 10f)
                        cubicTo(8f, 3f, 19f, 4f, 19f, 11f)
                        cubicTo(24f, 12f, 22f, 18f, 18f, 18f)
                        close()
                    }
                    drawPath(path, tint, style = stroke)
                }
                IconId.KEY -> { circle(8, 8, 4f); lines(11, 11, 20, 20); lines(15, 15, 18, 12); lines(18, 18, 21, 15) }
                IconId.SEARCH -> { circle(10, 10, 6f); lines(14, 14, 20, 20) }
                IconId.EDIT -> { lines(4, 20, 5, 15, 16, 4, 20, 8, 9, 19, 4, 20); lines(14, 6, 18, 10) }
                IconId.UPLOAD -> { lines(12, 16, 12, 4); lines(7, 9, 12, 4, 17, 9); lines(4, 16, 4, 21, 20, 21, 20, 16) }
                IconId.DOWNLOAD -> { lines(12, 3, 12, 15); lines(7, 10, 12, 15, 17, 10); lines(4, 16, 4, 21, 20, 21, 20, 16) }
                IconId.CHECK -> lines(4, 12, 9, 17, 20, 6)
                IconId.ALERT -> { circle(12, 12, 8f); lines(12, 7, 12, 12); drawCircle(tint, 1f, Offset(12f, 16f)) }
            }
        }
    }
}
