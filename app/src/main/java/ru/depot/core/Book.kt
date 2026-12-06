package ru.depot.core

import java.math.BigDecimal
import java.math.MathContext
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale
import java.util.UUID

internal val precision = MathContext.DECIMAL128

enum class Fx(val sign: String) {
    RUB("₽"), USD("$"), EUR("€"), GBP("£"), CNY("¥"), CHF("CHF"), JPY("¥"),
    HKD("HK$"), AED("AED"), CAD("CA$"), AUD("A$"), KZT("₸"), SGD("S$"),
    INR("₹"), SEK("kr"), TRY("₺"), BRL("R$"), KRW("₩"), NZD("NZ$"),
    NOK("kr"), DKK("kr"), PLN("zł"), CZK("Kč"), ZAR("R"), ISK("kr"), ILS("₪");

    companion object {
        fun parse(code: String): Fx? = when (code.trim()) {
            "SUR", "RUR" -> RUB
            "GBX", "GBp" -> GBP
            "ZAc", "ZAC" -> ZAR
            "ILA" -> ILS
            else -> entries.find { it.name == code.trim().uppercase(Locale.ROOT) }
        }
    }
}

enum class Category(val title: String, val isProperty: Boolean = false) {
    STOCK("Акции"), BOND("Облигации"), FUND("Фонды"), SECURITY("Прочие бумаги"),
    HOME("Недвижимость", true), CAR("Транспорт", true), CASH("Деньги", true), OTHER("Другое", true),
    DEPOSIT("Вклады"), LOAN_GIVEN("Выданные займы"), CRYPTO("Криптовалюта"), SAVINGS("Накопительные счета");

    val isSecurity get() = ordinal <= SECURITY.ordinal || this == CRYPTO
}

enum class Feed { MOEX, TWELVE, MANUAL, TIINGO }

data class Money(val amount: BigDecimal, val currency: Fx) {
    init { require(amount.signum() >= 0 && amount.precision() <= 32 && amount.scale() in -16..24) }
}

data class Listing(
    val symbol: String,
    val name: String,
    val isin: String,
    val currency: Fx,
    val feed: Feed = Feed.MANUAL,
    val board: String = "",
    val category: Category = Category.STOCK,
    val market: String = "",
) {
    init {
        require(symbol.isNotBlank() && name.isNotBlank() && category.isSecurity)
        require(isin.isEmpty() || validIsin(isin))
        if (category == Category.CRYPTO) {
            require(feed == Feed.MANUAL && isin.isEmpty() && validCryptoSymbol(symbol)) {
                "Укажите тикер криптовалюты, например BTC или ETH"
            }
        }
    }

    internal val legacyKey get() = if (category == Category.CRYPTO) "CRYPTO:$symbol:$currency" else "$feed:$board:$symbol:$currency"
    val key get() = "$legacyKey:${isin.uppercase(Locale.ROOT)}:$market"

    internal fun validTradeQuantity(quantity: BigDecimal): Boolean = quantity.signum() > 0 &&
        if (category == Category.CRYPTO) quantity.precision() <= 32 && quantity.scale() in 0..18
        else quantity.precision() <= 20 && quantity.scale() in -10..12

    val isMoexAlias get() = feed == Feed.TWELVE && board.equals("MISX", true)

    fun matchesMoex(candidate: Listing): Boolean =
        isMoexAlias && candidate.feed == Feed.MOEX && currency == candidate.currency &&
            symbol.equals(candidate.symbol, true) && (isin.isEmpty() || isin.equals(candidate.isin, true))
}

fun combineListingResults(moex: List<Listing>, global: List<Listing>): List<Listing> =
    (moex + global.filterNot { listing -> moex.any(listing::matchesMoex) }).distinctBy { it.key }

data class Stamp(val counter: Long, val device: String) : Comparable<Stamp> {
    init { require(counter in 0 until Long.MAX_VALUE) }

    override fun compareTo(other: Stamp): Int = compareValuesBy(this, other, Stamp::counter, Stamp::device)

    companion object { val Initial = Stamp(0, "") }
}

data class QuoteLink(val originalKey: String, val stamp: Stamp)

interface Entry {
    val id: String
    val stamp: Stamp
    val deleted: Boolean
}

