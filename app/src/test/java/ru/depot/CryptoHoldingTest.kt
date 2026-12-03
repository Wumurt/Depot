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
        val property = Property("bitcoin", "Bitcoin", Category.CRYPTO, bitcoin.value, null, null, crypto = bitcoin)
        val ref = AssetRef(AssetKind.PROPERTY, property.id)
        val book = Book(properties = listOf(property)).withAssetGroup("coins", "Монеты", Stamp(1, "phone"))
            .withAssetPlaced(ref, "coins", Stamp(2, "phone"))
        val restored = Codec.book(Codec.encodeBook(book))
        val cache = MarketCache(rates = Rates(dated, mapOf(Fx.USD to "90".toBigDecimal())))
        assertEquals(book, restored)
        assertEquals("5000.20", bitcoin.value.amount.setScale(2).toPlainString())
        assertEquals("450018.00", analyze(restored, cache, Fx.RUB).gross.setScale(2).toPlainString())
        assertEquals(Category.CRYPTO, analyze(restored, cache, Fx.RUB).allocation.single().category)
        assertEquals(listOf(ref), restored.assetRefs("coins"))
        assertEquals(Category.CRYPTO, balanceParts(restored, cache).assets.single().category)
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
