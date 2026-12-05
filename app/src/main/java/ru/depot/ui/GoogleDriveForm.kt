package ru.depot.ui

import android.accounts.AccountManager
import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.google.android.gms.auth.api.identity.AuthorizationResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import ru.depot.core.GoogleDriveConfig
import ru.depot.data.GoogleDriveAccess

@Composable
internal fun GoogleDriveForm(config: GoogleDriveConfig?, model: DepotViewModel) {
    val context = LocalContext.current
    val access = remember(context) { GoogleDriveAccess(context) }
    val scope = rememberCoroutineScope()
    var account by rememberSaveable(config?.account) { mutableStateOf(config?.account.orEmpty()) }
    var authorizing by remember { mutableStateOf(false) }
    var consentPending by rememberSaveable { mutableStateOf(false) }
    var selecting by rememberSaveable { mutableStateOf(false) }
    var disconnect by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf("") }
    val busy = selecting || authorizing || consentPending || model.working

    fun finishAuthorization(result: AuthorizationResult) {
        val token = access.token(result)
        if (config != null) model.sync()
        else model.connectDrive(GoogleDriveConfig(account, model.drivePhrase), token)
    }

    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { response ->
        consentPending = false
        val data = response.data
        if (response.resultCode == Activity.RESULT_OK && data != null) {
            runCatching { finishAuthorization(access.consentResult(data)) }
                .onFailure { error = it.message ?: "Не удалось получить доступ к Google Диску" }
        } else error = "Доступ к Google Диску не предоставлен"
    }
    val chooseAccount = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { response ->
        selecting = false
        if (response.resultCode == Activity.RESULT_OK) {
            val chosen = response.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
            if (chosen.isNullOrBlank()) error = "Google не вернул выбранный аккаунт"
            else {
                account = chosen
                error = ""
            }
        }
    }

    fun authorize() {
        scope.launch {
            authorizing = true
            error = ""
            try {
                val result = access.authorize(account)
                val resolution = result.pendingIntent
                if (resolution != null) {
                    consentPending = true
                    consent.launch(IntentSenderRequest.Builder(resolution).build())
                } else finishAuthorization(result)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                consentPending = false
                error = failure.message ?: "Не удалось подключиться к Google Диску"
            } finally {
                authorizing = false
            }
        }
    }

    Panel(Modifier.fillMaxWidth()) {
        Copy("Аккаунт Google", 18, bold = true)
        if (account.isNotBlank()) Copy(account, 14)
        if (config == null) {
            Press(if (account.isBlank()) "Выбрать аккаунт Google" else "Сменить аккаунт", Modifier.fillMaxWidth(),
                IconId.CLOUD, secondary = true, enabled = !busy) {
                runCatching {
                    selecting = true
                    chooseAccount.launch(access.accountPicker())
                }.onFailure {
                    selecting = false
                    error = "Выбор аккаунта Google недоступен на этом устройстве"
                }
            }
        }
    }
    if (config == null) {
        Panel(Modifier.fillMaxWidth()) {
            Field("Фраза шифрования", model.drivePhrase, { model.drivePhrase = it }, "Минимум 12 символов", limit = 256, password = true)
            Copy("Используйте один аккаунт и одну фразу на всех устройствах. Depot шифрует книгу до отправки на Google Диск.",
                13, Muted)
        }
        ErrorLine(error)
        Press("Подключить Google Диск", Modifier.fillMaxWidth(), IconId.CHECK,
            enabled = account.isNotBlank() && model.drivePhrase.length >= 12 && !busy, onClick = ::authorize)
    } else {
        ErrorLine(error)
        Press("Синхронизировать сейчас", Modifier.fillMaxWidth(), IconId.REFRESH,
            enabled = !busy, onClick = ::authorize)
        Press("Отключить на этом устройстве", Modifier.fillMaxWidth(), danger = true, enabled = !busy) { disconnect = true }
        if (disconnect) Confirm("Отключить Google Диск?", "Записи сохранятся на устройстве и в облаке.", { disconnect = false }) {
            disconnect = false
            model.cloud(null)
        }
    }
}
