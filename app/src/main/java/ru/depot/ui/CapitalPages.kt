package ru.depot.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import ru.depot.core.*
import ru.depot.data.DepotData
import java.math.BigDecimal
import java.math.MathContext

@Composable
internal fun DebtBreakdown(entries: List<ValuationLine>, data: DepotData, model: DepotViewModel) {
    Copy("Из чего состоят долги", 19, bold = true)
    if (entries.isEmpty()) Copy("Остатков долга нет.", 14, Muted)
    for (entry in entries.sortedByDescending { it.converted(data) }) {
        val value = entry.converted(data)?.let { amount(it, data.settings.currency) }
            ?: entry.amount?.let { amount(it, entry.currency) } ?: "—"
        ValuationRow(entry, value, model)
    }
}

@Composable
internal fun AssetBreakdown(data: DepotData, sort: AssetSort, onSort: (AssetSort) -> Unit, model: DepotViewModel) {
    val fx = data.settings.currency
    val items = remember(data.book, data.market, fx) { overviewAssets(data.book, data.market, fx) }
    Copy("Из чего состоят активы", 19, bold = true)
    if (items.isEmpty()) {
        Copy("Активов пока нет.", 14, Muted)
        return
    }

    Choice("Сортировка", sort, AssetSort.entries, AssetSort::title, onSort)
    var expanded by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val sorted = remember(items, sort) { sort.sorted(items, OverviewAsset::title) { it.value.amount } }
    for (item in sorted) {
        when (item) {
            is OverviewAsset.Separate -> {
                val entry = item.entry
                val value = item.value.amount?.let { amount(it, fx) } ?: entry.amount?.let { amount(it, entry.currency) } ?: "—"
                key(entry.ref) { ValuationRow(entry, value, model) }
            }
            is OverviewAsset.PortfolioRow -> key(item.portfolio.id) {
                val id = item.portfolio.id
                val open = id in expanded
                PortfolioBreakdown(item, fx, sort, open, model) { expanded = if (open) expanded - id else expanded + id }
            }
        }
    }
}

@Composable
internal fun PortfolioBreakdown(
    item: OverviewAsset.PortfolioRow, fx: Fx, sort: AssetSort, expanded: Boolean,
    model: DepotViewModel, actions: (@Composable () -> Unit)? = null, onToggle: () -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Panel(Modifier.fillMaxWidth().semantics { stateDescription = if (expanded) "Развёрнут" else "Свёрнут" }, onClick = onToggle) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Tile(IconId.WALLET)
                Column(Modifier.weight(1f)) {
                    Copy(item.title, 16, bold = true)
                    val count = item.positions.size
                    Copy("$count ${plural(count, "бумага", "бумаги", "бумаг")}", 12, Muted)
                }
                Copy(item.formatted(fx), 13, bold = true, mono = true)
                Mark(if (expanded) IconId.UP else IconId.DOWN, Muted, 18)
            }
        }
        actions?.invoke()
        if (expanded) Column(Modifier.fillMaxWidth().padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val positions = remember(item.positions, sort) {
                sort.sorted(item.positions, { it.holding.listing.symbol }) { it.value.amount }
            }
            for (position in positions) key(position.holding.key) {
                val holding = position.holding
                val value = if (position.value.amount == null) position.nativeValue.formatted(holding.listing.currency)
                    else position.value.formatted(fx)
                AssetRow(holding.listing.symbol, "${holding.listing.name}\n${holding.quantity.unitsFor(holding.listing)}",
                    value, null, holding.listing.category.icon()) {
                    model.go(Page.HOLDING, holding.lots.first().open.lot.id, item.portfolio.id, security = holding.key)
                }
            }
        }
    }
}

@Composable
private fun ValuationRow(entry: ValuationLine, value: String, model: DepotViewModel) {
    AssetRow(entry.title, entry.detail, value, null, entry.category?.icon() ?: IconId.DOCUMENT) {
        when (entry.ref.kind) {
            AssetKind.LOT -> model.go(Page.LOT_FORM, entry.ref.id, entry.portfolioId)
            AssetKind.PROPERTY -> model.go(Page.PROPERTY_FORM, entry.ref.id)
            AssetKind.ACCOUNT -> model.go(Page.ACCOUNT_DETAILS, entry.ref.id)
        }
    }
}

internal fun OverviewAsset.PortfolioRow.formatted(fx: Fx): String =
    valueForCurrency(fx).let { (value, currency) -> value.formatted(currency) }

