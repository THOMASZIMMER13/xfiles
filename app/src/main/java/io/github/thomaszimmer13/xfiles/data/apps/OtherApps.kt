package io.github.thomaszimmer13.xfiles.data.apps

import android.app.Application
import android.content.pm.PackageManager
import androidx.annotation.StringRes
import io.github.thomaszimmer13.xfiles.R
import io.github.thomaszimmer13.xfiles.XFilesApplication
import io.github.thomaszimmer13.xfiles.data.fs.deleteRecursivelyNoFollow
import io.github.thomaszimmer13.xfiles.data.update.ApkHttp
import io.github.thomaszimmer13.xfiles.data.update.ApkIdentity
import io.github.thomaszimmer13.xfiles.data.update.RemoteApk
import io.github.thomaszimmer13.xfiles.data.update.UpdateException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Mes autres applications. La liste est écrite ici : l'afficher ne demande rien au réseau. XFiles demande déjà
 * Android 11, donc plus que chacune d'elles : inutile de contrôler la version du téléphone.
 * Chaque paquet est aussi déclaré dans `<queries>` du manifeste, pour savoir s'il est installé.
 */
enum class OtherApp(
    val label: String,
    @param:StringRes val description: Int,
    val packageName: String,
    /** Empreinte SHA-256 du certificat qui la signe : un fichier signé par quelqu'un d'autre est refusé. */
    val signer: String,
    /** Dépôt sur GitHub. */
    val repository: String,
    /** Dernier APK publié, dans le dépôt ; sans passer par l'API de GitHub, limitée à 60 demandes par heure. */
    val file: String,
) {
    INDEXNOTES(
        "IndexNotes", R.string.other_app_indexnotes, "fr.tzimmer.indexnotes",
        "f27d4274941cfc8463a84af85312bbeb3d7733eea5c716e4c76adc24060af4b3",
        "THOMASZIMMER13/indexnotes-android", "releases/latest/download/IndexNotes.apk",
    ),
    LISIO(
        "Lisio", R.string.other_app_lisio, "org.grakovne.lissen.access.preview",
        "51ab868e4b1bbd472fa7c6d1c3699f57fb9f2a8a0e4d6bdd6cbd60aa8a8c0c00",
        "THOMASZIMMER13/lisio-android", "releases/latest/download/Lisio.apk",
    ),

    /**
     * Encore signée avec la clé d'exemple de React Native, que tout le monde possède : pour elle, seule l'adresse
     * de son dépôt, en https, garantit l'origine du fichier. Empreinte à remplacer dès que la clé change ; d'ici là,
     * un APK signé avec la nouvelle clé est refusé, et la page GitHub proposée.
     */
    JELLYACCESS(
        "JellyAccess", R.string.other_app_jellyaccess, "com.tzimmer.jellyaccess",
        "fac61745dc0903786fb9ede62a962b399f7348f0bb6f899b8332667591033b9c",
        "THOMASZIMMER13/jellyaccess", "releases/download/android-latest/app-release.apk",
    ),
    ;

    val page: String get() = "$SITE/$repository"

    companion object {
        const val SITE = "https://github.com"
    }
}

sealed interface OtherAppState {
    data object Absent : OtherAppState

    data object Installed : OtherAppState

    /** Sa taille est demandée. */
    data object Looking : OtherAppState

    /** Trouvée : rien n'est téléchargé avant la réponse à la question. */
    data class Found(val apk: RemoteApk) : OtherAppState

    data class Downloading(val percent: Int) : OtherAppState

    /** Contrôlée ; Android demande l'accord de l'utilisateur. */
    data object Installing : OtherAppState

    data class Failed(val reason: UpdateException.Reason) : OtherAppState

    val busy: Boolean get() = this is Downloading || this == Looking
}