data class Portfolio(
    override val id: String,
    val name: String,
    override val stamp: Stamp = Stamp.Initial,
    override val deleted: Boolean = false,
) : Entry {
    init { require(id.isNotBlank() && name.isNotBlank() && name.length <= 80) }
}

data class Lot(
    override val id: String,
    val portfolioId: String,
    val listing: Listing,
    val quantity: BigDecimal,
    val unitCost: Money?,
    val fee: BigDecimal,
    val purchased: LocalDate,
    val debt: Money?,
    val manualPrice: Money? = null,
    override val stamp: Stamp = Stamp.Initial,
    override val deleted: Boolean = false,
    val quantityAsOf: LocalDate? = null,
    val quoteLink: QuoteLink? = null,
    val manualPriceUnitsDate: LocalDate? = null,
    val time: LocalTime? = null,
    val sourceFingerprint: String? = null,
    val legacyCrypto: LegacyCryptoDetails? = null,
) : Entry {
    init {
        require(id.isNotBlank() && portfolioId.isNotBlank())
        require(listing.validTradeQuantity(quantity)) { "Проверьте количество" }
        require(legacyCrypto == null || listing.category == Category.CRYPTO)
        require(fee.signum() >= 0 && fee.precision() <= 20 && fee.scale() in -10..12)
        require(unitCost == null || unitCost.currency == listing.currency)
        require(manualPrice == null || manualPrice.currency == listing.currency)
        require(quantityAsOf == null || quantityAsOf >= purchased) { "Дата покупки позже даты снимка количества" }
    }
}

data class PropertyCategory(
    override val id: String,
    val name: String,
    override val stamp: Stamp = Stamp.Initial,
    override val deleted: Boolean = false,
) : Entry {
    init { require(id.isNotBlank() && name.isNotBlank() && name.length <= 60) }
}

data class Property(
    override val id: String,
    val name: String,
    val category: Category,
    val value: Money,
    val debt: Money?,
    val acquired: LocalDate?,
    val note: String = "",
    override val stamp: Stamp = Stamp.Initial,
    override val deleted: Boolean = false,
    val customCategoryId: String? = null,
    val crypto: CryptoHolding? = null,
) : Entry {
    init {
        require(id.isNotBlank() && name.isNotBlank() && name.length <= 100)
        require(customCategoryId == null || customCategoryId.isNotBlank() && category == Category.OTHER)
        require((category.isProperty || category == Category.CRYPTO) && note.length <= 1000)
        require((category == Category.CRYPTO) == (crypto != null))
        if (crypto != null) {
            require(value.currency == crypto.unitPrice.currency && value.amount.compareTo(crypto.value.amount) == 0) {
                "Стоимость криптоактива должна соответствовать количеству и цене монеты"
            }
        }
    }
}

enum class AccountType(val title: String, val assetCategory: Category? = null) {
    DEPOSIT("Вклад", Category.DEPOSIT),
    LOAN_GIVEN("Выданный заём", Category.LOAN_GIVEN),
    LOAN_TAKEN("Полученный заём"),
    CREDIT("Кредит"),
    SAVINGS("Накопительный счёт", Category.SAVINGS);

    val isDebt get() = assetCategory == null
    val isLoan get() = isDebt || this == LOAN_GIVEN
}

data class FinancialAccount(
    override val id: String,
    val name: String,
    val type: AccountType,
    val balance: Money,
    val annualRate: BigDecimal? = null,
    val maturity: LocalDate? = null,
    override val stamp: Stamp = Stamp.Initial,
    override val deleted: Boolean = false,
    val capitalization: Capitalization = Capitalization.NONE,
    val opened: LocalDate? = null,
    val openingPrincipal: BigDecimal? = null,
    val termInterestOverride: BigDecimal? = null,
    val balanceSince: LocalDate? = null,
    val loanTerms: LoanTerms? = null,
) : Entry {
    init {
        require(id.isNotBlank() && name.isNotBlank() && name.length <= 100)
        require(annualRate == null || annualRate.signum() >= 0 && annualRate.scale() in 0..8 && annualRate.precision() <= 24)
        require(type == AccountType.DEPOSIT ||
            capitalization == Capitalization.NONE && opened == null && openingPrincipal == null && termInterestOverride == null)
        require(opened == null || maturity == null || opened < maturity) { "Дата окончания должна быть позже даты открытия" }
        require(openingPrincipal == null || opened != null) { "Укажите дату открытия вклада" }
        require(termInterestOverride == null || opened != null && maturity != null) { "Укажите обе даты вклада" }
        require(loanTerms == null || type.isLoan && balanceSince != null && annualRate != null) {
            "Укажите дату начала учёта и годовую ставку"
        }
        require(loanTerms?.firstPayment == null || maturity == null || loanTerms.firstPayment <= maturity) {
            "Первый платёж должен быть не позже даты окончания"
        }
        listOfNotNull(openingPrincipal, termInterestOverride, loanTerms?.openingInterest).forEach { Money(it, balance.currency) }
    }
}

