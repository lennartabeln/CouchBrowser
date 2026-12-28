package de.couchbrowser.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
    fun combineReleaseNotesShowsCumulativeChangesSinceInstalledVersion() {
        val entries = listOf(
            AppUpdater.VersionNotes(
                "1.0.32",
                "## What's changed\n\n- Not released yet"
            ),
            AppUpdater.VersionNotes(
                "1.0.30",
                "## What's changed\n\n- Cookie banner lists\n\n" +
                    "**Full Changelog**: https://github.com/example/compare/v1.0.29...v1.0.30"
            ),
            AppUpdater.VersionNotes(
                "1.0.31",
                "## What's changed\n\n- Cross-frame stream picker\n\n" +
                    "**Full Changelog**: https://github.com/example/compare/v1.0.30...v1.0.31\n" +
                    "Couch Browser 1.0.31 is available to existing installs via the in-app updater."
            ),
            AppUpdater.VersionNotes(
                "1.0.28",
                "## What's changed\n\n- Already installed"
            ),
            AppUpdater.VersionNotes(
                "1.0.29",
                "## What's changed\n\n- Popup helper hardening"
            )
        )
        val combined = AppUpdater.combineReleaseNotes(entries, "1.0.28", "1.0.31")
        assertEquals(
            "Version 1.0.31\n- Cross-frame stream picker\n\n" +
                "Version 1.0.30\n- Cookie banner lists\n\n" +
                "Version 1.0.29\n- Popup helper hardening",
            combined
        )
        assertTrue(!combined.contains("Already installed"))
        assertTrue(!combined.contains("Not released yet"))
        assertTrue(!combined.contains("Full Changelog"))

        assertEquals("", AppUpdater.combineReleaseNotes(entries, "1.0.31", "1.0.31"))
        assertEquals(
            "Version 1.0.29\n- Popup helper hardening",
            AppUpdater.combineReleaseNotes(entries, "1.0.28", "1.0.29")
        )
    }

    @Test
    fun combineReleaseNotesSkipsReleasesWithoutNotes() {
        val entries = listOf(
            AppUpdater.VersionNotes("1.0.31", "  "),
            AppUpdater.VersionNotes("1.0.30", "Fixed player selection")
        )
        assertEquals(
            "Version 1.0.30\nFixed player selection",
            AppUpdater.combineReleaseNotes(entries, "1.0.29", "1.0.31")
        )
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
