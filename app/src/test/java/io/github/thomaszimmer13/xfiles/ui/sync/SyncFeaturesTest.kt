package io.github.thomaszimmer13.xfiles.ui.sync

import android.app.NotificationManager
import android.app.job.JobInfo
import android.app.job.JobScheduler
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.XFilesApplication
import io.github.thomaszimmer13.xfiles.data.remote.MemoryRemote
import io.github.thomaszimmer13.xfiles.data.remote.Protocol
import io.github.thomaszimmer13.xfiles.data.remote.RemoteException
import io.github.thomaszimmer13.xfiles.data.remote.RemoteServer
import io.github.thomaszimmer13.xfiles.data.sync.SyncDirection
import io.github.thomaszimmer13.xfiles.data.sync.SyncEvery
import io.github.thomaszimmer13.xfiles.data.sync.SyncJobService
import io.github.thomaszimmer13.xfiles.data.sync.SyncManager
import io.github.thomaszimmer13.xfiles.data.sync.SyncTask
import io.github.thomaszimmer13.xfiles.ui.browser.BrowserStack
import io.github.thomaszimmer13.xfiles.ui.browser.Routes
import io.github.thomaszimmer13.xfiles.ui.waitLooping
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch

/** Sauvegarde et synchronisation : écrans, horaires, passages silencieux. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h1200dp")
class SyncFeaturesTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val app: XFilesApplication get() = ApplicationProvider.getApplicationContext()
    private val sync get() = app.container.sync
    private val jobs get() = app.getSystemService(JobScheduler::class.java)
    private val nas = MemoryRemote().dir("/Copies").dir("/Copies/Photos")
    private val said = ArrayList<String>()

    @Before fun prepare() {
        runBlocking { app.container.servers.save(RemoteServer("nas", Protocol.SMB, "NAS", "nas")) }
        app.container.remote.connector = { nas.client() }
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun task(every: SyncEvery = SyncEvery.MANUAL, direction: SyncDirection = SyncDirection.BACKUP, deletes: Boolean = false) =
        SyncTask(sync.store.nextId(), "Photos", tmp.root.path, "nas", "/Copies/Photos", direction, deletes, every)

    private fun idle() = compose.waitLooping { !app.container.transfers.isBusy }
    private fun has(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() || compose.onAllNodes(hasContentDescription(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(text: String) = compose.waitLooping { has(text) }
    private fun press(text: String) = compose.onNode(hasText(text)).performSemanticsAction(SemanticsActions.OnClick)
    private fun pressRow(start: String) = compose.onNode(hasContentDescription(start, substring = true)).performSemanticsAction(SemanticsActions.OnClick)
    private fun row(name: String) = compose.onNode(hasContentDescription(name, substring = true)).fetchSemanticsNode().config
    private fun action(name: String, label: String) = row(name)[SemanticsActions.CustomActions].single { it.label == label }.action()
    private fun focused() = compose.onAllNodes(androidx.compose.ui.test.isFocused()).fetchSemanticsNodes().map { it.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString() }

    /** De « Nouvelle tâche » au premier passage, comme avec TalkBack. */
    @Test fun createsATaskAndRunsIt() {
        File(tmp.root, "a.jpg").writeText("a")
        lateinit var vm: SyncEditViewModel
        compose.setContent {
            vm = androidx.lifecycle.viewmodel.compose.viewModel(key = "sync-edit:null")
            BrowserStack(resetSignal = 0, rootLabel = "Explorer", openRequest = Routes.SYNC, onOpenRequestHandled = {}, root = { _, _, _ -> })
        }
        waitFor("Aucune tâche")
        press("Nouvelle tâche")
        waitFor("Dossier du serveur ou du compte, à choisir")
        press("Enregistrer")
        waitFor("Choisissez le dossier du téléphone.")
        compose.waitLooping { focused().any { it == "Dossier du téléphone, à choisir" } }

        pressRow("Dossier du serveur")
        waitFor("Serveurs et comptes, 1 dossier")
        pressRow("NAS")
        waitFor("NAS, 1 dossier")
        pressRow("Copies")
        waitFor("Copies, 1 dossier")
        compose.onNode(hasContentDescription("Retour")).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitLooping { focused().any { it == "Copies" } }
        pressRow("Copies")
        waitFor("Copies, 1 dossier")
        // Sans passer par le dialogue : sous Robolectric, un champ qui a le focus dans un dialogue n'est jamais « au repos ».
        vm.picker(SyncField.REMOTE).create("Nouveau dossier") { throw AssertionError(it) }
        waitFor("Nouveau dossier, 0 dossier")
        press("Choisir ce dossier")
        compose.waitLooping { focused().any { it == "Dossier du serveur ou du compte, NAS, Copies, Nouveau dossier" } }
        assertTrue("/Copies/Nouveau dossier" in nas.nodes)
        assertFalse("rien n'est enregistré avant", sync.store.tasks.value.isNotEmpty())
        vm.pick(SyncField.LOCAL)
        vm.picked(FolderPlace(tmp.root.path, "Photos"))
        waitFor("Dossier du téléphone, ")
        press("Synchroniser dans les deux sens")
        press("Enregistrer")
        // De retour dans la liste, sur la tâche créée.
        waitFor("Tâche Photos enregistrée.")
        compose.waitLooping { focused().any { it?.startsWith("Photos, synchronisation avec NAS, seulement à la demande, jamais lancée") == true } }
        action("Photos, ", "Lancer maintenant")
        compose.waitLooping { nas.text("/Copies/Nouveau dossier/a.jpg") == "a" }
    }

    @Test fun listTellsEverythingAndActs() {
        File(tmp.root, "a.jpg").writeText("a")
        sync.save(task(SyncEvery.DAY)); sync.justSaved = null
        val vm = SyncViewModel(app)
        compose.setContent { SyncScreen(cameFrom = null, onOpen = {}, onBack = {}, viewModel = vm) }
        waitFor("Photos, sauvegarde vers NAS, tous les jours, jamais lancée")
        assertEquals(listOf("Lancer maintenant", "Suspendre", "Supprimer"), row("Photos, ")[SemanticsActions.CustomActions].map { it.label })
        action("Photos, ", "Lancer maintenant")
        idle()
        waitFor("dernier passage aujourd'hui à")
        waitFor("1 fichier envoyé")
        assertEquals("a", nas.text("/Copies/Photos/a.jpg"))
        action("Photos, ", "Suspendre")
        waitFor("suspendue, dernier passage")
        assertTrue(jobs.allPendingJobs.isEmpty())
        action("Photos, ", "Supprimer")
        waitFor("Aucun fichier n'est supprimé")
        press("Supprimer")
        waitFor("Aucune tâche")
        assertEquals("a", nas.text("/Copies/Photos/a.jpg"))
    }

    @Test fun manyDeletionsAskFirst() {
        val t = task(deletes = true)
        sync.save(t)
        File(tmp.root, "a.jpg").writeText("a")
        sync.run(1, manual = true); idle()
        File(tmp.root, "a.jpg").delete()
        val vm = SyncViewModel(app)
        compose.setContent { SyncScreen(cameFrom = Routes.syncEdit(1), onOpen = {}, onBack = {}, viewModel = vm) }
        compose.waitLooping { focused().any { it?.startsWith("Photos, ") == true } }
        sync.run(1, manual = true); idle()
        waitFor("1 suppression attend votre accord")
        assertEquals(listOf("/Copies/Photos/a.jpg"), nas.files())
        action("Photos, ", "Confirmer les suppressions")
        waitFor("Supprimer 1 fichier ?")
        press("Supprimer")
        compose.waitLooping { nas.files().isEmpty() }
        idle()
        waitFor("1 fichier supprimé")
        assertFalse("Confirmer les suppressions" in row("Photos, ")[SemanticsActions.CustomActions].map { it.label })
    }

    @Test fun schedulesFollowTheTask() {
        val t = task(SyncEvery.SIX_HOURS)
        sync.save(t)
        val job = jobs.allPendingJobs.single()
        assertEquals(SyncManager.JOB_BASE + 1, job.id)
        assertEquals(6 * 3_600_000L, job.intervalMillis)
        assertEquals(JobInfo.NETWORK_TYPE_UNMETERED, job.networkType)
        assertTrue(job.isPersisted)
        sync.save(t.copy(every = SyncEvery.WEEK, wifiOnly = false, chargingOnly = true))
        jobs.allPendingJobs.single().let { assertEquals(168 * 3_600_000L, it.intervalMillis); assertEquals(JobInfo.NETWORK_TYPE_ANY, it.networkType); assertTrue(it.isRequireCharging) }
        // Perdu par Android : replanifié au démarrage suivant.
        jobs.cancelAll()
        sync.checkSchedules()
        assertEquals(1, jobs.allPendingJobs.size)
        // Serveur supprimé : ses tâches aussi.
        sync.forgetServer("nas")
        assertTrue(jobs.allPendingJobs.isEmpty() && sync.store.tasks.value.isEmpty())
    }

    /** Lancée par Android : rien n'est dit, sauf une panne, une seule fois ; injoignable, au troisième essai seulement. */
    @Test fun automaticRunsStayQuiet() {
        File(tmp.root, "a.jpg").writeText("a")
        sync.save(task(SyncEvery.DAY))
        val listening = CoroutineScope(Dispatchers.Unconfined).launch { app.container.transfers.messages.collect { said += it } }
        val notes = shadowOf(app.getSystemService(NotificationManager::class.java))
        fun pass() { assertTrue(sync.run(1, manual = false)); idle() }
        pass()
        assertEquals("a", nas.text("/Copies/Photos/a.jpg"))
        nas.before = { throw RemoteException(RemoteException.Reason.UNREACHABLE, "loin") }
        pass(); pass()
        assertEquals(0, notes.allNotifications.size)
        pass()
        assertEquals(1, notes.allNotifications.size)
        app.getSystemService(NotificationManager::class.java).cancelAll()
        nas.before = {}
        pass()
        assertTrue(sync.store.get(1)!!.last!!.ok)
        nas.before = { throw RemoteException(RemoteException.Reason.AUTH, "mot de passe") }
        pass()
        assertEquals(1, notes.allNotifications.size)
        app.getSystemService(NotificationManager::class.java).cancelAll()
        pass()
        assertEquals("pas deux fois la même", 0, notes.allNotifications.size)
        listening.cancel()
        assertEquals(emptyList<String>(), said)
    }

    /** Android arrête la tâche en route : rien n'est annoncé, et le passage suivant finit le travail. */
    @Test fun androidCanStopAJob() {
        File(tmp.root, "a.jpg").writeText("a"); File(tmp.root, "b.jpg").writeText("b")
        sync.save(task(SyncEvery.DAY))
        val listening = CoroutineScope(Dispatchers.Unconfined).launch { app.container.transfers.messages.collect { said += it } }
        val stuck = CountDownLatch(1)
        nas.before = { if (it.startsWith("upload")) { stuck.countDown(); Thread.sleep(60_000) } }
        val service = Robolectric.buildService(SyncJobService::class.java).create().get()
        val params = org.robolectric.util.ReflectionHelpers.newInstance(android.app.job.JobParameters::class.java)
        org.robolectric.util.ReflectionHelpers.setField(params, "jobId", SyncManager.JOB_BASE + 1)
        assertTrue(service.onStartJob(params))
        compose.waitLooping { stuck.count == 0L }
        assertTrue("à reprendre", service.onStopJob(params))
        idle()
        assertFalse(sync.isActive(1))
        assertNull(sync.store.get(1)!!.last)
        nas.before = {}
        assertTrue(sync.run(1, manual = false)); idle()
        assertEquals(listOf("/Copies/Photos/a.jpg", "/Copies/Photos/b.jpg"), nas.files().filter { ".xfiles" !in it })
        listening.cancel()
        assertEquals(emptyList<String>(), said)
    }

    @Test fun phoneFoldersGoBackUpToTheirStorage() = runBlocking<Unit> {
        val root = tmp.newFolder("carte"); File(root, "DCIM/Camera").mkdirs(); File(root, ".cache").mkdirs(); File(root, "f.txt").writeText("")
        val tree = PhoneFolders { listOf("Carte SD" to root.path) }
        val volume = tree.children(null).single()
        assertEquals("Carte SD", volume.name)
        val dcim = tree.children(volume).single()
        assertEquals("DCIM", dcim.name)
        assertEquals(volume, tree.parent(dcim))
        assertNull(tree.parent(volume))
        assertEquals(File(root, "DCIM/Neuf").path, tree.create(dcim, "Neuf").key)
    }
}
