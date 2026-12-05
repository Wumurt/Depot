package ru.depot.data

import android.accounts.Account
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.AccountPicker
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.tasks.await
import ru.depot.core.driveAppDataScope
import java.io.IOException

internal class GoogleDriveAccess(context: Context) {
    private val client = Identity.getAuthorizationClient(context)

    fun accountPicker(): Intent = AccountPicker.newChooseAccountIntent(
        AccountPicker.AccountChooserOptions.Builder()
            .setAllowableAccountsTypes(listOf(googleAccountType))
            .setAlwaysShowAccountPicker(true)
            .build()
    )

    suspend fun authorize(email: String): AuthorizationResult {
        val request = AuthorizationRequest.builder()
            .setAccount(Account(email, googleAccountType))
            .setRequestedScopes(listOf(Scope(driveAppDataScope)))
            .build()
        return try {
            client.authorize(request).await()
        } catch (error: ApiException) {
            throw IOException("Авторизация Google недоступна (код ${error.statusCode}). Проверьте аккаунт и настройки Google Cloud.", error)
        }
    }

    fun consentResult(data: Intent): AuthorizationResult = client.getAuthorizationResultFromIntent(data)

    fun token(result: AuthorizationResult): String =
        result.accessToken?.takeIf(String::isNotBlank)
            ?: throw IOException("Подтвердите доступ в настройках Google Диска")

    suspend fun forgetToken(token: String) {
        client.clearToken(ClearTokenRequest.builder().setToken(token).build()).await()
    }

    companion object { const val googleAccountType = "com.google" }
}
