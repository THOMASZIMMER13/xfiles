package io.github.thomaszimmer13.xfiles.ui.apps

import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.XFilesApplication
import io.github.thomaszimmer13.xfiles.data.apps.AppScope
import io.github.thomaszimmer13.xfiles.data.apps.AppSort
import io.github.thomaszimmer13.xfiles.data.apps.InstalledApp
import io.github.thomaszimmer13.xfiles.data.apps.InstalledApps
import io.github.thomaszimmer13.xfiles.data.transfer.LocalTransfer
import io.github.thomaszimmer13.xfiles.ui.waitLooping
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipFile

/** Gestion des applications : liste lue, actions, copie de l'APK, désinstallation. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppsScreenTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val app: XFilesApplication get() = ApplicationProvider.getApplicationContext()
    private val packages get() = shadowOf(app.packageManager)

    private fun install(name: String, label: String, system: Boolean = false, launchable: Boolean = true, parts: Int = 1) {
        val apks = (0 until parts).map { File(tmp.root, "$name-$it.apk").apply { writeText("contenu $name $it") } }
        packages.installPackage(
            PackageInfo().apply {
                packageName = name
                versionName = "1.2"
                longVersionCode = 12
                applicationInfo = ApplicationInfo().apply {
                    packageName = name
                    nonLocalizedLabel = label
                    this.name = label
                    flags = ApplicationInfo.FLAG_INSTALLED or if (system) ApplicationInfo.FLAG_SYSTEM else 0
                    enabled = true
                    sourceDir = apks.first().path
                    if (parts > 1) splitSourceDirs = apks.drop(1).map { it.path }.toTypedArray()
                }
            },
        )
        if (launchable) {
            val main = ComponentName(name, "$name.Main")
            packages.addOrUpdateActivity(ActivityInfo().apply { packageName = name; this.name = main.className })
            packages.addIntentFilterForActivity(main, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
        }
    }

    @Before fun apps() {
        install("org.b", "Bêta")
        install("org.a", "alpha", parts = 3)
        install("org.sys", "Clavier", system = true, launchable = false)
    }

    private fun row(text: String) = compose.onNode(hasContentDescription(text, substring = true))
    private fun shown(text: String) = compose.onAllNodes(hasContentDescription(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    private fun actions(text: String) = row(text).fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty()

    @Test fun rowsActionsAndUninstall() {
        val vm = AppsViewModel(app)
        compose.setContent { AppsScreen(onBack = {}, viewModel = vm) }
        vm.refresh()
        compose.waitLooping { shown("Bêta, version 1.2") }
        assertFalse("XFiles se désinstallerait lui-même", actions("XFiles, version").any { it.label == app.getString(R.string.app_uninstall) })
        assertFalse("application du système montrée d'emblée", shown("Clavier"))
        assertEquals(
            listOf(R.string.app_save, R.string.app_share, R.string.action_details, R.string.app_settings, R.string.app_uninstall).map(app::getString),
            actions("Bêta").map { it.label },
        )
        actions("Bêta").last().action()
        val asked = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_DELETE, asked.action)
        assertEquals("package:org.b", asked.dataString)

        // Désinstallée par Android : au retour, elle disparaît et le focus va à sa voisine.
        packages.deletePackage("org.b")
        vm.refresh()
        compose.waitLooping { !shown("Bêta, version") }
        assertTrue(vm.announcer.message.value!!.startsWith("Bêta est désinstallée"))
        // Voisine suivante dans l'ordre affiché (alpha, Bêta, XFiles).
        compose.waitLooping { compose.onAllNodes(hasContentDescription("XFiles, version", substring = true)).fetchSemanticsNodes().single().config.getOrNull(SemanticsProperties.Focused) == true }

        vm.setDisplay(AppScope.SYSTEM, AppSort.NAME)
        compose.waitLooping { shown("Clavier") }
        assertTrue(row("Clavier").fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single().contains("application du système"))
        assertFalse(actions("Clavier").any { it.label == app.getString(R.string.app_uninstall) })
        // Pas d'écran à ouvrir : l'appui double montre les détails.
        row("Clavier").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitLooping { shown("Nom de paquet : org.sys") }
    }

    private fun one(name: String) = app.container.installedApps.list().single { it.packageName == name }

    @Test fun exportsOneApkOrABundle() {
        val apps = InstalledApps(app, LocalTransfer())
        val dir = tmp.newFolder("sortie")
        val single = apps.export(one("org.b"), dir) { _, _ -> }
        assertEquals("Bêta 1.2.apk".length, single.name.length)
        assertTrue(single.name.endsWith(" 1.2.apk"))
        assertEquals("contenu org.b 0", single.readText())
        val bundle = apps.export(one("org.a"), dir) { _, _ -> }
        assertEquals("alpha 1.2.apks", bundle.name)
        ZipFile(bundle).use { zip ->
            assertEquals(listOf("org.a-0.apk", "org.a-1.apk", "org.a-2.apk"), zip.entries().toList().map { it.name })
            assertEquals("contenu org.a 2", zip.getInputStream(zip.getEntry("org.a-2.apk")).readBytes().decodeToString())
        }
        // Deuxième copie : à côté, pas à la place.
        assertEquals("alpha 1.2 2.apks", apps.export(one("org.a"), dir) { _, _ -> }.name)
    }

    @Test fun aStoppedExportLeavesNothing() {
        val apps = InstalledApps(app, LocalTransfer())
        val dir = tmp.newFolder("sortie")
        try {
            apps.export(one("org.a"), dir) { _, _ -> throw java.io.InterruptedIOException() }
            fail()
        } catch (_: java.io.InterruptedIOException) {
        }
        assertArrayEquals(emptyArray(), dir.list())
    }

    private fun fake(label: String, version: String = "1", system: Boolean = false, bytes: Long = 1, updated: Long = 1, parts: Int = 1) =
        InstalledApp("p.$label", label, version, 1, system, false, true, true, List(parts) { "x" }, bytes, 1, updated, 35)

    @Test fun arrangeAndNames() {
        val list = listOf(fake("Zoé", bytes = 5), fake("élan", bytes = 9, updated = 7), fake("Eau", bytes = 1, updated = 9), fake("Sys", system = true))
        fun order(scope: AppScope, sort: AppSort, q: String = "") = InstalledApps.arrange(list, scope, sort, q).map { it.label }
        assertEquals(listOf("Eau", "élan", "Zoé"), order(AppScope.MINE, AppSort.NAME))
        assertEquals(listOf("élan", "Zoé", "Eau"), order(AppScope.MINE, AppSort.SIZE))
        assertEquals(listOf("Eau", "élan", "Zoé"), order(AppScope.MINE, AppSort.RECENT))
        assertEquals(listOf("élan"), order(AppScope.ALL, AppSort.NAME, "ELA"))
        assertEquals(listOf("Sys"), order(AppScope.ALL, AppSort.NAME, "p.sys"))
        assertEquals("a_b_c 1_2.apk", InstalledApps.fileName(fake("a/b:c", "1/2")))
        assertEquals("Jeu 2.apks", InstalledApps.fileName(fake("Jeu", "2", parts = 2)))
    }

    /** Un faux .apks ne crée aucune demande d'installation. */
    @Test fun aBadBundleIsRefusedClearly() {
        val bad = File(tmp.root, "faux.apks").apply { writeText("pas un zip") }
        app.container.installBundle(bad.path, bad.name)
        compose.waitLooping { app.container.transfers.summary != null && !app.container.transfers.isBusy }
        assertTrue(app.container.transfers.summary!!.contains("n'est pas une application complète"))
        assertNull(app.packageManager.packageInstaller.mySessions.firstOrNull())
    }
}
