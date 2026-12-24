package app.fit100companion.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fit100companion.R
import app.fit100companion.data.TrainingData
import app.fit100companion.model.SessionOverview
import app.fit100companion.model.MeditationSession
import app.fit100companion.model.TrainingSession
import app.fit100companion.ui.sport.ActivityImage
import java.time.LocalDate

/** Which of the user's edits of one session is open. */
enum class SessionEdit { ACTIONS, RENAME, DELETE }

/**
 * The sheet of actions, or the rename or delete dialog, for [session], as [edit] says.
 * [onEdit] moves to another edit, or closes them all with null.
 */
@Composable
fun SessionEditing(
    session: SessionOverview,
    edit: SessionEdit,
    today: LocalDate,
    onEdit: (SessionEdit?) -> Unit,
    onRename: (String?) -> Unit,
    onDelete: () -> Unit,
    /** Offers "Select" among the actions, where the screen has a selection mode. */
    onSelect: (() -> Unit)? = null,
) {
    when (edit) {
        SessionEdit.ACTIONS -> SessionActionsSheet(
            session,
            today,
            onRename = { onEdit(SessionEdit.RENAME) },
            onDelete = { onEdit(SessionEdit.DELETE) },
            onDismiss = { onEdit(null) },
            onSelect = onSelect?.let { select ->
                {
                    onEdit(null)
                    select()
                }
            },
        )
        SessionEdit.RENAME -> RenameSessionDialog(
            session,
            onRename = {
                onEdit(null)
                onRename(it)
            },
            onDismiss = { onEdit(null) },
        )
        SessionEdit.DELETE -> DeleteSessionDialog(
            session,
            onDelete = {
                onEdit(null)
                onDelete()
            },
            onDismiss = { onEdit(null) },
        )
    }
}

/** What the user can do with one session from the activity list. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SessionActionsSheet(
    session: SessionOverview,
    today: LocalDate,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
    onSelect: (() -> Unit)?,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, modifier = Modifier.testTag("session-actions")) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 12.dp)) {
            Row(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                ActivityImage(session.sportKind, Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)))
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(sessionTitle(session), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        sessionSubtitle(session, today),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            HorizontalDivider(Modifier.padding(bottom = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
            if (onSelect != null) SheetAction(AppIcons.Check, stringResource(R.string.session_select), onSelect, Modifier.testTag("action-select"))
            SheetAction(AppIcons.Edit, stringResource(R.string.session_rename), onRename, Modifier.testTag("action-rename"))
            SheetAction(
                AppIcons.Delete,
                stringResource(R.string.session_delete),
                onDelete,
                Modifier.testTag("action-delete"),
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun SheetAction(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier, color: Color = MaterialTheme.colorScheme.onSurface) {
    Row(
        modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(horizontal = 24.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = color)
        Spacer(Modifier.width(16.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge, color = color)
    }
}

/**
 * Asks for the session's new name. It starts with the name shown now, selected, so typing
 * replaces it; an empty name, or the default one, gives the session its default title back.
 */
@Composable
private fun RenameSessionDialog(session: SessionOverview, onRename: (String?) -> Unit, onDismiss: () -> Unit) {
    val defaultTitle = defaultTitle(session.sportKind)
    val shown = session.title ?: defaultTitle
    var text by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(shown, TextRange(0, shown.length))) }
    val focus = remember { FocusRequester() }
    val save = {
        val title = TrainingData.normalizedTitle(text.text)
        onRename(title.takeIf { it != defaultTitle })
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("rename-dialog"),
        title = { Text(stringResource(R.string.rename_title)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { if (it.text.length <= TrainingData.MAX_TITLE_LENGTH) text = it },
                label = { Text(stringResource(R.string.rename_label)) },
                placeholder = { Text(defaultTitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                supportingText = { Text(stringResource(R.string.rename_default_hint, defaultTitle)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { save() }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("rename-field"),
            )
            LaunchedEffect(Unit) { focus.requestFocus() }
        },
        confirmButton = {
            TextButton(onClick = save, modifier = Modifier.testTag("rename-save")) { Text(stringResource(R.string.rename_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_cancel)) }
        },
    )
}

/** Makes sure the user means it: deleting cannot be undone, and the watch never sends a workout twice. */
@Composable
private fun DeleteSessionDialog(session: SessionOverview, onDelete: () -> Unit, onDismiss: () -> Unit) {
    val title = sessionTitle(session)
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("delete-dialog"),
        icon = { Icon(AppIcons.Delete, contentDescription = null) },
        iconContentColor = MaterialTheme.colorScheme.error,
        title = { Text(stringResource(R.string.delete_title)) },
        text = {
            Text(
                stringResource(
                    when {
                        MeditationSession.isMeditationId(session.id) -> R.string.delete_body_meditation
                        TrainingSession.isImportedId(session.id) -> R.string.delete_body_imported
                        else -> R.string.delete_body_watch
                    },
                    title,
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = {
            TextButton(
                onClick = onDelete,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.testTag("delete-confirm"),
            ) { Text(stringResource(R.string.delete_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_cancel)) }
        },
    )
}
