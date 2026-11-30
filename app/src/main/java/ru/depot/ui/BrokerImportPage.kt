package ru.depot.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.depot.core.*
import ru.depot.data.DepotData

@Composable
internal fun BrokerImportPage(data: DepotData, portfolio: String?, model: DepotViewModel, pickFile: () -> Unit) {
    val report = model.brokerReport
    Press(if (report == null) "Выбрать CSV или XLSX" else "Выбрать другой отчёт", Modifier.fillMaxWidth(), IconId.DOCUMENT,
        secondary = report != null, enabled = !model.working, onClick = pickFile)
    model.brokerReportError?.let { ErrorLine(it) }
    if (report == null) {
        Copy(if (model.working) "Читаем отчёт…" else "Загрузите таблицу покупок, продаж, комиссий и выплат. Перед сохранением можно проверить каждую строку.",
            14, Muted)
        return
    }
    if (report.operations.isEmpty()) {
        Panel(Modifier.fillMaxWidth()) {
            Copy("Нет операций для импорта", 20, bold = true)
            for (issue in report.problems.take(16)) Copy("${issue.location} · ${issue.reason}", 13, Rust)
            if (report.problems.size > 16) Copy("Всего строк с проблемами: ${report.problems.size}", 13, Muted)
        }
        return
    }
    val portfolios = data.book.activePortfolios
    var selected by rememberSaveable(portfolio) { mutableStateOf(portfolio ?: portfolios.singleOrNull()?.id.orEmpty()) }
    Panel(Modifier.fillMaxWidth()) {
        Copy("Портфель для импорта", 19, bold = true)
        if (portfolios.isNotEmpty()) PortfolioChoice(portfolios, selected) { selected = it }
        else {
            var name by rememberSaveable { mutableStateOf("") }
            Field("Название портфеля", name, { name = it }, limit = 80)
            Press("Создать портфель", Modifier.fillMaxWidth(), IconId.PLUS, secondary = true,
                enabled = name.isNotBlank() && !model.working) { model.portfolio(null, name) { selected = it } }
        }
    }
    if (portfolios.none { it.id == selected }) return
    BrokerPreview(data, report, selected, model)
}

private enum class PreviewFilter(val title: String) { ALL("Все"), CHECK("Требуют проверки"), SKIPPED("Пропущенные") }

@Composable
private fun BrokerPreview(data: DepotData, report: BrokerReport, portfolio: String, model: DepotViewModel) {
    var bindings by remember(report, portfolio) { mutableStateOf(emptyMap<String, Listing>()) }
    var excluded by remember(report, portfolio) { mutableStateOf(emptySet<String>()) }
    var selectedInstrument by remember { mutableStateOf<BrokerInstrument?>(null) }
    var confirm by remember { mutableStateOf(false) }
    val book = data.book
    val chosenBindings = bindings
    val excludedKeys = excluded
    val computed by produceState<BrokerImportPlan?>(null, book, portfolio, report, chosenBindings, excludedKeys) {
        value = null
        value = withContext(Dispatchers.Default) { book.planBrokerImport(portfolio, report, chosenBindings, excludedKeys) }
    }
    val plan = computed
    if (plan == null) {
        Copy("Проверяем операции и остатки…", 14, Muted)
        return
    }
    val duplicates = plan.rows.count { it.status == BrokerRowStatus.DUPLICATE }
    val unresolved = plan.rows.count { it.status == BrokerRowStatus.NEEDS_LISTING }
    val conflicts = plan.rows.count { it.status == BrokerRowStatus.CONFLICT }
    val skipped = plan.rows.count { it.status == BrokerRowStatus.EXCLUDED } + report.problems.size
    val missing = plan.rows.filter { it.status == BrokerRowStatus.NEEDS_LISTING }.mapNotNull { it.operation.instrument }
        .distinctBy(BrokerInstrument::identity)

    Panel(Modifier.fillMaxWidth()) {
        Copy("Проверка отчёта", 20, bold = true)
        KeyValue("Готово к импорту", plan.readyCount.toString())
        if (duplicates > 0) KeyValue("Уже в книге", duplicates.toString())
        if (unresolved + conflicts > 0) KeyValue("Требуют проверки", (unresolved + conflicts).toString(), Rust)
        if (skipped > 0) KeyValue("Вне импорта", skipped.toString(), Muted)
        if (duplicates > 0 && plan.readyCount == 0 && !plan.blocked && skipped == 0) {
            Copy("Все операции отчёта уже есть в этом портфеле.", 13, Muted)
        }
        if (missing.isNotEmpty()) {
            Press("Использовать тикеры из файла вручную", Modifier.fillMaxWidth(), secondary = true, enabled = !model.working) {
                bindings = bindings + missing.associate { it.identity to it.manualListing() }
            }
        }
        Press(if (plan.readyCount == 0) "Импортировать" else "Импортировать операции (${plan.readyCount})",
            Modifier.fillMaxWidth(), IconId.CHECK, enabled = !plan.blocked && plan.readyCount > 0 && !model.working) {
            if (skipped > 0) confirm = true else model.saveBrokerReport(portfolio, bindings, excluded)
        }
    }
    if (confirm) Confirm("Импортировать проверенные операции?",
        "Будет сохранено операций: ${plan.readyCount}. Строк вне импорта: $skipped.", { confirm = false }, "Импортировать") {
        confirm = false
        model.saveBrokerReport(portfolio, bindings, excluded)
    }

    var filter by rememberSaveable { mutableStateOf(PreviewFilter.ALL) }
    var page by rememberSaveable { mutableIntStateOf(0) }
    Choice("Показать строки", filter, PreviewFilter.entries, PreviewFilter::title) { filter = it; page = 0 }
    val rows = plan.rows.filter { row -> when (filter) {
        PreviewFilter.ALL -> true
        PreviewFilter.CHECK -> row.status == BrokerRowStatus.NEEDS_LISTING || row.status == BrokerRowStatus.CONFLICT
        PreviewFilter.SKIPPED -> row.status == BrokerRowStatus.EXCLUDED || row.status == BrokerRowStatus.DUPLICATE
    } }
    val issues = if (filter == PreviewFilter.CHECK) emptyList() else report.problems
    val size = rows.size + issues.size
    val pageSize = 16
    val last = ((size - 1) / pageSize).coerceAtLeast(0)
    val active = page.coerceIn(0, last)
    if (size == 0) Copy("В этой выборке нет строк.", 14, Muted)
    if (last > 0) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconPress(IconId.BACK, "Предыдущие строки", enabled = active > 0) { page = active - 1 }
        Copy("${active * pageSize + 1}–${minOf(size, (active + 1) * pageSize)} из $size", 13, Muted, modifier = Modifier.weight(1f))
        IconPress(IconId.RIGHT, "Следующие строки", enabled = active < last) { page = active + 1 }
    }
    for (index in active * pageSize until minOf(size, (active + 1) * pageSize)) {
        if (index < rows.size) key(rows[index].operation.key) {
            val row = rows[index]
            BrokerPreviewRow(row, onSelect = { selectedInstrument = row.operation.instrument }) {
                val id = row.operation.key
                excluded = if (id in excluded) excluded - id else excluded + id
            }
        } else {
            val issue = issues[index - rows.size]
            Panel(Modifier.fillMaxWidth()) {
                Copy(issue.location, 13, bold = true)
                Copy(issue.reason, 13, Rust)
            }
        }
    }
    selectedInstrument?.let { instrument ->
        BrokerListingDialog(book, portfolio, instrument, model, { selectedInstrument = null }) { listing ->
            bindings = bindings + (instrument.identity to listing)
            selectedInstrument = null
        }
    }
}