/** Installe les autres applications depuis leurs versions publiées sur GitHub ; vit aussi longtemps que l'app. */
class OtherApps(
    private val dir: File,
    private val present: (OtherApp) -> Boolean,
    private val inspect: (File) -> ApkIdentity?,
    /** Confie le fichier à Android ; le numéro de la demande est donné avant qu'Android puisse y répondre. */
    private val installer: (File, OtherApp, (Int) -> Unit) -> Unit,
    /** Une app en arrière-plan n'a pas le droit d'ouvrir la fenêtre d'Android. */
    private val visible: () -> Boolean = { true },
    private val site: String = OtherApp.SITE,
    private val http: ApkHttp = ApkHttp(),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var work: Job? = null

    /** Demande en cours chez Android : la réponse à une autre, abandonnée, ne compte pas. */
    private val requests = ConcurrentHashMap<OtherApp, Int>()

    private val _states = MutableStateFlow(OtherApp.entries.associateWith { presence(it) })
    val states: StateFlow<Map<OtherApp, OtherAppState>> = _states.asStateFlow()

    private fun presence(app: OtherApp): OtherAppState = if (present(app)) OtherAppState.Installed else OtherAppState.Absent

    private fun set(app: OtherApp, state: OtherAppState) = _states.update { it + (app to state) }

    /** Une application a pu être installée ou retirée entre-temps. */
    fun refresh() = _states.update { states ->
        states.mapValues { (app, state) ->
            when (state) {
                OtherAppState.Absent, OtherAppState.Installed -> presence(app)
                OtherAppState.Installing, is OtherAppState.Failed -> if (present(app)) OtherAppState.Installed else state
                else -> state
            }
        }
    }

    /** Cherche la taille de [app], à dire avant de télécharger. Une seule demande à la fois. */
    fun look(app: OtherApp) = start(app) {
        set(app, OtherAppState.Looking)
        set(app, OtherAppState.Found(http.find("$site/${app.repository}/${app.file}", "$site/${app.repository}/releases/download/")))
    }

    /** Réponse « Annuler » à la question. */
    fun giveUp(app: OtherApp) {
        if (_states.value[app] is OtherAppState.Found) set(app, presence(app))
    }

    fun install(app: OtherApp) {
        val found = (_states.value[app] as? OtherAppState.Found)?.apk ?: return
        start(app) {
            set(app, OtherAppState.Downloading(0))
            val apk = File(dir, "${app.label}.apk")
            var asked = false
            try {
                http.download(found.url, apk, found.size, { done, total -> set(app, OtherAppState.Downloading((done * 100 / total).toInt())) }) { tmp, _ ->
                    verify(tmp, app)
                }
                set(app, OtherAppState.Installing)
                while (!visible()) delay(VISIBLE_MS)
                // Une seule question d'Android à la fois : celle d'une autre application, sans réponse, est retirée.
                OtherApp.entries.filter { it != app && _states.value[it] == OtherAppState.Installing }.forEach { set(it, presence(it)) }
                installer(apk, app) { requests[app] = it }
                asked = true
            } finally {
                // Remplacée par un autre essai avant d'arriver chez Android.
                if (!asked && _states.value[app] == OtherAppState.Installing) set(app, presence(app))
                // Android a sa propre copie.
                apk.delete()
            }
        }
    }

    /** Coupe la recherche ou le téléchargement en cours. */
    fun cancel() {
        if (_states.value.values.any { it.busy }) work?.cancel()
    }

    private fun verify(file: File, app: OtherApp) {
        val received = inspect(file) ?: throw UpdateException(UpdateException.Reason.CORRUPT)
        if (received.packageName != app.packageName) throw UpdateException(UpdateException.Reason.WRONG_PACKAGE)
        if (received.signers != setOf(app.signer)) throw UpdateException(UpdateException.Reason.NOT_OURS)
    }

    private fun start(app: OtherApp, steps: suspend () -> Unit) {
        if (_states.value.values.any { it.busy }) return
        val previous = work
        work = scope.launch {
            // Un fichier prêt attendait peut-être le retour dans l'app : ce nouvel essai le remplace.
            previous?.cancel()
            previous?.join()
            try {
                steps()
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                set(app, OtherAppState.Failed((e as? UpdateException)?.reason ?: UpdateException.Reason.REFUSED))
            } finally {
                // Annulé en chemin.
                val state = _states.value[app]
                if (state != null && state.busy) set(app, presence(app))
            }
        }
    }

    /** Réponse d'Android à la demande [request] ; [problem] : null si l'application est installée. */
    fun onAnswer(app: OtherApp, request: Int, cancelled: Boolean, problem: UpdateException.Reason?) {
        if (request != (requests[app] ?: request)) return
        requests.remove(app)
        // Question abandonnée pour un nouvel essai, déjà en cours.
        val state = _states.value.getValue(app)
        if (problem != null && (state.busy || state is OtherAppState.Found)) return
        set(app, if (problem == null) OtherAppState.Installed else if (cancelled) presence(app) else OtherAppState.Failed(problem))
    }

    /** Au démarrage : téléchargement interrompu par un arrêt de l'app. */
    fun cleanUp() {
        deleteRecursivelyNoFollow(dir)
    }

    companion object {
        private const val VISIBLE_MS = 300L

        fun create(application: Application): OtherApps {
            val packages = application.packageManager
            return OtherApps(
                dir = File(application.cacheDir, "apps"),
                present = { packages.getLaunchIntentForPackage(it.packageName) != null },
                inspect = { file ->
                    packages.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNING_CERTIFICATES)?.let { ApkIdentity.of(it, history = false) }
                },
                installer = AndroidInstaller(application)::install,
                visible = { (application as XFilesApplication).isInForeground },
            )
        }
    }
}
