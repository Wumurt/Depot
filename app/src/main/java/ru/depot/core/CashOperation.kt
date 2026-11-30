package ru.depot.core

import java.time.LocalDate
import java.time.LocalTime

enum class CashKind(val title: String) {
    DIVIDEND("Дивиденды"), COUPON("Купон"), FEE("Комиссия");

    val isExpense get() = this == FEE
}

data class CashOperation(
    override val id: String,
    val portfolioId: String,
    val date: LocalDate,
    val kind: CashKind,
    val money: Money,
    val listing: Listing? = null,
    val time: LocalTime? = null,
    override val stamp: Stamp = Stamp.Initial,
    override val deleted: Boolean = false,
    val sourceFingerprint: String? = null,
) : Entry {
    init {
        require(id.isNotBlank() && portfolioId.isNotBlank())
        require(money.amount.signum() > 0)
    }
}
