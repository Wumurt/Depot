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
import android.os.Build
import android.provider.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import ru.depot.MainActivity
import ru.depot.R
import ru.depot.core.GitHubReleases
import ru.depot.core.HttpsClient
import ru.depot.core.ReleaseUpdate
import ru.depot.core.releaseCheckDue
import ru.depot.showReleaseUpdateAction
import java.io.IOException
import java.net.HttpURLConnection

internal sealed interface ReleaseTransfer {
    val release: ReleaseUpdate

    data class Downloading(override val release: ReleaseUpdate, val percent: Int) : ReleaseTransfer
    data class Ready(override val release: ReleaseUpdate) : ReleaseTransfer
    data class Failed(override val release: ReleaseUpdate, val reason: String) : ReleaseTransfer
}

internal class ReleaseUpdates(private val context: Context) {
    private val preferences = context.getSharedPreferences("release_updates", Context.MODE_PRIVATE)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val mutex = Mutex()
    private val downloading = Mutex()
    val installer = ReleaseApkStore(context)

    @Suppress("DEPRECATION")
    val installed = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

    private val available = MutableStateFlow(cachedRelease())
    val update = available.asStateFlow()
    private val transfer = MutableStateFlow<ReleaseTransfer?>(null)
    val downloadState = transfer.asStateFlow()

    private fun cachedRelease(): ReleaseUpdate? {
        val tag = preferences.getString("tag", null) ?: return null
        val version = ReleaseUpdate.newerVersion(tag, installed) ?: return null
        return ReleaseUpdate.fromAsset(version, preferences.getString("apkName", null), preferences.getString("apkUrl", null),
            preferences.getLong("apkSize", 0), preferences.getString("apkDigest", null))
    }

    suspend fun download(release: ReleaseUpdate) {
        if (!downloading.tryLock()) return
        try {
            transfer.value = ReleaseTransfer.Downloading(release, 0)
            installer.download(release) { percent -> transfer.value = ReleaseTransfer.Downloading(release, percent) }
            transfer.value = ReleaseTransfer.Ready(release)
        } catch (cancel: CancellationException) {
            transfer.value = null
            throw cancel
        } catch (error: IOException) {
            installFailed(release, error.message ?: "Не удалось скачать обновление")
        } catch (_: SecurityException) {
            installFailed(release, "Не удалось проверить APK")
        } finally {
            downloading.unlock()
        }
    }

    suspend fun restoreDownload(release: ReleaseUpdate) {
        if (transfer.value?.release == release) return
        val cached = withContext(Dispatchers.IO) { installer.hasCachedApk(release) }
        if (cached) download(release)
    }

    fun installFailed(release: ReleaseUpdate, reason: String) {
        transfer.value = ReleaseTransfer.Failed(release, reason)
    }

    suspend fun check(force: Boolean = false, network: Network? = null): ReleaseUpdate? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val now = System.currentTimeMillis()
            val lastCheck = preferences.getLong("checkedAt", -1).takeIf { it >= 0 }
            val legacyTag = preferences.getString("tag", null)
            val needsApk = available.value == null && legacyTag?.let { ReleaseUpdate.newerVersion(it, installed) } != null
            if (force || needsApk && preferences.getBoolean("succeeded", false) ||
                releaseCheckDue(now, lastCheck, preferences.getBoolean("succeeded", false))
            ) {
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
                    .putString("tag", candidate?.let { "v${it.version}" })
                    .putString("apkName", candidate?.apk?.name)
                    .putString("apkUrl", candidate?.apk?.url)
                    .putLong("apkSize", candidate?.apk?.size ?: 0L)
                    .putString("apkDigest", candidate?.apk?.let { "sha256:${it.sha256}" }).apply()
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
        val openUpdate = Intent(context, MainActivity::class.java).setAction(showReleaseUpdateAction)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val page = PendingIntent.getActivity(context, NOTIFICATION,
            openUpdate, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_update_notification)
            .setContentTitle("Доступна Depot ${release.version}")
            .setContentText("Скачайте обновление в Depot")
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
