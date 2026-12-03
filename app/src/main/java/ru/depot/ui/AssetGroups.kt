package ru.depot.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import ru.depot.core.*
import ru.depot.data.DepotData

private const val ungrouped = "Без группы"

@Composable
internal fun AssetGroupsList(book: Book, control: OrderControl, model: DepotViewModel, drag: OrderDrag) {
    val groups = remember(book) { book.activeAssetGroups }
    Press("Новая группа", Modifier.fillMaxWidth(), IconId.PLUS, enabled = !model.working) {
        model.go(Page.ASSET_GROUP_FORM)
    }
    for ((index, group) in groups.withIndex()) {
        key(group.id) {
            Panel(Modifier.fillMaxWidth().orderRow(drag, index, control)) {
                val count = remember(book, group.id) { book.groupAssetRows(book.assetRefs(group.id)).size }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.weight(1f).heightIn(min = 48.dp).clickable(role = Role.Button) {
                        model.go(Page.ASSET_GROUP, group.id)
                    }, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Tile(IconId.GROUP)
                        Column(Modifier.weight(1f)) {
                            Copy(group.name, 16, bold = true)
                            Copy(assetCount(count), 12, Muted)
                        }
                        Mark(IconId.RIGHT, Muted, 15)
                    }
                    OrderControls(group.name, index, groups.lastIndex, model.working, control, drag) { offset ->
                        model.moveAssetGroup(group.id, offset)
                    }
                }
            }
        }
    }
    val unassignedCount = remember(book) { book.groupAssetRows(book.assetRefs(null)).size }
    AssetRow(ungrouped, assetCount(unassignedCount), "", null, IconId.BOX) { model.go(Page.ASSET_GROUP) }
}

@Composable
internal fun AssetGroupForm(book: Book, id: String?, model: DepotViewModel) {
    val group = book.activeAssetGroups.firstOrNull { it.id == id }
    if (id != null && group == null) {
        Copy("Группа недоступна", 20, bold = true)
        return
    }
    var name by rememberSaveable { mutableStateOf(group?.name.orEmpty()) }
    var confirm by rememberSaveable { mutableStateOf(false) }
    Panel(Modifier.fillMaxWidth()) { Field("Название группы", name, { name = it }, limit = 80) }
    Press("Сохранить группу", Modifier.fillMaxWidth(), IconId.CHECK, enabled = name.isNotBlank() && !model.working) {
        model.assetGroup(id, name)
    }
    if (group != null) {
        Press("Удалить группу", Modifier.fillMaxWidth(), danger = true, enabled = !model.working) { confirm = true }
        if (confirm) Confirm("Удалить группу?", "Активы появятся в списке «Без группы».", { confirm = false }, "Удалить") {
            confirm = false
            model.deleteAssetGroup(group.id)
        }
    }
}