@Composable
private fun BrokerPreviewRow(row: BrokerImportRow, onSelect: () -> Unit, toggle: () -> Unit) {
    val item = row.operation
    val fx = item.currency
    val symbol = row.listing?.symbol ?: item.instrument?.let { it.symbol.ifBlank { it.isin } }
    val vital = row.status == BrokerRowStatus.NEEDS_LISTING || row.status == BrokerRowStatus.CONFLICT
    Panel(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Copy(listOfNotNull(item.kind.title, symbol).joinToString(" · "), 16, bold = true, modifier = Modifier.weight(1f))
            Tag(row.status.title, color = if (vital) Rust else Moss)
        }
        Copy(listOfNotNull(item.date.label(), item.time?.toString(), item.location).joinToString(" · "), 12, Muted)
        item.quantity?.let { KeyValue("Количество", it.shareUnits()) }
        item.unitPrice?.let { KeyValue("Цена за бумагу", "${decimal(it, 8)} ${fx.sign}") }
        if (item.fee.signum() > 0) KeyValue("Комиссия сделки", amount(item.fee, fx))
        item.amount?.let { KeyValue("Сумма", signed(if (item.kind == BrokerKind.FEE) it.negate() else it, fx)) }
        row.listing?.let { Copy("${feedName(it.feed)}${if (it.board.isNotBlank()) " · ${it.board}" else ""}", 12, Muted) }
        row.detail?.let { Copy(it, 13, Rust) }
        if (row.status == BrokerRowStatus.NEEDS_LISTING) {
            Press("Сопоставить бумагу", Modifier.fillMaxWidth(), IconId.SEARCH, secondary = true, onClick = onSelect)
        }
        if (row.status != BrokerRowStatus.DUPLICATE) {
            Press(if (row.status == BrokerRowStatus.EXCLUDED) "Вернуть строку" else "Пропустить строку",
                Modifier.fillMaxWidth(), secondary = true, onClick = toggle)
        }
    }
}

@Composable
private fun BrokerListingDialog(book: Book, portfolio: String, instrument: BrokerInstrument, model: DepotViewModel,
                                dismiss: () -> Unit, select: (Listing) -> Unit) {
    val local = remember(book, portfolio, instrument) { book.brokerListingMatches(portfolio, instrument) }
    var loading by remember(instrument) { mutableStateOf(true) }
    var remote by remember(instrument) { mutableStateOf(emptyList<Listing>()) }
    var failed by remember(instrument) { mutableStateOf(false) }
    LaunchedEffect(instrument) {
        try {
            val result = model.findBrokerListings(instrument)
            remote = result.listings
            failed = result.failedSources > 0
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            remote = emptyList()
            failed = true
        } finally {
            loading = false
        }
    }
    Dialog(onDismissRequest = dismiss) {
        Panel(Modifier.fillMaxWidth()) {
            Copy("Сопоставить бумагу", 19, bold = true)
            Copy("${instrument.symbol.ifBlank { instrument.isin }} · ${instrument.currency.name}", 13, Muted)
            val listings = (local + remote).distinctBy(Listing::key)
            if (loading) Copy("Ищем совпадения по бумаге…", 13, Muted)
            else if (listings.isEmpty()) Copy(if (failed) "Поиск котировок сейчас недоступен." else "Точного совпадения у источников котировок нет.", 13, Muted)
            Column(Modifier.heightIn(max = 264.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (listing in listings) AssetRow(listing.symbol, "${listing.name}\n${feedName(listing.feed)} · ${listing.board}",
                    listing.currency.name, null, listing.category.icon()) { select(listing) }
            }
            Press("Использовать данные из файла", Modifier.fillMaxWidth(), secondary = true) { select(instrument.manualListing()) }
        }
    }
}
