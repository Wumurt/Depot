package ru.depot.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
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
internal fun AssetGroupsList(book: Book, model: DepotViewModel) {
    val groups = remember(book) { book.activeAssetGroups }
    Press("Новая группа", Modifier.fillMaxWidth(), IconId.PLUS, enabled = !model.working) {
        model.go(Page.ASSET_GROUP_FORM)
    }
    for ((index, group) in groups.withIndex()) {
        key(group.id) {
            Panel(Modifier.fillMaxWidth(), onClick = { model.go(Page.ASSET_GROUP, group.id) }) {
                val count = remember(book, group.id) { book.assetRefs(group.id).size }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Tile(IconId.GROUP)
                    Column(Modifier.weight(1f)) {
                        Copy(group.name, 16, bold = true)
                        Copy(assetCount(count), 12, Muted)
                    }
                    OrderControls(group.name, index, groups.lastIndex, model.working) { offset ->
                        model.moveAssetGroup(group.id, offset)
                    }
                    Mark(IconId.RIGHT, Muted, 15)
                }
            }
        }
    }
    val unassignedCount = remember(book) { book.assetRefs(null).size }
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
    val members = remember(book, groupId) { book.assetRefs(groupId) }
    val assets = remember(book, data.market, data.settings.currency) { describeAssets(data) }
    val candidates = remember(assets, members) {
        val existing = members.toHashSet()
        assets.keys.filterNot { it in existing }.sortedBy { assets.getValue(it).title.lowercase(Russian) }
    }
    val assignments = remember(book) {
        val names = book.activeAssetGroups.associate { it.id to it.name }
        book.assetPlacements.mapNotNull { placement -> names[placement.groupId]?.let { placement.asset to it } }.toMap()
    }
    var chosen by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var moving by remember { mutableStateOf<AssetRef?>(null) }

    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Copy(group?.name ?: ungrouped, 28, bold = true, modifier = Modifier.weight(1f))
            if (group != null && !adding) IconPress(IconId.EDIT, "Настройки группы") {
                model.go(Page.ASSET_GROUP_FORM, group.id)
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(start = 20.dp, top = 8.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (adding) {
                if (candidates.isEmpty()) item { Copy("Все активы уже в группе.", 14, Muted) }
                items(candidates, key = AssetRef::itemKey) { ref ->
                    val selected = ref.itemKey() in chosen
                    val toggle = Modifier.fillMaxWidth().toggleable(selected, role = Role.Checkbox) { checked ->
                        chosen = if (checked) chosen + ref.itemKey() else chosen - ref.itemKey()
                    }
                    Panel(toggle, color = if (selected) Tint else Surface) {
                        AssetDetails(assets.getValue(ref), selected)
                        assignments[ref]?.let { Copy("Сейчас в группе «$it»", 12, Muted) }
                    }
                }
            } else {
                if (group != null && candidates.isNotEmpty()) item {
                    Press("Добавить активы", Modifier.fillMaxWidth(), IconId.PLUS, enabled = !model.working) {
                        model.go(Page.ASSET_GROUP_ADD, group.id)
                    }
                }
                if (members.isEmpty()) item { Copy("В этой группе пока нет активов.", 14, Muted) }
                itemsIndexed(members, key = { _, ref -> ref.itemKey() }) { index, ref ->
                    val asset = assets.getValue(ref)
                    Panel(Modifier.fillMaxWidth()) {
                        AssetDetails(asset)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                            if (book.activeAssetGroups.isNotEmpty()) IconPress(IconId.GROUP, "Переместить ${asset.title}", !model.working) {
                                moving = ref
                            }
                            OrderControls(asset.title, index, members.lastIndex, model.working) { offset ->
                                model.moveAsset(ref, groupId, offset)
                            }
                        }
                    }
                }
            }
        }
        if (adding) {
            val marked = candidates.filter { it.itemKey() in chosen }
            val action = if (marked.any { it in assignments }) "Переместить" else "Добавить"
            Press(if (marked.isEmpty()) action else "$action (${marked.size})",
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), IconId.CHECK,
                enabled = marked.isNotEmpty() && !model.working) {
                model.placeAssets(marked, groupId)
            }
        }
    }
    val selected = moving
    if (selected != null && selected in assets) {
        MoveAssetDialog(assets.getValue(selected).title, book, groupId, { moving = null }) { destination ->
            moving = null
            model.placeAssets(listOf(selected), destination)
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
private fun OrderControls(title: String, index: Int, lastIndex: Int, working: Boolean, move: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        IconPress(IconId.UP, "Поднять $title", index > 0 && !working) { move(-1) }
        IconPress(IconId.DOWN, "Опустить $title", index < lastIndex && !working) { move(1) }
    }
}

@Composable
private fun AssetDetails(asset: GroupAsset, selected: Boolean = false) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        Tile(asset.category.icon(), asset.category.tone())
        Column(Modifier.weight(1f)) {
            Copy(asset.title, 16, bold = true)
            Copy(asset.detail, 12, Muted)
        }
        Copy(asset.value, 13, bold = true, mono = true)
        if (selected) Mark(IconId.CHECK, Moss, 18)
    }
}

private data class GroupAsset(val title: String, val detail: String, val value: String, val category: Category)

private fun describeAssets(data: DepotData): Map<AssetRef, GroupAsset> = buildMap {
    val book = data.book
    val fx = data.settings.currency
    val portfolios = book.activePortfolios.associateBy(Portfolio::id)
    fun value(money: Money): String = data.market.rates.convert(money, fx)?.let { amount(it, fx) }
        ?: amount(money.amount, money.currency)
    for (open in book.tradeReport().openLots) {
        val lot = open.lot
        val position = open.position(data.market)
        val total = position.amount?.let { original ->
            data.market.rates.convert(original, position.currency, fx)?.let { amount(it, fx) }
                ?: amount(original, position.currency)
        } ?: "—"
        val detail = listOfNotNull(portfolios[lot.portfolioId]?.name, open.remainingQuantity.shareUnits(), lot.purchased.label())
            .joinToString(" · ")
        put(AssetRef(AssetKind.LOT, lot.id), GroupAsset(lot.listing.symbol, detail, total, lot.listing.category))
    }
    for (property in book.activeProperties) {
        put(AssetRef(AssetKind.PROPERTY, property.id), GroupAsset(property.name, property.category.title, value(property.value), property.category))
    }
    for (account in book.activeAccounts) {
        val category = account.type.assetCategory ?: continue
        put(AssetRef(AssetKind.ACCOUNT, account.id), GroupAsset(account.name, account.type.title, value(account.balance), category))
    }
}

private fun AssetRef.itemKey() = "${kind.name}:$id"

private fun assetCount(count: Int) = "$count ${plural(count, "актив", "актива", "активов")}"
