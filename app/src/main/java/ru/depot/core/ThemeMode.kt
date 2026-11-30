package ru.depot.core

enum class ThemeMode(val title: String, val isDark: Boolean) {
    SYSTEM("Системная", false), LIGHT("Светлая", false),
    DARK("Тёмная", true), VIOLET("Чёрно-фиолетовая", true);

    fun resolve(systemDark: Boolean): ThemeMode = if (this != SYSTEM) this else if (systemDark) DARK else LIGHT

    companion object {
        fun fromStored(value: String?): ThemeMode = entries.firstOrNull { it.name == value } ?: SYSTEM
    }
}