@Composable
internal fun AssetGroupScreen(data: DepotData, groupId: String?, adding: Boolean, model: DepotViewModel, modifier: Modifier) {
    val book = data.book
    val group = book.activeAssetGroups.firstOrNull { it.id == groupId }
    if (groupId != null && group == null) {
        Box(modifier.fillMaxWidth().padding(20.dp)) { Copy("Группа недоступна", 20, bold = true) }
        return
    }
    val memberRefs = remember(book, groupId) { book.assetRefs(groupId) }
    val members = remember(book, memberRefs) { book.groupAssetRows(memberRefs) }
    val assets = remember(book, data.market) { balanceParts(book, data.market).assets.associateBy(ValuationLine::ref) }
    val open = remember(book) { book.tradeReport().openLots.associateBy { it.lot.id } }
    val fx = data.settings.currency
    val candidates = remember(book, assets, memberRefs) {
        val existing = memberRefs.toHashSet()
        book.groupAssetRows(assets.keys.filterNot { it in existing }).sortedBy { row ->
            (row.portfolio?.name ?: assets.getValue(row.assets.first()).title).lowercase(Russian)
        }
    }
    val assignments = remember(book) {
        val names = book.activeAssetGroups.associate { it.id to it.name }
        book.assetPlacements.mapNotNull { placement -> names[placement.groupId]?.let { placement.asset to it } }.toMap()
    }
    var chosen by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var expanded by rememberSaveable(groupId) { mutableStateOf(emptyList<String>()) }
    var moving by remember { mutableStateOf<String?>(null) }
    val drag = remember { OrderDrag() }
    val control = data.settings.orderControl
    val scroll = rememberScrollState()
    if (control == OrderControl.DRAG) ScrollWhileReordering(drag, scroll)

    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Copy(group?.name ?: ungrouped, 28, bold = true, modifier = Modifier.weight(1f))
            if (group != null && !adding) IconPress(IconId.EDIT, "Настройки группы") {
                model.go(Page.ASSET_GROUP_FORM, group.id)
            }
        }
        Column(Modifier.weight(1f).fillMaxWidth().orderViewport(drag).verticalScroll(scroll)
            .padding(start = 20.dp, top = 8.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (adding) {
                if (candidates.isEmpty()) Copy("Все активы уже в группе.", 14, Muted)
                for (row in candidates) key(row.key) {
                    val selected = row.key in chosen
                    val toggle = Modifier.fillMaxWidth().toggleable(selected, role = Role.Checkbox) { checked ->
                        chosen = if (checked) chosen + row.key else chosen - row.key
                    }
                    val preview = remember(row, open, data.market, fx) { row.preview(open, data.market, fx) }
                    Panel(toggle, color = if (selected) Tint else Surface) {
                        AssetDetails(row.details(assets, preview, data.market.rates, fx), selected)
                        val assigned = row.assets.mapNotNull(assignments::get).distinct()
                        if (assigned.isNotEmpty()) Copy(assigned.joinToString(prefix = "Группы · "), 12, Muted)
                    }
                }
            } else {
                if (group != null && candidates.isNotEmpty()) {
                    Press("Добавить активы", Modifier.fillMaxWidth(), IconId.PLUS, enabled = !model.working) {
                        model.go(Page.ASSET_GROUP_ADD, group.id)
                    }
                }
                if (members.isEmpty()) Copy("В этой группе пока нет активов.", 14, Muted)
                for ((index, row) in members.withIndex()) key(row.key) {
                    val portfolio = remember(row, open, data.market, fx) { row.preview(open, data.market, fx) }
                    val asset = row.details(assets, portfolio, data.market.rates, fx)
                    val order = Modifier.fillMaxWidth().orderRow(drag, index, control)
                    val controls: @Composable () -> Unit = {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                            if (portfolio != null) IconPress(IconId.WALLET, "Открыть портфель ${asset.title}") {
                                model.go(Page.PORTFOLIO, portfolio.portfolio.id)
                            }
                            if (book.activeAssetGroups.isNotEmpty()) IconPress(IconId.GROUP, "Переместить ${asset.title}", !model.working) {
                                moving = row.key
                            }
                            OrderControls(asset.title, index, members.lastIndex, model.working, control, drag) { offset ->
                                model.moveGroupedAsset(groupId, row.key, offset)
                            }
                        }
                    }
                    if (portfolio != null) Column(order) {
                        val isExpanded = row.key in expanded
                        PortfolioBreakdown(portfolio, fx, AssetSort.VALUE_DESC, isExpanded, model, controls) {
                            expanded = if (isExpanded) expanded - row.key else expanded + row.key
                        }
                    } else Panel(order) {
                        AssetDetails(asset)
                        controls()
                    }
                }
            }
        }
        if (adding) {
            val marked = candidates.filter { it.key in chosen }
            val refs = marked.flatMap(GroupAssetRow::assets)
            val action = if (refs.any { it in assignments }) "Переместить" else "Добавить"
            Press(if (marked.isEmpty()) action else "$action (${marked.size})",
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), IconId.CHECK,
                enabled = marked.isNotEmpty() && !model.working) {
                model.placeAssets(refs, groupId)
            }
        }
    }
    val selected = members.find { it.key == moving }
    if (selected != null) {
        val title = selected.portfolio?.name ?: assets.getValue(selected.assets.first()).title
        MoveAssetDialog(title, book, groupId, { moving = null }) { destination ->
            moving = null
            model.placeAssets(selected.assets, destination)
        }
    }
}

@Composable
private fun MoveAssetDialog(title: String, book: Book, current: String?, close: () -> Unit, move: (String?) -> Unit) {
    Dialog(onDismissRequest = close) {
        Panel(Modifier.fillMaxWidth()) {
            Copy("Переместить актив", 20, bold = true)
            Copy(title, 14, Muted)
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (current != null) Press(ungrouped, Modifier.fillMaxWidth(), secondary = true) { move(null) }
                for (group in book.activeAssetGroups) {
                    if (group.id != current) Press(group.name, Modifier.fillMaxWidth(), secondary = true) { move(group.id) }
                }
            }
            Press("Отмена", Modifier.fillMaxWidth(), secondary = true, onClick = close)
        }
    }
}

@Composable
private fun AssetDetails(asset: GroupAsset, selected: Boolean = false) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        Tile(asset.icon ?: asset.category.icon(), asset.category.tone())
        Column(Modifier.weight(1f)) {
            Copy(asset.title, 16, bold = true)
            Copy(asset.detail, 12, Muted)
        }
        Copy(asset.value, 13, bold = true, mono = true)
        if (selected) Mark(IconId.CHECK, Moss, 18)
    }
}

private data class GroupAsset(val title: String, val detail: String, val value: String, val category: Category, val icon: IconId? = null)

private fun GroupAssetRow.preview(open: Map<String, OpenLot>, market: MarketCache, fx: Fx): OverviewAsset.PortfolioRow? =
    portfolio?.let { overviewPortfolio(it, assets.mapNotNull { ref -> open[ref.id] }, market, fx) }

private fun GroupAssetRow.details(
    entries: Map<AssetRef, ValuationLine>, preview: OverviewAsset.PortfolioRow?, rates: Rates, fx: Fx,
): GroupAsset {
    if (preview != null) {
        val count = preview.positions.size
        return GroupAsset(preview.title, "$count ${plural(count, "бумага", "бумаги", "бумаг")}",
            preview.formatted(fx), Category.STOCK, IconId.WALLET)
    }
    val entry = entries.getValue(assets.first())
    val value = entry.amount?.let { original ->
        rates.convert(original, entry.currency, fx)?.let { amount(it, fx) } ?: amount(original, entry.currency)
    } ?: "—"
    return GroupAsset(entry.title, entry.detail, value, entry.category ?: Category.OTHER)
}

private fun assetCount(count: Int) = "$count ${plural(count, "актив", "актива", "активов")}"
