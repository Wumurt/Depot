package ru.depot.core

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest

internal data class ApkIdentity(
    val packageName: String,
    val version: String,
    val code: Long,
    val signers: Set<String>,
    val legacySigners: Set<String> = emptySet(),
) {
    fun canReplace(installed: ApkIdentity, expectedVersion: String): Boolean {
        if (packageName != installed.packageName || version != expectedVersion || code <= installed.code) return false
        if (signers.isNotEmpty() && installed.signers.isNotEmpty()) return signers == installed.signers
        return legacySigners.isNotEmpty() && legacySigners == installed.legacySigners
    }
}

internal class ReleaseDownloader(private val open: (URL) -> HttpURLConnection = {
    it.openConnection() as HttpURLConnection
}) {
    fun download(apk: ReleaseApk, output: OutputStream, checkActive: () -> Unit, progress: (Int) -> Unit) {
        var url = URI(apk.url)
        repeat(6) {
            checkActive()
            if (!url.isGitHubDownload()) throw IOException("Некорректный адрес обновления")
            val connection = open(url.toURL())
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 12_000
                connection.readTimeout = 15_000
                connection.setRequestProperty("Accept", "application/octet-stream")
                connection.setRequestProperty("Accept-Encoding", "identity")
                connection.setRequestProperty("User-Agent", "Depot-Android")
                when (val code = connection.responseCode) {
                    200 -> {
                        val contentSize = connection.contentLengthLong
                        if (contentSize >= 0 && contentSize != apk.size) {
                            throw IOException("Размер APK отличается от указанного в релизе")
                        }
                        connection.inputStream.use { it.verifyApkBytes(apk, output, checkActive, progress) }
                        return
                    }
                    301, 302, 303, 307, 308 -> {
                        val location = connection.getHeaderField("Location") ?: throw IOException("GitHub не вернул адрес APK")
                        url = try {
                            url.resolve(location)
                        } catch (error: IllegalArgumentException) {
                            throw IOException("Некорректный адрес обновления", error)
                        }
                    }
                    else -> throw IOException("Не удалось скачать APK (HTTP $code)")
                }
            } finally {
                connection.disconnect()
            }
        }
        throw IOException("Слишком много перенаправлений при скачивании APK")
    }
}

internal fun InputStream.verifyApkBytes(
    apk: ReleaseApk,
    output: OutputStream?,
    checkActive: () -> Unit,
    progress: (Int) -> Unit,
) {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    var lastPercent = 0
    while (true) {
        checkActive()
        val count = read(buffer)
        if (count < 0) break
        total += count
        if (total > apk.size) throw IOException("Размер APK отличается от указанного в релизе")
        digest.update(buffer, 0, count)
        output?.write(buffer, 0, count)
        val percent = (total * 100 / apk.size).toInt()
        if (percent != lastPercent) {
            lastPercent = percent
            progress(percent)
        }
    }
    checkActive()
    if (total != apk.size) throw IOException("APK скачан не полностью")
    if (digest.digest().sha256Hex() != apk.sha256) throw IOException("Контрольная сумма APK не совпала с релизом")
}

internal fun ByteArray.sha256Hex() = BigInteger(1, this).toString(16).padStart(64, '0')

private fun URI.isGitHubDownload(): Boolean =
    scheme == "https" && rawUserInfo == null && rawFragment == null && port in listOf(-1, 443) &&
        host in setOf("github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com")
