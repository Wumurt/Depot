package ru.depot.core

import java.math.BigDecimal
import java.time.LocalDate
import java.time.temporal.ChronoField.PROLEPTIC_MONTH
import java.time.temporal.ChronoUnit.DAYS

enum class Capitalization(val title: String) {
    NONE("Без капитализации"),
    MONTHLY("Ежемесячная"),
}

/** [termInterest] is available for a dated deposit when the estimate fits the display range. */
data class DepositForecast(val monthlyInterest: BigDecimal, val termInterest: BigDecimal?)

private const val monthsPerCalendarCycle = 400L * 12
private val annualPercentDayCount = BigDecimal(36500)
// Keep the size of a projected balance bounded even for extreme imported dates or rates.
private val forecastBalanceLimit = BigDecimal("1E+80")

/** Computes interest from the opening date using the agreed principal and the capitalization schedule. */
fun FinancialAccount.estimatedTermInterest(): BigDecimal? {
    if (type != AccountType.DEPOSIT || deleted) return null
    val start = opened ?: return null
    val end = maturity ?: return null
    val rate = annualRate ?: return null
    val principal = openingPrincipal ?: balance.amount
    val dailyRate = rate.divide(annualPercentDayCount, precision)
    return if (capitalization == Capitalization.MONTHLY) principal.compoundInterest(start, end, dailyRate)
    else principal.simpleInterest(start, end, dailyRate)
}

fun FinancialAccount.contractInterest(): BigDecimal? =
    if (deleted) null else termInterestOverride ?: estimatedTermInterest()

/** Estimates future interest on the current balance using actual days and a 365-day year. */
fun FinancialAccount.depositForecast(asOf: LocalDate): DepositForecast? {
    val rate = annualRate ?: return null
    if (type != AccountType.DEPOSIT || deleted || maturity?.let { it <= asOf } == true) return null

    val dailyRate = rate.divide(annualPercentDayCount, precision)
    val monthEnd = if (asOf.getLong(PROLEPTIC_MONTH) == LocalDate.MAX.getLong(PROLEPTIC_MONTH)) {
        LocalDate.MAX
    } else asOf.plusMonths(1)
    val monthly = balance.amount.simpleInterest(asOf, minOf(maturity ?: monthEnd, monthEnd), dailyRate)
    val term = maturity?.let { end ->
        when {
            end <= monthEnd -> monthly
            capitalization == Capitalization.MONTHLY -> balance.amount.compoundInterest(asOf, end, dailyRate)
            else -> balance.amount.simpleInterest(asOf, end, dailyRate)
        }
    }
    return DepositForecast(monthly, term)
}

private fun BigDecimal.simpleInterest(start: LocalDate, end: LocalDate, dailyRate: BigDecimal): BigDecimal =
    multiply(dailyRate.multiply(BigDecimal(DAYS.between(start, end))), precision)

private fun BigDecimal.compoundInterest(start: LocalDate, end: LocalDate, dailyRate: BigDecimal): BigDecimal? {
    if (signum() == 0 || dailyRate.signum() == 0) return BigDecimal.ZERO

    val monthDistance = end.getLong(PROLEPTIC_MONTH) - start.getLong(PROLEPTIC_MONTH)
    val fullMonths = if (start.plusMonths(monthDistance) <= end) monthDistance else monthDistance - 1
    val growthLimit = forecastBalanceLimit.divide(this, precision)
    val cycles = fullMonths / monthsPerCalendarCycle

    // The month lengths and leap days repeat every 400 years, including for month-end dates.
    var growth = if (cycles == 0L) BigDecimal.ONE else {
        val cycleGrowth = monthlyGrowth(start, monthsPerCalendarCycle, dailyRate, growthLimit)
        cycleGrowth.boundedPower(cycles, growthLimit)
    }
    if (growth >= growthLimit) return null

    val remainingStart = start.plusMonths(cycles * monthsPerCalendarCycle)
    val remainingGrowth = monthlyGrowth(remainingStart, fullMonths % monthsPerCalendarCycle, dailyRate, growthLimit)
    val finalDays = DAYS.between(start.plusMonths(fullMonths), end)
    growth = growth.multiply(remainingGrowth, precision).multiply(interestFactor(dailyRate, finalDays), precision)
    if (growth >= growthLimit) return null
    return multiply(growth.subtract(BigDecimal.ONE), precision)
}

private fun monthlyGrowth(start: LocalDate, months: Long, dailyRate: BigDecimal, limit: BigDecimal): BigDecimal {
    var growth = BigDecimal.ONE
    var previous = start
    for (month in 1L..months) {
        val next = start.plusMonths(month)
        growth = growth.multiply(interestFactor(dailyRate, DAYS.between(previous, next)), precision)
        if (growth >= limit) return limit
        previous = next
    }
    return growth
}

private fun interestFactor(dailyRate: BigDecimal, days: Long): BigDecimal =
    BigDecimal.ONE.add(dailyRate.multiply(BigDecimal(days)), precision)

private fun BigDecimal.boundedPower(exponent: Long, limit: BigDecimal): BigDecimal {
    var remaining = exponent
    var power = this
    var result = BigDecimal.ONE
    while (remaining > 0) {
        if (remaining % 2 == 1L) {
            result = result.multiply(power, precision)
            if (result >= limit) return limit
        }
        remaining /= 2
        power = power.multiply(power, precision).min(limit)
    }
    return result
}
