package ru.depot.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import ru.depot.core.*
import ru.depot.data.DepotData
import ru.depot.data.newId
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

private val listingSaver = listSaver<Listing?, String>(
    save = { listing -> listing?.let {
        listOf(it.symbol, it.name, it.isin, it.currency.name, it.feed.name, it.board, it.category.name,
            it.market)
    } ?: listOf("") },
    restore = { row -> if (row.size == 1) null else
        Listing(row[0], row[1], row[2], Fx.valueOf(row[3]), Feed.valueOf(row[4]), row[5],
            Category.valueOf(row[6]), row[7]) }
)

@Composable
internal fun LotForm(data: DepotData, item: Lot?, portfolio: String?, model: DepotViewModel) {
    val available = data.book.activePortfolios
    if (available.isEmpty()) {
        Copy("Создайте портфель для новых покупок.", 16, Muted)
        Press("Создать портфель", Modifier.fillMaxWidth(), IconId.PLUS) {
            model.replace(Page.PORTFOLIO_FORM, addLot = true)
        }
        return
    }
    var portfolioId by rememberSaveable { mutableStateOf(item?.portfolioId ?: portfolio.orEmpty()) }
    var day by rememberSaveable {
        mutableStateOf(if (item?.legacyCrypto?.purchaseDateKnown == false) "" else (item?.purchased ?: LocalDate.now()).toString())
    }
    PortfolioChoice(available, portfolioId) { portfolioId = it }
    PurchaseEditor(data, item, portfolioId.takeIf { id -> available.any { it.id == id } }, day, { day = it }, model,
        onSave = { model.purchases(listOf(it)) }, onDelete = item?.let { { model.deleteLot(it.id) } })
}

private val batchSaver = listSaver<List<Lot>, String>(
    save = { rows -> listOf(Codec.encodeBook(Book(lots = rows)).decodeToString()) + rows.map(Lot::id) },
    restore = { state ->
        val rows = Codec.book(state.first().encodeToByteArray()).lots.associateBy(Lot::id)
        state.drop(1).map(rows::getValue)
    },
)

@Composable
internal fun PurchaseBatch(
    data: DepotData,
    portfolio: String?,
    scroll: ScrollState,
    editing: String?,
    edit: (String?) -> Unit,
    model: DepotViewModel,
) {
    val available = data.book.activePortfolios
    var portfolioId by rememberSaveable { mutableStateOf(portfolio ?: available.singleOrNull()?.id.orEmpty()) }
    var day by rememberSaveable { mutableStateOf(LocalDate.now().toString()) }
    var rows by rememberSaveable(stateSaver = batchSaver) { mutableStateOf(emptyList<Lot>()) }
    val selectedPortfolio = portfolioId.takeIf { id -> available.any { it.id == id } }

    LaunchedEffect(editing) { if (editing != null) scroll.scrollTo(0) }
    Panel(Modifier.fillMaxWidth()) {
        if (available.isEmpty()) {
            var name by rememberSaveable { mutableStateOf("") }
            Field("Название портфеля", name, { name = it }, limit = 80)
            Press("Создать портфель", Modifier.fillMaxWidth(), IconId.PLUS, secondary = true,
                enabled = name.isNotBlank() && !model.working) {
                model.portfolio(null, name) { portfolioId = it }
            }
        } else PortfolioChoice(available, portfolioId) { portfolioId = it }
        DayField("Дата для всех покупок", day) { day = it }
        if (rows.any { it.purchased.toString() != day }) {
            Copy("Дата применится ко всему списку. Указанные цены сохранены.", 12, Muted)
        }
    }

    if (editing != null) {
        Press("К списку покупок", Modifier.fillMaxWidth(), secondary = true) { edit(null) }
        val item = rows.firstOrNull { it.id == editing }
        key(editing) {
            PurchaseEditor(data, item, selectedPortfolio, day, null, model, onSave = { purchase ->
                rows = if (item == null) rows + purchase else rows.map { if (it.id == purchase.id) purchase else it }
                edit(null)
            }, onDelete = item?.let { removed ->
                { rows = rows.filterNot { it.id == removed.id }; edit(null) }
            })
        }
    } else {
        if (rows.isNotEmpty()) {
            Copy("Покупки в списке · ${rows.size}", 20, bold = true)
            for (row in rows) {
                AssetRow(row.listing.symbol, row.listing.name, row.quantity.unitsFor(row.listing),
                    row.unitCost?.let { amount(it.amount, it.currency) }, row.listing.category.icon()) { edit(row.id) }
            }
        }
        Press("Добавить бумагу", Modifier.fillMaxWidth(), IconId.PLUS, secondary = rows.isNotEmpty(),
            enabled = selectedPortfolio != null && !model.working) { edit("") }
        if (rows.isNotEmpty()) {
            Press("Сохранить все покупки", Modifier.fillMaxWidth(), IconId.CHECK,
                enabled = selectedPortfolio != null && !model.working) {
                if (selectedPortfolio != null) {
                    val date = LocalDate.parse(day)
                    model.purchases(rows.map { it.copy(portfolioId = selectedPortfolio, purchased = date) })
                }
            }
        }
    }
}

