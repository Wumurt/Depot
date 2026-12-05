package ru.depot

import org.junit.Assert.*
import org.junit.Test
import ru.depot.core.*
import java.math.BigDecimal
import java.time.LocalDate

class CryptoHoldingTest {
    private val dated = LocalDate.of(2026, 12, 1)
    private val bitcoin = CryptoHolding("BTC", "0.125005".toBigDecimal(),
        Money("40000".toBigDecimal(), Fx.USD), dated, "Холодный кошелёк")

    @Test fun cryptoPositionIsValuedInFiatAndFlowsThroughCapitalAndGroups() {
        val debt = Money("100".toBigDecimal(), Fx.USD)
        val property = Property("bitcoin", "Bitcoin", Category.CRYPTO, bitcoin.value, debt, null,
            note = "Заметка о покупке", stamp = Stamp(1, "phone"), crypto = bitcoin)
        val ref = AssetRef(AssetKind.PROPERTY, property.id)
        val book = Book(properties = listOf(property)).withAssetGroup("coins", "Монеты", Stamp(1, "phone"))
            .withAssetPlaced(ref, "coins", Stamp(2, "phone"))
        val restored = Codec.book(Codec.encodeBook(book))
        val cache = MarketCache(rates = Rates(dated, mapOf(Fx.USD to "90".toBigDecimal())))
        assertTrue(restored.activeProperties.isEmpty())
        val portfolio = restored.activePortfolios.single()
        assertEquals("Криптовалюта", portfolio.name)
        val lot = restored.activeLots.single()
        assertEquals(portfolio.id, lot.portfolioId)
        assertEquals("BTC", lot.listing.symbol)
        assertEquals(bitcoin.quantity, lot.quantity)
        assertEquals(bitcoin.unitPrice, lot.manualPrice)
        assertEquals(debt, lot.debt)
        assertNull(lot.unitCost)
        assertEquals(bitcoin.pricedOn, lot.quantityAsOf)
        assertEquals(LegacyCryptoDetails(bitcoin.storage, property.note, bitcoin.pricedOn, false), lot.legacyCrypto)
        assertEquals("5000.20", bitcoin.value.amount.setScale(2).toPlainString())
        assertEquals("450018.00", analyze(restored, cache, Fx.RUB).gross.setScale(2).toPlainString())
        assertEquals(Category.CRYPTO, analyze(restored, cache, Fx.RUB).allocation.single().category)
        assertEquals(listOf(AssetRef(AssetKind.LOT, lot.id)), restored.assetRefs("coins"))
        assertEquals(Category.CRYPTO, balanceParts(restored, cache).assets.single().category)
        assertEquals(restored, Codec.book(Codec.encodeBook(restored)))
        assertEquals(restored, restored.merge(Codec.book(Codec.encodeBook(book))))
        val deleted = restored.withoutLot(lot.id, Stamp(3, "phone"))
        assertTrue(deleted.merge(Codec.book(Codec.encodeBook(book))).activeLots.isEmpty())
    }

    @Test fun cryptoLotsTradeFractionalCoinsWithoutMatchingANamesakeStock() {
        val coin = Listing("BTC", "Bitcoin", "", Fx.RUB, category = Category.CRYPTO)
        val stock = Listing("BTC", "Stock", "", Fx.RUB)
        val amount = "0.000000000000000001".toBigDecimal()
        val price = Money("2500000".toBigDecimal(), Fx.RUB)
        val book = Book(portfolios = listOf(Portfolio("portfolio", "Инвестиции")))
            .withSavedLots(listOf(
                Lot("coin", "portfolio", coin, amount, price, BigDecimal.ZERO, dated, null),
                Lot("stock", "portfolio", stock, BigDecimal.ONE, price, BigDecimal.ZERO, dated, null)
            ), Stamp(1, "phone"))
        assertNotEquals(book.instrumentKey("portfolio", coin), book.instrumentKey("portfolio", stock))
        assertFalse(coin.canLookUpMoex)
        val sold = book.withSavedSale(Sale("sale", "portfolio", coin, amount, price, BigDecimal.ZERO, dated, Stamp(2, "phone")))
        assertEquals("stock", sold.tradeReport().openLots.single().lot.id)
        assertEquals(0, sold.tradeReport().sales.single().unmatchedQuantity.signum())
        assertEquals(sold, Codec.book(Codec.encodeBook(sold)))
    }

    @Test fun recordedPurchaseDateIsUsableAndAQuotingDateDoesNotDelayAnExistingAsset() {
        val today = LocalDate.now()
        val acquired = today.minusYears(1)
        val futureQuote = bitcoin.copy(pricedOn = today.plusDays(2))
        val old = Book(properties = listOf(
            Property("btc", "Bitcoin", Category.CRYPTO, bitcoin.value, null, acquired, crypto = bitcoin),
            Property("coins", "Bitcoin", Category.CRYPTO, futureQuote.value, null, null, crypto = futureQuote),
        ))
        val migrated = Codec.book(Codec.encodeBook(old))
        val purchase = migrated.activeLots.single { it.id.endsWith(":btc") }
        assertNull(purchase.quantityAsOf)
        assertEquals(acquired, purchase.purchased)
        assertEquals(2, migrated.tradeReport().openLots.size)
        val sale = Sale("sell", purchase.portfolioId, purchase.listing, "0.01".toBigDecimal(),
            bitcoin.unitPrice, BigDecimal.ZERO, acquired.plusDays(1), Stamp(1, "phone"))
        assertEquals(0, migrated.withSavedSale(sale).tradeReport().sales.single().unmatchedQuantity.signum())
    }

    @Test fun handlesProductsOfTwoHighPrecisionFormInputs() {
        val amount = bitcoin.copy(quantity = "0.123456789012345678".toBigDecimal(),
            unitPrice = Money("1000000000.123456789012345678".toBigDecimal(), Fx.USD)).value.amount
        assertEquals("123456789.03", amount.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString())
        assertTrue(amount.precision() <= 32)
    }

    @Test fun keepsSmallFractionalBalancesAndValidatesInconsistentValuations() {
        val tiny = CryptoHolding("ETH", "0.000000000000000001".toBigDecimal(),
            Money("1234.56789".toBigDecimal(), Fx.USD), dated)
        assertEquals("0.00000000000000123456789", tiny.value.amount.toPlainString())
        assertThrows(IllegalArgumentException::class.java) { bitcoin.copy(quantity = BigDecimal.ZERO) }
        assertThrows(IllegalArgumentException::class.java) {
            Property("btc", "Bitcoin", Category.CRYPTO, Money(BigDecimal.ONE, Fx.USD), null, null, crypto = bitcoin)
        }
    }
}
