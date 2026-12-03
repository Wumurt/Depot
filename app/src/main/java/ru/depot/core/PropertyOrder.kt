package ru.depot.core

import java.math.BigDecimal
import java.text.Collator
import java.util.Locale

enum class PropertySort(val title: String) {
    NAME_ASC("Название от А до Я"), NAME_DESC("Название от Я до А"),
    VALUE_DESC("Стоимость по убыванию"), VALUE_ASC("Стоимость по возрастанию"),
    DEBT_DESC("Долг по убыванию"), DEBT_ASC("Долг по возрастанию"),
    TYPE_ASC("Категория от А до Я"), MANUAL("Ручной порядок");

    companion object {
        fun fromStored(value: String) = entries.firstOrNull { it.name == value } ?: NAME_ASC
    }
}

enum class OrderControl(val title: String) {
    BUTTONS("Кнопками вверх и вниз"), DRAG("Перетаскиванием");

    companion object {
        fun fromStored(value: String) = entries.firstOrNull { it.name == value } ?: BUTTONS
    }
}

data class PropertyOrder(
    override val id: String,
    val order: BigDecimal,
    override val stamp: Stamp = Stamp.Initial,
) : Entry {
    init { require(id.isNotBlank()) }
    override val deleted get() = false
}

private fun propertyCollator() = Collator.getInstance(Locale.forLanguageTag("ru-RU"))

private fun propertyNames(collator: Collator) = Comparator<Property> { first, second ->
    collator.compare(first.name, second.name).takeIf { it != 0 } ?: first.id.compareTo(second.id)
}

internal fun Book.propertyRanks(): List<PropertyOrder> {
    val ids = activeProperties.mapTo(hashSetOf(), Property::id)
    val existing = propertyOrders.filter { it.id in ids }.sortedWith(compareBy(PropertyOrder::order, PropertyOrder::id))
    val known = existing.mapTo(hashSetOf(), PropertyOrder::id)
    val tail = orderAfter(existing.lastOrNull()?.order)
    val additions = activeProperties.filterNot { it.id in known }.sortedWith(propertyNames(propertyCollator()))
        .mapIndexed { index, property -> PropertyOrder(property.id, tail + index.toBigDecimal()) }
    return existing + additions
}

fun Book.sortedProperties(sort: PropertySort, rates: Rates, currency: Fx): List<Property> {
    val collator = propertyCollator()
    val names = propertyNames(collator)
    fun byMoney(descending: Boolean, amount: (Property) -> BigDecimal?): List<Property> {
        val values = activeProperties.associate { it.id to amount(it) }
        val byValue = if (descending) compareByDescending<Property> { values[it.id] } else compareBy { values[it.id] }
        return activeProperties.sortedWith(compareBy<Property> { values[it.id] == null }.then(byValue).then(names))
    }
    return when (sort) {
        PropertySort.NAME_ASC -> activeProperties.sortedWith(names)
        PropertySort.NAME_DESC -> activeProperties.sortedWith(names.reversed())
        PropertySort.TYPE_ASC -> activeProperties.sortedWith(Comparator<Property> { first, second ->
            collator.compare(propertyCategoryTitle(first), propertyCategoryTitle(second))
        }.then(names))
        PropertySort.VALUE_DESC, PropertySort.VALUE_ASC ->
            byMoney(sort == PropertySort.VALUE_DESC) { rates.convert(it.value, currency) }
        PropertySort.DEBT_DESC, PropertySort.DEBT_ASC ->
            byMoney(sort == PropertySort.DEBT_DESC) { property ->
                if (property.debt == null) BigDecimal.ZERO else rates.convert(property.debt, currency)
            }
        PropertySort.MANUAL -> {
            val properties = activeProperties.associateBy(Property::id)
            propertyRanks().map { properties.getValue(it.id) }
        }
    }
}

internal fun orderScrollStep(pointer: Float, top: Float, bottom: Float, edge: Float, limit: Float): Float = when {
    pointer < top + edge -> -((top + edge - pointer) / edge).coerceIn(0f, 1f) * limit
    pointer > bottom - edge -> ((pointer - bottom + edge) / edge).coerceIn(0f, 1f) * limit
    else -> 0f
}

internal fun reorderOffset(index: Int, origin: Float, distance: Float, centers: Map<Int, Float>): Int {
    val dropped = origin + distance
    val target = when {
        distance > 0 -> centers.keys.filter { it > index && centers.getValue(it) <= dropped }.maxOrNull()
        distance < 0 -> centers.keys.filter { it < index && centers.getValue(it) >= dropped }.minOrNull()
        else -> null
    }
    return (target ?: index) - index
}
