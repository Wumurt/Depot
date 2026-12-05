package ru.depot.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.depot.data.ReleaseTransfer
import java.io.IOException
import java.math.BigDecimal

@Composable
internal fun AvailableRelease(model: DepotViewModel, offerNotifications: Boolean = false) {
    val update by model.releaseUpdates.update.collectAsStateWithLifecycle()
    val release = update ?: return
    AssetRow("Доступна Depot ${release.version}", "Скачивание и установка", "", null, IconId.DOWNLOAD,
        onClick = model::showReleaseUpdate)
    if (offerNotifications) UpdateNotificationControl(model, onlyWhenDisabled = true)
}

@Composable
internal fun AppUpdatePage(model: DepotViewModel) {
    val context = LocalContext.current
    val updates = model.releaseUpdates
    val available by updates.update.collectAsStateWithLifecycle()
    val downloads by updates.downloadState.collectAsStateWithLifecycle()
    val release = available
    if (release == null) {
        Copy("Нет доступного обновления", 18, bold = true)
        Press(if (model.checkingUpdates) "Проверяем обновления…" else "Проверить обновления",
            Modifier.fillMaxWidth(), IconId.REFRESH, enabled = !model.checkingUpdates, onClick = model::checkForUpdate)
        return
    }
    val state = downloads?.takeIf { it.release == release }
    val installer = updates.installer
    var installAfterPermission by rememberSaveable(release.version) { mutableStateOf(false) }
    LaunchedEffect(release) { model.downloadRelease(release, cachedOnly = true) }
    fun install() {
        try {
            context.openUpdateIntent(installer.installIntent(release))
        } catch (error: IOException) {
            updates.installFailed(release, error.message ?: "Скачанный APK недоступен")
        }
    }
    val allowInstall = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        installAfterPermission = installer.canInstall()
    }
    LaunchedEffect(installAfterPermission, state) {
        if (installAfterPermission && state is ReleaseTransfer.Ready) {
            installAfterPermission = false
            install()
        }
    }

    Panel(Modifier.fillMaxWidth()) {
        Copy("Depot ${release.version}", 28, bold = true)
        val size = BigDecimal.valueOf(release.apk.size).divide(BigDecimal.valueOf(1_048_576))
        Copy("Установлена ${updates.installed} · APK ${decimal(size, 1)} МБ", 13, Muted)
        when (state) {
            is ReleaseTransfer.Downloading -> {
                val progress = state.percent / 100f
                Copy(if (state.percent < 100) "Скачиваем · ${state.percent}%" else "Проверяем APK…", 14)
                Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(4.dp)).background(Line)
                    .progressSemantics(progress)) {
                    Box(Modifier.fillMaxWidth(progress).height(6.dp).background(Moss))
                }
                Press("Отменить скачивание", Modifier.fillMaxWidth(), secondary = true,
                    onClick = model::cancelReleaseDownload)
            }
            is ReleaseTransfer.Ready -> {
                Copy("APK скачан и проверен. Подтвердите установку в Android.", 14)
                Press("Установить обновление", Modifier.fillMaxWidth(), IconId.CHECK) {
                    if (installer.canInstall()) install()
                    else try {
                        allowInstall.launch(installer.permissionIntent())
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(context, "Откройте разрешение на установку приложений в настройках Android",
                            Toast.LENGTH_SHORT).show()
                    } catch (_: SecurityException) {
                        Toast.makeText(context, "Android запретил открыть разрешение на установку",
                            Toast.LENGTH_SHORT).show()
                    }
                }
            }
            else -> {
                if (state is ReleaseTransfer.Failed) ErrorLine(state.reason)
                Press(if (state is ReleaseTransfer.Failed) "Повторить скачивание" else "Скачать обновление",
                    Modifier.fillMaxWidth(), IconId.DOWNLOAD) { model.downloadRelease(release) }
            }
        }
    }
    Press("О релизе на GitHub", Modifier.fillMaxWidth(), IconId.DOCUMENT, secondary = true) {
        context.openUpdateIntent(Intent(Intent.ACTION_VIEW, Uri.parse(release.page)))
    }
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
        Toast.makeText(this, "Не удалось открыть ссылку или действие Android", Toast.LENGTH_SHORT).show()
    } catch (_: SecurityException) {
        Toast.makeText(this, "Android запретил это действие", Toast.LENGTH_SHORT).show()
    }
}
