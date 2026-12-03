package ru.depot.core

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.time.LocalDate

private val cryptoSymbol = Regex("[A-Z0-9][A-Z0-9._-]{0,15}")

data class CryptoHolding(
    val symbol: String,
    val quantity: BigDecimal,
    val unitPrice: Money,
    val pricedOn: LocalDate? = null,
    val storage: String = "",
) {
    init {
        require(cryptoSymbol.matches(symbol)) { "Введите тикер, например BTC или ETH" }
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
