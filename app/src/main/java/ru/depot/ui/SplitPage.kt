package ru.depot.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import ru.depot.core.Book
import ru.depot.core.Feed
import ru.depot.core.Listing
import ru.depot.core.SplitTerms
import ru.depot.core.StockSplit
import ru.depot.core.portfolioHoldings
import ru.depot.core.totalShares
import ru.depot.data.DepotData
import java.math.BigDecimal
import java.time.LocalDate

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SplitManagementPage(
    data: DepotData,
    portfolioId: String?,
    lotId: String?,
    security: String?,
    model: DepotViewModel,
) {
    val book = data.book
    val portfolio = book.activePortfolios.firstOrNull { it.id == portfolioId }
    if (portfolio == null) {
        Copy("Портфель недоступен", 20, bold = true)
        return
    }
    val listing = remember(book, data.market, portfolio.id, lotId, security) {
        val holdings = portfolioHoldings(book.tradeReport(portfolio.id), data.market)
        fun matches(listing: Listing) = listing.key == security || book.instrumentKey(portfolio.id, listing) == security
        holdings.firstOrNull { holding -> holding.lots.any { it.open.lot.id == lotId } }?.listing
            ?: holdings.firstOrNull { matches(it.listing) }?.listing
            ?: book.activeLots.firstOrNull { it.portfolioId == portfolio.id && it.id == lotId }?.listing
            ?: book.activeLots.firstOrNull { it.portfolioId == portfolio.id && matches(it.listing) }?.listing
            ?: book.activeSales.firstOrNull { it.portfolioId == portfolio.id && matches(it.listing) }?.listing
            ?: book.splitsForPortfolio(portfolio.id).firstOrNull { matches(it.listing) }?.listing
    }
    if (listing == null) {
        Copy("Бумага недоступна", 20, bold = true)
        return
    }

    val events = remember(book, portfolio.id, listing) { book.splitsFor(portfolio.id, listing) }
    val hasManualPrice = remember(book, portfolio.id, listing) {
        val key = book.instrumentKey(portfolio.id, listing)
        book.tradeReport(portfolio.id).openLots.any { it.instrumentKey == key && it.lot.manualPrice != null }
    }
    val focusManager = LocalFocusManager.current
    val formHeading = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    val instrument = book.instrumentKey(portfolio.id, listing)
    var date by rememberSaveable(portfolio.id, instrument) { mutableStateOf(LocalDate.now().toString()) }
    var before by rememberSaveable(portfolio.id, instrument) { mutableStateOf("") }
    var after by rememberSaveable(portfolio.id, instrument) { mutableStateOf("") }
    var editingId by rememberSaveable(portfolio.id, instrument) { mutableStateOf<String?>(null) }
    var removingId by rememberSaveable(portfolio.id, instrument) { mutableStateOf<String?>(null) }
    var submitted by remember(portfolio.id, instrument) { mutableStateOf<SplitTerms?>(null) }
    LaunchedEffect(events, submitted) {
        if (events.any { it.terms == submitted }) {
            before = ""
            after = ""
            editingId = null
            submitted = null
        }
    }

    Copy(listing.symbol, 28, bold = true)
    Copy(listing.name, 14, Muted)
    Panel(Modifier.fillMaxWidth()) {
        KeyValue("Портфель", portfolio.name)
        Copy("Сплит действует с начала торгов в выбранную дату. Покупки этой датой и импортированные снимки количества на эту дату или позже уже учитываются в новых единицах.")
        Copy("Учитываются только операции этого портфеля. Суммарная себестоимость остатка сохраняется.", 13, Muted)
    }

    fun fillTerms(suggested: SplitTerms, id: String? = null) {
        editingId = id
        date = suggested.date.toString()
        before = suggested.before.splitInput()
        after = suggested.after.splitInput()
        focusManager.clearFocus()
        scope.launch { formHeading.bringIntoView() }
    }
    SplitSuggestions(data, portfolio.id, listing, events, model) { fillTerms(it) }

    val preview = remember(book, portfolio.id, listing, date, before, after, editingId) {
        if (before.isBlank() || after.isBlank()) null
        else runCatching {
            val terms = SplitTerms(LocalDate.parse(date), before.splitCount("До"), after.splitCount("После"))
            val changed = book.withSavedSplit(portfolio.id, listing, terms, book.nextStamp("preview"), editingId)
            SplitPreview(terms, book.splitQuantity(portfolio.id, listing), changed.splitQuantity(portfolio.id, listing))
        }
    }
    Panel(Modifier.fillMaxWidth()) {
        Copy(if (editingId == null) "Добавить сплит" else "Редактирование сплита", 20, bold = true,
            modifier = Modifier.bringIntoViewRequester(formHeading))
        DayField("Дата сплита", date) { date = it }
        Copy("Сколько бумаг было до обмена и сколько стало после него.", 13, Muted)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Field("До", before, { before = it }, limit = 9, keyboard = KeyboardType.Number)
            }
            Column(Modifier.weight(1f)) {
                Field("После", after, { after = it }, limit = 9, keyboard = KeyboardType.Number)
            }
        }
        val calculation = preview?.getOrNull()
        if (calculation != null) {
            KeyValue("Остаток сейчас", calculation.before.shareUnits())
            KeyValue("Остаток после применения", calculation.after.shareUnits())
            if (calculation.terms.before > calculation.terms.after) {
                Copy("При консолидации возможен дробный остаток. Сверьте его с отчётом брокера.", 13, Muted)
            }
            if (hasManualPrice) Copy("После изменения сплита проверьте ручные цены. Оценка использует цену в новых единицах.", 13, Muted)
        }
        if (preview?.isFailure == true) ErrorLine(preview.exceptionOrNull()?.message ?: "Проверьте условия сплита.")
        Press(if (editingId == null) "Применить сплит" else "Сохранить сплит", Modifier.fillMaxWidth(), IconId.CHECK,
            enabled = calculation != null && !model.working) {
            calculation?.let {
                focusManager.clearFocus()
                submitted = it.terms
                model.saveStockSplit(portfolio.id, listing, it.terms, editingId)
            }
        }
        if (editingId != null) Press("Отменить редактирование", Modifier.fillMaxWidth(), secondary = true) {
            editingId = null
            date = LocalDate.now().toString()
            before = ""
            after = ""
        }
    }

    Copy("Применённые сплиты", 20, bold = true)
    if (events.isEmpty()) {
        Copy("В этом портфеле ещё нет сплитов по этой бумаге.", 14, Muted)
    } else {
        for (entry in events.sortedByDescending { it.terms.date }) {
            Panel(Modifier.fillMaxWidth()) {
                KeyValue(entry.terms.date.label(), entry.terms.splitRatio())
                Press("Изменить сплит", Modifier.fillMaxWidth(), secondary = true, enabled = !model.working) {
                    fillTerms(entry.terms, entry.id)
                }
                Press("Удалить сплит", Modifier.fillMaxWidth(), danger = true, enabled = !model.working) {
                    removingId = entry.id
                }
            }
        }
    }
    events.firstOrNull { it.id == removingId }?.let { entry ->
        Confirm(
            "Удалить сплит?",
            "${listing.symbol} · ${entry.terms.date.label()} · ${entry.terms.splitRatio()}. Depot пересчитает историю и остаток в портфеле «${portfolio.name}».",
            { removingId = null }, "Удалить",
        ) {
            removingId = null
            if (!model.working) model.deleteStockSplit(entry.id)
        }
    }
}

