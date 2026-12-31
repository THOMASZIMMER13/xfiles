package io.github.thomaszimmer13.xfiles.ui.update

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.core.net.toUri
import io.github.thomaszimmer13.xfiles.R

/**
 * Exécute une installation si Android le permet déjà ; sinon explique le réglage, l'ouvre, et continue au retour.
 * [onRefused] : revenu sans avoir donné l'autorisation.
 */
@Composable
fun rememberInstallPermission(onLeaving: () -> Unit = {}, onRefused: () -> Unit): (() -> Unit) -> Unit {
    val context = LocalContext.current
    var waiting by remember { mutableStateOf<(() -> Unit)?>(null) }
    var explain by remember { mutableStateOf(false) }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val install = waiting
        waiting = null
        if (context.packageManager.canRequestPackageInstalls()) install?.invoke() else onRefused()
    }
    if (explain) {
        AlertDialog(
            onDismissRequest = { explain = false },
            title = { Text(stringResource(R.string.update_allow_title), modifier = Modifier.semantics { heading() }) },
            text = { Text(stringResource(R.string.update_allow_message)) },
            confirmButton = {
                TextButton(onClick = {
                    explain = false
                    onLeaving()
                    val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri())
                    // Réglage absent sur ce téléphone : l'installeur posera lui-même la question.
                    runCatching { settings.launch(intent) }.onFailure { waiting?.invoke() }
                }) { Text(stringResource(R.string.update_allow_open)) }
            },
            dismissButton = { TextButton(onClick = { explain = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    return { install ->
        if (context.packageManager.canRequestPackageInstalls()) {
            install()
        } else {
            waiting = install
            explain = true
        }
    }
}
