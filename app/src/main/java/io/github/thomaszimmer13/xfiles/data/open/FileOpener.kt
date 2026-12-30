package io.github.thomaszimmer13.xfiles.data.open

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import io.github.thomaszimmer13.xfiles.OpenFileActivity
import io.github.thomaszimmer13.xfiles.R
import java.io.File
import java.util.Locale

/** Transmission d'un fichier aux autres apps : ouvrir, ouvrir avec, partager. */
object FileOpener {

    /** Au-delà, Android refuse de transmettre la liste (environ 1 Mo en tout). */
    const val MAX_SHARED = 500

    enum class Result { OK, NO_APP, FAILED, TOO_MANY }

    /** Type MIME d'après l'extension ; « * / * » si inconnu. */
    fun mimeType(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
    }

    /**
     * Ouvre le fichier dans l'app par défaut (ou le sélecteur d'Android s'il n'y en a pas).
     * @param chooserTitle si non nul, force le choix de l'app (« Ouvrir avec »).
     */
    fun open(context: Context, path: String, name: String, chooserTitle: String? = null): Result {
        val uri = uriFor(context, path) ?: return Result.FAILED
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mimeType(name))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val own = ComponentName(context, OpenFileActivity::class.java)
        if (chooserTitle == null && !offersItself(context, view, own)) return start(context, view)
        // XFiles sait aussi ouvrir ce type pour les autres apps : il ne se propose pas à lui-même.
        val chooser = Intent.createChooser(view, chooserTitle ?: context.getString(R.string.chooser_open_with))
            .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(own))
        return start(context, chooser)
    }

    /** Vrai si Android ouvrirait [view] avec XFiles, ou le montrerait dans la liste faute d'app par défaut. */
    private fun offersItself(context: Context, view: Intent, own: ComponentName): Boolean {
        val packages = context.packageManager
        val candidates = packages.queryIntentActivities(view, PackageManager.MATCH_DEFAULT_ONLY)
        if (candidates.none { it.activityInfo.name == own.className && it.activityInfo.packageName == own.packageName }) return false
        val chosen = packages.resolveActivity(view, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo ?: return true
        // Une vraie app par défaut figure parmi les candidates ; la liste de choix d'Android, non.
        return chosen.packageName == own.packageName || candidates.none { it.activityInfo.packageName == chosen.packageName && it.activityInfo.name == chosen.name }
    }

    fun share(context: Context, path: String, name: String, chooserTitle: String): Result {
        val uri = uriFor(context, path) ?: return Result.FAILED
        val send = Intent(Intent.ACTION_SEND)
            .setType(mimeType(name))
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // ClipData : nécessaire pour que l'autorisation de lecture suive jusqu'à l'app choisie.
        send.clipData = ClipData.newRawUri(name, uri)
        return start(context, Intent.createChooser(send, chooserTitle))
    }

    /** Partage plusieurs fichiers d'un coup (ACTION_SEND_MULTIPLE). [files] : couples (chemin, nom). */
    fun shareMany(context: Context, files: List<Pair<String, String>>, chooserTitle: String): Result {
        if (files.size == 1) return share(context, files[0].first, files[0].second, chooserTitle)
        if (files.size > MAX_SHARED) return Result.TOO_MANY
        val uris = files.map { (path, _) -> uriFor(context, path) ?: return Result.FAILED }
        val types = files.map { (_, name) -> mimeType(name) }.distinct()
        // Type commun : « image/jpeg » si tous identiques, « image/* » si même famille, sinon « */* ».
        val type = when {
            types.size == 1 -> types[0]
            types.map { it.substringBefore('/') }.distinct().size == 1 -> types[0].substringBefore('/') + "/*"
            else -> "*/*"
        }
        val send = Intent(Intent.ACTION_SEND_MULTIPLE)
            .setType(type)
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(files[0].second, uris[0]).apply {
            uris.drop(1).forEach { addItem(ClipData.Item(it)) }
        }
        return start(context, Intent.createChooser(send, chooserTitle))
    }

    fun copyToClipboard(context: Context, label: String, text: String) {
        context.getSystemService(ClipboardManager::class.java)
            ?.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    fun uriFor(context: Context, path: String): Uri? = try {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", File(path))
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun start(context: Context, intent: Intent): Result = try {
        context.startActivity(intent)
        Result.OK
    } catch (_: ActivityNotFoundException) {
        Result.NO_APP
    } catch (_: SecurityException) {
        Result.FAILED
    } catch (e: RuntimeException) {
        // Des milliers de fichiers dépassent ce qu'Android transmet d'une app à l'autre : échec annoncé,
        // pas un plantage (audit A-16).
        if (e.cause is android.os.TransactionTooLargeException) Result.TOO_MANY else throw e
    }
}
