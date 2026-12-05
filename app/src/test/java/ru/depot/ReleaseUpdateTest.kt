package ru.depot

import org.junit.Assert.*
import org.junit.Test
import ru.depot.core.*
import java.io.IOException

class ReleaseUpdateTest {
    @Test fun comparesNumericVersionsAndIgnoresPreviewTags() {
        assertEquals("1.10.0", check(tag = "v1.10.0", installed = "1.9.9")?.version)
        assertNull(check(tag = "v1.4.10", installed = "1.5.0"))
        assertNull(check(tag = "v1.5.0", installed = "1.5.0"))
        assertNull(check(tag = "v2.0.0-beta.1"))
        assertNull(check(tag = "v99999999999.0.0"))
        assertNull(check(installed = "custom"))
    }

    @Test fun readsOnlyStablePublishedReleasesWithAnUploadedDepotApk() {
        assertEquals("https://github.com/Wumurt/depot/releases/tag/v1.6.0", check()?.page)
        assertNull(check(prerelease = true))
        assertNull(check(draft = true))
        assertNull(check(name = "source.zip"))
        assertNull(check(name = "depot_2026-11-30_1.5.0.apk"))
        assertNull(check(state = "starter"))
        assertNull(check(size = 0))
        assertNull(check(origin = "https://example.org"))
        assertNull(check(digest = "sha256:abcd"))
        assertNull(check(size = Int.MAX_VALUE))
    }

    @Test fun includesExactAssetUrlSizeAndDigestForTheInAppDownload() {
        val update = requireNotNull(check(repository = "Wumurt/Depot", size = 1234))
        assertEquals("depot_2026-11-30_1.6.0.apk", update.apk.name)
        assertEquals("https://github.com/Wumurt/Depot/releases/download/v1.6.0/depot_2026-11-30_1.6.0.apk", update.apk.url)
        assertEquals(1234L, update.apk.size)
        assertEquals("a".repeat(64), update.apk.sha256)
    }

    @Test fun acceptsGitHubRepositoryCasingWithAnExactDownloadPath() {
        assertEquals("1.6.0", check(repository = "Wumurt/Depot")?.version)
        assertEquals("1.6.0", check(repository = "wumurt/DEPOT")?.version)
        assertNull(check(repository = "Wumurt/other"))
        assertNull(check(repository = "other/Depot"))
        assertNull(check(downloadPath = "releases/Download"))
        assertNull(check(urlSuffix = "?download=1"))
    }

    @Test fun usesOnlyThePublicEndpointAndDistinguishesErrorsFromNoUpdate() {
        val source = GitHubReleases { request ->
            assertEquals("https://api.github.com/repos/Wumurt/depot/releases/latest", request.url)
            assertEquals("GET", request.method)
            assertFalse(request.headers.containsKey("Authorization"))
            Reply(403, byteArrayOf())
        }
        assertThrows(IOException::class.java) { source.updateFor("1.5.0") }
        assertThrows(IOException::class.java) {
            GitHubReleases { Reply(200, "{}".encodeToByteArray()) }.updateFor("1.5.0")
        }
    }

    @Test fun throttlesAutomaticChecksAndRetriesFailuresEarlier() {
        val day = 86_400_000L
        val hour = 3_600_000L
        assertTrue(releaseCheckDue(day, null, false))
        assertFalse(releaseCheckDue(day * 2 - 1, day, true))
        assertTrue(releaseCheckDue(day * 2, day, true))
        assertFalse(releaseCheckDue(day + hour - 1, day, false))
        assertTrue(releaseCheckDue(day + hour, day, false))
        assertTrue(releaseCheckDue(day - 1, day, true))
    }

    private fun check(
        tag: String = "v1.6.0",
        installed: String = "1.5.0",
        name: String = "depot_2026-11-30_${tag.removePrefix("v")}.apk",
        draft: Boolean = false,
        prerelease: Boolean = false,
        state: String = "uploaded",
        size: Int = 100,
        origin: String = "https://github.com",
        repository: String = "Wumurt/depot",
        downloadPath: String = "releases/download",
        urlSuffix: String = "",
        digest: String = "sha256:" + "a".repeat(64),
    ): ReleaseUpdate? = GitHubReleases {
        val json = """{
            "tag_name": "$tag", "draft": $draft, "prerelease": $prerelease,
            "html_url": "https://example.org/untrusted-page",
            "assets": [{"name": "$name", "state": "$state", "size": $size, "digest": "$digest",
                "browser_download_url": "$origin/$repository/$downloadPath/$tag/$name$urlSuffix"}]
        }"""
        Reply(200, json.encodeToByteArray())
    }.updateFor(installed)
}
