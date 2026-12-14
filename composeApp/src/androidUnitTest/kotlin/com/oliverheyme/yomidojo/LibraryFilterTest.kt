package com.oliverheyme.yomidojo

import com.oliverheyme.yomidojo.core.data.LibraryCard
import com.russhwolf.settings.MapSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LibraryFilterTest {

    private fun card(
        chapters: Int = 3,
        unread: Int = 3,
        started: Int = 0,
        status: String? = null,
        externalId: String? = null,
        favorite: Boolean = false,
    ) = LibraryCard(
        id = "s", title = "S", sortTitle = "s", author = null, coverPath = null,
        chapterCount = chapters, unreadCount = unread, startedCount = started,
        favorite = favorite, favoriteUpdatedAt = null, latestChapterAdded = 0, latestRead = null,
        startYear = null, status = status, externalId = externalId, metadataCheckedAt = null,
        titleRomaji = null, titleEnglish = null, titleNative = null, coverModel = null,
    )

    @Test fun readStates() {
        val unread = card()
        val started = card(started = 1)
        val partly = card(unread = 1)
        val done = card(unread = 0)

        assertTrue(LibraryFilter.UNREAD.matches(unread))
        assertFalse(LibraryFilter.UNREAD.matches(started), "a mid-read first chapter counts as read")
        assertFalse(LibraryFilter.UNREAD.matches(partly))

        assertTrue(LibraryFilter.IN_PROGRESS.matches(started))
        assertTrue(LibraryFilter.IN_PROGRESS.matches(partly))
        assertFalse(LibraryFilter.IN_PROGRESS.matches(done))

        assertTrue(LibraryFilter.READ.matches(done))
        assertFalse(LibraryFilter.READ.matches(partly))
        assertFalse(LibraryFilter.READ.matches(card(chapters = 0, unread = 0)), "no chapters isn't 'read'")
    }

    @Test fun filtersCombineWithAnd() {
        val finishedFavMatched = card(unread = 0, status = "FINISHED", externalId = "1", favorite = true)
        val releasingFav = card(status = "RELEASING", favorite = true)

        val both = setOf(LibraryFilter.COMPLETE_SERIES, LibraryFilter.FAVORITES)
        assertTrue(both.matches(finishedFavMatched))
        assertFalse(both.matches(releasingFav))

        assertTrue(emptySet<LibraryFilter>().matches(releasingFav), "no filter shows everything")
        assertFalse(setOf(LibraryFilter.MATCHED, LibraryFilter.UNMATCHED).matches(finishedFavMatched))
        assertTrue(setOf(LibraryFilter.UNMATCHED, LibraryFilter.UNREAD).matches(releasingFav))
    }

    @Test fun prefsRoundTripAndLegacyMigration() {
        val settings = MapSettings()
        val prefs = LibraryPreferences(settings)
        assertEquals(emptySet(), prefs.filters)

        settings.putString("library.filter", "SHOW_COMPLETED")
        assertEquals(setOf(LibraryFilter.COMPLETE_SERIES), prefs.filters, "old single choice carries over")
        settings.putString("library.filter", "HIDE_READ")
        assertEquals(emptySet(), prefs.filters, "no counterpart for the old 'Show unread'")

        prefs.filters = setOf(LibraryFilter.FAVORITES, LibraryFilter.UNREAD)
        assertEquals(setOf(LibraryFilter.FAVORITES, LibraryFilter.UNREAD), prefs.filters)
        prefs.filters = emptySet()
        assertEquals(emptySet(), prefs.filters, "cleared stays cleared, not the legacy value")
    }
}
