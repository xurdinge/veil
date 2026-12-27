package app.veil.update

import java.net.URI
import org.junit.Test
import org.junit.Assert.*

class UpdateMirrorTest {
    @Test fun builtInRoutesHaveDistinctHostsAndSelectionKeys() {
        val defaults = UpdateMirror.DEFAULTS
        assertEquals(UpdateMirror.DIRECT,defaults.first())
        assertEquals(defaults.size,defaults.map { it.host }.toSet().size)
        assertEquals(defaults.size,defaults.map { it.id }.toSet().size)
        assertTrue(defaults.none { it.id == UpdateMirror.AUTO || it.id == "custom" })
        for (mirror in defaults.drop(1)) {
            assertEquals("https://${mirror.host}/",mirror.prefix)
        }
    }

    @Test fun routesOnlyWrapHttpsGitHubAddressesAndKeepCanonicalAssetIdentity() {
        val asset = "https://github.com/xurdinge/veil/releases/download/v1.1.3/veil-arm64-v8a.apk"
        assertEquals(asset,UpdateMirror.DIRECT.url(asset))
        for (mirror in UpdateMirror.DEFAULTS.drop(1)) {
            assertEquals(mirror.prefix+asset,mirror.url(asset))
            assertTrue(mirror.allows(URI(mirror.url(asset))))
            assertFalse(mirror.allows(URI("https://${mirror.host}.evil.test/")))
            assertFalse(mirror.allows(URI("https://unrelated.test/")))
            assertFalse(mirror.allows(URI("http://${mirror.host}/")))
            assertEquals(mirror.prefix+"https://release-assets.githubusercontent.com/asset?token=fixture",
                mirror.redirect(URI("https://release-assets.githubusercontent.com/asset?token=fixture")))
        }
        assertThrows(IllegalArgumentException::class.java) { UpdateMirror.DIRECT.url("https://github.com.evil.test/file") }
    }
    @Test fun customPrefixesRejectCredentialsQueriesFragmentsAndNonHttpsSchemes() {
        assertEquals("https://mirror.example/download/",UpdateMirror.custom(" https://mirror.example/download ").prefix)
        for (value in listOf("http://mirror.example","file:///tmp","https://user:pass@mirror.example/",
            "https://mirror.example/?token=private","https://mirror.example/#fragment","https://mirror.example:444/","relative/path")) {
            assertThrows(value,IllegalArgumentException::class.java) { UpdateMirror.custom(value) }
        }
    }
}