internal fun OverviewValue.formatted(fx: Fx): String = amount?.let { (if (approximate) "≈ " else "") + amount(it, fx) } ?: "—"

@Composable
internal fun QuoteIssuesPage(data: DepotData, portfolioId: String?, model: DepotViewModel, missingCosts: Boolean = false) {
    val rows = remember(data.book, data.market, portfolioId, missingCosts) {
        val report = data.book.tradeReport(portfolioId)
        if (missingCosts) report.openLots.filter { it.remainingBasis == null }.map { PricedLot(it, it.position(data.market)) }
        else quoteIssues(report, data.market)
    }
    val portfolios = data.book.activePortfolios.associateBy(Portfolio::id)
    if (rows.isEmpty()) {
        Copy(if (missingCosts) "Цены покупки заполнены." else "Все позиции оценены.", 16, Muted)
        return
    }
    for (row in rows) {
        val lot = row.open.lot
        val status = when {
            missingCosts -> "Цена покупки не указана"
            row.position.estimated -> "Оценка по цене покупки"
            else -> "Цена неизвестна"
        }
        val portfolio = portfolios[lot.portfolioId]?.name
        val details = listOfNotNull(portfolio.takeIf { portfolioId == null }, lot.purchased.label(), status).joinToString(" · ")
        AssetRow(lot.listing.symbol, "$details\n${lot.listing.name}",
            row.position.amount?.let { amount(it, lot.listing.currency) } ?: "—", null, lot.listing.category.icon()) {
            model.go(Page.LOT_FORM, lot.id, lot.portfolioId)
        }
    }
}

@Composable
internal fun CapitalAnalysisPage(data: DepotData, portfolioId: String?, model: DepotViewModel) {
    val book = data.book
    val market = data.market
    val portfolio = book.activePortfolios.firstOrNull { it.id == portfolioId }
    if (portfolioId != null && portfolio == null) {
        Copy("Портфель недоступен", 19, bold = true)
        return
    }
    val parts = remember(book, market, portfolioId) { balanceParts(book, market, portfolioId) }
    val fx = remember(parts, market.rates, data.settings.currency) {
        analyticsCurrency(parts.assets + parts.debts, market.rates, data.settings.currency)
    }
    val result = remember(book, market, fx, portfolioId) { analyze(book, market, fx, portfolioId) }
    val report = remember(book, portfolioId) { book.tradeReport(portfolioId) }
    val performance = remember(report, market, fx) { portfolioReturn(report, market, fx) }

    Copy(portfolio?.name ?: "Весь капитал", 29, bold = true)
    Panel(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Copy(if (portfolio == null) "Стоимость активов" else "Открытые позиции", 13, Muted, modifier = Modifier.weight(1f))
            Tag(fx.name)
        }
        FittedAmount(valuation(result.gross, fx, result.missingValues, result.assetItems), preferredSize = 30)
        if (portfolio != null) {
            KeyValue("Себестоимость остатка", valuation(result.cost, fx, result.missingCosts, result.assetItems))
            PortfolioReturnLine(performance, fx, showDetails = true)
        }
        if (portfolio == null || parts.debts.isNotEmpty()) {
            KeyValue("Долги", valuation(result.debt, fx, result.missingDebts, parts.debts.size))
            KeyValue(if (portfolio == null) "Чистый капитал" else "Чистая стоимость",
                valuation(result.net, fx, result.missingValues + result.missingDebts, result.items, net = true))
        }
    }
    if (portfolio != null) PortfolioValueChart(data, portfolio.id, model)
    Coverage(result, data) { model.go(Page.QUOTE_ISSUES, portfolioId) }
    if (portfolio != null && performance.missingBasis > 0) {
        Press("Заполнить цены покупки", Modifier.fillMaxWidth(), IconId.EDIT, secondary = true) {
            model.go(Page.PURCHASE_COSTS, portfolioId)
        }
    }
    AssetAllocation(result, fx)
    if (parts.assets.isNotEmpty()) {
        val currencies = remember(parts, market.rates, fx) {
            capitalDistribution(parts.assets, market.rates, fx, ValuationLine::currency)
        }
        DistributionCard("Валюты активов", currencies, fx, Fx::name)
    }
    if (portfolio == null) {
        if (parts.assets.isNotEmpty()) CapitalSources(book, market.rates, parts.assets, fx)
        DebtAnalysis(data, parts, result, fx, model)
    } else if (parts.assets.isNotEmpty()) {
        PositionsDistribution(book, portfolio.id, parts.assets, market.rates, fx)
    }
    if (portfolio != null || report.openLots.isNotEmpty() || report.sales.isNotEmpty()) {
        SecuritiesResults(report, performance, market.rates, fx, portfolioId, model)
    }
}

