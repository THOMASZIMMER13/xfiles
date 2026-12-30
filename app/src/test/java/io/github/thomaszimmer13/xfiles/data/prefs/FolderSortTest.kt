package io.github.thomaszimmer13.xfiles.data.prefs

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.thomaszimmer13.xfiles.domain.NameMatcher
import io.github.thomaszimmer13.xfiles.domain.SortKey
import io.github.thomaszimmer13.xfiles.domain.SortOptions
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Tri propre à un dossier, et recherche par nom. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FolderSortTest {
    private val prefs = PreferencesRepository(ApplicationProvider.getApplicationContext())

    @Test fun ownSortThenGeneralAgain() = runBlocking {
        val size = SortOptions(SortKey.SIZE, descending = true)
        prefs.setSortFor("/a", size, onlyHere = true)
        assertEquals(FolderSort(size, own = true, general = SortOptions()), prefs.sortFor("/a").first())
        assertEquals(SortOptions(), prefs.sortOptions.first())
        assertFalse(prefs.sortFor("/a/b").first().own)

        // Fichiers cachés : commun à tous, même changé depuis un dossier qui a son tri.
        prefs.setSortFor("/a", size.copy(showHidden = true), onlyHere = true)
        assertTrue(prefs.sortFor("/z").first().options.showHidden)

        // Le dossier renommé garde son tri, ses sous-dossiers aussi.
        prefs.setSortFor("/a/b", SortOptions(SortKey.DATE, true), onlyHere = true)
        prefs.onPathRenamed("/a", "/c")
        assertTrue(prefs.sortFor("/c").first().own)
        assertEquals(SortKey.DATE, prefs.sortFor("/c/b").first().options.key)
        assertFalse(prefs.sortFor("/a").first().own)

        prefs.setSortFor("/c", SortOptions(SortKey.TYPE), onlyHere = false)
        assertFalse(prefs.sortFor("/c").first().own)
        assertEquals(SortKey.TYPE, prefs.sortOptions.first().key)
        assertTrue(prefs.sortFor("/c/b").first().own)
    }

    @Test fun oddNamesDoNotBreakTheOthers() = runBlocking {
        prefs.setSortFor("/x", SortOptions(SortKey.SIZE), onlyHere = true)
        prefs.setSortFor("/b\nad\tname", SortOptions(SortKey.DATE), onlyHere = true)
        assertTrue(prefs.sortFor("/x").first().own)
        assertEquals(SortKey.DATE, prefs.sortFor("/b\nad\tname").first().options.key)
        prefs.setSortFor("/a\\n", SortOptions(SortKey.TYPE), onlyHere = true)
        assertTrue(prefs.sortFor("/a\\n").first().own)
        prefs.toggleRemoteFavorite(RemoteFavorite("s", "/x\ny"))
        assertEquals(listOf(RemoteFavorite("s", "/x\ny")), prefs.remoteFavorites.first())
    }

    @Test fun nameMatcher() {
        fun m(q: String, name: String) = NameMatcher(q).matches(name)
        assertTrue(m("éte 2024", "Photos Été 2024.zip"))
        assertFalse(m("été 2025", "Photos Été 2024.zip"))
        assertTrue(m("*.PDF", "facture.pdf"))
        assertFalse(m("*.pdf", "facture.pdf.txt"))
        assertTrue(m("img_???.jpg", "IMG_123.JPG"))
        assertFalse(m("img_???.jpg", "IMG_1234.JPG"))
        assertTrue(m("a+b(1)*", "a+b(1) copie.txt"))
        assertTrue(NameMatcher("  ").isEmpty)
        assertTrue(m("", "tout"))
    }
}
