package io.github.thomaszimmer13.xfiles.domain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class SearchFiltersTest {
    private val now = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 30, 9, 0, 0) }.timeInMillis
    private val hour = 3_600_000L

    private fun SearchFilters.ok(name: String, dir: Boolean = false, bytes: Long = 10, modified: Long = now) = accepts(name, dir, { bytes }, { modified }, now)

    @Test fun kinds() {
        assertTrue(SearchFilters(kind = SearchKind.DOCUMENTS).ok("Lettre.DOCX"))
        assertFalse(SearchFilters(kind = SearchKind.DOCUMENTS).ok("photo.jpg"))
        assertFalse(SearchFilters(kind = SearchKind.IMAGES).ok("Images", dir = true))
        assertTrue(SearchFilters(kind = SearchKind.FOLDERS).ok("Images", dir = true))
        assertFalse(SearchFilters(kind = SearchKind.FOLDERS).ok("Images"))
        assertTrue(SearchFilters(kind = SearchKind.ARCHIVES).ok("a.tar.gz"))
        assertTrue(SearchFilters(kind = SearchKind.APPS).ok("a.apk"))
        assertTrue(SearchFilters().ok("n'importe quoi"))
    }

    @Test fun sizes() {
        assertTrue(SearchFilters(size = SearchSize.SMALL).ok("a", bytes = 999_999))
        assertFalse(SearchFilters(size = SearchSize.SMALL).ok("a", bytes = 1_000_000))
        assertTrue(SearchFilters(size = SearchSize.MEDIUM).ok("a", bytes = 1_000_000))
        assertTrue(SearchFilters(size = SearchSize.LARGE).ok("a", bytes = 2_000_000_000))
        assertFalse(SearchFilters(size = SearchSize.HUGE).ok("a", bytes = 999_999_999))
        assertFalse("un dossier n'a pas de taille", SearchFilters(size = SearchSize.SMALL).ok("d", dir = true, bytes = 0))
    }

    @Test fun periods() {
        assertTrue(SearchFilters(period = SearchPeriod.TODAY).ok("a", modified = now - 8 * hour))
        assertFalse(SearchFilters(period = SearchPeriod.TODAY).ok("a", modified = now - 10 * hour))
        assertTrue(SearchFilters(period = SearchPeriod.WEEK).ok("a", modified = now - 6 * 24 * hour))
        assertFalse(SearchFilters(period = SearchPeriod.WEEK).ok("a", modified = now - 8 * 24 * hour))
        assertTrue(SearchFilters(period = SearchPeriod.OLDER).ok("a", modified = now - 400 * 24 * hour))
        assertFalse(SearchFilters(period = SearchPeriod.OLDER).ok("a", modified = now))
        assertFalse("date inconnue", SearchFilters(period = SearchPeriod.OLDER).ok("a", modified = 0))
    }
}
