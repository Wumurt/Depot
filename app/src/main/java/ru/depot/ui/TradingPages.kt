package ru.depot.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ru.depot.core.*
import ru.depot.data.DepotData
import ru.depot.data.newId
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalTime

@Composable
internal fun PortfolioPage(data: DepotData, model: DepotViewModel, id: String?) {
    val portfolio = data.book.activePortfolios.firstOrNull { it.id == id }
    if (portfolio == null) {
        Copy("Портфель недоступен", 20, bold = true)
        return
    }
    val fx = data.settings.currency
    val report = remember(data.book, id) { data.book.tradeReport(id) }
    val result = remember(data.book, data.market, fx, id) { analyze(data.book, data.market, fx, id) }
    val holdings = remember(report, data.market) { portfolioHoldings(report, data.market) }
    val performance = remember(report, data.market, fx) { portfolioReturn(report, data.market, fx) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Copy(portfolio.name, 29, bold = true, modifier = Modifier.weight(1f))
        IconPress(IconId.EDIT, "Настройки портфеля") { model.go(Page.PORTFOLIO_FORM, id) }
        IconPress(IconId.REFRESH, "Обновить котировки", onClick = model::refresh)
    }
    Panel(Modifier.fillMaxWidth()) {
        Copy("Стоимость портфеля", 13, Muted)
        FittedAmount(valuation(result.gross, fx, result.missingValues, result.assetItems), preferredSize = 30)
        if (performance.total > 0) PortfolioReturnLine(performance, fx)
        if (result.debt.signum() > 0 || result.missingDebts > 0) {
            KeyValue("Долги по бумагам", valuation(result.debt, fx, result.missingDebts, 0, net = true))
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Press("Купить", Modifier.weight(1f), IconId.PLUS) { model.go(Page.LOT_FORM, portfolio = id) }
        Press("Продать", Modifier.weight(1f), secondary = true, enabled = holdings.isNotEmpty()) {
            model.go(Page.SALE_FORM, portfolio = id)
        }
    }
    MarketDataLink(data, model, id)
    Press("История операций", Modifier.fillMaxWidth(), IconId.DOCUMENT, secondary = true) { model.go(Page.OPERATIONS, id) }
    Press("Аналитика", Modifier.fillMaxWidth(), IconId.CHART, secondary = true) { model.go(Page.ANALYTICS, id) }
    Coverage(result, data) { model.go(Page.QUOTE_ISSUES, id) }
    Copy("Позиции", 20, bold = true)
    if (holdings.isEmpty()) Copy("В портфеле нет открытых позиций.", 14, Muted)
    val sorted = holdings.sortedWith(compareByDescending<Holding> { holding ->
        holding.value?.let { data.market.rates.convert(it, holding.listing.currency, fx) }
    }.thenBy { it.listing.symbol })
    for (holding in sorted) {
        val value = holding.valueLabel(data.market.rates, fx)
        val caption = buildList {
            add(holding.quantity.unitsFor(holding.listing))
            holding.quote?.let { add(unitAmount(it.money.amount, it.money.currency)) }
        }.joinToString(" · ")
        val change = holding.returnIn(data.market.rates, fx)
        AssetRow(
            holding.listing.symbol, "${holding.listing.name}\n$caption", value,
            change?.let { it.amount?.let { gain -> signed(gain, fx) } ?: "—" },
            holding.listing.category.icon(),
            detailColor = change?.amount?.let { changeColor(it) },
            extraDetail = change?.let { it.percent?.let(::signedPercent) ?: "—" },
            extraDetailColor = change?.percent?.let { changeColor(it) } ?: Muted,
        ) {
            model.go(Page.HOLDING, holding.lots.first().open.lot.id, id, security = holding.key)
        }
    }
    Press("Добавить несколько бумаг", Modifier.fillMaxWidth(), IconId.DOCUMENT, secondary = true) {
        model.go(Page.LOT_BATCH, portfolio = id)
    }
    Press("Импорт из файла", Modifier.fillMaxWidth(), IconId.DOWNLOAD, secondary = true) { model.go(Page.LOT_IMPORT, portfolio = id) }
    Press("Импорт брокерского отчёта", Modifier.fillMaxWidth(), IconId.DOCUMENT, secondary = true) {
        model.go(Page.BROKER_IMPORT, portfolio = id)
    }
}

private fun Holding.valueLabel(rates: Rates, displayCurrency: Fx): String {
    val native = value ?: return "—"
    val converted = rates.convert(native, listing.currency, displayCurrency)
    val formatted = if (converted == null) amount(native, listing.currency) else amount(converted, displayCurrency)
    return if (hasEstimates) "≈ $formatted" else formatted
}

@Composable
internal fun HoldingPage(data: DepotData, portfolioId: String?, lotId: String?, security: String?, model: DepotViewModel) {
    val holding = remember(data.book, data.market, portfolioId, lotId, security) {
        val holdings = portfolioHoldings(data.book.tradeReport(portfolioId), data.market)
        holdings.firstOrNull { group -> group.lots.any { it.open.lot.id == lotId } }
            ?: holdings.firstOrNull { it.key == security }
    }
    if (holding == null || portfolioId == null) {
        Copy("Открытая позиция не найдена", 19, bold = true)
        return
    }
    val fx = holding.listing.currency
    val displayCurrency = data.settings.currency
    Copy(holding.listing.symbol, 32, bold = true)
    Copy(holding.listing.name, 14, Muted)
    Panel(Modifier.fillMaxWidth()) {
        KeyValue("Количество", holding.quantity.unitsFor(holding.listing))
        KeyValue("Стоимость позиции", holding.valueLabel(data.market.rates, displayCurrency))
        KeyValue("Себестоимость остатка", holding.cost?.let { amount(it, fx) } ?: "—")
        KeyValue("Средняя себестоимость", holding.cost?.let {
            unitAmount(it.divide(holding.quantity, java.math.MathContext.DECIMAL64), fx)
        } ?: "—")
        holding.returnIn(data.market.rates, displayCurrency)?.let { change ->
            KeyValue("Нереализованный результат", change.amount?.let { signed(it, displayCurrency) } ?: "—",
                change.amount?.let { changeColor(it) } ?: Muted)
            KeyValue("Изменение, %", change.percent?.let(::signedPercent) ?: "—",
                change.percent?.let { changeColor(it) } ?: Muted)
        }
        val quote = holding.quote
        if (quote != null) {
            KeyValue("Котировка за единицу", unitAmount(quote.money.amount, fx))
            Copy(quote.originAndDate(), 13, Muted)
        }
    }
    Press(if (holding.listing.category == Category.CRYPTO) "Продать монеты" else "Продать бумагу", Modifier.fillMaxWidth(), IconId.UPLOAD) {
        model.go(Page.SALE_FORM, portfolio = portfolioId, security = holding.key)
    }
    Press("История операций", Modifier.fillMaxWidth(), IconId.DOCUMENT, secondary = true) {
        model.go(Page.OPERATIONS, portfolioId, security = holding.key)
    }
    if (holding.listing.category != Category.BOND && holding.listing.category != Category.CRYPTO) {
        val count = data.book.splitsFor(portfolioId, holding.listing).size
        val label = if (count == 0) "Сплиты и консолидации" else "Сплиты и консолидации · $count"
        Press(label, Modifier.fillMaxWidth(), IconId.DATE, secondary = true) {
            model.go(Page.SPLITS, holding.lots.first().open.lot.id, portfolioId, security = holding.key)
        }
    }
    Copy("Открытые покупки", 20, bold = true)
    for (priced in holding.lots) {
        val lot = priced.open.lot
        val status = when {
            priced.position.estimated -> "Оценка по цене покупки"
            priced.position.amount == null -> "Цена неизвестна"
            priced.position.manual -> "Ручная оценка"
            else -> feedName(lot.listing.feed)
        }
        val dateLabel = if (lot.legacyCrypto?.purchaseDateKnown == false) "Перенесённый остаток" else lot.purchased.label()
        AssetRow(dateLabel, status, priced.open.remainingQuantity.unitsFor(lot.listing),
            priced.open.unitCost?.let { unitAmount(it, fx) }, IconId.DOCUMENT) {
            model.go(Page.LOT_FORM, lot.id, portfolioId)
        }
    }
}

private enum class OperationsFilter(val title: String) { ALL("Все"), BUYS("Покупки"), SALES("Продажи"), CASH("Выплаты и комиссии") }

private data class OperationRow(
    val lot: Lot?, val sale: SaleResult?, val date: LocalDate, val split: StockSplit? = null, val cash: CashOperation? = null,
) {
    val time get() = lot?.time ?: sale?.sale?.time ?: cash?.time
    val label get() = listOfNotNull(date.label(), time?.toString()).joinToString(" · ")
}

@Composable
internal fun OperationsPage(data: DepotData, portfolioId: String?, security: String?, model: DepotViewModel) {
    val portfolio = data.book.activePortfolios.firstOrNull { it.id == portfolioId }
    if (portfolio == null) {
        Copy("Портфель недоступен", 20, bold = true)
        return
    }
    val report = remember(data.book, portfolioId) { data.book.tradeReport(portfolio.id) }
    val rows = remember(data.book, report, security, portfolio.id) {
        val buys = data.book.activeLots.filter {
            it.portfolioId == portfolio.id && (security == null || data.book.instrumentKey(portfolio.id, it.listing) == security)
        }.map { OperationRow(it, null, it.purchased) }
        val sales = report.sales.filter { security == null || it.instrumentKey == security }.map { OperationRow(null, it, it.sale.date) }
        val splits = data.book.splitsForPortfolio(portfolio.id).filter {
            security == null || data.book.instrumentKey(portfolio.id, it.listing) == security
        }.map { OperationRow(null, null, it.terms.date, it) }
        val cash = data.book.activeCashOperations.filter { payment ->
            payment.portfolioId == portfolio.id && (security == null || payment.listing?.let {
                data.book.instrumentKey(portfolio.id, it) == security
            } == true)
        }.map { OperationRow(null, null, it.date, cash = it) }
        (sales + buys + splits + cash).sortedWith(compareByDescending<OperationRow> { it.date }.thenByDescending {
            it.time ?: if (it.sale != null) LocalTime.MAX else LocalTime.MIN
        })
    }
    var filter by rememberSaveable { mutableStateOf(OperationsFilter.ALL) }
    var page by rememberSaveable { mutableIntStateOf(0) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    Copy(portfolio.name, 26, bold = true)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (item in OperationsFilter.entries.filter { it != OperationsFilter.CASH }) {
            Press(item.title, Modifier.weight(1f), secondary = filter != item) { filter = item; page = 0 }
        }
    }
    if (rows.any { it.cash != null }) Press(OperationsFilter.CASH.title, Modifier.fillMaxWidth(), secondary = filter != OperationsFilter.CASH) {
        filter = OperationsFilter.CASH
        page = 0
    }
    val visible = rows.filter {
        when (filter) {
            OperationsFilter.ALL -> true
            OperationsFilter.BUYS -> it.lot != null
            OperationsFilter.SALES -> it.sale != null
            OperationsFilter.CASH -> it.cash != null
        }
    }
    if (visible.isEmpty()) Copy("Нет операций в этой выборке.", 14, Muted)
    val pageSize = 36
    val lastPage = ((visible.size - 1) / pageSize).coerceAtLeast(0)
    val selectedPage = page.coerceIn(0, lastPage)
    val start = selectedPage * pageSize
    val end = minOf(visible.size, start + pageSize)
    if (lastPage > 0) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconPress(IconId.BACK, "Предыдущие операции", enabled = selectedPage > 0) { page = selectedPage - 1 }
        Copy("${start + 1}–$end из ${visible.size}", 13, Muted, modifier = Modifier.weight(1f))
        IconPress(IconId.RIGHT, "Следующие операции", enabled = selectedPage < lastPage) { page = selectedPage + 1 }
    }
    for (row in visible.subList(start, end)) {
        val lot = row.lot
        val split = row.split
        val cash = row.cash
        if (cash != null) {
            val value = if (cash.kind.isExpense) cash.money.amount.negate() else cash.money.amount
            val detail = listOfNotNull(cash.listing?.symbol, row.label).joinToString(" · ")
            AssetRow(cash.kind.title, detail, signed(value, cash.money.currency), null, IconId.BANK,
                if (cash.kind.isExpense) Rust else PositiveChange) { deleting = cash.id }
        } else if (split != null) {
            val type = if (split.terms.before > split.terms.after) "Консолидация" else "Сплит"
            val ratio = "${decimal(split.terms.before, 0)} → ${decimal(split.terms.after, 0)}"
            AssetRow(split.listing.symbol, "$type · ${row.date.label()}", ratio, null, IconId.DATE) {
                model.go(Page.SPLITS, portfolio = portfolio.id, security = data.book.instrumentKey(portfolio.id, split.listing))
            }
        } else if (lot != null) {
            val fx = lot.listing.currency
            val paid = lot.unitCost?.let { amount(it.amount.multiply(lot.quantity).add(lot.fee), fx) } ?: "—"
            val operation = if (lot.legacyCrypto?.purchaseDateKnown == false) "Перенесённый остаток" else "Покупка · ${row.label}"
            AssetRow(lot.listing.symbol, "$operation\n${lot.quantity.unitsFor(lot.listing)}", paid,
                lot.unitCost?.let { unitAmount(it.amount, fx) }, IconId.DOWNLOAD) { model.go(Page.LOT_FORM, lot.id, portfolio.id) }
        } else {
            val result = checkNotNull(row.sale)
            val sale = result.sale
            val state = if (result.unmatchedQuantity.signum() > 0) "\nНе покрыто покупками: ${decimal(result.unmatchedQuantity, 8)} шт." else ""
            AssetRow(sale.listing.symbol, "Продажа · ${row.label}\n${result.executedQuantity.unitsFor(sale.listing)}$state",
                signed(result.netProceeds, sale.listing.currency), result.realizedProfit?.let { "Результат ${signed(it, sale.listing.currency)}" },
                IconId.UPLOAD, detailColor = result.realizedProfit?.let { changeColor(it) }) { model.go(Page.SALE_FORM, sale.id, portfolio.id) }
        }
    }
    rows.mapNotNull(OperationRow::cash).firstOrNull { it.id == deleting }?.let { payment ->
        Confirm("Удалить операцию?", "${payment.kind.title} · ${amount(payment.money.amount, payment.money.currency)}",
            { deleting = null }, "Удалить") {
            deleting = null
            model.deleteCashOperation(payment.id)
        }
    }
}