@Composable
internal fun OverviewAllocation(data: DepotData, summary: Summary, scope: SummaryScope, previewSize: Int = 3) {
    val preferred = data.settings.currency
    val fx = remember(data.book, data.market, summary, preferred, scope) {
        if (summary.missingValues == 0) preferred else {
            val assets = balanceParts(data.book, data.market).assets.filter {
                when (scope) {
                    SummaryScope.ALL -> true
                    SummaryScope.PROPERTY -> it.ref.kind == AssetKind.PROPERTY
                    SummaryScope.ACCOUNTS -> it.ref.kind == AssetKind.ACCOUNT
                }
            }
            analyticsCurrency(assets, data.market.rates, preferred)
        }
    }
    val distributionSummary = remember(data.book, data.market, summary, preferred, scope, fx) {
        if (fx == preferred) summary else analyze(data.book, data.market, fx, scope = scope)
    }
    AssetAllocation(distributionSummary, fx, previewSize)
}

@Composable
private fun AssetAllocation(summary: Summary, fx: Fx, previewSize: Int = 3) {
    val categories = remember(summary) {
        CapitalDistribution(summary.allocation.filter { it.amount.signum() > 0 }
            .map { CapitalSlice(it.category to it.title, it.amount) }, summary.missingValues)
    }
    DistributionCard("Структура активов", categories, fx, { it.second }, color = { (category, title) -> category.tone().takeIf { title == category.title } },
        previewSize = previewSize)
}

@Composable
private fun PositionsDistribution(book: Book, portfolioId: String, assets: List<ValuationLine>, rates: Rates, fx: Fx) {
    val (distribution, labels) = remember(book, portfolioId, assets, rates, fx) {
        val lots = book.activeLots.associateBy(Lot::id)
        val keysById = assets.associate { row -> row.ref.id to book.instrumentKey(portfolioId, lots.getValue(row.ref.id).listing) }
        val listings = assets.associate { row -> keysById.getValue(row.ref.id) to lots.getValue(row.ref.id).listing }
        val symbolCounts = listings.values.groupingBy { it.symbol.uppercase(Russian) }.eachCount()
        val labels = listings.mapValues { (_, listing) ->
            if (symbolCounts.getValue(listing.symbol.uppercase(Russian)) == 1) listing.symbol
            else listOf(listing.symbol, listing.board, listing.currency.name, listing.isin).filter(String::isNotBlank).joinToString(" · ")
        }
        capitalDistribution(assets, rates, fx) { keysById.getValue(it.ref.id) } to labels
    }
    DistributionCard("Доли бумаг в портфеле", distribution, fx, labels::getValue)
}

@Composable
private fun CapitalSources(book: Book, rates: Rates, assets: List<ValuationLine>, fx: Fx) {
    val sources = remember(assets, rates, fx) {
        capitalDistribution(assets, rates, fx) { it.ref.kind to it.portfolioId }
    }
    val names = remember(book) { book.activePortfolios.associate { it.id to it.name } }
    DistributionCard("Портфели, имущество и счета", sources, fx, label = { (kind, id) ->
        when (kind) {
            AssetKind.LOT -> names[id] ?: "Портфель"
            AssetKind.PROPERTY -> "Имущество"
            AssetKind.ACCOUNT -> "Счета"
        }
    })
    if (book.activeAssetGroups.isNotEmpty()) {
        val groupNames = remember(book) { book.activeAssetGroups.associate { it.id to it.name } }
        val groups = remember(book, assets, rates, fx) {
            val memberships = book.activeAssetGroups.flatMap { group -> book.assetRefs(group.id).map { it to group.id } }.toMap()
            capitalDistribution(assets, rates, fx) { memberships[it.ref] }
        }
        DistributionCard("Группы активов", groups, fx, label = { groupNames[it] ?: "Без группы" })
    }
}

