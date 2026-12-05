package ru.depot.core

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.time.LocalDate

private val cryptoSymbol = Regex("[A-Z0-9][A-Z0-9._-]{0,15}")
internal fun validCryptoSymbol(value: String) = cryptoSymbol.matches(value)

data class CryptoHolding(
    val symbol: String,
    val quantity: BigDecimal,
    val unitPrice: Money,
    val pricedOn: LocalDate? = null,
    val storage: String = "",
) {
    init {
        require(validCryptoSymbol(symbol)) { "Введите тикер, например BTC или ETH" }
        require(quantity.signum() > 0 && quantity.precision() <= 32 && quantity.scale() in 0..18) {
            "Введите положительное количество монет"
        }
        require(storage.length <= 100) { "Название места хранения слишком длинное" }
    }

    val value: Money
        get() {
            val total = quantity.multiply(unitPrice.amount).round(MathContext(32, RoundingMode.HALF_UP))
            val rounded = total.setScale(total.scale().coerceIn(-16, 24), RoundingMode.HALF_UP)
            require(rounded.precision() <= 32) { "Оценка криптоактива слишком велика" }
            return Money(rounded, unitPrice.currency)
        }
}

data class LegacyCryptoDetails(
    val storage: String,
    val note: String,
    val pricedOn: LocalDate?,
    val purchaseDateKnown: Boolean,
) {
    init { require(storage.length <= 100 && note.length <= 1000) }
}

private const val migratedPortfolioId = "legacy-crypto-portfolio"
private val undatedBalance = LocalDate.ofEpochDay(0)

internal fun Book.migrateCryptoProperties(): Book {
    val legacy = properties.filter { it.crypto != null }
    if (legacy.isEmpty()) return this
    val purchases = legacy.associate { property ->
        val holding = checkNotNull(property.crypto)
        val purchased = property.acquired ?: holding.pricedOn ?: undatedBalance
        property.id to Lot(
            "legacy-crypto:${property.id}", migratedPortfolioId,
            Listing(holding.symbol, property.name, "", holding.unitPrice.currency, category = Category.CRYPTO),
            holding.quantity, null, BigDecimal.ZERO, purchased, property.debt, holding.unitPrice,
            stamp = property.stamp, deleted = property.deleted,
            quantityAsOf = holding.pricedOn.takeIf { property.acquired == null },
            legacyCrypto = LegacyCryptoDetails(holding.storage, property.note, holding.pricedOn, property.acquired != null),
        )
    }
    val placements = assetPlacements.filter { it.asset.kind == AssetKind.PROPERTY && it.asset.id in purchases }
    val migrated = Book(
        portfolios = if (legacy.any { !it.deleted } && portfolios.none { it.id == migratedPortfolioId }) {
            listOf(Portfolio(migratedPortfolioId, "Криптовалюта"))
        } else emptyList(),
        lots = purchases.values.toList(),
        assetPlacements = placements.map { it.copy(asset = AssetRef(AssetKind.LOT, purchases.getValue(it.asset.id).id)) },
    )
    return copy(
        properties = properties.filterNot { it.id in purchases },
        propertyOrders = propertyOrders.filterNot { it.id in purchases },
        assetPlacements = assetPlacements - placements.toSet(),
    ).merge(migrated)
}
