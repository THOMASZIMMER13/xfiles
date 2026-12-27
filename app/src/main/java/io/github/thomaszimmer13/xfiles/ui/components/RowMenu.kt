package io.github.thomaszimmer13.xfiles.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import io.github.thomaszimmer13.xfiles.R

/** Mêmes actions pour TalkBack ([RowMenu] les montre à l'écran) : une seule liste, donc aucun oubli possible. */
fun List<RowAction>.asCustomActions(): List<CustomAccessibilityAction> =
    map { a -> CustomAccessibilityAction(a.label) { a.run(); true } }

/**
 * Bouton « ⋮ » en bout de ligne : les actions personnalisées de la ligne, pour qui n'utilise pas TalkBack.
 * À placer dans une ligne dont la sémantique est remplacée (`clearAndSetSemantics`) : TalkBack ne voit alors
 * que la ligne, et trouve les actions dans son menu habituel ; le bouton n'ajoute aucun arrêt.
 */
@Composable
fun RowMenu(actions: List<RowAction>) {
    if (actions.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.testTag(ROW_MENU_TAG)) {
            Icon(
                painterResource(R.drawable.ic_more),
                contentDescription = stringResource(R.string.row_more_actions),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        ActionsDropdown(open, actions) { open = false }
    }
}

@Composable
fun ActionsDropdown(open: Boolean, actions: List<RowAction>, onDismiss: () -> Unit) {
    DropdownMenu(expanded = open, onDismissRequest = onDismiss) {
        actions.forEach { action ->
            DropdownMenuItem(text = { Text(action.label) }, onClick = { onDismiss(); action.run() })
        }
    }
}

const val ROW_MENU_TAG = "row-menu"
