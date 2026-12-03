package ru.depot.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import ru.depot.core.Book
import ru.depot.core.PropertyCategory

@Composable
internal fun PropertyCategoriesPage(book: Book, model: DepotViewModel) {
    val categories = book.activePropertyCategories
    for (category in categories) {
        AssetRow(book.propertyCategoryName(category), "", "", null, IconId.GROUP) { model.go(Page.PROPERTY_CATEGORY_FORM, category.id) }
    }
    if (categories.isEmpty()) Copy("Свои категории появятся в форме имущества.", 14, Muted)
    Press("Добавить категорию", Modifier.fillMaxWidth(), IconId.PLUS) { model.go(Page.PROPERTY_CATEGORY_FORM) }
}

@Composable
internal fun PropertyCategoryForm(category: PropertyCategory?, model: DepotViewModel) {
    var name by rememberSaveable { mutableStateOf(category?.name.orEmpty()) }
    var confirm by rememberSaveable { mutableStateOf(false) }
    Panel(Modifier.fillMaxWidth()) { Field("Название категории", name, { name = it }, limit = 60) }
    Press("Сохранить категорию", Modifier.fillMaxWidth(), IconId.CHECK,
        enabled = name.isNotBlank() && !model.working) { model.propertyCategory(category?.id, name) }
    if (category != null) {
        Press("Удалить категорию", Modifier.fillMaxWidth(), danger = true, enabled = !model.working) { confirm = true }
        if (confirm) Confirm("Удалить категорию?", "Её активы перейдут в категорию «Другое».", { confirm = false }, "Удалить") {
            confirm = false
            model.deletePropertyCategory(category.id)
        }
    }
}
