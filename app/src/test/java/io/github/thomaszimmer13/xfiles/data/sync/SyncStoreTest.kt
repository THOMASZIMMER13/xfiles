package io.github.thomaszimmer13.xfiles.data.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class SyncStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun keepsTasksAndForgetsFilesOfAnotherFolder() {
        val store = SyncStore(tmp.root)
        val task = SyncTask(store.nextId(), "Photos", "/a", "nas", "/b", SyncDirection.BOTH, true, SyncEvery.DAY, false, true)
        store.save(task)
        store.setResult(1, SyncResult(5, false, "Échec", 2, 7))
        assertEquals(task.copy(last = SyncResult(5, false, "Échec", 2, 7)), SyncStore(tmp.root).get(1))

        val name = "dossier\tétrange\n\\n/a.txt"
        val known = SyncKnown(SyncSide(1, 2), SyncSide(3, 4))
        store.manifest(1).run { this.known[name] = known; save() }
        SyncStore(tmp.root).manifest(1).run { assertEquals(mapOf(name to known), this.known) }
        store.save(store.get(1)!!.copy(name = "Autre nom"))
        assertEquals(1, store.manifest(1).known.size)
        store.save(store.get(1)!!.copy(remoteDir = "/c"))
        assertTrue(store.manifest(1).known.isEmpty())
        store.delete(1)
        assertTrue(SyncStore(tmp.root).tasks.value.isEmpty())
    }

    @Test fun aDamagedFileIsPutAside() {
        java.io.File(tmp.root, "taches.json").writeText("{pas du json")
        assertTrue(SyncStore(tmp.root).tasks.value.isEmpty())
        assertTrue(java.io.File(tmp.root, "taches.json.illisible").exists())
    }
}
