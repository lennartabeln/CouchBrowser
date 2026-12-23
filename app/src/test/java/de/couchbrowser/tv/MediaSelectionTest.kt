package de.couchbrowser.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaSelectionTest {

    @Test
    fun candidateScoringPrefersManifestsAndRejectsSegments() {
        assertEquals(0, MediaSelection.mediaCandidateScore("https://cdn.test/master.m3u8"))
        assertEquals(1, MediaSelection.mediaCandidateScore("https://cdn.test/stream.m3u8?token=1"))
        assertEquals(2, MediaSelection.mediaCandidateScore("https://cdn.test/movie.mp4"))
        assertEquals(3, MediaSelection.mediaCandidateScore("https://cdn.test/media"))
        assertEquals(50, MediaSelection.mediaCandidateScore("https://cdn.test/segment-1"))
        assertEquals(99, MediaSelection.mediaCandidateScore("https://cdn.test/segment-1.m4s"))
        assertEquals(99, MediaSelection.mediaCandidateScore("https://cdn.test/stream.ts"))
        assertEquals(99, MediaSelection.mediaCandidateScore("rtsp://cdn.test/stream"))
        assertTrue(MediaSelection.isPlayableMediaUrl("https://cdn.test/master.m3u8"))
        assertFalse(MediaSelection.isPlayableMediaUrl("https://cdn.test/segment-1.m4s"))
    }

    @Test
    fun chooseMediaCandidatePrefersRecentManifestOverDirectMedia() {
        val chosen = MediaSelection.chooseMediaCandidate(
            jsCandidates = listOf("https://cdn.test/trailer.mp4"),
            captured = listOf(
                CapturedMedia("https://cdn.test/stream.m3u8", at = 2_000L),
                CapturedMedia("https://cdn.test/movie.mp4", at = 1_000L)
            )
        )
        assertEquals("https://cdn.test/stream.m3u8", chosen)
    }

    @Test
    fun chooseMediaCandidateFallsBackToNewerDirectMediaWhenManifestIsStale() {
        val chosen = MediaSelection.chooseMediaCandidate(
            jsCandidates = emptyList(),
            captured = listOf(
                CapturedMedia("https://cdn.test/old.m3u8", at = 1_000L),
                CapturedMedia("https://cdn.test/new.mp4", at = 7_000L)
            )
        )
        assertEquals("https://cdn.test/new.mp4", chosen)
    }

    @Test
    fun chooseMediaCandidateIgnoresNonPlayableCandidates() {
        val chosen = MediaSelection.chooseMediaCandidate(
            jsCandidates = listOf("https://cdn.test/segment-1.m4s"),
            captured = emptyList()
        )
        assertNull(chosen)
    }

    @Test
    fun parsePageVideoStatePrefersVisibleUnpausedAndLargeVideo() {
        val raw = """[
            {"t": 5.0, "paused": true, "visible": false, "area": 20},
            {"t": 12.5, "paused": false, "visible": true, "area": 100},
            {"t": 99.0, "paused": true, "visible": true, "area": 50}
        ]"""
        val state = MediaSelection.parsePageVideoState(raw)
        assertEquals(12.5, state?.t)
        assertEquals(false, state?.paused)
        assertTrue(MediaSelection.isPageVideoReady(state))
    }

    @Test
    fun parsePageVideoStateHandlesDoubleEncodedAndMalformedInput() {
        val raw = "\"[{\\\"t\\\": 3.25, \\\"paused\\\": true, \\\"visible\\\": true, \\\"area\\\": 10}]\""
        val state = MediaSelection.parsePageVideoState(raw)
        assertEquals(3.25, state?.t)
        assertEquals(true, state?.paused)
        assertNull(MediaSelection.parsePageVideoState("not json"))
        assertNull(MediaSelection.parsePageVideoState("[{\"t\": -1}]"))
    }
}
