package io.github.thomaszimmer13.xfiles.ui.web

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.XFilesApplication
import io.github.thomaszimmer13.xfiles.data.web.WebShare
import io.github.thomaszimmer13.xfiles.ui.waitLooping
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.URL

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h900dp")
class WebShareScreenTest {
    @get:Rule val compose = createComposeRule()

    private val app: XFilesApplication get() = ApplicationProvider.getApplicationContext()

    private fun use(address: InetAddress?) {
        val c = app.container
        c.webShare = WebShare(app, c.volumeRepository, c.preferences, c.transfer, c.trash) { address }
    }

    @After fun stop() = app.container.webShare.stop()

    private fun press(id: Int) = compose.onNode(hasText(app.getString(id))).performSemanticsAction(SemanticsActions.OnClick)
    private fun texts(t: String) = compose.onAllNodes(hasText(t, substring = true)).fetchSemanticsNodes().isNotEmpty()
    private fun described(t: String) = compose.onAllNodes(hasContentDescription(t, substring = true)).fetchSemanticsNodes().isNotEmpty()

    /** L'adresse et le code sont annoncés, relisibles chiffre par chiffre, et l'accès se ferme vraiment. */
    @Test fun opensTellsAndCloses() {
        use(InetAddress.getByName("127.0.0.1"))
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val vm = WebShareViewModel(app)
        compose.setContent { WebShareScreen(onBack = {}, viewModel = vm) }
        assertTrue(texts("Touchez Démarrer"))
        press(R.string.web_start)
        compose.waitLooping { vm.share.state.value.running && vm.announcer.message.value != null }
        val state = vm.share.state.value
        val digits = state.code.toList().joinToString(" ")
        assertTrue(vm.announcer.message.value!!, "127 point 0 point 0 point 1, deux-points, " in vm.announcer.message.value!! && digits in vm.announcer.message.value!!)
        compose.waitLooping { described("Code : $digits") && described("Adresse : 127 point 0") }
        assertEquals(401, (URL(state.address).openConnection() as java.net.HttpURLConnection).responseCode)
        press(R.string.web_stop)
        compose.waitLooping { !vm.share.state.value.running && texts("Accès fermé.") }
        compose.waitLooping { runCatching { URL(state.address).openStream().close() }.exceptionOrNull() is java.net.ConnectException }
    }

    @Test fun withoutWifiSaysWhatToDo() {
        use(null)
        val vm = WebShareViewModel(app)
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        compose.setContent { WebShareScreen(onBack = {}, viewModel = vm) }
        press(R.string.web_start)
        compose.waitLooping { vm.announcer.message.value?.startsWith("Pas de Wi-Fi") == true }
        assertEquals(false, vm.share.state.value.running)
    }
}