@Composable
internal fun SaleForm(data: DepotData, id: String?, portfolioId: String?, security: String?, model: DepotViewModel) {
    val portfolio = data.book.activePortfolios.firstOrNull { it.id == portfolioId }
    val item = data.book.activeSales.firstOrNull { it.id == id && it.portfolioId == portfolioId }
    if (portfolio == null || id != null && item == null) {
        Copy("Операция недоступна", 20, bold = true)
        return
    }
    val options = remember(data.book, portfolio.id) {
        val listings = data.book.activeLots.filter { it.portfolioId == portfolio.id }.map(Lot::listing) +
            data.book.activeSales.filter { it.portfolioId == portfolio.id }.map(Sale::listing)
        listings.associateBy { data.book.instrumentKey(portfolio.id, it) }.toList().sortedBy { it.second.symbol }.toMap()
    }
    val recordId = rememberSaveable { item?.id ?: newId() }
    var chosen by rememberSaveable { mutableStateOf(item?.let { data.book.instrumentKey(portfolio.id, it.listing) } ?: security ?: options.keys.singleOrNull().orEmpty()) }
    var date by rememberSaveable { mutableStateOf((item?.date ?: LocalDate.now()).toString()) }
    var count by rememberSaveable { mutableStateOf(item?.quantity.input()) }
    var price by rememberSaveable { mutableStateOf(item?.unitPrice?.amount.input()) }
    var fee by rememberSaveable { mutableStateOf(item?.fee.input()) }
    var error by rememberSaveable { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf(false) }
    val listing = options[chosen]
    Panel(Modifier.fillMaxWidth()) {
        Choice("Инструмент", chosen, options.keys.toList(), { options[it]?.let { paper -> "${paper.symbol} · ${paper.name}" } ?: "Выберите бумагу" }) {
            if (it != chosen) { price = ""; fee = "" }
            chosen = it
        }
        DayField("Дата продажи", date) { date = it }
        NumberField("Количество", count, { count = it }, limit = if (listing?.category == Category.CRYPTO) 51 else 32)
        if (listing != null && data.book.splitsFor(portfolio.id, listing).any { it.terms.before > it.terms.after }) {
            Copy("Чтобы закрыть дробный остаток, введите показанное количество с точностью до 12 знаков. Для остатка меньше 0,000000000001 введите 0,000000000001.", 12, Muted)
        }
        val unit = if (listing?.category == Category.CRYPTO) "монету" else "бумагу"
        NumberField("Цена продажи за $unit${listing?.let { " · ${it.currency.name}" }.orEmpty()}", price, { price = it })
        NumberField("Комиссия${listing?.let { " · ${it.currency.name}" }.orEmpty()}", fee, { fee = it }, "Необязательно")
    }
    ErrorLine(error)
    Press("Сохранить продажу", Modifier.fillMaxWidth(), IconId.CHECK, enabled = listing != null && !model.working) {
        try {
            val paper = requireNotNull(listing) { "Выберите бумагу" }
            val crypto = paper.category == Category.CRYPTO
            val size = if (crypto) count.number("Количество", 18, 32) else count.number("Количество", 12)
            require(size.signum() > 0) { "Количество должно быть больше нуля" }
            val rate = price.number("Цена продажи", if (crypto) 18 else 8)
            require(rate.signum() > 0) { "Цена продажи должна быть больше нуля" }
            val commission = if (fee.isBlank()) BigDecimal.ZERO else fee.number("Комиссия")
            model.sale(Sale(recordId, portfolio.id, paper, size, Money(rate, paper.currency), commission, LocalDate.parse(date), time = item?.time))
            error = ""
        } catch (failure: IllegalArgumentException) {
            error = failure.message ?: "Проверьте данные продажи"
        }
    }
    if (item != null) {
        Press("Удалить продажу", Modifier.fillMaxWidth(), danger = true, enabled = !model.working) { confirm = true }
        if (confirm) Confirm("Удалить продажу?", item.listing.name, { confirm = false }, "Удалить") {
            confirm = false
            model.deleteSale(item.id)
        }
    }
}

private fun unitAmount(value: BigDecimal, fx: Fx) = "${decimal(value, 6)} ${fx.sign}"
