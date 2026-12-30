package io.github.thomaszimmer13.xfiles.ui.search

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.XFilesApplication
import io.github.thomaszimmer13.xfiles.domain.SearchFilters
import io.github.thomaszimmer13.xfiles.domain.SearchKind
import io.github.thomaszimmer13.xfiles.domain.SearchPeriod
import io.github.thomaszimmer13.xfiles.ui.waitLooping
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Recherche avec filtres et dans le texte, de l'écran jusqu'aux fichiers. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AdvancedSearchTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val app: XFilesApplication get() = ApplicationProvider.getApplicationContext()

    private fun file(path: String, text: String = "x", daysOld: Int = 0) = File(tmp.root, path).apply {
        parentFile!!.mkdirs()
        writeText(text)
        setLastModified(System.currentTimeMillis() - daysOld * 24L * 3600 * 1000)
    }

    private fun names(vm: SearchViewModel) = vm.state.value.results?.map { it.item.name }?.sorted()

    private fun done(vm: SearchViewModel) = compose.waitLooping { !vm.state.value.searching && vm.state.value.results != null }

    @Test fun filtersAloneAreASearch() {
        file("a.pdf", daysOld = 2); file("sous/b.pdf", daysOld = 90); file("c.jpg")
        val vm = SearchViewModel(app).apply { setScope(tmp.root.path) }
        vm.setFilters(SearchFilters(kind = SearchKind.DOCUMENTS))
        done(vm)
        assertEquals(listOf("a.pdf", "b.pdf"), names(vm))
        vm.setFilters(SearchFilters(kind = SearchKind.DOCUMENTS, period = SearchPeriod.WEEK))
        compose.waitLooping { names(vm) == listOf("a.pdf") && !vm.state.value.searching }
        // Plus rien à chercher : la liste disparaît au lieu de tout montrer.
        vm.setFilters(SearchFilters())
        compose.waitLooping { vm.state.value.results == null }
    }

    @Test fun findsInTheTextOnlyWhenAsked() {
        file("notes/reunion.txt", "Penser à la chaudière avant l'hiver"); file("Chaudiere.jpg")
        val vm = SearchViewModel(app).apply { setScope(tmp.root.path) }
        vm.setQuery("chaudière")
        // La pause de frappe suit l'horloge du téléphone simulé.
        org.robolectric.shadows.ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
        done(vm)
        assertEquals(listOf("Chaudiere.jpg"), names(vm))
        assertNull(vm.state.value.results!!.single().excerpt)
        vm.setFilters(SearchFilters(content = true))
        compose.waitLooping { names(vm)?.size == 2 && !vm.state.value.searching }
        assertEquals("Penser à la chaudière avant l'hiver", vm.state.value.results!!.first { it.item.name == "reunion.txt" }.excerpt)
    }

    /** À l'écran : bouton Filtres, choix sous des titres, résumé relu, extrait lu avec le résultat. */
    @Test fun filterDialogIsReadable() {
        file("reunion.txt", "Penser à la chaudière avant l'hiver")
        val vm = SearchViewModel(app)
        compose.setContent { SearchScreen(scope = tmp.root.path, onOpen = {}, onReveal = {}, onBack = {}, viewModel = vm) }
        compose.onNode(hasText("Filtres : aucun")).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        val headings = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).fetchSemanticsNodes()
            .flatMap { it.config.getOrElse(SemanticsProperties.Text) { emptyList() } }.map { it.text }
        assertTrue(headings.toString(), headings.containsAll(listOf("Filtres de recherche", "Genre", "Modifié", "Taille")))
        val radios = compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)).fetchSemanticsNodes()
        assertEquals(19, radios.size)
        compose.onNode(hasText(app.getString(R.string.filters_content))).performSemanticsAction(SemanticsActions.OnClick)
        compose.onNode(hasText("Documents")).performSemanticsAction(SemanticsActions.OnClick)
        compose.onNode(hasText(app.getString(R.string.action_apply))).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitLooping { compose.onAllNodes(hasText("Filtres : documents, dans le texte aussi")).fetchSemanticsNodes().isNotEmpty() }
        vm.setQuery("chaudière")
        val row = hasContentDescription("texte : « Penser à la chaudière", substring = true)
        compose.waitLooping { compose.onAllNodes(row).fetchSemanticsNodes().isNotEmpty() }
    }
}
