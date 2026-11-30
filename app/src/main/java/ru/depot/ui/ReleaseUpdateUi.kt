package ru.depot.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun AvailableRelease(model: DepotViewModel, offerNotifications: Boolean = false) {
    val update by model.releaseUpdates.update.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val release = update ?: return
    AssetRow("Доступна Depot ${release.version}", "Открыть обновление на GitHub", "", null, IconId.DOWNLOAD) {
        context.openUpdateIntent(Intent(Intent.ACTION_VIEW, Uri.parse(release.page)))
    }
    if (offerNotifications) UpdateNotificationControl(model, onlyWhenDisabled = true)
}

@Composable
internal fun ReleaseUpdateSettings(model: DepotViewModel) {
    Copy("Обновления", 20, bold = true)
    Copy("Версия Depot · ${model.releaseUpdates.installed}", 13, Muted)
    AvailableRelease(model)
    Press(if (model.checkingUpdates) "Проверяем GitHub…" else "Проверить обновления",
        Modifier.fillMaxWidth(), IconId.REFRESH, secondary = true, enabled = !model.checkingUpdates,
        onClick = model::checkForUpdate)
    UpdateNotificationControl(model)
}

@Composable
private fun UpdateNotificationControl(model: DepotViewModel, onlyWhenDisabled: Boolean = false) {
    val context = LocalContext.current
    val updates = model.releaseUpdates
    var notificationsEnabled by remember(updates) { mutableStateOf(updates.notificationsEnabled()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { notificationsEnabled = updates.notificationsEnabled() }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notificationsEnabled = updates.notificationsEnabled()
        model.notificationPermissionChanged()
    }

    val manage: () -> Unit = {
        if (updates.shouldAskNotificationPermission) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        else context.openUpdateIntent(updates.notificationSettings())
    }
    if (onlyWhenDisabled) {
        if (!notificationsEnabled) Press("Включить уведомления об обновлениях", Modifier.fillMaxWidth(),
            secondary = true, onClick = manage)
    } else {
        AssetRow("Уведомления об обновлениях", if (notificationsEnabled) "Включены" else "Выключены в Android",
            "", null, IconId.SETTINGS, onClick = manage)
    }
}

private fun Context.openUpdateIntent(intent: Intent) {
    try {
        startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, "Не удалось открыть ссылку или настройки Android", Toast.LENGTH_SHORT).show()
    }
}
