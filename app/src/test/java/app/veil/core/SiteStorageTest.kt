package app.veil.core

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class SiteStorageTest {
    @Test fun namesRespectPartitionsAndExcludeOtherContainers() {
        assertEquals("example.com",SiteStorage.siteFromDirectory("https+++example.com+8443"))
        assertEquals("example.net",SiteStorage.siteFromDirectory("https+++cdn.example.com^partitionKey=%28https%2Cexample.net%29"))
        assertEquals("::1",SiteStorage.siteFromDirectory("http+++[++1]+8080"))
        assertEquals("::1",LoginSites.normalize("http://[::1]:8080/path"))
        assertEquals("::1",LoginSites.normalize("::1"))
        assertNull(SiteStorage.siteFromDirectory("moz-extension+++a-private-extension"))
        assertNull(SiteStorage.siteFromDirectory("https+++example.com^privateBrowsingId=1"))
        assertNull(SiteStorage.siteFromDirectory("https+++example.com^geckoViewSessionContextId=vault"))
        assertNull(SiteStorage.siteFromDirectory("https+++example.com^userContextId=2"))
        for (name in listOf("https--example.com","https+++example.com^newContainer=2","https+++example.com^partitionKey=unknown"))
            assertThrows(SiteStorage.Incompatible::class.java) { SiteStorage.siteFromDirectory(name) }
    }
    @Test fun diskScanCountsFilesWithoutReadingThemAndRejectsEscapingProfiles() {
        val root = Files.createTempDirectory("veil-storage-").toFile()
        try {
            val mozilla = root.resolve("mozilla").apply { mkdirs() }
            val profile = mozilla.resolve("fixture.default").apply { mkdirs() }
            val ini = mozilla.resolve("profiles.ini")
            ini.writeText("[Profile0]\nName=default\nIsRelative=1\nPath=fixture.default\nDefault=1\n")
            profile.resolve("storage/default/https+++example.com/idb").apply { mkdirs() }.resolve("data.sqlite").writeBytes(ByteArray(1024))
            profile.resolve("storage/default/moz-extension+++hidden/idb").apply { mkdirs() }.resolve("data.sqlite").writeBytes(ByteArray(4096))
            assertEquals(mapOf("example.com" to 1024L),SiteStorage.scan(root))
            ini.writeText("[Profile0]\nIsRelative=1\nPath=../../outside\nDefault=1\n")
            assertThrows(SiteStorage.Incompatible::class.java) { SiteStorage.scan(root) }
        } finally { root.deleteRecursively() }
    }
}
