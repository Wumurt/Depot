package ru.depot.core

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import java.io.IOException

private const val REPOSITORY = "Wumurt/depot"
private const val GITHUB = "https://github.com/"
private const val RELEASES = "$GITHUB$REPOSITORY/releases"
private val stableVersion = Regex("(0|[1-9]\\d{0,9})\\.(0|[1-9]\\d{0,9})\\.(0|[1-9]\\d{0,9})")

internal class ReleaseUpdate private constructor(val version: String) {
    val page: String get() = "$RELEASES/tag/v$version"

    companion object {
        fun newer(tag: String, installed: String): ReleaseUpdate? {
            if (!tag.startsWith('v')) return null
            val version = tag.drop(1)
            val remote = stableVersion.matchEntire(version) ?: return null
            val local = stableVersion.matchEntire(installed) ?: return null
            for (index in 1..3) {
                val order = remote.groupValues[index].toLong().compareTo(local.groupValues[index].toLong())
                if (order != 0) return if (order > 0) ReleaseUpdate(version) else null
            }
            return null
        }
    }
}

internal class GitHubReleases(private val http: Http) {
    fun updateFor(installed: String): ReleaseUpdate? {
        val result = http.exchange(Request("https://api.github.com/repos/$REPOSITORY/releases/latest",
            headers = mapOf("Accept" to "application/vnd.github+json")))
        if (result.code != 200) throw IOException("GitHub HTTP ${result.code}")
        val release = try {
            JsonParser.parseString(result.body.decodeToString()) as? JsonObject ?: throw invalidRelease()
        } catch (error: JsonParseException) {
            throw invalidRelease(error)
        }
        val tag = release.text("tag_name") ?: throw invalidRelease()
        if (release.flag("draft") || release.flag("prerelease")) return null
        val update = ReleaseUpdate.newer(tag, installed) ?: return null
        val filename = Regex("depot_\\d{4}-\\d{2}-\\d{2}_${Regex.escape(update.version)}\\.apk")
        val assets = release.get("assets") as? JsonArray ?: throw invalidRelease()
        val hasApk = assets.any { entry ->
            val asset = entry as? JsonObject ?: return@any false
            val name = asset.text("name") ?: return@any false
            filename.matches(name) && asset.text("state") == "uploaded" &&
                ((asset.get("size") as? JsonPrimitive)?.asString?.toLongOrNull() ?: 0L) > 0 &&
                isReleaseDownload(asset.text("browser_download_url"), tag, name)
        }
        return update.takeIf { hasApk }
    }

    private fun isReleaseDownload(url: String?, tag: String, name: String): Boolean {
        val path = "/releases/download/$tag/$name"
        if (url == null || !url.startsWith(GITHUB) || !url.endsWith(path)) return false
        val repository = url.drop(GITHUB.length).dropLast(path.length)
        return repository.equals(REPOSITORY, ignoreCase = true)
    }

    private fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.asString
    private fun JsonObject.flag(name: String) = (get(name) as? JsonPrimitive)?.takeIf { it.isBoolean }?.asBoolean
        ?: throw invalidRelease()

    private fun invalidRelease(cause: Throwable? = null) = IOException("Некорректный ответ GitHub", cause)
}

internal fun releaseCheckDue(now: Long, checkedAt: Long?, succeeded: Boolean): Boolean {
    val interval = if (succeeded) 86_400_000L else 3_600_000L
    return checkedAt == null || now - checkedAt !in 0L until interval
}
