package ru.depot

import org.junit.Assert.*
import org.junit.Test
import ru.depot.core.*
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

class ReleaseDownloadTest {
    private val payload = "authenticated apk bytes".encodeToByteArray()
    private val digest = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
    private val asset = ReleaseApk("depot_2026-12-05_1.8.0.apk",
        "https://github.com/Wumurt/Depot/releases/download/v1.8.0/depot_2026-12-05_1.8.0.apk", payload.size.toLong(), digest)

    @Test fun streamsTheAssetThroughAGitHubRedirectAndReportsProgress() {
        val output = ByteArrayOutputStream()
        val progress = mutableListOf<Int>()
        val redirects = mutableListOf<String>()
        val downloader = ReleaseDownloader { url ->
            redirects += url.host
            if (url.host == "github.com") connection(url, 302, "https://release-assets.githubusercontent.com/payload?q=1")
            else connection(url, 200, bytes = payload)
        }
        downloader.download(asset, output, {}, progress::add)
        assertArrayEquals(payload, output.toByteArray())
        assertEquals(listOf("github.com", "release-assets.githubusercontent.com"), redirects)
        assertEquals(100, progress.last())
    }

    @Test fun refusesForeignRedirectsAndInvalidStreamLengthOrDigest() {
        val output = ByteArrayOutputStream()
        val redirect = ReleaseDownloader { url ->
            assertEquals("github.com", url.host)
            connection(url, 302, "https://github.com.example.org/payload")
        }
        assertThrows(IOException::class.java) { redirect.download(asset, output, {}, {}) }
        for (invalid in listOf(payload + byteArrayOf(1), payload.copyOf(4), ByteArray(payload.size))) {
            val downloader = ReleaseDownloader { url -> connection(url, 200, bytes = invalid) }
            assertThrows(IOException::class.java) { downloader.download(asset, ByteArrayOutputStream(), {}, {}) }
        }
    }

    @Test fun requiresTheInstalledPackageKeyAndStrictlyNewerVersionCode() {
        val installed = ApkIdentity("ru.depot", "1.7.1", 20, setOf("certificate"))
        val candidate = installed.copy(version = "1.8.0", code = 21)
        assertTrue(candidate.canReplace(installed, "1.8.0"))
        assertFalse(candidate.copy(packageName = "ru.other").canReplace(installed, "1.8.0"))
        assertFalse(candidate.copy(code = 20).canReplace(installed, "1.8.0"))
        assertFalse(candidate.copy(version = "1.8.1").canReplace(installed, "1.8.0"))
        assertFalse(candidate.copy(signers = setOf("other")).canReplace(installed, "1.8.0"))
        assertFalse(candidate.copy(signers = emptySet()).canReplace(installed.copy(signers = emptySet()), "1.8.0"))
    }

    @Test fun supportsLegacyArchiveCertificatesWithoutOverridingAModernMismatch() {
        val installed = ApkIdentity("ru.depot", "1.7.1", 20, setOf("current"), setOf("legacy"))
        val oldApiArchive = ApkIdentity("ru.depot", "1.8.0", 21, emptySet(), setOf("legacy"))
        assertTrue(oldApiArchive.canReplace(installed, "1.8.0"))
        assertFalse(oldApiArchive.copy(legacySigners = setOf("foreign")).canReplace(installed, "1.8.0"))
        assertFalse(oldApiArchive.copy(signers = setOf("foreign")).canReplace(installed, "1.8.0"))
    }

    private fun connection(url: URL, code: Int, redirect: String? = null, bytes: ByteArray = byteArrayOf()) =
        object : HttpURLConnection(url) {
            override fun connect() = Unit
            override fun disconnect() = Unit
            override fun usingProxy() = false
            override fun getResponseCode() = code
            override fun getHeaderField(name: String) = if (name == "Location") redirect else null
            override fun getInputStream() = bytes.inputStream()
        }
}
