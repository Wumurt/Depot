package ru.depot

import org.junit.Assert.*
import org.junit.Test
import ru.depot.core.*
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

class DepositContractTest {
    private val opened = LocalDate.of(2024, 1, 31)
    private val closing = LocalDate.of(2024, 4, 10)
    private val deposit = FinancialAccount("term", "Вклад", AccountType.DEPOSIT,
        Money("400000".toBigDecimal(), Fx.RUB), "10".toBigDecimal(), closing,
        opened = opened, openingPrincipal = "365000".toBigDecimal())

    @Test fun contractStartsAtOpeningAndUsesTheOpeningPrincipal() {
        assertEquals("7000.00", deposit.estimatedTermInterest()?.cents())
        assertEquals("7041.14", deposit.copy(capitalization = Capitalization.MONTHLY).estimatedTermInterest()?.cents())
        assertEquals("7000.00", deposit.contractInterest()?.cents())
        assertNotEquals("7000.00", deposit.depositForecast(opened.plusDays(15))?.termInterest?.cents())
    }

    @Test fun manualContractAmountRoundTripsAndAutomaticAmountCanBeRestored() {
        val edited = deposit.copy(termInterestOverride = "6942.35".toBigDecimal())
        val book = Book(accounts = listOf(edited))
        val restored = Codec.book(Codec.encodeBook(book)).activeAccounts.single()
        assertEquals(edited, restored)
        assertEquals("6942.35", restored.contractInterest()?.cents())
        assertEquals("7000.00", restored.copy(termInterestOverride = null).contractInterest()?.cents())
        assertNull(restored.depositForecast(closing))
    }

    @Test fun firstSaveCapturesTheCurrentBalanceAsTheDefaultOpeningPrincipal() {
        val firstSave = Book().withSavedAccount(deposit.copy(openingPrincipal = null)).activeAccounts.single()
        assertEquals(firstSave.balance.amount, firstSave.openingPrincipal)
        val edited = firstSave.copy(balance = Money("450000".toBigDecimal(), Fx.RUB))
        assertEquals(firstSave.contractInterest()?.cents(), edited.contractInterest()?.cents())
    }

    @Test fun rejectsReversedDatesAndAllowsLegacyForecasts() {
        assertThrows(IllegalArgumentException::class.java) { deposit.copy(opened = closing.plusDays(1)) }
        assertThrows(IllegalArgumentException::class.java) { deposit.copy(maturity = null, termInterestOverride = BigDecimal.ONE) }
        val legacy = deposit.copy(opened = null, openingPrincipal = null)
        assertNull(legacy.contractInterest())
        assertNotNull(legacy.depositForecast(opened))
    }

    private fun BigDecimal.cents() = setScale(2, RoundingMode.HALF_UP).toPlainString()
}
