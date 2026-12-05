package ru.depot.data

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import ru.depot.core.ApkIdentity
import ru.depot.core.ReleaseDownloader
import ru.depot.core.ReleaseUpdate
import ru.depot.core.sha256Hex
import ru.depot.core.verifyApkBytes
import java.io.File
import java.io.IOException
import java.security.MessageDigest

class UpdateFileProvider : FileProvider()

internal class ReleaseApkStore(private val context: Context) {
    private val directory get() = File(context.cacheDir, "updates")
    private val manager get() = context.packageManager

    suspend fun download(release: ReleaseUpdate, progress: (Int) -> Unit) = withContext(Dispatchers.IO) {
        val job = coroutineContext
        val checkActive = { job.ensureActive() }
        val destination = fileFor(release)
        if (destination.isFile) {
            try {
                destination.inputStream().use { it.verifyApkBytes(release.apk, null, checkActive) {} }
                verifyPackage(destination, release)
                return@withContext
            } catch (_: IOException) {
                if (!destination.delete() && destination.exists()) throw IOException("Не удалось заменить скачанный APK")
            }
        }
        if (!directory.mkdirs() && !directory.isDirectory) throw IOException("Не удалось создать папку обновлений")
        directory.listFiles()?.filter { it != destination }?.forEach { it.delete() }
        val part = File.createTempFile("update-", ".part.apk", directory)
        try {
            part.outputStream().buffered().use { output ->
                ReleaseDownloader().download(release.apk, output, checkActive, progress)
            }
            verifyPackage(part, release)
            checkActive()
            if (!part.renameTo(destination)) throw IOException("Не удалось сохранить обновление")
        } finally {
            part.delete()
        }
    }

    fun hasCachedApk(release: ReleaseUpdate): Boolean = fileFor(release).isFile

    fun canInstall(): Boolean = manager.canRequestPackageInstalls()

    fun permissionIntent() = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", context.packageName, null))

    @Suppress("DEPRECATION")
    fun installIntent(release: ReleaseUpdate): Intent {
        val file = fileFor(release)
        if (!file.isFile || file.length() != release.apk.size) throw IOException("Скачанный APK недоступен. Скачайте его ещё раз.")
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
        val request = Intent(Intent.ACTION_INSTALL_PACKAGE).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val systemInstaller = manager.queryIntentActivities(request, PackageManager.MATCH_DEFAULT_ONLY or PackageManager.MATCH_SYSTEM_ONLY)
            .firstOrNull()?.activityInfo ?: throw IOException("Системный установщик Android недоступен")
        return request.setComponent(ComponentName(systemInstaller.packageName, systemInstaller.name))
    }

    private fun fileFor(release: ReleaseUpdate): File =
        File(directory, "${release.apk.sha256}-${release.apk.name}")

    @Suppress("DEPRECATION")
    private fun verifyPackage(file: File, release: ReleaseUpdate) {
        // Some Android versions populate archive signingInfo only when both flags are present.
        val flags = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
        val installed = manager.getPackageInfo(context.packageName, flags).apkIdentity()
        val apk = manager.getPackageArchiveInfo(file.absolutePath, flags)?.apkIdentity()
        if (apk?.canReplace(installed, release.version) != true) {
            throw IOException("APK не подходит для обновления этой установки Depot")
        }
    }

    @Suppress("DEPRECATION")
    private fun PackageInfo.apkIdentity(): ApkIdentity =
        ApkIdentity(packageName, versionName.orEmpty(), longVersionCode,
            fingerprints(signingInfo?.apkContentsSigners), fingerprints(signatures))

    private fun fingerprints(signatures: Array<Signature>?): Set<String> {
        val digest = MessageDigest.getInstance("SHA-256")
        return signatures.orEmpty().mapTo(hashSetOf()) { digest.digest(it.toByteArray()).sha256Hex() }
    }
}
