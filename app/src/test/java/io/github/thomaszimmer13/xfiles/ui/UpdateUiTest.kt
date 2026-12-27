package io.github.thomaszimmer13.xfiles.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.sun.net.httpserver.HttpServer
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.XFilesApplication
import io.github.thomaszimmer13.xfiles.data.update.ApkIdentity
import io.github.thomaszimmer13.xfiles.data.update.InstalledApp
import io.github.thomaszimmer13.xfiles.data.update.Updater
import io.github.thomaszimmer13.xfiles.ui.update.UpdateDialogs
import io.github.thomaszimmer13.xfiles.ui.update.UpdateSettings
import io.github.thomaszimmer13.xfiles.ui.update.UpdateState
import io.github.thomaszimmer13.xfiles.ui.update.UpdateViewModel
import kotlinx.coroutines.runBlocking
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
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** De « Rechercher une mise à jour » à l'installeur d'Android. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UpdateUiTest {

    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private val app: XFilesApplication get() = ApplicationProvider.getApplicationContext()
    private val apk = ByteArray(100_000) { it.toByte() }
    private val threads = Executors.newCachedThreadPool()
    private val questions = AtomicInteger()
    private var version = "1.0.1"
    private lateinit var server: HttpServer

    @Before fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = threads
        val base = "http://127.0.0.1:${server.address.port}"
        val sha = MessageDigest.getInstance("SHA-256").digest(apk).joinToString("") { "%02x".format(it) }
        val json = """{"tag_name":"v1.1.0","published_at":"2026-12-28T10:00:00Z","body":"### Titre\n- Une ligne","assets":[
            {"name":"xfiles-1.1.0.apk","size":${apk.size},"digest":"sha256:$sha","browser_download_url":"$base/dl/x.apk"}]}"""
        fun serve(path: String, body: ByteArray, onCall: () -> Unit) = server.createContext(path) { x ->
            onCall()
            x.use { it.sendResponseHeaders(200, body.size.toLong()); it.responseBody.write(body) }
        }
        serve("/api", json.toByteArray()) { questions.incrementAndGet() }
        serve("/dl/", apk) {}
        server.start()
        app.container.updater = Updater(
            File(app.cacheDir, "update"), { InstalledApp(ApkIdentity("x", 1, setOf("cle")), version, 0) },
            { ApkIdentity("x", 2, setOf("cle")) }, emptyList(), "$base/api", "$base/dl/",
        )
        app.container.updateState.value = UpdateState()
    }

    @After fun stop() {
        server.stop(0)
        threads.shutdownNow()
    }

    private fun waitFor(text: String) = compose.waitLooping { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }

    private fun show(): UpdateViewModel {
        val vm = UpdateViewModel(app)
        compose.setContent { Column { UpdateSettings(vm); UpdateDialogs(vm) } }
        return vm
    }

    @Test fun fromTheButtonToTheInstaller() {
        show()
        val label = app.getString(R.string.update_check)
        compose.onNode(hasContentDescription(label)).performClick()
        waitFor(app.getString(R.string.update_available_title, "1.1.0"))
        // Une ligne par élément ; les titres des nouveautés se parcourent.
        assertTrue(compose.onAllNodes(hasText("Titre")).fetchSemanticsNodes().single().config.contains(SemanticsProperties.Heading))
        assertEquals(1, compose.onAllNodes(hasText("Une ligne")).fetchSemanticsNodes().size)
        compose.onNode(hasText(app.getString(R.string.update_download))).performClick()
        waitFor(app.getString(R.string.update_ready_title, "1.1.0"))
        assertEquals(1, compose.onAllNodes(hasContentDescription(label + ", " + app.getString(R.string.update_ready_value, "1.1.0"))).fetchSemanticsNodes().size)

        // Installation pas encore autorisée : l'explication d'abord, puis le bon réglage d'Android.
        shadowOf(app.packageManager).setCanRequestPackageInstalls(false)
        compose.onNode(hasText(app.getString(R.string.update_install))).performClick()
        waitFor(app.getString(R.string.update_allow_title))
        compose.onNode(hasText(app.getString(R.string.update_allow_open))).performClick()
        compose.waitForIdle()
        val activity = shadowOf(compose.activity)
        val settings = activity.nextStartedActivityForResult
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, settings.intent.action)

        // Retour, autorisation donnée : l'installeur s'ouvre sans rien redemander.
        shadowOf(app.packageManager).setCanRequestPackageInstalls(true)
        activity.receiveResult(settings.intent, 0, null)
        var installer: Intent? = null
        // La file contient encore l'ouverture du réglage.
        compose.waitLooping {
            if (installer == null) installer = generateSequence { activity.nextStartedActivity }.firstOrNull { it.action == Intent.ACTION_VIEW }
            installer != null
        }
        val opened = installer!!
        assertEquals(opened.toString(), "application/vnd.android.package-archive", opened.type)
        assertTrue(opened.toString(), opened.data.toString().endsWith("fileprovider/update/XFiles.apk"))
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, opened.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
    }

    @Test fun nothingNewIsSaid() {
        version = "1.1.0"
        show()
        val label = app.getString(R.string.update_check)
        compose.onNode(hasContentDescription(label)).performClick()
        compose.waitLooping { compose.onAllNodes(hasContentDescription(label + ", " + app.getString(R.string.update_none))).fetchSemanticsNodes().isNotEmpty() }
        assertEquals("aucune fenêtre", 0, compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.IsDialog)).fetchSemanticsNodes().size)
    }

    /** Vérification automatique : jamais sans l'option, une fois par jour, et sans fenêtre qui prenne le focus. */
    @Test fun dailyCheckIsQuietAndRare() = runBlocking {
        val prefs = app.container.preferences
        val vm = show()
        fun settle() = repeat(40) { compose.mainClock.advanceTimeByFrame(); org.robolectric.shadows.ShadowLooper.idleMainLooper(); Thread.sleep(10) }
        settle()
        assertEquals("option désactivée", 0, questions.get())
        prefs.setAutoUpdateCheck(true)
        prefs.setLastUpdateCheck(System.currentTimeMillis() - 3_600_000)
        vm.checkDaily()
        settle()
        assertEquals("déjà fait aujourd'hui", 0, questions.get())
        prefs.setLastUpdateCheck(System.currentTimeMillis() - 25 * 3_600_000)
        vm.checkDaily()
        compose.waitLooping { app.container.updateState.value.release != null }
        settle()
        assertEquals(1, questions.get())
        assertEquals("aucune fenêtre", 0, compose.onAllNodes(hasText(app.getString(R.string.update_available_title, "1.1.0"))).fetchSemanticsNodes().size)
        vm.checkDaily()
        settle()
        assertEquals(1, questions.get())
        prefs.setAutoUpdateCheck(false)
    }
}