data class Book(
    val portfolios: List<Portfolio> = emptyList(),
    val lots: List<Lot> = emptyList(),
    val properties: List<Property> = emptyList(),
    val accounts: List<FinancialAccount> = emptyList(),
    val assetGroups: List<AssetGroup> = emptyList(),
    val assetPlacements: List<AssetPlacement> = emptyList(),
    val sales: List<Sale> = emptyList(),
    val splits: List<StockSplit> = emptyList(),
    val cashOperations: List<CashOperation> = emptyList(),
    val propertyCategories: List<PropertyCategory> = emptyList(),
    val propertyOrders: List<PropertyOrder> = emptyList(),
    val accountOperations: List<AccountOperation> = emptyList(),
) {
    val activeLots get() = lots.filterNot { it.deleted }
    val activeSales get() = sales.filterNot { it.deleted }
    val activeProperties get() = properties.filterNot { it.deleted }
    private val accountLedgers by lazy {
        val operations = accountOperations.filterNot { it.deleted }.groupBy(AccountOperation::accountId)
        accounts.filterNot { it.deleted }.associate { it.id to it.ledger(operations[it.id].orEmpty()) }
    }
    fun accountLedger(id: String): AccountLedger? = accountLedgers[id]
    val activeAccounts by lazy { accountLedgers.values.map(AccountLedger::currentAccount) }
    val activeCashOperations get() = cashOperations.filterNot { it.deleted }
    val activePropertyCategories by lazy {
        propertyCategories.filterNot(PropertyCategory::deleted).sortedBy { it.name.lowercase(Locale.ROOT) }
    }
    private val propertyCategoryNames by lazy {
        fun key(name: String) = name.lowercase(Locale.ROOT)
        val reserved = activePropertyCategories.mapTo(hashSetOf()) { key(it.name) }
        val used = Category.entries.filter(Category::isProperty).mapTo(hashSetOf()) { key(it.title) }
        activePropertyCategories.sortedBy(PropertyCategory::id).associate { category ->
            val title = if (used.add(key(category.name))) category.name else {
                generateSequence(2) { it + 1 }.map { "${category.name} · $it" }
                    .first { key(it) !in reserved && used.add(key(it)) }
            }
            category.id to title
        }
    }

    fun propertyCategoryName(category: PropertyCategory): String = propertyCategoryNames[category.id] ?: category.name

    fun propertyCategoryTitle(property: Property): String =
        propertyCategoryNames[property.customCategoryId] ?: property.category.title

    fun withPropertyCategory(id: String, name: String, stamp: Stamp): Book {
        val existing = propertyCategories.find { it.id == id }
        require(existing?.deleted != true) { "Категория уже удалена" }
        val trimmed = name.trim()
        require(trimmed.isNotBlank() && trimmed.length <= 60) { "Введите название категории до 60 символов" }
        require(Category.entries.none { it.isProperty && it.title.equals(trimmed, ignoreCase = true) } &&
            activePropertyCategories.none { it.id != id && it.name.equals(trimmed, ignoreCase = true) }) {
            "Категория с таким названием уже есть"
        }
        if (existing != null && (stamp <= existing.stamp || trimmed == existing.name)) return this
        return copy(propertyCategories = mergeEntries(propertyCategories, listOf(PropertyCategory(id, trimmed, stamp))))
    }

    fun withoutPropertyCategory(id: String, stamp: Stamp): Book {
        val existing = propertyCategories.find { it.id == id && !it.deleted } ?: return this
        if (stamp <= existing.stamp) return this
        return copy(propertyCategories = mergeEntries(propertyCategories, listOf(existing.copy(stamp = stamp, deleted = true))))
    }

    private val trading by lazy { Trading(lots, sales, splits) }

    fun instrumentKey(portfolioId: String, listing: Listing): String = trading.instrumentKey(portfolioId, listing)

    fun splitsFor(portfolioId: String, listing: Listing): List<StockSplit> =
        trading.splitRecords(portfolioId, instrumentKey(portfolioId, listing)).filterNot(StockSplit::deleted)

    fun splitsForPortfolio(portfolioId: String): List<StockSplit> = trading.splitRecords(portfolioId).filterNot(StockSplit::deleted)

    fun tradeReport(portfolioId: String? = null): TradeReport {
        val report = trading.report
        if (portfolioId == null) return report
        return TradeReport(report.openLots.filter { it.lot.portfolioId == portfolioId },
            report.sales.filter { it.sale.portfolioId == portfolioId })
    }

    val activePortfolios: List<Portfolio>
        get() {
            val known = portfolios.associateBy { it.id }
            val active = portfolios.filterNot { it.deleted }
            val activeIds = active.mapTo(mutableSetOf()) { it.id }
            val recovered = (activeLots.map { it.portfolioId } + activeSales.map { it.portfolioId } + activeCashOperations.map { it.portfolioId })
                .distinct().filterNot { it in activeIds }
                .map { id -> Portfolio(id, known[id]?.name ?: "Восстановленный портфель") }
            return (active + recovered).sortedWith(compareBy({ it.name.lowercase(Locale.ROOT) }, { it.id }))
        }

    val activeAssetGroups: List<AssetGroup> by lazy {
        assetGroups.filterNot { it.deleted }.sortedWith(compareBy(AssetGroup::order, AssetGroup::id))
    }
    private val assetOrganization by lazy { AssetOrganization(this) }

    fun assetRefs(groupId: String?): List<AssetRef> = assetOrganization.inGroup(groupId).map(AssetPlacement::asset)

    fun withAssetGroup(id: String, name: String, stamp: Stamp): Book {
        val previous = assetGroups.find { it.id == id }
        val trimmed = name.trim()
        if (previous != null && (previous.deleted || stamp <= previous.stamp || trimmed == previous.name)) return this
        val order = previous?.order ?: orderAfter(activeAssetGroups.lastOrNull()?.order)
        return copy(assetGroups = mergeEntries(assetGroups, listOf(AssetGroup(id, trimmed, order, stamp))))
    }

    fun withoutAssetGroup(id: String, stamp: Stamp): Book {
        val group = activeAssetGroups.find { it.id == id } ?: return this
        if (stamp <= group.stamp) return this
        return copy(assetGroups = mergeEntries(assetGroups, listOf(group.copy(stamp = stamp, deleted = true))))
    }

    fun withAssetPlaced(asset: AssetRef, groupId: String?, stamp: Stamp): Book {
        val group = assetOrganization
        val current = group.placement(asset) ?: return this
        if (stamp <= current.stamp || groupId == group.groupOf(current) || groupId != null && !group.hasGroup(groupId)) return this
        val order = orderAfter(group.inGroup(groupId).lastOrNull()?.order)
        return copy(assetPlacements = mergeEntries(assetPlacements, listOf(current.copy(groupId = groupId, order = order, stamp = stamp))))
    }

    fun withAssetMoved(asset: AssetRef, offset: Int, stamp: Stamp): Book {
        val group = assetOrganization
        val current = group.placement(asset) ?: return this
        val assets = group.inGroup(group.groupOf(current))
        val moved = assets.moveBy(assets.indexOf(current), offset, AssetPlacement::order)
        if (moved.isEmpty() || moved.any { (entry, _) -> stamp <= entry.stamp }) return this
        return copy(assetPlacements = mergeEntries(assetPlacements, moved.map { (entry, order) ->
            entry.copy(order = order, stamp = stamp)
        }))
    }

    internal fun withGroupedAssetMoved(groupId: String?, key: String, offset: Int, stamp: Stamp): Book {
        val records = assetOrganization.inGroup(groupId)
        val rows = groupAssetRows(records.map(AssetPlacement::asset)).toMutableList()
        val index = rows.indexOfFirst { it.key == key }
        val target = index + offset
        if (index !in rows.indices || target !in rows.indices || offset == 0) return this
        if (rows.all { it.assets.size == 1 }) return withAssetMoved(rows[index].assets.single(), offset, stamp)
        val byRef = records.associateBy(AssetPlacement::asset)
        val anchors = rows.associate { it.key to byRef.getValue(it.assets.first()).order }
        val moved = rows.moveBy(index, offset) { anchors.getValue(it.key) }.associate { (row, rank) -> row.key to rank }
        rows.add(target, rows.removeAt(index))
        val updates = rows.flatMapIndexed { rowIndex, row ->
            val rank = moved[row.key] ?: return@flatMapIndexed emptyList()
            val next = rows.getOrNull(rowIndex + 1)?.let { moved[it.key] ?: anchors.getValue(it.key) }
            val gap = (next ?: orderAfter(rank)).subtract(rank)
            // Fractional ranks preserve the order of the lots within the visible portfolio row.
            val divisions = java.math.BigInteger.ONE.shiftLeft(Integer.SIZE - Integer.numberOfLeadingZeros(row.assets.size))
            val step = gap.divide(divisions.toBigDecimal())
            row.assets.mapIndexed { itemIndex, ref ->
                byRef.getValue(ref).copy(order = rank.add(step.multiply(itemIndex.toBigDecimal())), stamp = stamp)
            }
        }
        if (updates.any { stamp <= byRef.getValue(it.asset).stamp }) return this
        return copy(assetPlacements = mergeEntries(assetPlacements, updates))
    }

    fun withAssetGroupMoved(id: String, offset: Int, stamp: Stamp): Book {
        val groups = activeAssetGroups
        val moved = groups.moveBy(groups.indexOfFirst { it.id == id }, offset, AssetGroup::order)
        if (moved.isEmpty() || moved.any { (entry, _) -> stamp <= entry.stamp }) return this
        return copy(assetGroups = mergeEntries(assetGroups, moved.map { (entry, order) ->
            entry.copy(order = order, stamp = stamp)
        }))
    }

    fun withPropertyMoved(id: String, offset: Int, stamp: Stamp): Book {
        val orders = propertyRanks()
        val moved = orders.moveBy(orders.indexOfFirst { it.id == id }, offset, PropertyOrder::order)
        if (moved.isEmpty() || moved.any { (record, _) -> stamp <= record.stamp }) return this
        val stored = propertyOrders.mapTo(hashSetOf(), PropertyOrder::id)
        val changed = moved.associate { (record, order) -> record.id to order }
        val updates = orders.filter { it.id in changed || it.id !in stored }
            .map { record -> changed[record.id]?.let { record.copy(order = it, stamp = stamp) } ?: record }
        return copy(propertyOrders = mergeEntries(propertyOrders, updates))
    }

    fun nextStamp(device: String): Stamp {
        val entries = sequenceOf(portfolios, lots, properties, accounts, assetGroups, assetPlacements, sales, splits, cashOperations, propertyCategories, propertyOrders, accountOperations)
            .flatten().map { it.stamp.counter }
        val links = lots.asSequence().mapNotNull { it.quoteLink?.stamp?.counter } +
            sales.asSequence().mapNotNull { it.quoteLink?.stamp?.counter } +
            splits.asSequence().mapNotNull { it.quoteLink?.stamp?.counter }
        val max = (entries + links).maxOrNull() ?: 0L
        return Stamp(max + 1, device)
    }

    fun withSavedAccount(account: FinancialAccount): Book {
        require(accounts.none { it.id == account.id && it.deleted }) { "Этот счёт уже удалён" }
        val saved = if (account.opened != null && account.openingPrincipal == null) {
            account.copy(openingPrincipal = account.balance.amount)
        } else account
        return copy(accounts = mergeEntries(accounts, listOf(saved)))
    }

    fun withSavedLots(purchases: List<Lot>, stamp: Stamp): Book {
        require(purchases.isNotEmpty()) { "Добавьте хотя бы одну покупку" }
        val first = purchases.first()
        require(purchases.all { it.portfolioId == first.portfolioId && it.purchased == first.purchased }) {
            "Выберите один портфель и одну дату для всех покупок"
        }
        require(activePortfolios.any { it.id == first.portfolioId }) { "Этот портфель уже удалён" }
        val ids = purchases.mapTo(hashSetOf()) { it.id }
        require(ids.size == purchases.size) { "В списке есть повторяющиеся покупки" }
        require(lots.none { it.id in ids && it.deleted }) { "Одна из покупок уже удалена" }
        val previous = lots.associateBy(Lot::id)
        val changed = purchases.filter { item -> previous[item.id]?.let { stamp > it.stamp } ?: true }.map { item ->
            val stored = previous[item.id]
            if (stored?.quoteLink?.originalKey == item.listing.key) item.copy(listing = stored.listing) else item
        }
        val verified = changed.mapNotNull { item ->
            val old = previous[item.id]?.listing ?: return@mapNotNull null
            if (old != item.listing && old.canResolveToMoex(item.listing)) old to item.listing else null
        }.toMap()
        val routed = replaceMoexRoutes(verified, stamp, includeManualPrices = true)
        val changedIds = changed.mapTo(hashSetOf(), Lot::id)
        val routedById = routed.lots.associateBy(Lot::id)
        val updated = routed.copy(lots = mergeEntries(routed.lots.filterNot { it.id in changedIds },
            changed.map { lot ->
                val link = routedById[lot.id]?.takeIf { it.listing.key == lot.listing.key }?.quoteLink
                lot.copy(stamp = stamp, deleted = false, quoteLink = link,
                    sourceFingerprint = previous[lot.id]?.sourceFingerprint ?: lot.sourceFingerprint)
            }))
        return validateTradeChange(updated)
    }

    fun withoutLot(id: String, stamp: Stamp): Book {
        val lot = lots.find { it.id == id } ?: return this
        if (lot.deleted || stamp <= lot.stamp) return this
        return validateTradeChange(copy(lots = mergeEntries(lots, listOf(lot.copy(stamp = stamp, deleted = true)))))
    }

    fun withSavedSale(sale: Sale): Book {
        val previous = sales.find { it.id == sale.id }
        require(previous == null || !previous.deleted) { "Эта продажа уже удалена" }
        if (previous != null && sale.stamp <= previous.stamp) return this
        require(sale.date <= LocalDate.now()) { "Дата продажи не может быть в будущем" }
        require(activePortfolios.any { it.id == sale.portfolioId }) { "Этот портфель уже удалён" }
        val listing = previous?.takeIf { it.quoteLink?.originalKey == sale.listing.key }?.listing ?: sale.listing
        val link = previous?.takeIf { it.listing.key == listing.key }?.quoteLink
        val updated = copy(sales = mergeEntries(sales, listOf(sale.copy(listing = listing, deleted = false, quoteLink = link,
            sourceFingerprint = previous?.sourceFingerprint ?: sale.sourceFingerprint))))
        return validateTradeChange(updated, sale.id)
    }

    fun withoutSale(id: String, stamp: Stamp): Book {
        val sale = sales.find { it.id == id } ?: return this
        if (sale.deleted || stamp <= sale.stamp) return this
        return copy(sales = mergeEntries(sales, listOf(sale.copy(stamp = stamp, deleted = true))))
    }

    fun withoutCashOperation(id: String, stamp: Stamp): Book {
        val operation = cashOperations.find { it.id == id } ?: return this
        if (operation.deleted || stamp <= operation.stamp) return this
        return copy(cashOperations = mergeEntries(cashOperations, listOf(operation.copy(stamp = stamp, deleted = true))))
    }

    fun withSavedSplit(portfolioId: String, listing: Listing, terms: SplitTerms, stamp: Stamp, replacingId: String? = null): Book {
        require(terms.date <= LocalDate.now()) { "Дата сплита не может быть в будущем" }
        require(listing.category != Category.BOND) { "Сплиты доступны для акций и фондов" }
        val key = instrumentKey(portfolioId, listing)
        val eligible = activeLots.any { it.portfolioId == portfolioId && it.availableOn < terms.date &&
            instrumentKey(portfolioId, it.listing) == key }
        require(eligible) { "В этом портфеле нет покупок или снимков остатка до даты сплита" }
        val records = trading.splitRecords(portfolioId, key)
        val replacing = replacingId?.let { id ->
            requireNotNull(records.find { it.id == id && !it.deleted }) { "Сплит уже изменён или удалён" }
        }
        val previous = records.find { it.terms.date == terms.date }
        require(previous == null || previous.deleted || previous.id == replacingId) { "Сплит на эту дату уже применён" }
        if (previous != null && stamp <= previous.stamp) return this
        if (replacing != null && stamp <= replacing.stamp) return this
        val origin = "${portfolioId.length}:$portfolioId:$key:${terms.date}"
        val usedIds = splits.mapTo(hashSetOf(), StockSplit::id)
        val id = replacing?.id ?: previous?.id ?: generateSequence(0) { it + 1 }
            .map { UUID.nameUUIDFromBytes("$origin:$it".encodeToByteArray()).toString() }.first { it !in usedIds }
        val split = StockSplit(id, portfolioId, listing, terms, stamp,
            quoteLink = (replacing ?: previous)?.takeIf { it.listing.key == listing.key }?.quoteLink)
        return validateTradeChange(copy(splits = mergeEntries(splits, listOf(split))))
    }

    fun withoutSplit(id: String, stamp: Stamp): Book {
        val previous = splits.find { it.id == id } ?: return this
        if (previous.deleted || stamp <= previous.stamp) return this
        val removed = previous.copy(stamp = stamp, deleted = true)
        return validateTradeChange(copy(splits = mergeEntries(splits, listOf(removed))))
    }

    private fun validateTradeChange(updated: Book, savedSaleId: String? = null): Book {
        if (updated.sales.none { !it.deleted }) return updated
        val shortages = updated.tradeReport().sales.filter { it.unmatchedQuantity.signum() > 0 }
        require(shortages.none { it.sale.id == savedSaleId }) { "На дату продажи недостаточно бумаг в портфеле" }
        if (shortages.isNotEmpty()) {
            val previous = tradeReport().sales.associate { it.sale.id to it.unmatchedQuantity }
            require(shortages.none { it.unmatchedQuantity > (previous[it.sale.id] ?: BigDecimal.ZERO) }) {
                "После изменения не хватит бумаг для сохранённой продажи"
            }
        }
        return updated
    }

    fun withImportedLots(purchases: List<Lot>): Book {
        val known = lots.mapTo(hashSetOf(), Lot::id)
        val new = purchases.filterNot { it.id in known }
        // An edit or deletion on either device must win over an independent import of the same file.
        return if (new.isEmpty()) this else withSavedLots(new, Stamp.Initial)
    }

    fun withResolvedMoexListings(resolved: Map<Listing, Listing>, device: String): Book {
        if (resolved.isEmpty()) return this
        val migrated = replaceMoexRoutes(resolved, nextStamp(device))
        // A relink is metadata repair. Do not change which sales are covered by purchases.
        return try {
            validateTradeChange(migrated)
        } catch (_: IllegalArgumentException) {
            this
        }
    }

    private fun replaceMoexRoutes(resolved: Map<Listing, Listing>, stamp: Stamp, includeManualPrices: Boolean = false): Book {
        if (resolved.isEmpty()) return this
        val candidates = activeLots.filter {
            includeManualPrices || it.matchingManualPrice(splitsFor(it.portfolioId, it.listing).lastOrNull()?.terms?.date) == null
        }.mapNotNull { lot ->
            val target = resolved[lot.listing]?.takeIf(lot.listing::canResolveToMoex) ?: return@mapNotNull null
            (lot.portfolioId to instrumentKey(lot.portfolioId, lot.listing)) to target
        }.groupBy({ it.first }, { it.second })
        val shared = candidates.mapValues { (_, targets) -> targets.distinctBy { it.isin.ifEmpty { it.key } }.singleOrNull() }
        fun target(portfolio: String, original: Listing): Listing? =
            shared[portfolio to instrumentKey(portfolio, original)]?.takeIf(original::canResolveToMoex)
        return copy(
            lots = lots.map { lot ->
                val direct = target(lot.portfolioId, lot.listing)
                if (!lot.deleted && direct != null && direct != lot.listing) {
                    lot.copy(listing = direct, quoteLink = QuoteLink(lot.quoteLink?.originalKey ?: lot.listing.key, stamp))
                } else lot
            },
            sales = sales.map { sale ->
                val direct = target(sale.portfolioId, sale.listing)
                if (!sale.deleted && direct != null && direct != sale.listing) {
                    sale.copy(listing = direct, quoteLink = QuoteLink(sale.quoteLink?.originalKey ?: sale.listing.key, stamp))
                } else sale
            },
            splits = splits.map { split ->
                val direct = target(split.portfolioId, split.listing)
                if (direct != null && direct != split.listing) {
                    split.copy(listing = direct, quoteLink = QuoteLink(split.quoteLink?.originalKey ?: split.listing.key, stamp))
                } else split
            },
        )
    }

    fun merge(other: Book): Book = Book(
        mergeEntries(portfolios, other.portfolios),
        mergeTrades(lots, other.lots, Lot::listing, Lot::quoteLink) { lot, listing, link -> lot.copy(listing = listing, quoteLink = link) },
        mergeEntries(properties, other.properties),
        // A pre-ledger copy cannot replace the starting snapshot of an account with configured tracking.
        mergeEntries(accounts, other.accounts,
            compareBy<FinancialAccount>({ it.deleted }, { it.balanceSince != null }, { it.stamp })),
        mergeAssetGroups(assetGroups, other.assetGroups),
        mergeEntries(assetPlacements, other.assetPlacements),
        mergeTrades(sales, other.sales, Sale::listing, Sale::quoteLink) { sale, listing, link -> sale.copy(listing = listing, quoteLink = link) },
        mergeTrades(splits, other.splits, StockSplit::listing, StockSplit::quoteLink) { split, listing, link -> split.copy(listing = listing, quoteLink = link) },
        mergeEntries(cashOperations, other.cashOperations),
        mergePropertyCategories(propertyCategories, other.propertyCategories),
        mergeEntries(propertyOrders, other.propertyOrders),
        mergeEntries(accountOperations, other.accountOperations, compareBy<AccountOperation>({ it.deleted }, { it.stamp })),
    )
}

