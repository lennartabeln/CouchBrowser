package de.couchbrowser.tv

import org.junit.Assert.assertEquals
import org.junit.Test

class AppUpdaterTest {

    @Test
    fun compareVersionsHandlesNumericPartsAndPrefixes() {
        assertEquals(0, AppUpdater.compareVersions("1.0.19", "v1.0.19"))
        assertEquals(1, AppUpdater.compareVersions("1.0.10", "1.0.9"))
        assertEquals(-1, AppUpdater.compareVersions("1.0.19", "1.0.20"))
        assertEquals(1, AppUpdater.compareVersions("v2.0", "1.9.9"))
        assertEquals(0, AppUpdater.compareVersions("1.0.19-test", "1.0.19"))
        assertEquals(0, AppUpdater.compareVersions("1.0", "1.0.0"))
    }

    @Test
    fun parseSha256DigestAcceptsOnlyValidSha256Digests() {
        val hash = "a".repeat(64)
        assertEquals(hash, AppUpdater.parseSha256Digest("sha256:$hash"))
        assertEquals(hash, AppUpdater.parseSha256Digest(" SHA256:${hash.uppercase()} "))
        assertEquals("", AppUpdater.parseSha256Digest("sha256:1234"))
        assertEquals("", AppUpdater.parseSha256Digest("md5:$hash"))
        assertEquals("", AppUpdater.parseSha256Digest(null))
    }
}
