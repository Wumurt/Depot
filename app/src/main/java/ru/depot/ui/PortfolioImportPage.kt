package ru.depot.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ru.depot.core.Feed
import ru.depot.data.DepotData

@Composable
internal fun PortfolioImportPage(data: DepotData, portfolio: String?, model: DepotViewModel, pickFile: () -> Unit) {
    val file = model.portfolioImport
    Copy("Загрузите файл покупок Depot в формате JSON.", 15, Muted)
    Press(if (file == null) "Выбрать файл" else "Выбрать другой файл", Modifier.fillMaxWidth(), IconId.DOCUMENT,
        secondary = file != null, enabled = !model.working, onClick = pickFile)
    model.portfolioImportError?.let { ErrorLine(it) }
    if (file == null) return

    val portfolios = data.book.activePortfolios
    var portfolioId by rememberSaveable { mutableStateOf(portfolio ?: portfolios.singleOrNull()?.id.orEmpty()) }
    val selected = portfolioId.takeIf { id -> portfolios.any { it.id == id } }
    val preview = remember(file, selected) { selected?.let(file::lotsFor).orEmpty() }
    val pending = remember(preview, data.book.lots) {
        val existing = data.book.lots.mapTo(hashSetOf()) { it.id }
        preview.count { it.id !in existing }
    }
    Panel(Modifier.fillMaxWidth()) {
        Copy("Позиции в файле · ${file.positions.size}", 20, bold = true)
        KeyValue("Дата покупки", file.purchaseDate.label())
        file.quantityAsOf?.let { KeyValue("Количество на дату", it.label()) }
        val unknown = remember(file) { file.positions.count { it.unitCost == null } }
        if (unknown > 0) Copy("Цена покупки не указана для $unknown поз. Её можно добавить позже.", 13, Muted)
        if (portfolios.isEmpty()) {
            var name by rememberSaveable { mutableStateOf("") }
            Field("Название портфеля", name, { name = it }, limit = 80)
            Press("Создать портфель", Modifier.fillMaxWidth(), IconId.PLUS, secondary = true,
                enabled = name.isNotBlank() && !model.working) {
                model.portfolio(null, name) { portfolioId = it }
            }
        } else PortfolioChoice(portfolios, portfolioId) { portfolioId = it }
        if (selected != null && pending < preview.size) {
            Copy(if (pending == 0) "Этот файл уже импортирован в выбранный портфель."
            else "Ранее импортировано позиций: ${preview.size - pending}.", 13, Muted)
        }
        Press("Добавить бумаги${if (pending > 0) " ($pending)" else ""}", Modifier.fillMaxWidth(), IconId.CHECK,
            enabled = selected != null && pending > 0 && !model.working) {
            selected?.let(model::saveImportedPurchases)
        }
    }

    var page by rememberSaveable(file) { mutableIntStateOf(0) }
    val pageSize = 25
    val lastPage = (file.positions.size - 1) / pageSize
    val currentPage = page.coerceIn(0, lastPage)
    val from = currentPage * pageSize
    val to = minOf(from + pageSize, file.positions.size)
    if (lastPage > 0) {
        Copy("Позиции ${from + 1}–$to из ${file.positions.size}", 14, Muted)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Press("Предыдущие", Modifier.weight(1f), secondary = true, enabled = currentPage > 0) { page = currentPage - 1 }
            Press("Следующие", Modifier.weight(1f), secondary = true, enabled = currentPage < lastPage) { page = currentPage + 1 }
        }
    }
    for (position in file.positions.subList(from, to)) {
        val listing = position.listing
        Panel(Modifier.fillMaxWidth()) {
            KeyValue(listing.symbol, "${decimal(position.quantity, 8)} шт.")
            if (listing.name != listing.symbol) Copy(listing.name, 13, Ink)
            val source = if (listing.feed == Feed.MANUAL) "Ручная оценка" else "${feedName(listing.feed)} · ${listing.board}"
            Copy("${listing.currency.name} · $source", 12, Muted)
            position.unitCost?.let { KeyValue("Цена покупки", amount(it.amount, it.currency)) }
            if (position.fee.signum() > 0) KeyValue("Комиссия", amount(position.fee, listing.currency))
        }
    }
}
