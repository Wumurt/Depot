package ru.depot

import org.junit.Assert.*
import org.junit.Test
import ru.depot.ui.fittingAmountSize
import kotlin.math.roundToInt

class AmountFitTest {
    @Test fun anAmountThatWrappedOnANarrowCardUsesTheLargestSizeThatFits() {
        val net = "8 543 219,87 ₽"
        val gross = "16 843 219,87 ₽"
        val debt = "8 300 000 ₽"
        val heroWidth = 280
        val tileWidth = 122

        assertTrue(monospacedWidth(net, 36) > heroWidth)
        assertTrue(monospacedWidth(gross, 20) > tileWidth)
        assertEquals(32, fittingAmountSize(36, 18, heroWidth) { monospacedWidth(net, it) })
        assertEquals(13, fittingAmountSize(20, 12, tileWidth) {
            maxOf(monospacedWidth(gross, it), monospacedWidth(debt, it))
        })
        assertEquals(36, fittingAmountSize(36, 18, 360) { monospacedWidth(net, it) })
    }

    @Test fun tilesFallBackToWiderCardsWhenAnAccessibleFontCannotFit() {
        val gross = "16 843 219,87 ₽"
        val largeText = { size: Int -> monospacedWidth(gross, size * 2) }
        assertNull(fittingAmountSize(20, 12, 122, largeText))
        assertEquals(15, fittingAmountSize(20, 12, 280, largeText))
        assertNull(fittingAmountSize(20, 12, 0, largeText))
    }

    private fun monospacedWidth(text: String, size: Int) = (text.length * size * 0.62).roundToInt()
}
