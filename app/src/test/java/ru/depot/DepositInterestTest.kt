package ru.depot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import ru.depot.core.AccountType
import ru.depot.core.Capitalization
import ru.depot.core.FinancialAccount
import ru.depot.core.Fx
import ru.depot.core.Money
import ru.depot.core.depositForecast
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

class DepositInterestTest {
    private val today = LocalDate.of(2024, 1, 31)
    private val deposit = FinancialAccount("deposit", "Вклад", AccountType.DEPOSIT,
        Money("365000".toBigDecimal(), Fx.RUB), "10".toBigDecimal())

    @Test fun usesActualDaysInNextCalendarMonthAndInFullTerm() {
        val forecast = deposit.copy(maturity = LocalDate.of(2024, 4, 10)).depositForecast(today)!!

        assertEquals("2900.00", forecast.monthlyInterest.cents())
        assertEquals("7000.00", forecast.termInterest?.cents())
    }

    @Test fun monthlyCapitalizationAccruesOnInterestAndProratesTheFinalPartialMonth() {
        val forecast = deposit.copy(maturity = LocalDate.of(2024, 4, 10), capitalization = Capitalization.MONTHLY)
            .depositForecast(today)!!

        assertEquals("2900.00", forecast.monthlyInterest.cents())
        assertEquals("7041.14", forecast.termInterest?.cents())
    }

    @Test fun nearMaturityCapsNextMonthAtTheEndOfTheDeposit() {
        val forecast = deposit.copy(maturity = LocalDate.of(2024, 2, 5), capitalization = Capitalization.MONTHLY)
            .depositForecast(today)!!

        assertEquals("500.00", forecast.monthlyInterest.cents())
        assertEquals("500.00", forecast.termInterest?.cents())
    }

    @Test fun missingMaturityStillAllowsAMonthlyEstimate() {
        val forecast = deposit.depositForecast(today)!!

        assertEquals("2900.00", forecast.monthlyInterest.cents())
        assertNull(forecast.termInterest)
    }

    @Test fun nonDepositsAndDepositsWithoutAnyRemainingAccrualHaveNoForecast() {
        assertNull(deposit.copy(annualRate = null).depositForecast(today))
        assertNull(deposit.copy(maturity = today).depositForecast(today))
        assertNull(deposit.copy(maturity = today.minusDays(1)).depositForecast(today))
        assertNull(deposit.copy(deleted = true).depositForecast(today))
        for (type in AccountType.entries.filterNot { it == AccountType.DEPOSIT }) {
            assertNull(deposit.copy(type = type).depositForecast(today))
        }
    }

    @Test(timeout = 2000) fun anUnrepresentableTermDoesNotPreventTheMonthlyForecast() {
        val forecast = deposit.copy(maturity = LocalDate.MAX, capitalization = Capitalization.MONTHLY)
            .depositForecast(today)!!

        assertEquals("2900.00", forecast.monthlyInterest.cents())
        assertNull(forecast.termInterest)
    }

    @Test(timeout = 2000) fun capitalizationAcrossRepeatedCalendarCyclesKeepsTheMonthEndAnchor() {
        val forecast = deposit.copy(annualRate = "0.5".toBigDecimal(), maturity = LocalDate.of(2824, 2, 29),
            capitalization = Capitalization.MONTHLY).depositForecast(today)!!

        assertEquals("19607612.95", forecast.termInterest?.cents())
    }

    @Test(timeout = 2000) fun zeroRateOnAVeryLongDepositProducesZeroInterest() {
        val forecast = deposit.copy(annualRate = BigDecimal.ZERO, maturity = LocalDate.MAX,
            capitalization = Capitalization.MONTHLY).depositForecast(today)!!

        assertEquals("0.00", forecast.monthlyInterest.cents())
        assertEquals("0.00", forecast.termInterest?.cents())
    }

    private fun BigDecimal.cents() = setScale(2, RoundingMode.HALF_UP).toPlainString()
}