@Composable
private fun DebtAnalysis(data: DepotData, parts: BalanceParts, summary: Summary, fx: Fx, model: DepotViewModel) {
    Panel(Modifier.fillMaxWidth()) {
        Copy("Долговая нагрузка", 18, bold = true)
        if (parts.debts.isEmpty()) Copy("Остатков долга нет.", 13, Muted)
        else {
            val ratio = if (summary.missingValues == 0 && summary.missingDebts == 0) weight(summary.debt, summary.gross) else null
            KeyValue("Отношение долга к активам", ratio?.let { "${decimal(it, 1)}%" } ?: "—")
            Press("Состав долгов", Modifier.fillMaxWidth(), IconId.DOCUMENT, secondary = true) { model.go(Page.DEBT_DETAILS) }
        }
    }
    if (parts.debts.isNotEmpty()) {
        val debts = remember(parts, data.book, data.market.rates, fx) {
            val accountTypes = data.book.activeAccounts.associate { it.id to it.type }
            capitalDistribution(parts.debts, data.market.rates, fx) { line ->
                when (line.ref.kind) {
                    AssetKind.LOT -> "Долги по бумагам"
                    AssetKind.PROPERTY -> "Долги по имуществу"
                    AssetKind.ACCOUNT -> when (accountTypes[line.ref.id]) {
                        AccountType.CREDIT -> "Кредиты"
                        AccountType.LOAN_TAKEN -> "Полученные займы"
                        else -> line.detail
                    }
                }
            }
        }
        DistributionCard("Структура долгов", debts, fx, label = { it })
    }
}

@Composable
private fun SecuritiesResults(report: TradeReport, performance: PortfolioReturn, rates: Rates, fx: Fx,
                              portfolioId: String?, model: DepotViewModel) {
    val results = remember(report, rates, fx) { portfolioResults(report, rates, fx) }
    Panel(Modifier.fillMaxWidth()) {
        Copy(if (portfolioId == null) "Результат по всем бумагам" else "Реализованный результат", 18, bold = true)
        if (portfolioId == null && performance.total > 0) PortfolioReturnLine(performance, fx, showDetails = true)
        if (results.realizedSales == 0) Copy("Пока нет продаж.", 13, Muted)
        else {
            KeyValue("По закрытым сделкам", results.realized?.let { signed(it, results.currency) } ?: "—",
                results.realized?.let { changeColor(it) } ?: Muted)
            if (results.incompleteSales > 0) Copy("Не хватает данных по ${results.incompleteSales} продажам.", 12, Rust)
            Copy("Себестоимость по FIFO. Валюты пересчитаны по текущим курсам.", 12, Muted)
        }
        if (portfolioId == null && performance.missingBasis > 0) {
            Press("Заполнить цены покупки", Modifier.fillMaxWidth(), IconId.EDIT, secondary = true) {
                model.go(Page.PURCHASE_COSTS, portfolioId)
            }
        }
        if (portfolioId != null) {
            Press("История операций", Modifier.fillMaxWidth(), IconId.DOCUMENT, secondary = true) { model.go(Page.OPERATIONS, portfolioId) }
        }
    }
}

@Composable
internal fun PortfolioReturnLine(performance: PortfolioReturn, preferred: Fx, showDetails: Boolean = false) {
    val gain = performance.gain
    val label = if (gain != null && performance.covered < performance.total) "Результат по оценённым покупкам" else "Нереализованный результат"
    val value = if (gain == null) "—" else listOfNotNull(signed(gain, performance.currency), performance.percent?.let(::signedPercent)).joinToString(" · ")
    KeyValue(label, value, gain?.let { changeColor(it) } ?: Muted)
    if (performance.total > 0 && performance.covered < performance.total) {
        Copy("В расчёте ${performance.covered} из ${performance.total} покупок.", 12, Muted)
        if (showDetails) {
            if (performance.missingBasis > 0) Copy("Без цены покупки · ${performance.missingBasis}", 12, Muted)
            if (performance.missingPrice > 0) Copy("Без текущей оценки · ${performance.missingPrice}", 12, Muted)
            if (performance.missingExchange > 0) Copy("Без курса для пересчёта · ${performance.missingExchange}", 12, Muted)
        }
    }
    if (gain != null && performance.currency != preferred) Copy("Результат в ${performance.currency.name}", 12, Muted)
}

private fun ValuationLine.converted(data: DepotData): BigDecimal? = amount?.let { data.market.rates.convert(it, currency, data.settings.currency) }

internal fun weight(value: BigDecimal, total: BigDecimal): BigDecimal? =
    total.takeIf { it.signum() > 0 }?.let { value.movePointRight(2).divide(it, MathContext.DECIMAL64) }

internal fun signedPercent(value: BigDecimal) = (if (value.signum() > 0) "+" else "") + decimal(value, 2) + "%"

@Composable
internal fun changeColor(value: BigDecimal) = when (value.signum()) {
    1 -> PositiveChange
    -1 -> Rust
    else -> Muted
}
