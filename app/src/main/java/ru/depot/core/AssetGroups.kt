package ru.depot.core

import java.math.BigDecimal
import java.math.BigInteger

enum class AssetKind { LOT, PROPERTY, ACCOUNT }

data class AssetRef(val kind: AssetKind, val id: String) {
    init { require(id.isNotBlank()) }
}

data class AssetGroup(
    override val id: String,
    val name: String,
    val order: BigDecimal,
    override val stamp: Stamp = Stamp.Initial,
    override val deleted: Boolean = false,
) : Entry {
    init { require(id.isNotBlank() && name.isNotBlank() && name.length <= 80) }
}

data class AssetPlacement(
    val asset: AssetRef,
    val groupId: String?,
    val order: BigDecimal,
    override val stamp: Stamp = Stamp.Initial,
) : Entry {
    init { require(groupId == null || groupId.isNotBlank()) }

    override val id get() = "${asset.kind}:${asset.id}"
    override val deleted get() = false
}

internal data class GroupAssetRow(val key: String, val assets: List<AssetRef>, val portfolio: Portfolio?)

internal fun Book.groupAssetRows(refs: List<AssetRef>): List<GroupAssetRow> {
    val lots = activeLots.associateBy(Lot::id)
    val portfolios = activePortfolios.associateBy(Portfolio::id)
    fun portfolio(ref: AssetRef): Portfolio? =
        if (ref.kind == AssetKind.LOT) portfolios[lots[ref.id]?.portfolioId] else null
    return refs.groupBy { ref -> portfolio(ref)?.let { "portfolio:${it.id}" } ?: "${ref.kind.name}:${ref.id}" }
        .map { (key, members) -> GroupAssetRow(key, members, portfolio(members.first())) }
}

internal class AssetOrganization(book: Book) {
    private val groups = book.activeAssetGroups.mapTo(hashSetOf(), AssetGroup::id)
    private val stored = book.assetPlacements.associateBy(AssetPlacement::asset)
    private val assets = buildList {
        book.tradeReport().openLots.mapTo(this) { AssetRef(AssetKind.LOT, it.lot.id) }
        book.activeProperties.mapTo(this) { AssetRef(AssetKind.PROPERTY, it.id) }
        book.activeAccounts.filterNot { it.type.isDebt }.mapTo(this) { AssetRef(AssetKind.ACCOUNT, it.id) }
    }.associateWith { asset -> stored[asset] ?: AssetPlacement(asset, null, asset.defaultOrder()) }
    private val byGroup = assets.values.sortedWith(compareBy(AssetPlacement::order, AssetPlacement::id))
        .groupBy { groupOf(it) }

    fun hasGroup(id: String) = id in groups
    fun groupOf(placement: AssetPlacement) = placement.groupId?.takeIf(::hasGroup)
    fun placement(asset: AssetRef) = assets[asset]
    fun inGroup(id: String?) = byGroup[id].orEmpty()
}

// Give legacy assets stable, distinct ranks in kind and identifier order. Each code unit occupies
// five decimal digits and zero is reserved for the end of an identifier.
private fun AssetRef.defaultOrder(): BigDecimal = buildString {
    append(kind.ordinal).append('.')
    for (char in id) append((char.code + 1).toString().padStart(5, '0'))
}.toBigDecimal()

internal fun orderAfter(previous: BigDecimal?) = previous?.add(BigDecimal.ONE) ?: BigDecimal.ZERO

internal fun <T> List<T>.moveBy(index: Int, offset: Int, order: (T) -> BigDecimal): List<Pair<T, BigDecimal>> {
    val target = index + offset
    if (index !in indices || target !in indices || offset == 0) return emptyList()
    val item = this[index]
    val remaining = toMutableList().apply { removeAt(index) }
    val before = remaining.getOrNull(target - 1)?.let(order)
    val after = remaining.getOrNull(target)?.let(order)
    if (before == null) return listOf(item to after!!.subtract(BigDecimal.ONE))
    if (after == null) return listOf(item to orderAfter(before))
    if (before < after) return listOf(item to before.add(after).divide(BigDecimal.valueOf(2)))

    // Concurrent edits can leave equal ranks. Redistribute only the tied items and the item moved between them.
    val first = remaining.indexOfFirst { order(it).compareTo(before) == 0 }
    val last = remaining.indexOfLast { order(it).compareTo(after) == 0 }
    val tied = remaining.subList(first, last + 1).toMutableList().apply { add(target - first, item) }
    val lower = remaining.getOrNull(first - 1)?.let(order) ?: before.subtract(BigDecimal.ONE)
    val upper = remaining.getOrNull(last + 1)?.let(order) ?: orderAfter(after)
    val divisions = BigInteger.ONE.shiftLeft(Integer.SIZE - Integer.numberOfLeadingZeros(tied.size))
    val step = upper.subtract(lower).divide(divisions.toBigDecimal())
    return tied.mapIndexed { indexInTie, entry -> entry to lower.add(step.multiply((indexInTie + 1).toBigDecimal())) }
}
