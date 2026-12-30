package io.github.thomaszimmer13.xfiles.ui

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.sun.net.httpserver.HttpServer
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.XFilesApplication
import io.github.thomaszimmer13.xfiles.data.apps.OtherApp
import io.github.thomaszimmer13.xfiles.data.apps.OtherAppState
import io.github.thomaszimmer13.xfiles.data.apps.OtherApps
import io.github.thomaszimmer13.xfiles.data.update.ApkIdentity
import io.github.thomaszimmer13.xfiles.ui.apps.OtherAppsSection
import io.github.thomaszimmer13.xfiles.ui.apps.OtherAppsViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetSocketAddress
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore

/** Paramètres, À propos, « Mes autres applications » : ce que TalkBack rencontre et entend. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OtherAppsUiTest {

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val app: XFilesApplication get() = ApplicationProvider.getApplicationContext()
    private val threads = Executors.newCachedThreadPool()
    private lateinit var server: HttpServer
    private val lisio = OtherApp.LISIO
    private val apk = ByteArray(1_000_000)

    /** Dixièmes du fichier que le serveur a le droit d'envoyer. */
    private val parts = Semaphore(0)
    private var signer = lisio.signer
    private val installed = mutableSetOf(OtherApp.INDEXNOTES)
    private val said = Collections.synchronizedList(mutableListOf<String>())

    @Before fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = threads
        server.createContext("/") { x ->
            x.use {
                if (it.requestMethod == "HEAD") {
                    it.responseHeaders.add("Content-Length", apk.size.toString())
                    it.sendResponseHeaders(200, -1)
                } else {
                    it.sendResponseHeaders(200, apk.size.toLong())
                    repeat(10) { n ->
                        parts.acquire()
                        it.responseBody.write(apk, n * 100_000, 100_000)
                        it.responseBody.flush()
                    }
                }
            }
        }
        // Adresse directe : les redirections sont vérifiées dans OtherAppsTest.
        server.createContext("/${lisio.repository}/releases/latest/download/") { x ->
            x.use {
                it.responseHeaders.add("Location", "/${lisio.repository}/releases/download/v1/Lisio.apk")
                it.sendResponseHeaders(302, -1)
            }
        }
        server.start()
        app.container.otherApps = OtherApps(
            File(app.cacheDir, "apps"), { it in installed }, { ApkIdentity(lisio.packageName, 1, setOf(signer)) },
            { _, _, onRequest -> onRequest(1) }, site = "http://127.0.0.1:${server.address.port}",
        )
        shadowOf(app.packageManager).setCanRequestPackageInstalls(true)
    }

    @After fun stop() {
        server.stop(0)
        threads.shutdownNow()
    }

    private fun show(): OtherAppsViewModel {
        val vm = OtherAppsViewModel(app)
        compose.setContent { Column(Modifier.verticalScroll(rememberScrollState())) { OtherAppsSection(vm) } }
        return vm
    }

    private fun button(label: Int, which: OtherApp = lisio) = hasContentDescription(app.getString(label) + ", " + which.label)

    private fun waitFor(matcher: SemanticsMatcher) = compose.waitLooping { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }

    private fun listen(vm: OtherAppsViewModel) {
        val now = vm.message.value?.removeSuffix("\u200B")
        if (now != null && said.lastOrNull() != now) said += now
    }

    /** Deux arrêts par application : la présentation, puis un bouton qui porte le nom de l'application. */
    @Test fun twoStopsForEachApp() {
        show()
        val stops = compose.onAllNodes(SemanticsMatcher("arrêt") { it.config.contains(SemanticsProperties.Text) || it.config.contains(SemanticsProperties.ContentDescription) })
            .fetchSemanticsNodes().map { n ->
                n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString() ?: n.config[SemanticsProperties.Text].joinToString { it.text }
            }
        assertEquals(
            listOf(
                app.getString(R.string.other_apps_section),
                app.getString(R.string.other_apps_detail),
                "IndexNotes, Notes en dossiers, synchronisées avec Google Drive ou WebDAV., Installée",
                "Ouvrir, IndexNotes",
                "Lisio, Livres audio depuis un serveur Audiobookshelf., Non installée",
                "Installer, Lisio",
                "JellyAccess, Films, séries et télévision en direct depuis un serveur Jellyfin., Non installée",
                "Installer, JellyAccess",
            ),
            stops,
        )
    }

    @Test fun sizeThenQuartersThenAndroid() {
        val vm = show()
        compose.onNode(button(R.string.other_app_install)).performScrollTo().performClick()
        waitFor(hasText(app.getString(R.string.other_app_question, "Lisio")))
        assertEquals(1, compose.onAllNodes(hasText("1 mégaoctet", substring = true)).fetchSemanticsNodes().size)
        compose.onNode(hasText(app.getString(R.string.other_app_install)) and !hasContentDescription("Installer", substring = true)).performClick()
        waitFor(button(R.string.action_cancel))
        // Les autres boutons attendent ; un seul téléchargement à la fois.
        assertTrue(compose.onAllNodes(button(R.string.other_app_install, OtherApp.JELLYACCESS)).fetchSemanticsNodes().single().config.contains(SemanticsProperties.Disabled))
        listen(vm)
        repeat(10) { n ->
            parts.release()
            compose.waitLooping {
                listen(vm)
                val state = vm.states.value.getValue(lisio)
                state == OtherAppState.Installing || (state is OtherAppState.Downloading && state.percent >= (n + 1) * 10 - 1)
            }
            // L'annonce de ce palier est publiée par le fil principal : l'entendre avant de laisser venir la suite.
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            listen(vm)
        }
        compose.waitLooping { listen(vm); vm.states.value[lisio] == OtherAppState.Installing && said.last().startsWith("Lisio est prête") }
        val percents = said.mapNotNull { Regex("""Téléchargement de Lisio, (\d+) %""").matchEntire(it)?.groupValues?.get(1)?.toInt() }
        assertTrue("$said", percents.containsAll(listOf(25, 50, 75)) && percents.all { it % 25 == 0 } && percents == percents.distinct())

        installed += lisio
        app.container.otherApps.onAnswer(lisio, 1, cancelled = false, problem = null)
        waitFor(button(R.string.other_app_open))
        compose.waitLooping { listen(vm); said.last() == "Lisio est installée." }
    }

    @Test fun failureSaysWhyAndOffersThePage() {
        signer = "autre"
        parts.release(10)
        val vm = show()
        compose.onNode(button(R.string.other_app_install)).performScrollTo().performClick()
        waitFor(hasText(app.getString(R.string.other_app_question, "Lisio")))
        assertEquals("page proposée trop tôt", 0, compose.onAllNodes(button(R.string.other_app_page)).fetchSemanticsNodes().size)
        compose.onNode(hasText(app.getString(R.string.other_app_install)) and !hasContentDescription("Installer", substring = true)).performClick()
        waitFor(button(R.string.other_app_page))
        val why = app.getString(R.string.other_app_failed, "Lisio", app.getString(R.string.other_app_error_signature))
        assertEquals(1, compose.onAllNodes(hasText(why)).fetchSemanticsNodes().size)
        compose.waitLooping { listen(vm); said.lastOrNull() == why }
        compose.onNode(button(R.string.other_app_page)).performScrollTo().performClick()
        var opened: Intent? = null
        compose.waitLooping {
            if (opened == null) opened = shadowOf(compose.activity).nextStartedActivity
            opened != null
        }
        assertEquals("https://github.com/THOMASZIMMER13/lisio-android", opened!!.dataString)
        assertTrue(compose.onNode(button(R.string.other_app_install)).fetchSemanticsNode().config.contains(SemanticsActions.OnClick))
    }

    @Test fun cancelIsSaid() {
        val vm = show()
        compose.onNode(button(R.string.other_app_install)).performScrollTo().performClick()
        waitFor(hasText(app.getString(R.string.other_app_question, "Lisio")))
        compose.onNode(hasText(app.getString(R.string.other_app_install)) and !hasContentDescription("Installer", substring = true)).performClick()
        waitFor(button(R.string.action_cancel))
        compose.onNode(button(R.string.action_cancel)).performScrollTo().performClick()
        waitFor(button(R.string.other_app_install))
        compose.waitLooping { listen(vm); said.lastOrNull() == app.getString(R.string.other_app_cancelled) }
    }
}
