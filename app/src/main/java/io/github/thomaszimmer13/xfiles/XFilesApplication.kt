package io.github.thomaszimmer13.xfiles

import android.app.Activity
import android.app.Application
import android.os.Bundle
import io.github.thomaszimmer13.xfiles.data.feedback.Feedback
import io.github.thomaszimmer13.xfiles.data.incoming.IncomingRequests
import io.github.thomaszimmer13.xfiles.data.prefs.PreferencesRepository
import io.github.thomaszimmer13.xfiles.data.source.FileSource
import io.github.thomaszimmer13.xfiles.data.source.LocalFileSource
import io.github.thomaszimmer13.xfiles.data.transfer.FileClipboard
import io.github.thomaszimmer13.xfiles.data.transfer.LocalTransfer
import io.github.thomaszimmer13.xfiles.data.transfer.TransferManager
import io.github.thomaszimmer13.xfiles.data.trash.LocalTrash
import io.github.thomaszimmer13.xfiles.data.volumes.VolumeRepository
import kotlinx.coroutines.launch

class XFilesApplication : Application() {
    lateinit var container: AppContainer
        private set

    /** Vrai quand une activité de l'app est visible (pour décider d'une notification de bilan). */
    @Volatile var isInForeground = false
        private set
    private var startedActivities = 0

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // Copies déchiffrées des coffres laissées par un arrêt de l'application.
        // Remplacements interrompus par un arrêt brutal (H-03).
        val startedAt = System.currentTimeMillis()
        Thread {
            runCatching { container.vaults.purgeCache() }
            // Photos d'un scan interrompu.
            runCatching { io.github.thomaszimmer13.xfiles.ui.scanner.ScannerViewModel.purgeOrphans(cacheDir, startedAt) }
            runCatching { container.transfer.recover() }
            // Renommages interrompus : les fichiers reprennent leur nom.
            runCatching { container.renameJournal.recover() }
        }.start()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                if (startedActivities++ == 0) {
                    container.cancelIdleLock()
                    container.appLock.onForeground()
                }
                isInForeground = true
            }

            override fun onActivityStopped(activity: Activity) {
                startedActivities--
                isInForeground = startedActivities > 0
                // Rotation : pas une sortie de l'application.
                if (startedActivities == 0 && !activity.isChangingConfigurations) {
                    container.appLock.onBackground()
                    container.scheduleIdleLock()
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }
}

/** Injection de dépendances manuelle : un seul endroit où les objets partagés sont créés. */
class AppContainer(application: Application) {
    val volumeRepository = VolumeRepository(application)
    val preferences = PreferencesRepository(application)

    /** Pour l'instant une seule source ; un routeur choisira plus tard selon le chemin (Shizuku…). */
    val renameJournal = io.github.thomaszimmer13.xfiles.data.rename.RenameJournal(java.io.File(application.filesDir, "renommages.txt"))
    val fileSource: FileSource = LocalFileSource(renameJournal)

    /** Corbeille du stockage local, une par volume. */
    val trash = LocalTrash({ volumeRepository.volumeRoots().map { it.second } })

    /** Copier / Déplacer → Coller ici, partagé entre tous les dossiers et onglets. */
    val clipboard = FileClipboard()
    val transfer = LocalTransfer(java.io.File(application.filesDir, "remplacements.txt"))

    /** Opérations longues (coller, extraire, compresser), qui survivent aux changements d'écran. */
    val feedback = Feedback(preferences)

    /** Nettoyage et analyse du stockage ; le résultat reste disponible tant que l'app vit. */
    val analyzer = io.github.thomaszimmer13.xfiles.data.analysis.StorageAnalyzer { volumeRepository.volumeRoots().map { it.second } }
    val transfers = TransferManager(application, preferences, clipboard, transfer, feedback)

    /** Lecteur audio et vidéo intégré. */
    val player = io.github.thomaszimmer13.xfiles.player.PlayerHub(application, preferences, feedback)

    /** Reconnaissance de texte (images, PDF scannés, scanner). */
    val ocr = io.github.thomaszimmer13.xfiles.data.ocr.OcrService(application, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default))

    /** Serveurs réseau (SMB, SFTP, FTP, WebDAV) et leurs connexions. */
    val servers = io.github.thomaszimmer13.xfiles.data.remote.ServerStore(application)
    private val remoteScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    /** Comptes en ligne (Google Drive, OneDrive, Dropbox…) par rclone intégré. */
    val rclone = io.github.thomaszimmer13.xfiles.data.remote.Rclone(application)
    /** Dossiers Android/data et obb par Shizuku. */
    val shizuku = io.github.thomaszimmer13.xfiles.data.shizuku.ShizukuAccess(application)
    val vaultKeys = io.github.thomaszimmer13.xfiles.data.vault.VaultKeys()
    val remote = io.github.thomaszimmer13.xfiles.data.remote.RemoteSessions(remoteScope, rclone, vaultKeys::get, shizuku::files)

    /** Coffres chiffrés (rclone crypt). */
    val vaults = io.github.thomaszimmer13.xfiles.data.vault.Vaults(application, rclone, servers, remote, vaultKeys,
        onLocked = { remoteScope.launch { preferences.forgetEphemeral() } },
        onClosing = player::forgetPrivate,
    )

    /** Verrouillage de l'app ; après une longue absence, les coffres se referment. */
    val appLock = io.github.thomaszimmer13.xfiles.data.security.AppLock(application) { lockVaultsWhenIdle() }

    private var idleLock: kotlinx.coroutines.Job? = null

    /**
     * Coffres refermés hors du fil principal, une fois finie l'opération en cours : fermer pendant un envoi vers
     * un coffre l'interromprait. L'app, elle, est déjà verrouillée si ce réglage est actif.
     */
    private fun lockVaultsWhenIdle() {
        if (vaultKeys.open.value.isEmpty()) return
        remoteScope.launch {
            transfers.awaitIdle()
            vaults.lockAll()
        }
    }

    /**
     * Sortie de l'app : les coffres se referment vraiment au bout de cinq minutes, sans attendre le retour
     * (les copies déchiffrées restaient sinon sur le téléphone tant qu'on ne revenait pas, audit A-21).
     * Écouter un média de coffre, écran éteint, repousse la fermeture.
     */
    fun scheduleIdleLock() {
        idleLock?.cancel()
        if (vaultKeys.open.value.isEmpty()) return
        idleLock = remoteScope.launch {
            kotlinx.coroutines.delay(io.github.thomaszimmer13.xfiles.data.security.AppLock.VAULT_IDLE_MS)
            while (kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { player.isPlayingPrivate() }) kotlinx.coroutines.delay(30_000)
            transfers.awaitIdle()
            vaults.lockAll()
        }
    }

    fun cancelIdleLock() {
        idleLock?.cancel()
        idleLock = null
    }

    /** Éléments choisis pour le renommage par lot. */
    val pendingRename = io.github.thomaszimmer13.xfiles.ui.rename.PendingRename()

    /** Partage vers XFiles, choix d'un fichier pour une autre app, raccourci vers un dossier. */
    val incoming = IncomingRequests()

    /** Textes tapés dans l'éditeur et pas encore enregistrés. */
    val drafts = io.github.thomaszimmer13.xfiles.data.document.TextDrafts(java.io.File(application.filesDir, "brouillons"), application.cacheDir)
}
