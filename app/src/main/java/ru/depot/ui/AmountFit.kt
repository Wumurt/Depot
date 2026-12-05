package ru.depot.ui

internal fun fittingAmountSize(preferredSize: Int, minimumSize: Int, width: Int, measure: (Int) -> Int): Int? =
    (preferredSize downTo minimumSize).firstOrNull { measure(it) <= width }
