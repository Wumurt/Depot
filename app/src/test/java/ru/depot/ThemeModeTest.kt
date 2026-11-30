package ru.depot

import org.junit.Assert.*
import org.junit.Test
import ru.depot.core.ThemeMode

class ThemeModeTest {
    @Test fun explicitThemeOverridesTheDeviceAndSystemModeFollowsIt() {
        assertTrue(ThemeMode.DARK.resolve(systemDark = false).isDark)
        assertFalse(ThemeMode.LIGHT.resolve(systemDark = true).isDark)
        assertTrue(ThemeMode.SYSTEM.resolve(systemDark = true).isDark)
        assertFalse(ThemeMode.SYSTEM.resolve(systemDark = false).isDark)
    }

    @Test fun persistedModesRoundTripAndOldSettingsFollowTheDevice() {
        for (mode in ThemeMode.entries) assertEquals(mode, ThemeMode.fromStored(mode.name))
        for (value in listOf(null, "", "UNKNOWN")) assertEquals(ThemeMode.SYSTEM, ThemeMode.fromStored(value))
    }

    @Test fun violetIsAnIndependentDarkModeOnEitherSystemAppearance() {
        val violet = ThemeMode.fromStored("VIOLET")
        assertEquals(ThemeMode.VIOLET, violet)
        assertTrue(violet.isDark)
        assertEquals(violet, violet.resolve(systemDark = false))
        assertEquals(violet, violet.resolve(systemDark = true))
        assertEquals(ThemeMode.DARK, ThemeMode.SYSTEM.resolve(systemDark = true))
        assertEquals(ThemeMode.LIGHT, ThemeMode.SYSTEM.resolve(systemDark = false))
    }
}