private fun mergePropertyCategories(first: List<PropertyCategory>, second: List<PropertyCategory>): List<PropertyCategory> {
    val removed = (first + second).filter { it.deleted }.mapTo(hashSetOf(), PropertyCategory::id)
    return mergeEntries(first, second).map { if (it.id in removed) it.copy(deleted = true) else it }
}

private fun mergeAssetGroups(first: List<AssetGroup>, second: List<AssetGroup>): List<AssetGroup> {
    val removed = (first + second).filter { it.deleted }.mapTo(hashSetOf(), AssetGroup::id)
    // Group IDs are never re-used. A concurrent rename or reorder can carry a newer stamp.
    return mergeEntries(first, second).map { group ->
        if (!group.deleted && group.id in removed) group.copy(deleted = true) else group
    }
}

private fun <T : Entry> mergeEntries(
    first: List<T>, second: List<T>, priority: Comparator<T> = compareBy { it.stamp },
): List<T> = (first + second).groupBy { it.id }.values.map { it.maxWith(priority) }.sortedBy { it.id }

private fun <T : Entry> mergeTrades(
    first: List<T>, second: List<T>, listing: (T) -> Listing, link: (T) -> QuoteLink?,
    relink: (T, Listing, QuoteLink) -> T,
): List<T> = (first + second).groupBy { it.id }.values.map { entries ->
    val record = entries.maxBy { it.stamp }
    if (record.deleted) record else {
        val original = link(record)?.originalKey ?: listing(record).key
        val newest = entries.filter { !it.deleted && listing(it).currency == listing(record).currency }
            .mapNotNull { entry -> link(entry)?.takeIf { it.originalKey == original }?.let { entry to it } }
            .maxByOrNull { it.second.stamp }
        if (newest == null) record else relink(record, listing(newest.first), newest.second)
    }
}.sortedBy { it.id }

fun validIsin(value: String): Boolean {
    val isin = value.trim().uppercase(Locale.ROOT)
    if (!isin.matches(Regex("[A-Z]{2}[A-Z0-9]{9}[0-9]"))) return false
    val digits = buildString {
        for (char in isin) {
            if (char in 'A'..'Z') append(char - 'A' + 10) else append(char)
        }
    }
    return digits.reversed().mapIndexed { index, char ->
        val n = char.digitToInt() * if (index % 2 == 0) 1 else 2
        n / 10 + n % 10
    }.sum() % 10 == 0
}
