package com.abhinavxt.novelforge.net

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plain-http plugin repositories need cleartext allowed; the config must stay referenced and system-CA only. */
class NetworkSecurityConfigTest {
    private fun src(path: String) = File("src/main/$path").readText()

    @Test fun manifestReferencesConfig() {
        assertTrue(src("AndroidManifest.xml").contains("android:networkSecurityConfig=\"@xml/network_security_config\""))
    }

    @Test fun configAllowsCleartextWithSystemTrustOnly() {
        val xml = src("res/xml/network_security_config.xml")
        assertTrue(xml.contains("<base-config cleartextTrafficPermitted=\"true\">"))
        assertTrue(xml.contains("<certificates src=\"system\" />"))
        assertTrue(!xml.contains("src=\"user\""))
    }
}
