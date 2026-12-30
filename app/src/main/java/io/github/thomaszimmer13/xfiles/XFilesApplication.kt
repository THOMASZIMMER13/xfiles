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
        Thread {
            runCatching { container.vaults.purgeCache() }
            // Scans interrompus trop anciens ; les photos laissées dans le cache par la 1.0.0.
            runCatching { container.scans.purge() }
            runCatching { io.github.thomaszimmer13.xfiles.data.fs.deleteRecursivelyNoFollow(java.io.File(cacheDir, "scan")) }
            runCatching { container.openedFiles.purge(all = true) }
            runCatching { container.installedApps.cleanUp() }
            runCatching { container.updater.cleanUp() }
            runCatching { container.otherApps.cleanUp() }
            runCatching { container.transfer.recover() }
            // Renommages interrompus : les fichiers reprennent leur nom.
            runCatching { container.renameJournal.recover() }
            runCatching { container.sync.checkSchedules() }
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

    /** Accès depuis un ordinateur du même réseau. */
    var webShare = io.github.thomaszimmer13.xfiles.data.web.WebShare(application, volumeRepository, preferences, transfer, trash)
        @androidx.annotation.VisibleForTesting set

    /** Lecteur audio et vidéo intégré. */
    val player = io.github.thomaszimmer13.xfiles.player.PlayerHub(application, preferences, feedback)

    /** Reconnaissance de texte (images, PDF scannés, scanner). */
    val ocr = io.github.thomaszimmer13.xfiles.data.ocr.OcrService(application, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default))

    /** Mises à jour d'XFiles, depuis GitHub. */
    var updater = io.github.thomaszimmer13.xfiles.data.update.Updater.create(application)
        @androidx.annotation.VisibleForTesting set
    val updateState = kotlinx.coroutines.flow.MutableStateFlow(io.github.thomaszimmer13.xfiles.ui.update.UpdateState())

    /** Mes autres applications (Réglages, À propos) : rien n'est demandé au réseau avant « Installer ». */
    var otherApps = io.github.thomaszimmer13.xfiles.data.apps.OtherApps.create(application)
        @androidx.annotation.VisibleForTesting set

    /** Gestion des applications installées. */
    val installedApps = io.github.thomaszimmer13.xfiles.data.apps.InstalledApps(application, transfer)

    /** Pages d'un scan pas encore enregistré. */
    val scans = io.github.thomaszimmer13.xfiles.data.ocr.ScanStore(java.io.File(application.noBackupFilesDir, "scans"))

    /** Serveurs réseau (SMB, SFTP, FTP, WebDAV) et leurs connexions. */
    val servers = io.github.thomaszimmer13.xfiles.data.remote.ServerStore(application)
    private val remoteScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    /** Comptes en ligne (Google Drive, OneDrive, Dropbox…) par rclone intégré. */
    val rclone = io.github.thomaszimmer13.xfiles.data.remote.Rclone(application)
    /** Dossiers Android/data et obb par Shizuku. */
    val shizuku = io.github.thomaszimmer13.xfiles.data.shizuku.ShizukuAccess(application)
    val vaultKeys = io.github.thomaszimmer13.xfiles.data.vault.VaultKeys()
    val remote = io.github.thomaszimmer13.xfiles.data.remote.RemoteSessions(remoteScope, rclone, vaultKeys::get, shizuku::files)

    /** Copies entre le téléphone et les serveurs ; même dossier de passage que rclone, vidé au démarrage. */
    val copier = io.github.thomaszimmer13.xfiles.data.remote.RemoteCopier(remote, transfer, java.io.File(application.cacheDir, "rclone-transfers"))

    /** Sauvegarde et synchronisation de dossiers. */
    val sync by lazy { io.github.thomaszimmer13.xfiles.data.sync.SyncManager(application, this) }

    /** Coffres chiffrés (rclone crypt). */
    val vaults = io.github.thomaszimmer13.xfiles.data.vault.Vaults(application, rclone, servers, remote, vaultKeys,
        onLocked = { remoteScope.launch { preferences.forgetEphemeral() } },
        onClosing = player::forgetPrivate,
    )

    /** Fichiers distants ouverts, et peut-être modifiés, dans une autre application. */
    val edited = io.github.thomaszimmer13.xfiles.data.remote.EditedCopies(java.io.File(application.noBackupFilesDir, "copies-ouvertes.json"))
    private val app = application

    /** À dire au retour dans l'app : ce qu'est devenu un fichier de coffre modifié ailleurs, une fois le coffre refermé. */
    val editNotice = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    /** Nom d'une version enregistrée à côté de l'original : « notes (version modifiée).txt ». */
    fun besideName(name: String): String {
        val stem = name.substringBeforeLast('.', name).ifEmpty { name }
        return app.getString(R.string.edited_beside_name, stem) + name.removePrefix(stem)
    }

    /**
     * Renvoie dans le coffre [id] ses fichiers modifiés dans une autre app. On n'est pas là pour répondre : ils sont
     * enregistrés à côté de l'original, jamais à sa place.
     * @return faux s'il en reste.
     */
    suspend fun saveVaultEdits(id: String): Boolean {
        val server = servers.get(id) ?: return true
        for (copy in edited.changed().filter { it.serverId == id }) {
            try {
                remote.use(server) { c -> edited.save(c, copy, ::besideName, beside = true) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                return false
            }
        }
        return true
    }

    /** Ferme les coffres après avoir renvoyé les fichiers modifiés ailleurs ; quelques essais si le réseau manque. */
    private suspend fun closeVaults() {
        val names = mutableListOf<String>()
        val lost = mutableListOf<String>()
        for (id in vaultKeys.open.value.keys) {
            if (edited.changed().none { it.serverId == id }) continue
            val name = servers.get(id)?.name ?: continue
            var saved = false
            for (attempt in 0 until 3) {
                if (attempt > 0) kotlinx.coroutines.delay(20_000)
                saved = saveVaultEdits(id)
                if (saved) break
            }
            if (saved) names += name else lost += name
        }
        vaults.lockAll()
        // Sans nom de fichier : le coffre est fermé, son contenu ne se dévoile plus.
        val lines = names.map { app.getString(R.string.vault_edits_saved, it) } + lost.map { app.getString(R.string.vault_edits_lost, it) }
        if (lines.isNotEmpty()) editNotice.value = lines.joinToString("\n")
    }

    /** Donne à Android une application en plusieurs morceaux (« .apks ») ; il pose ensuite sa question. */
    fun installBundle(path: String, name: String) {
        val started = transfers.launchRemote(
            app.getString(R.string.bundle_preparing, name),
            onError = { app.getString(if (it is java.util.zip.ZipException || it is io.github.thomaszimmer13.xfiles.data.source.FileOperationException) R.string.bundle_bad else R.string.bundle_refused, name) },
            key = listOf("installer", path),
        ) { report ->
            kotlinx.coroutines.runInterruptible(kotlinx.coroutines.Dispatchers.IO) {
                io.github.thomaszimmer13.xfiles.data.apps.BundleInstaller(app).install(java.io.File(path), report)
            }
            null
        }
        if (!started) transfers.say(app.getString(R.string.transfer_busy))
    }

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
            closeVaults()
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
            closeVaults()
        }
    }

    fun cancelIdleLock() {
        idleLock?.cancel()
        idleLock = null
    }

    /** Éléments choisis pour le renommage par lot. */
    val pendingRename = io.github.thomaszimmer13.xfiles.ui.rename.PendingRename()

    /** MP3 dont on modifie les informations. */
    val pendingTags = io.github.thomaszimmer13.xfiles.ui.tags.PendingTags()

    /** Partage vers XFiles, choix d'un fichier pour une autre app, raccourci vers un dossier. */
    val incoming = IncomingRequests()

    /** Fichiers qu'une autre app ouvre avec XFiles. */
    val openedFiles = io.github.thomaszimmer13.xfiles.data.incoming.OpenedFiles(application, { volumeRepository.volumeRoots().map { it.second } })

    /** Textes tapés dans l'éditeur et pas encore enregistrés. */
    val drafts = io.github.thomaszimmer13.xfiles.data.document.TextDrafts(java.io.File(application.filesDir, "brouillons"), application.cacheDir)
}
