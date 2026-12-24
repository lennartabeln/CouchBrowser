package de.couchbrowser.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryPolicyTest {

    @Test
    fun recordAddsNewestAndDeduplicatesConsecutiveVisits() {
        val entries = ArrayList<HistoryEntry>()
        HistoryPolicy.record(entries, "First", "https://one.test/", 100L)
        HistoryPolicy.record(entries, "Second", "https://two.test/", 200L)
        assertEquals(listOf("Second", "First"), entries.map { it.title })

        HistoryPolicy.record(entries, "Second reloaded", "https://two.test/", 300L)
        assertEquals(2, entries.size)
        assertEquals("Second reloaded", entries[0].title)
        assertEquals(300L, entries[0].visitedAt)
    }

    @Test
    fun recordPreservesExistingTitleWhenNewTitleMissing() {
        val entries = ArrayList<HistoryEntry>()
        HistoryPolicy.record(entries, "Real Title", "https://one.test/", 100L)
        HistoryPolicy.record(entries, null, "https://one.test/", 200L)
        assertEquals("Real Title", entries[0].title)
    }

    @Test
    fun recordRejectsLocalAndNonHttpUrlsAndCapsAt500() {
        val entries = ArrayList<HistoryEntry>()
        HistoryPolicy.record(entries, "Local", "https://couchbrowser.local/home", 1L)
        HistoryPolicy.record(entries, "Blocked", "about:blank", 2L)
        assertTrue(entries.isEmpty())

        for (i in 0 until 505) {
            HistoryPolicy.record(entries, "Page $i", "https://example.test/$i", i.toLong())
        }
        assertEquals(HistoryPolicy.MAX_ENTRIES, entries.size)
        assertEquals("https://example.test/504", entries.first().url)
    }

    @Test
    fun filterMatchesTitleOrUrlCaseInsensitively() {
        val entries = listOf(
            HistoryEntry("SerienStream Home", "https://serienstream.to/", 2L),
            HistoryEntry("Filmo", "https://filmo.to/movies", 1L)
        )
        assertEquals(entries, HistoryPolicy.filter(entries, " "))
        assertEquals(1, HistoryPolicy.filter(entries, "FILMO").size)
        assertEquals(1, HistoryPolicy.filter(entries, "serienstream").size)
        assertTrue(HistoryPolicy.filter(entries, "missing").isEmpty())
    }

    @Test
    fun labelMarksCurrentEntryAndTruncatesLongTitles() {
        val entry = HistoryEntry("A very long title ".repeat(10), "https://example.test/page", 1L)
        val current = HistoryPolicy.label(entry, "https://example.test/page/")
        assertTrue(current.startsWith("▶ "))
        assertEquals(88, current.removePrefix("▶ ").length)

        val other = HistoryPolicy.label(entry, "https://other.test/")
        assertFalse(other.startsWith("▶ "))
    }
}
