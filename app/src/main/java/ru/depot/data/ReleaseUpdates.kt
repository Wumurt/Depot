package ru.depot.data

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Network
import android.net.Uri
import android.os.Build
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import ru.depot.R
import ru.depot.core.GitHubReleases
import ru.depot.core.HttpsClient
import ru.depot.core.ReleaseUpdate
import ru.depot.core.releaseCheckDue
import java.io.IOException
import java.net.HttpURLConnection

internal class ReleaseUpdates(private val context: Context) {
    private val preferences = context.getSharedPreferences("release_updates", Context.MODE_PRIVATE)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val mutex = Mutex()

    @Suppress("DEPRECATION")
    val installed = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

    private val available = MutableStateFlow(preferences.getString("tag", null)?.let { ReleaseUpdate.newer(it, installed) })
    val update = available.asStateFlow()

    suspend fun check(force: Boolean = false, network: Network? = null): ReleaseUpdate? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val now = System.currentTimeMillis()
            val lastCheck = preferences.getLong("checkedAt", -1).takeIf { it >= 0 }
            if (force || releaseCheckDue(now, lastCheck, preferences.getBoolean("succeeded", false))) {
                val http = if (network == null) HttpsClient()
                else HttpsClient { network.openConnection(it) as HttpURLConnection }
                val candidate = try {
                    GitHubReleases(http).updateFor(installed)
                } catch (error: IOException) {
                    ensureActive()
                    preferences.edit().putLong("checkedAt", now).putBoolean("succeeded", false).apply()
                    offerNotification(available.value)
                    throw error
                }
                ensureActive()
                preferences.edit().putLong("checkedAt", now).putBoolean("succeeded", true)
                    .putString("tag", candidate?.let { "v${it.version}" }).apply()
                available.value = candidate
            }
            available.value.also(::offerNotification)
        }
    }

    val shouldAskNotificationPermission: Boolean get() = Build.VERSION.SDK_INT >= 33 &&
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
        !preferences.getBoolean("permissionAsked", false)

    fun notificationPermissionAsked() {
        preferences.edit().putBoolean("permissionAsked", true).apply()
    }

    fun notificationsEnabled(): Boolean = notifications.areNotificationsEnabled() &&
        notifications.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE

    fun notificationSettings(): Intent {
        createChannel()
        val channelBlocked = notifications.areNotificationsEnabled() && !notificationsEnabled()
        return Intent(if (channelBlocked) Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS else Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, CHANNEL)
    }

    private fun offerNotification(release: ReleaseUpdate?) {
        if (release == null) {
            notifications.cancel(NOTIFICATION)
            return
        }
        if (!notificationsEnabled() || preferences.getString("notified", null) == release.version) return
        createChannel()
        val page = PendingIntent.getActivity(context, NOTIFICATION,
            Intent(Intent.ACTION_VIEW, Uri.parse(release.page)), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_update_notification)
            .setContentTitle("Доступна Depot ${release.version}")
            .setContentText("Откройте релиз на GitHub, чтобы скачать APK")
            .setContentIntent(page)
            .setAutoCancel(true)
            .build()
        try {
            notifications.notify(NOTIFICATION, notification)
            preferences.edit().putString("notified", release.version).apply()
        } catch (_: SecurityException) {
            // Permission may have been revoked since checking it.
        }
    }

    private fun createChannel() {
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "Обновления Depot", NotificationManager.IMPORTANCE_DEFAULT))
    }

    private companion object {
        const val CHANNEL = "depot_release_updates"
        const val NOTIFICATION = 1
    }
}
