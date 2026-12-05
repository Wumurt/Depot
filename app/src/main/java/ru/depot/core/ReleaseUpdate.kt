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

internal data class ReleaseApk(val name: String, val url: String, val size: Long, val sha256: String)

@ConsistentCopyVisibility
internal data class ReleaseUpdate private constructor(val version: String, val apk: ReleaseApk) {
    val page: String get() = "$RELEASES/tag/v$version"

    companion object {
        fun newerVersion(tag: String, installed: String): String? {
            if (!tag.startsWith('v')) return null
            val version = tag.drop(1)
            val remote = stableVersion.matchEntire(version) ?: return null
            val local = stableVersion.matchEntire(installed) ?: return null
            for (index in 1..3) {
                val order = remote.groupValues[index].toLong().compareTo(local.groupValues[index].toLong())
                if (order != 0) return if (order > 0) version else null
            }
            return null
        }

        fun fromAsset(version: String, name: String?, url: String?, size: Long, digest: String?): ReleaseUpdate? {
            if (!stableVersion.matches(version) || name == null || url == null || digest == null) return null
            val filename = Regex("depot_\\d{4}-\\d{2}-\\d{2}_${Regex.escape(version)}\\.apk")
            val path = "/releases/download/v$version/$name"
            if (!filename.matches(name) || size !in 1..128L * 1024 * 1024 ||
                !url.startsWith(GITHUB) || !url.endsWith(path)
            ) return null
            val repository = url.drop(GITHUB.length).dropLast(path.length)
            if (!repository.equals(REPOSITORY, ignoreCase = true)) return null
            if (!digest.matches(Regex("sha256:[0-9a-fA-F]{64}"))) return null
            return ReleaseUpdate(version, ReleaseApk(name, url, size, digest.removePrefix("sha256:").lowercase()))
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
        val version = ReleaseUpdate.newerVersion(tag, installed) ?: return null
        val assets = release.get("assets") as? JsonArray ?: throw invalidRelease()
        return assets.asSequence().mapNotNull { entry ->
            val asset = entry as? JsonObject ?: return@mapNotNull null
            if (asset.text("state") != "uploaded") return@mapNotNull null
            val size = (asset.get("size") as? JsonPrimitive)?.asString?.toLongOrNull() ?: return@mapNotNull null
            ReleaseUpdate.fromAsset(version, asset.text("name"), asset.text("browser_download_url"), size, asset.text("digest"))
        }.firstOrNull()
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
