package io.github.thomaszimmer13.xfiles.data.transfer

import androidx.test.core.app.ApplicationProvider
import io.github.thomaszimmer13.xfiles.XFilesApplication
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** File d'attente des opérations : ordre, annulation d'une seule, retrait, double demande, coffre qui se ferme. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TransferQueueTest {
    @get:Rule val tmp = TemporaryFolder()

    private val app: XFilesApplication get() = ApplicationProvider.getApplicationContext()
    private val manager get() = app.container.transfers
    private val scope = CoroutineScope(Dispatchers.Default)
    private val order = CopyOnWriteArrayList<String>()
    private val outcomes = CopyOnWriteArrayList<TransferOutcome>()

    @After fun tearDown() = scope.cancel()

    private fun listen() {
        val ready = CompletableDeferred<Unit>()
        scope.launch {
            ready.complete(Unit)
            manager.outcomes.collect { outcomes += it }
        }
        runBlocking { ready.await() }
        Thread.sleep(50)
    }

    private fun remote(name: String, gate: CompletableDeferred<Unit>? = null, owners: Set<String> = emptySet()) =
        manager.launchRemote(name, { "échec $name" }, owners = owners) {
            order += "début $name"
            gate?.await()
            order += "fin $name"
            "$name fait"
        }

    private fun idle() = runBlocking { withTimeout(20_000) { manager.awaitIdle() } }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val limit = System.currentTimeMillis() + 10_000
        while (!condition()) {
            if (System.currentTimeMillis() > limit) throw AssertionError(what)
            Thread.sleep(5)
        }
    }

    @Test fun runsOneAfterTheOtherInOrder() {
        listen()
        val gate = CompletableDeferred<Unit>()
        assertTrue(remote("A", gate))
        assertTrue(remote("B"))
        assertTrue(remote("C"))
        waitFor("A commence") { "début A" in order }
        assertEquals(listOf("B", "C"), manager.queue.value.map { it.progress.subject })
        assertEquals("A", manager.progress.value!!.subject)
        gate.complete(Unit)
        idle()
        assertEquals(listOf("début A", "fin A", "début B", "fin B", "début C", "fin C"), order.toList())
        assertEquals("A fait\nB fait\nC fait", manager.summary)
        assertTrue(manager.queue.value.isEmpty())
        assertFalse(manager.isBusy)
        waitFor("bilans") { outcomes.size == 3 }
    }

    /** L'indicateur de progression ne passe pas par « rien » entre deux opérations : le service resterait sinon arrêté. */
    @Test fun progressNeverDropsBetweenTwoOperations() {
        val seen = CopyOnWriteArrayList<String?>()
        val gate = CompletableDeferred<Unit>()
        remote("A", gate)
        scope.launch(Dispatchers.Unconfined) { manager.progress.collect { seen += it?.subject } }
        remote("B")
        gate.complete(Unit)
        idle()
        waitFor("fin vue") { seen.lastOrNull() == null && seen.isNotEmpty() }
        assertEquals(listOf("A", "B", null), seen.distinct().toList())
        assertEquals(1, seen.count { it == null })
    }

    @Test fun cancellingTheCurrentOneLeavesTheOthers() {
        val gate = CompletableDeferred<Unit>()
        remote("A", gate)
        remote("B")
        waitFor("A commence") { "début A" in order }
        val id = manager.progress.value!!.id
        manager.cancel(id)
        idle()
        assertEquals(listOf("début A", "début B", "fin B"), order.toList())
        // Numéro déjà passé : une nouvelle opération n'est pas touchée.
        val second = CompletableDeferred<Unit>()
        remote("C", second)
        manager.cancel(id)
        second.complete(Unit)
        idle()
        assertTrue("fin C" in order)
    }

    @Test fun removeMoveFirstAndCancelAll() {
        val gate = CompletableDeferred<Unit>()
        remote("A", gate)
        listOf("B", "C", "D").forEach { remote(it) }
        fun id(name: String) = manager.queue.value.first { it.progress.subject == name }.id
        assertTrue(manager.remove(id("B")))
        assertTrue(manager.moveFirst(id("D")))
        assertEquals(listOf("D", "C"), manager.queue.value.map { it.progress.subject })
        assertFalse(manager.remove(9999))
        manager.cancelAll()
        idle()
        assertFalse("D ou C lancé", order.any { it.endsWith("C") || it.endsWith("D") || it.endsWith("B") })
        // La file repart normalement ensuite.
        remote("E")
        idle()
        assertTrue("fin E" in order)
    }

    @Test fun theSameRequestTwiceIsDoneOnce() {
        val gate = CompletableDeferred<Unit>()
        assertTrue(remote("A", gate))
        assertFalse(remote("A"))
        assertTrue(remote("B"))
        assertFalse(remote("B"))
        gate.complete(Unit)
        idle()
        assertEquals(1, order.count { it == "début B" })
        assertTrue(remote("A"))
        idle()
    }

    @Test fun aClosedVaultLosesItsOperationsOnly() {
        val gate = CompletableDeferred<Unit>()
        remote("A", gate, owners = setOf("coffre", "nas"))
        remote("B", owners = setOf("coffre"))
        remote("C", owners = setOf("nas"))
        manager.cancelOwned("coffre")
        idle()
        assertFalse("fin A" in order)
        assertFalse("début B" in order)
        assertTrue("fin C" in order)
    }

    /** Une opération qui s'interrompt d'elle-même ne bloque pas les suivantes. */
    @Test fun anInternalCancellationDoesNotBlockTheQueue() {
        manager.launchRemote("A", { "x" }) { throw kotlinx.coroutines.CancellationException("interne") }
        remote("B")
        idle()
        assertTrue("fin B" in order)
    }

    /** Copies locales à la suite ; le focus ne va que sur le résultat de la dernière. */
    @Test fun localCopiesQueueAndOnlyTheLastTakesTheFocus() {
        listen()
        val from = tmp.newFolder("a")
        val to = tmp.newFolder("b")
        val files = (1..3).map { File(from, "f$it.txt").apply { writeText("contenu $it") } }
        val gate = CompletableDeferred<Unit>()
        remote("A", gate)
        files.forEach { f -> assertTrue(manager.paste(ClipContent(listOf(ClipItem(f.path, f.name, false)), TransferMode.COPY), to.path, "b")) }
        gate.complete(Unit)
        idle()
        assertEquals(listOf("contenu 1", "contenu 2", "contenu 3"), files.map { File(to, it.name).readText() })
        waitFor("bilans") { outcomes.size == 4 }
        assertNull(outcomes[1].focusPath)
        assertNull(outcomes[2].focusPath)
        assertEquals(File(to, "f3.txt").path, outcomes[3].focusPath)
    }
}