@Composable
internal fun PortfolioChoice(available: List<Portfolio>, selected: String, change: (String) -> Unit) {
    val names = available.associate { it.id to it.name }
    Choice("Портфель", selected, available.map(Portfolio::id), { names[it] ?: "Выберите портфель" }, change)
}

@Composable
private fun PurchaseEditor(
    data: DepotData,
    item: Lot?,
    portfolioId: String?,
    date: String,
    onDateChange: ((String) -> Unit)?,
    model: DepotViewModel,
    onSave: (Lot) -> Unit,
    onDelete: (() -> Unit)?,
) {
    var listing by rememberSaveable(stateSaver = listingSaver) { mutableStateOf(item?.listing) }
    var units by rememberSaveable { mutableStateOf(item?.quantity.input()) }
    var price by rememberSaveable { mutableStateOf(item?.unitCost?.amount.input()) }
    var fee by rememberSaveable { mutableStateOf(item?.fee.input()) }
    val previousSplit = item?.let { data.book.splitsFor(it.portfolioId, it.listing).lastOrNull()?.terms?.date }
    val heldManualPrice = item?.manualPrice?.takeIf { item.matchingManualPrice(previousSplit) == null }
    var manualPrice by rememberSaveable(item?.id, previousSplit) { mutableStateOf(item?.matchingManualPrice(previousSplit)?.amount.input()) }
    var debt by rememberSaveable { mutableStateOf(item?.debt?.amount.input()) }
    var debtFx by rememberSaveable { mutableStateOf(item?.debt?.currency ?: listing?.currency ?: data.settings.currency) }
    var error by rememberSaveable { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf(false) }
    var linking by remember { mutableStateOf(false) }
    var linkMessage by rememberSaveable { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val recordId = rememberSaveable { item?.id ?: newId() }
    val selected = listing
    if (selected == null) {
        Lookup(data.settings.currency, model) { value ->
            listing = value
            if (debt.isBlank()) debtFx = value.currency
            error = ""
            linkMessage = ""
        }
    } else {
        val crypto = selected.category == Category.CRYPTO
        val unit = if (crypto) "монету" else "бумагу"
        val legacy = item?.legacyCrypto?.takeIf { crypto }
        val allowUnknownCost = crypto || item != null && item.unitCost == null
        val lastSplit = portfolioId?.let { data.book.splitsFor(it, selected).lastOrNull()?.terms?.date }
        Panel(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Tile(selected.category.icon())
                Column(Modifier.weight(1f)) {
                    Copy(selected.symbol, 19, bold = true)
                    Copy(selected.name, 13, Muted)
                }
                Tag(selected.currency.name)
            }
            Copy(listOf(feedName(selected.feed), selected.board, selected.isin).filter { it.isNotBlank() }.joinToString(" · "), 12, Muted)
            if (selected.feed == Feed.MANUAL && selected.canLookUpMoex) {
                Press(if (linking) "Проверяем котировку…" else "Подключить котировки Мосбиржи", Modifier.fillMaxWidth(),
                    secondary = true, enabled = !linking && !model.working) {
                    scope.launch {
                        linking = true
                        linkMessage = ""
                        try {
                            val linked = model.linkMoex(selected)
                            if (linked == null) linkMessage = "Пока не удалось подтвердить котировку этой бумаги."
                            else {
                                listing = linked
                                linkMessage = "${linked.symbol} · ${linked.board}. Сохраните покупку, чтобы подключить котировки."
                            }
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (_: Exception) {
                            linkMessage = "Мосбиржа сейчас недоступна. Попробуйте ещё раз позже."
                        } finally {
                            linking = false
                        }
                    }
                }
            }
            if (linkMessage.isNotBlank()) Copy(linkMessage, 12, Muted)
            Press(if (crypto) "Сменить инструмент" else "Выбрать другую бумагу", Modifier.fillMaxWidth(),
                secondary = true, enabled = !linking) {
                listing = null
                price = ""
                manualPrice = ""
                fee = ""
                linkMessage = ""
            }
        }
        Panel(Modifier.fillMaxWidth()) {
            if (onDateChange != null) DayField("Дата покупки", date, optional = legacy?.purchaseDateKnown == false,
                update = onDateChange)
            item?.quantityAsOf?.let { KeyValue("Количество на дату", it.label()) }
            val quantityLabel = if (crypto) "Количество монет" else "Количество"
            NumberField(quantityLabel, units, { units = it }, limit = if (crypto) 51 else 32)
            val priceLabel = if (crypto) "Цена покупки за монету" else "Цена за бумагу"
            NumberField("$priceLabel · ${selected.currency.name}", price, { price = it },
                if (allowUnknownCost) "Можно оставить пустой" else "")
            if (item?.quantityAsOf?.toString()?.let { it != date } == true) {
                Copy("Укажите цену покупки в пересчёте на единицу из снимка количества.", 12, Muted)
            } else {
                HistoricalPriceHint(selected, date, model) { price = it; error = "" }
            }
            NumberField("Комиссия · ${selected.currency.name}", fee, { fee = it }, "Необязательно")
            val lastKnown = data.market.quotes[selected.key]
            if (lastKnown != null) {
                Copy("${feedName(selected.feed)} за ${lastKnown.day.label()} · ${amount(lastKnown.money.amount, lastKnown.money.currency)}", 12, Muted)
            }
            NumberField(
                "${if (lastSplit == null) "Ручная цена за $unit" else "Ручная цена после сплита"} · ${selected.currency.name}",
                manualPrice, { manualPrice = it },
                if (selected.feed != Feed.MANUAL) "Если поле пустое, используется котировка"
                else if (price.isNotBlank()) "Если поле пустое, используется цена покупки" else "Необязательно",
            )
            if (heldManualPrice != null && item?.listing == selected) {
                Copy("Прежняя ручная цена (${amount(heldManualPrice.amount, heldManualPrice.currency)}) приостановлена до обновления.", 12, Muted)
            }
        }
        if (legacy != null) {
            Panel(Modifier.fillMaxWidth()) {
                Copy("Перенесено из имущества", 15, bold = true)
                if (legacy.storage.isNotBlank()) KeyValue("Место хранения", legacy.storage)
                legacy.pricedOn?.let { KeyValue("Дата оценки при переносе", it.label()) }
                if (legacy.note.isNotBlank()) Copy(legacy.note, 13, Muted)
            }
        }
        DebtPanel(debt, { debt = it }, debtFx) { debtFx = it }
        ErrorLine(error)
        val saveLabel = when {
            onDateChange != null -> "Сохранить покупку"
            item != null -> "Сохранить строку"
            else -> "Добавить в список"
        }
        Press(saveLabel, Modifier.fillMaxWidth(), IconId.CHECK, enabled = !model.working && !linking) {
            try {
                require(portfolioId != null) { "Выберите портфель" }
                val count = if (crypto) units.number("Количество монет", 18, 32) else units.number("Количество")
                require(count.signum() > 0) { "Количество должно быть больше нуля" }
                val priceDigits = if (crypto) 18 else 8
                val purchase = if (price.isBlank() && allowUnknownCost) null else {
                    val cost = price.number("Цена покупки", priceDigits)
                    require(item?.unitCost?.amount?.signum() == 0 || cost.signum() > 0) { "Цена покупки должна быть больше нуля" }
                    Money(cost, selected.currency)
                }
                val commission = if (fee.isBlank()) BigDecimal.ZERO else fee.number("Комиссия")
                val enteredPrice = manualPrice.takeIf { it.isNotBlank() }?.let { Money(it.number("Ручная цена", priceDigits), selected.currency) }
                val previousPrice = heldManualPrice.takeIf { item?.listing == selected }
                onSave(Lot(recordId, portfolioId, selected, count, purchase, commission,
                    if (date.isBlank() && legacy?.purchaseDateKnown == false) checkNotNull(item).purchased else LocalDate.parse(date),
                    debt.debt(debtFx), enteredPrice ?: previousPrice, quantityAsOf = item?.quantityAsOf,
                    manualPriceUnitsDate = if (enteredPrice != null) lastSplit else item?.manualPriceUnitsDate.takeIf { previousPrice != null },
                    time = item?.time, legacyCrypto = legacy?.copy(purchaseDateKnown = date.isNotBlank())))
                error = ""
            } catch (failure: IllegalArgumentException) {
                error = failure.message ?: "Проверьте параметры покупки"
            }
        }
    }
    if (item != null && onDelete != null) {
        val label = if (onDateChange == null) "Убрать из списка" else "Удалить покупку"
        Press(label, Modifier.fillMaxWidth(), danger = true, enabled = !model.working) { confirm = true }
        if (confirm) Confirm("$label?", item.listing.name, { confirm = false }) {
            confirm = false
            onDelete()
        }
    }
}

@Composable
private fun HistoricalPriceHint(listing: Listing, date: String, model: DepotViewModel, apply: (String) -> Unit) {
    if (listing.feed == Feed.MANUAL) return
    var result by remember(listing, date) { mutableStateOf<Quote?>(null) }
    var loading by remember(listing, date) { mutableStateOf(true) }
    LaunchedEffect(listing, date) {
        try {
            result = model.historicalClose(listing, LocalDate.parse(date))
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            result = null
        } finally {
            loading = false
        }
    }
    val quote = result
    if (quote == null) {
        Copy(if (loading) "Загружаем цену на дату покупки…" else "Биржевая цена на эту дату недоступна.", 12, Muted)
    } else {
        val rounded = quote.money.amount.setScale(8, RoundingMode.HALF_UP).stripTrailingZeros()
        val input = rounded.input().takeIf { runCatching { it.number("Цена").signum() > 0 }.getOrDefault(false) }
        if (input != null) {
            Copy("Закрытие ${quote.day.label()} · ${decimal(rounded, 8)} ${listing.currency.sign}", 13, Moss, bold = true)
            Press("Подставить цену", Modifier.fillMaxWidth(), secondary = true) { apply(input) }
        }
    }
}
