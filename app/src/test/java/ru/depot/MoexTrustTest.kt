package ru.depot

import org.junit.Assert.*
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.xml.parsers.DocumentBuilderFactory

class MoexTrustTest {
    private val main = listOf(File("app/src/main"), File("src/main"))
        .first { File(it, "AndroidManifest.xml").isFile }

    @Test fun androidAcceptsOfficialMoexCertificateOnlyForTheIssHost() {
        val application = document("AndroidManifest.xml").getElementsByTagName("application").item(0) as Element
        val reference = application.getAttributeNS("http://schemas.android.com/apk/res/android", "networkSecurityConfig")
        assertEquals("APK must apply the ISS certificate configuration", "@xml/network_security_config", reference)

        val configuration = document("res/xml/network_security_config.xml")
        val defaults = configuration.getElementsByTagName("base-config")
        assertEquals(1, defaults.length)
        val base = defaults.item(0) as Element
        assertEquals("false", base.getAttribute("cleartextTrafficPermitted"))
        assertEquals(listOf("system"), anchors(base))
        assertEquals(0, configuration.getElementsByTagName("debug-overrides").length)

        val domains = configuration.getElementsByTagName("domain-config")
        assertEquals(1, domains.length)
        val scope = domains.item(0) as Element
        val hosts = scope.getElementsByTagName("domain")
        assertEquals(1, hosts.length)
        val host = hosts.item(0) as Element
        assertEquals("iss.moex.com", host.textContent.trim())
        assertEquals("false", host.getAttribute("includeSubdomains"))
        assertEquals(listOf("system", "@raw/moex_iss_root_ca"), anchors(scope))

        val root = File(main, "res/raw/moex_iss_root_ca.pem").inputStream().use {
            CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate
        }
        assertTrue(root.basicConstraints >= 0)
        root.verify(root.publicKey)
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(root.encoded)
            .joinToString("") { "%02x".format(it) }
        assertEquals("d26d2d0231b7c39f92cc738512ba54103519e4405d68b5bd703e9788ca8ecf31", fingerprint)
    }

    private fun anchors(element: Element): List<String> {
        val sources = element.getElementsByTagName("certificates")
        return List(sources.length) { (sources.item(it) as Element).getAttribute("src") }
    }

    private fun document(path: String) = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
    }.newDocumentBuilder().parse(File(main, path))
}