@Composable
private fun SplitSuggestions(
    data: DepotData,
    portfolioId: String,
    listing: Listing,
    events: List<StockSplit>,
    model: DepotViewModel,
    select: (SplitTerms) -> Unit,
) {
    val marketKey = data.settings.marketKey
    val tiingoKey = data.settings.tiingoKey
    var request by remember(portfolioId, listing.key) { mutableIntStateOf(0) }
    var result by remember(portfolioId, listing.key, marketKey, tiingoKey) { mutableStateOf<Result<List<SplitTerms>>?>(null) }
    LaunchedEffect(portfolioId, listing, marketKey, tiingoKey, request) {
        result = null
        result = try {
            Result.success(model.stockSplits(portfolioId, listing))
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            Result.failure(failure)
        }
    }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Copy("Найденные сплиты", 20, bold = true, modifier = Modifier.weight(1f))
        IconPress(IconId.REFRESH, "Обновить сплиты", enabled = result != null) { request++ }
    }
    val loaded = result
    val suggestions = loaded?.getOrNull().orEmpty()
    val appliedDays = events.mapTo(hashSetOf()) { it.terms.date }
    val available = suggestions.filterNot { it.date in appliedDays }.sortedByDescending(SplitTerms::date)
    when {
        loaded == null -> Copy("Загружаем сплиты…", 13, Muted)
        loaded.isFailure && marketKey.isBlank() && tiingoKey.isBlank() && listing.feed == Feed.TWELVE && !listing.isMoexAlias ->
            Copy("Подключите источник в разделе «Зарубежные котировки» или добавьте сплит вручную.", 13, Muted)
        loaded.isFailure -> {
            val reason = loaded.exceptionOrNull()?.message?.takeIf { it.length < 120 && it.any { char -> char in 'А'..'я' } }
            Copy(listOfNotNull(reason ?: "Данные о сплитах недоступны.", "Событие можно добавить вручную.").joinToString(" "), 13, Muted)
        }
        suggestions.isEmpty() -> Copy("Подходящие события не найдены. Событие можно добавить вручную.", 13, Muted)
        available.isEmpty() -> Copy("Все найденные события уже применены.", 13, Muted)
        else -> for (terms in available) {
            AssetRow(terms.date.label(), "Заполнить условия сплита", terms.splitRatio(), null, IconId.DATE) { select(terms) }
        }
    }
}

private data class SplitPreview(val terms: SplitTerms, val before: BigDecimal, val after: BigDecimal)

private fun Book.splitQuantity(portfolioId: String, listing: Listing): BigDecimal {
    val instrument = instrumentKey(portfolioId, listing)
    return tradeReport(portfolioId).openLots.filter { it.instrumentKey == instrument }.totalShares()
}

private val splitInteger = Regex("[0-9]{1,9}")

private fun String.splitCount(label: String): BigDecimal {
    require(matches(splitInteger)) { "В поле «$label» введите целое число до 9 цифр." }
    return toBigDecimal()
}

private fun BigDecimal.splitInput() = stripTrailingZeros().toPlainString()

private fun SplitTerms.splitRatio() = "${before.splitInput()} → ${after.splitInput()}"
