package io.github.thomaszimmer13.xfiles

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.thomaszimmer13.xfiles.ui.incoming.OpenedFileApp

/**
 * « Ouvrir avec XFiles » depuis une autre app. Fenêtre à part (taskAffinity vide) : la refermer ramène à cette app,
 * sans toucher aux onglets d'XFiles.
 */
class OpenFileActivity : MainActivity() {
    private var asked by mutableStateOf<Intent?>(null)

    override fun handle(intent: Intent?) {
        asked = intent
    }

    @Composable
    override fun Content() {
        // Après une rotation, la demande n'est pas relue : c'est toujours celle de cette fenêtre.
        val request = asked ?: intent
        val uri = request?.takeIf { it.action == Intent.ACTION_VIEW }?.data
        // Un autre fichier demandé dans la même fenêtre : tout recommence pour lui.
        key(uri) {
            OpenedFileApp(uri, request?.type, onClose = ::finishAndRemoveTask, viewModel = viewModel(key = "recu:$uri"))
        }
    }

    companion object {
        private fun component(context: Context) = ComponentName(context, OpenFileActivity::class.java)

        /** Réglage « Proposer XFiles pour ouvrir les fichiers » : l'activité elle-même, activée ou non. */
        fun isOffered(context: Context): Boolean =
            context.packageManager.getComponentEnabledSetting(component(context)) != PackageManager.COMPONENT_ENABLED_STATE_DISABLED

        fun setOffered(context: Context, offered: Boolean) = context.packageManager.setComponentEnabledSetting(
            component(context),
            if (offered) PackageManager.COMPONENT_ENABLED_STATE_DEFAULT else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP,
        )
    }
}
