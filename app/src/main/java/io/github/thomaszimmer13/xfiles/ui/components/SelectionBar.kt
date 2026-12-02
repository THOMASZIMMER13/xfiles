package io.github.thomaszimmer13.xfiles.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.thomaszimmer13.xfiles.R

/** Bouton supplémentaire de la barre de sélection, propre à un écran (« Retirer de l'historique »…). */
class SelectionExtra(val icon: Int, val label: String, val onClick: () -> Unit)

/**
 * Actions sur la sélection, en bas de l'écran (lues après la liste) : Copier, Déplacer, Renommer, Partager,
 * Compresser, Corbeille ; puis les envois vers l'autre panneau et les actions propres à l'écran.
 */
@Composable
fun SelectionBar(
    enabled: Boolean,
    onCopy: () -> Unit,
    onMove: () -> Unit,
    onCompress: () -> Unit,
    onRename: () -> Unit,
    onShare: () -> Unit,
    onTrash: () -> Unit,
    otherName: String? = null,
    onCopyOther: () -> Unit = {},
    onMoveOther: () -> Unit = {},
    extras: List<SelectionExtra> = emptyList(),
) {
    Column {
        HorizontalDivider()
        Row(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            ToolButton(R.drawable.ic_copy, stringResource(R.string.action_copy), enabled, onCopy)
            ToolButton(R.drawable.ic_move, stringResource(R.string.action_move), enabled, onMove)
            ToolButton(R.drawable.ic_edit, stringResource(R.string.action_rename), enabled, onRename)
            ToolButton(R.drawable.ic_share, stringResource(R.string.action_share), enabled, onShare)
            ToolButton(R.drawable.ic_archive, stringResource(R.string.action_compress), enabled, onCompress)
            ToolButton(R.drawable.ic_delete, stringResource(R.string.action_trash_short), enabled, onTrash)
        }
        // Double panneau : envoi direct vers le dossier de l'autre panneau.
        if (otherName != null) {
            Row(modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
                ToolButton(R.drawable.ic_copy, stringResource(R.string.action_copy_other_pane, otherName), enabled, onCopyOther)
                ToolButton(R.drawable.ic_move, stringResource(R.string.action_move_other_pane, otherName), enabled, onMoveOther)
            }
        }
        if (extras.isNotEmpty()) {
            Row(modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
                extras.forEach { ToolButton(it.icon, it.label, enabled, it.onClick) }
            }
        }
    }
}

/** Bouton de barre d'outils : icône et libellé court dessous ; un seul élément TalkBack (« Copier, bouton »). */
@Composable
fun RowScope.ToolButton(icon: Int, label: String, enabled: Boolean, onClick: () -> Unit) {
    val color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .weight(1f)
            .heightIn(min = 56.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(vertical = 6.dp),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = color)
        Text(label, style = MaterialTheme.typography.labelSmall, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
