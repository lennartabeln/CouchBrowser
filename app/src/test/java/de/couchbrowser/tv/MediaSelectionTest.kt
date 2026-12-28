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
    fun parseMediaQueryReadsSelectedFrameAndDomMetadata() {
        val raw = """{
            "selected": {"path": [1], "urls": ["https://player.test/embed/1"]},
            "items": [{
                "url": "https://cdn.test/real.mp4",
                "frameUrl": "https://player.test/embed/1",
                "framePath": [1],
                "tag": "video",
                "duration": 120.5,
                "currentTime": 3.0,
                "paused": false,
                "ended": false,
                "readyState": 4,
                "networkState": 1,
                "hasError": false,
                "visible": true,
                "area": 300000.0,
                "viewportArea": 1000000.0,
                "videoWidth": 1280,
                "videoHeight": 720
            }]
        }"""
        val snapshot = MediaSelection.parseMediaQuery(raw)
        assertEquals(listOf(1), snapshot.selectedFramePath)
        assertEquals(listOf("https://player.test/embed/1"), snapshot.selectedFrameUrls)
        assertEquals(1, snapshot.items.size)
        val item = snapshot.items[0]
        assertEquals("https://cdn.test/real.mp4", item.url)
        assertEquals(listOf(1), item.framePath)
        assertEquals(120.5, item.durationSec, 0.001)
        assertEquals(false, item.paused)
        assertEquals(4, item.readyState)
        assertEquals(1280, item.videoWidth)
        assertEquals(720, item.videoHeight)

        val encoded = "\"" + raw.replace("\"", "\\\"").replace("\n", "\\n") + "\""
        assertEquals(1, MediaSelection.parseMediaQuery(encoded).items.size)
        assertTrue(MediaSelection.parseMediaQuery("broken").items.isEmpty())
    }

    @Test
    fun rankMediaOptionsPrefersSelectedIframeOverStubAndShortClips() {
        val snapshot = MediaQuerySnapshot(
            selectedFramePath = listOf(1),
            selectedFrameUrls = listOf("https://player.test/embed/1"),
            items = listOf(
                DomMediaCandidate(
                    url = "https://cdn.test/stub.mp4",
                    frameUrl = "https://page.test/",
                    framePath = emptyList(),
                    durationSec = 0.0,
                    readyState = 0,
                    hasError = true,
                    visible = true,
                    area = 900000.0,
                    viewportArea = 1000000.0
                ),
                DomMediaCandidate(
                    url = "https://cdn.test/clip.mp4",
                    frameUrl = "https://page.test/",
                    framePath = emptyList(),
                    durationSec = 4.0,
                    readyState = 4,
                    paused = true,
                    visible = true,
                    area = 400000.0,
                    viewportArea = 1000000.0
                ),
                DomMediaCandidate(
                    url = "https://cdn.test/real.mp4",
                    frameUrl = "https://player.test/embed/1",
                    framePath = listOf(1),
                    durationSec = 3600.0,
                    readyState = 4,
                    paused = false,
                    visible = true,
                    area = 800000.0,
                    viewportArea = 1000000.0,
                    videoWidth = 1920,
                    videoHeight = 1080
                )
            )
        )
        val options = MediaSelection.rankMediaOptions(snapshot, emptyList())
        assertEquals("https://cdn.test/real.mp4", options[0].url)
        assertTrue(options[0].inSelectedFrame)
        assertEquals(2, options.size)
        assertTrue(options.none { it.url.contains("stub.mp4") })
        assertEquals("https://cdn.test/clip.mp4", options.last().url)
    }

    @Test
    fun rankMediaOptionsDeprioritizesUnloadedAndShortDomVideos() {
        val snapshot = MediaQuerySnapshot(
            items = listOf(
                DomMediaCandidate(
                    url = "https://cdn.test/stub.mp4",
                    framePath = emptyList(),
                    durationSec = 0.0,
                    readyState = 0,
                    hasError = true,
                    visible = true,
                    area = 500000.0,
                    viewportArea = 1000000.0
                ),
                DomMediaCandidate(
                    url = "https://cdn.test/clip.mp4",
                    framePath = emptyList(),
                    durationSec = 4.0,
                    readyState = 4,
                    paused = true,
                    visible = true,
                    area = 500000.0,
                    viewportArea = 1000000.0
                ),
                DomMediaCandidate(
                    url = "https://cdn.test/movie.mp4",
                    framePath = emptyList(),
                    durationSec = 5400.0,
                    readyState = 4,
                    paused = false,
                    visible = true,
                    area = 700000.0,
                    viewportArea = 1000000.0,
                    videoWidth = 1920,
                    videoHeight = 1080
                )
            )
        )
        val captured = listOf(
            CapturedMedia("https://cdn.test/show.m3u8", at = 1_000L, sourceUrl = "https://page.test/")
        )
        val options = MediaSelection.rankMediaOptions(snapshot, captured, nowElapsedMs = 5_000L)
        assertEquals("https://cdn.test/movie.mp4", options[0].url)
        assertTrue(options.none { it.url.contains("stub.mp4") })
        assertTrue(options.indexOfFirst { it.url.endsWith("clip.mp4") } >
            options.indexOfFirst { it.url.endsWith("movie.mp4") })
    }

    @Test
    fun rankMediaOptionsKeepsEndedVisibleShortClipAndFiltersStub() {
        val snapshot = MediaQuerySnapshot(
            items = listOf(
                DomMediaCandidate(
                    url = "https://cdn.test/stub.mp4",
                    framePath = emptyList(),
                    durationSec = 0.0,
                    readyState = 0,
                    paused = true,
                    visible = true,
                    area = 800000.0,
                    viewportArea = 1000000.0
                ),
                DomMediaCandidate(
                    url = "https://cdn.test/real.mp4",
                    framePath = emptyList(),
                    durationSec = 4.0,
                    readyState = 4,
                    paused = true,
                    ended = true,
                    visible = true,
                    area = 800000.0,
                    viewportArea = 1000000.0,
                    videoWidth = 960,
                    videoHeight = 540
                )
            )
        )
        val options = MediaSelection.rankMediaOptions(snapshot, emptyList())
        assertEquals(1, options.size)
        assertEquals("https://cdn.test/real.mp4", options[0].url)
        assertTrue(MediaSelection.isShortClip(options[0]))
        assertTrue(options.none { it.url.contains("stub.mp4") })
    }

    @Test
    fun rankMediaOptionsDoesNotRecommendUnloadedStubInSelectedIframe() {
        val snapshot = MediaQuerySnapshot(
            selectedFrameUrls = listOf("https://player.test/embed/1"),
            items = listOf(
                DomMediaCandidate(
                    url = "https://cdn.test/stub.mp4",
                    frameUrl = "https://player.test/embed/1",
                    framePath = listOf(1),
                    durationSec = 0.0,
                    readyState = 0,
                    visible = true,
                    area = 800000.0,
                    viewportArea = 1000000.0
                ),
                DomMediaCandidate(
                    url = "https://cdn.test/movie.mp4",
                    frameUrl = "https://page.test/",
                    framePath = emptyList(),
                    durationSec = 5400.0,
                    readyState = 4,
                    paused = false,
                    visible = true,
                    area = 600000.0,
                    viewportArea = 1000000.0,
                    videoWidth = 1920,
                    videoHeight = 1080
                )
            )
        )
        val options = MediaSelection.rankMediaOptions(snapshot, emptyList())
        assertEquals(1, options.size)
        assertEquals("https://cdn.test/movie.mp4", options[0].url)
        assertFalse(options[0].inSelectedFrame)
    }

    @Test
    fun rankMediaOptionsPrefersNewerMediaOverStaleManifest() {
        val options = MediaSelection.rankMediaOptions(
            snapshot = MediaQuerySnapshot(),
            captured = listOf(
                CapturedMedia("https://cdn.test/old.m3u8", at = 1_000L),
                CapturedMedia("https://cdn.test/new.mp4", at = 7_000L)
            ),
            nowElapsedMs = 8_000L
        )
        assertEquals("https://cdn.test/new.mp4", options[0].url)
    }

    @Test
    fun rankMediaOptionsDedupesDomAndCapturedStreamInSelectedIframe() {
        val snapshot = MediaQuerySnapshot(
            selectedFrameUrls = listOf("https://player.test/embed/1"),
            items = listOf(
                DomMediaCandidate(
                    url = "https://cdn.test/real.mp4",
                    frameUrl = "https://player.test/embed/1",
                    durationSec = 180.0,
                    readyState = 4,
                    paused = false,
                    visible = true,
                    area = 600000.0,
                    viewportArea = 1000000.0
                )
            )
        )
        val captured = listOf(
            CapturedMedia(
                "https://cdn.test/real.mp4",
                at = 5_000L,
                sourceUrl = "https://player.test/embed/1"
            )
        )
        val options = MediaSelection.rankMediaOptions(snapshot, captured, nowElapsedMs = 6_000L)
        assertEquals(1, options.size)
        assertTrue(options[0].fromDom)
        assertTrue(options[0].inSelectedFrame)
        assertEquals(5_000L, options[0].capturedAt)
    }

    @Test
    fun rankMediaOptionsPrefersExtractedManifestOverStubInSelectedIframe() {
        val snapshot = MediaQuerySnapshot(
            selectedFramePath = listOf(0),
            selectedFrameUrls = listOf("https://ok.ru/videoembed/16456485243539"),
            items = listOf(
                DomMediaCandidate(
                    url = "https://st-ok.cdn-vk.ru/res/i/video/stub.mp4",
                    frameUrl = "https://ok.ru/videoembed/16456485243539",
                    framePath = listOf(0),
                    tag = "video",
                    durationSec = 1.021678,
                    currentTime = 1.021678,
                    paused = true,
                    ended = true,
                    readyState = 4,
                    visible = false,
                    area = 0.0,
                    viewportArea = 297360.0
                ),
                DomMediaCandidate(
                    url = "https://ok6-1.vkuser.net/video.m3u8?cmd=videoPlayerCdn",
                    frameUrl = "https://ok.ru/videoembed/16456485243539",
                    framePath = listOf(0),
                    tag = "manifest"
                )
            )
        )
        val options = MediaSelection.rankMediaOptions(snapshot, emptyList(), nowElapsedMs = 10_000L)
        assertEquals(1, options.size)
        assertEquals("https://ok6-1.vkuser.net/video.m3u8?cmd=videoPlayerCdn", options[0].url)
        assertFalse(options[0].fromDom)
        assertTrue(options[0].inSelectedFrame)
    }

    @Test
    fun rankMediaOptionsFiltersPlaceholderFilesAndKeepsFallback() {
        val placeholder = MediaQuerySnapshot(
            items = listOf(
                DomMediaCandidate(
                    url = "https://cdn.test/stub.mp4",
                    durationSec = 1.0,
                    readyState = 4,
                    ended = true,
                    visible = false
                )
            )
        )
        val fallback = MediaSelection.rankMediaOptions(placeholder, emptyList())
        assertEquals(1, fallback.size)
        assertTrue(MediaSelection.isPlaceholderOption(fallback[0]))

        val mixed = MediaSelection.rankMediaOptions(
            snapshot = MediaQuerySnapshot(
                items = listOf(
                    DomMediaCandidate(
                        url = "https://cdn.test/placeholder.mp4",
                        durationSec = 120.0,
                        readyState = 4,
                        visible = true
                    ),
                    DomMediaCandidate(
                        url = "https://cdn.test/real.mp4",
                        durationSec = 120.0,
                        readyState = 4,
                        paused = false,
                        visible = true
                    )
                )
            ),
            captured = emptyList()
        )
        assertEquals(listOf("https://cdn.test/real.mp4"), mixed.map { it.url })
    }

    @Test
    fun rankMediaOptionsCollapsesMasterPlaylistWithAudioAndVideoChildren() {
        val base = "https://usercontent-media-cdn-w6d2sbave59dwcfbycd1.latencywriter-uplink.com/" +
            "engine/hls2-c/01/16744/y6rmxl0cvykm_,n,.urlset/"
        val query = "?t=token&s=1798451057&e=14400"
        val snapshot = MediaQuerySnapshot(
            selectedFramePath = listOf(0),
            selectedFrameUrls = listOf("https://brittanytotalunder.com/e/mc48laypy272"),
            items = listOf(
                DomMediaCandidate(
                    url = base + "index-v1.m3u8" + query,
                    frameUrl = "https://brittanytotalunder.com/e/mc48laypy272",
                    framePath = listOf(0),
                    tag = "manifest"
                ),
                DomMediaCandidate(
                    url = base + "index-a1.m3u8" + query,
                    frameUrl = "https://brittanytotalunder.com/e/mc48laypy272",
                    framePath = listOf(0),
                    tag = "manifest"
                ),
                DomMediaCandidate(
                    url = base + "master.m3u8" + query,
                    frameUrl = "https://brittanytotalunder.com/e/mc48laypy272",
                    framePath = listOf(0),
                    tag = "manifest"
                )
            )
        )
        val options = MediaSelection.rankMediaOptions(snapshot, emptyList(), nowElapsedMs = 10_000L)
        assertEquals(1, options.size)
        assertEquals(base + "master.m3u8" + query, options[0].url)
        assertTrue(options[0].inSelectedFrame)
    }

    @Test
    fun rankMediaOptionsKeepsSiblingPlaylistsWithoutMasterAndKeepsOtherDirectories() {
        val siblingSnapshot = MediaQuerySnapshot(
            items = listOf(
                DomMediaCandidate(url = "https://cdn.test/a/index.m3u8", tag = "manifest"),
                DomMediaCandidate(url = "https://cdn.test/a/backup.m3u8", tag = "manifest")
            )
        )
        val siblings = MediaSelection.rankMediaOptions(siblingSnapshot, emptyList())
        assertEquals(2, siblings.size)

        val mixed = MediaSelection.rankMediaOptions(
            snapshot = MediaQuerySnapshot(
                items = listOf(
                    DomMediaCandidate(url = "https://cdn.test/a/master.m3u8", tag = "manifest"),
                    DomMediaCandidate(url = "https://cdn.test/a/video.m3u8", tag = "manifest"),
                    DomMediaCandidate(url = "https://cdn.test/b/other.m3u8", tag = "manifest")
                )
            ),
            captured = emptyList()
        )
        assertEquals(2, mixed.size)
        assertTrue(mixed.any { it.url.endsWith("/master.m3u8") })
        assertTrue(mixed.any { it.url.endsWith("/b/other.m3u8") })
        assertTrue(mixed.none { it.url.endsWith("/a/video.m3u8") })
    }

    @Test
    fun rankMediaOptionsDoesNotTreatLiveStreamsAsShortClips() {
        val snapshot = MediaQuerySnapshot(
            items = listOf(
                DomMediaCandidate(
                    url = "https://cdn.test/live.m3u8",
                    durationSec = 4.0,
                    isLive = true,
                    readyState = 4,
                    paused = false,
                    visible = true,
                    area = 400000.0,
                    viewportArea = 1000000.0
                ),
                DomMediaCandidate(
                    url = "https://cdn.test/clip.mp4",
                    durationSec = 4.0,
                    isLive = false,
                    readyState = 4,
                    paused = false,
                    visible = true,
                    area = 400000.0,
                    viewportArea = 1000000.0
                )
            )
        )
        val options = MediaSelection.rankMediaOptions(snapshot, emptyList())
        assertEquals("https://cdn.test/live.m3u8", options[0].url)
        assertTrue(options[0].isLive)
        assertFalse(MediaSelection.isShortClip(options[0]))
        assertTrue(MediaSelection.isShortClip(options[1]))

        val parsed = MediaSelection.parseMediaQuery(
            """{"items":[{"url":"https://cdn.test/stream.m3u8","live":true}]}"""
        )
        assertTrue(parsed.items[0].isLive)
        assertEquals(0.0, parsed.items[0].durationSec, 0.001)
        assertFalse(MediaSelection.isShortClip(
            MediaOption(url = "https://cdn.test/live2", fromDom = true, isLive = true)
        ))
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
    fun parsePageVideoStatePrefersChosenUrlAndRestartsEndedVideo() {
        val raw = """[
            {"url": "https://cdn.test/clip.mp4", "t": 3.5, "d": 4.0, "paused": false, "visible": true, "area": 100},
            {"url": "https://cdn.test/real.mp4", "t": 5.05, "d": 5.05, "ended": true, "paused": true, "visible": true, "area": 1000}
        ]"""
        val fromClip = MediaSelection.parsePageVideoState(raw, "https://cdn.test/clip.mp4")
        assertEquals(3.5, fromClip?.t ?: -1.0, 0.001)
        assertEquals(false, fromClip?.paused)
        val ended = MediaSelection.parsePageVideoState(raw, "https://cdn.test/real.mp4")
        assertEquals(0.0, ended?.t ?: -1.0, 0.001)
        assertEquals(true, ended?.paused)
        val fallback = MediaSelection.parsePageVideoState(raw)
        assertEquals(3.5, fallback?.t ?: -1.0, 0.001)
        assertEquals(false, fallback?.paused)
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
