package com.pocketbotwin.feature.contacts.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pocketbotwin.core.contracts.ContactsRepository
import com.pocketbotwin.core.designsystem.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.contacts.domain.ContactValidation

/** The composition root supplies a selected-contact picker and ACTION_DIAL / ACTION_SENDTO callbacks. */
@Composable
fun ContactsScreen(
    repository: ContactsRepository,
    selectedRecordId: RecordId? = null,
    onSelectContext: (RecordRef) -> Unit = {},
    onRequestImport: (() -> Unit)? = null,
    importCandidate: Contact? = null,
    importError: String? = null,
    onImportConsumed: () -> Unit = {},
    onDial: ((String) -> Unit)? = null,
    onEmail: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val vm: ContactsViewModel = viewModel(key = "contacts-${System.identityHashCode(repository)}", factory = object : ViewModelProvider.Factory { @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>): T = ContactsViewModel(repository) as T })
    val state by vm.state.collectAsStateWithLifecycle()
    var search by rememberSaveable { mutableStateOf("") }
    var archived by rememberSaveable { mutableStateOf(false) }
    var confirmUndo by remember { mutableStateOf(false) }
    var contextContact by remember { mutableStateOf<Contact?>(null) }
    LaunchedEffect(selectedRecordId) { selectedRecordId?.let(vm::open) }
    LaunchedEffect(importCandidate) { importCandidate?.let { vm.reviewImport(it); onImportConsumed() } }
    BackHandler(state.editor != null || state.importReview != null || state.detail != null) { when { state.editor != null -> vm.dismissEditor(); state.importReview != null -> vm.dismissImport(); else -> vm.closeDetail() } }
    Column(modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeader("CONTACTS", "Your app contacts · local only")
        state.error?.let { InlineError(it, vm::retry) }
        importError?.let { InlineError(it) }
        val detail = state.detail
        if (detail == null) {
            TerminalTextField(search, { search = it }, Modifier.fillMaxWidth(), label = "Search people", singleLine = true)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(onClick = { vm.edit() }) { Text("New") }
                OutlinedButton(onClick = { onRequestImport?.invoke() }, enabled = onRequestImport != null) { Text("Import selected") }
            }
            if (onRequestImport == null) Text("Device import is unavailable here. You can create and edit app contacts without contacts permission.", style = MaterialTheme.typography.bodySmall)
            FilterChip(archived, { archived = !archived }, label = { Text(if (archived) "Archived contacts" else "Active contacts") })
            if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            val shown = state.contacts.filter { contact -> contact.archived == archived && (search.isBlank() || listOf(contact.displayName, contact.organization, contact.notes).any { it.contains(search, true) } || (contact.phones + contact.emails).any { it.value.contains(search, true) }) }
            if (!state.loading && shown.isEmpty()) EmptyState(if (search.isNotBlank()) "No matching people" else "Keep the people you need", "App contacts stay separate from your device address book. Nothing is uploaded automatically.", if (search.isBlank()) "Add contact" else null, if (search.isBlank()) ({ vm.edit() }) else null)
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                items(shown, key = { it.id.value }) { contact -> ClippedPanel(Modifier.fillMaxWidth(), onClick = { vm.open(contact.id) }) {
                    Text(contact.displayName, style = MaterialTheme.typography.titleMedium)
                    if (contact.organization.isNotBlank()) Text(contact.organization)
                    Text("${contact.phones.size} phone · ${contact.emails.size} email", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { vm.open(contact.id) }) { Text("Open contact") }
                } }
            }
        } else {
            Row(Modifier.horizontalScroll(rememberScrollState())) { TextButton(onClick = vm::closeDetail) { Text("Back") }; TextButton(onClick = { vm.edit(detail) }) { Text("Edit") }; TextButton(onClick = { vm.archive(detail) }, enabled = !state.busy) { Text(if (detail.archived) "Restore" else "Archive") } }
            SelectionContainer(Modifier.weight(1f)) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(detail.displayName, style = MaterialTheme.typography.headlineSmall)
                    if (detail.organization.isNotBlank()) Text(detail.organization, style = MaterialTheme.typography.titleMedium)
                    detail.phones.forEach { field -> ClippedPanel(Modifier.fillMaxWidth()) { Text(field.value); if (field.label.isNotBlank()) Text(field.label, style = MaterialTheme.typography.labelSmall); TextButton(onClick = { onDial?.invoke(field.value) }, enabled = onDial != null) { Text("Open dialer") } } }
                    detail.emails.forEach { field -> ClippedPanel(Modifier.fillMaxWidth()) { Text(field.value); if (field.label.isNotBlank()) Text(field.label, style = MaterialTheme.typography.labelSmall); TextButton(onClick = { onEmail?.invoke(field.value) }, enabled = onEmail != null) { Text("Compose email") } } }
                    if (detail.notes.isNotBlank()) Text(detail.notes)
                    if (detail.sourceLinks.isNotEmpty()) { Text("Selected import sources", style = MaterialTheme.typography.titleSmall); detail.sourceLinks.forEach { Text("${it.provider} · imported copy", style = MaterialTheme.typography.bodySmall) } }
                    Text("Call and email actions open another app for you to complete. Imported contacts are not synced back or uploaded.", style = MaterialTheme.typography.bodySmall)
                    if (state.undoImport != null) TextButton(onClick = { confirmUndo = true }) { Text("Undo last import merge") }
                    TextButton(onClick = { contextContact = detail }) { Text("Review for chat") }
                    TextButton(onClick = { vm.askDelete(detail) }) { Text("Delete local contact") }
                }
            }
        }
    }
    state.editor?.let { editor -> AlertDialog(onDismissRequest = vm::dismissEditor, title = { Text(if (editor.imported) "Review imported contact" else if (editor.original == null) "New contact" else "Edit contact") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (editor.imported) Text("Review all fields before saving. This only changes the app contact on this phone. A merge retains the existing name and organization unless you edit them here.", style = MaterialTheme.typography.bodySmall)
            TerminalTextField(editor.name, { value -> vm.update { it.copy(name = value) } }, label = "Name", singleLine = true)
            TerminalTextField(editor.phones, { value -> vm.update { it.copy(phones = value) } }, label = "Phone numbers · one per line", minLines = 2)
            TerminalTextField(editor.emails, { value -> vm.update { it.copy(emails = value) } }, label = "Email addresses · one per line", minLines = 2)
            TerminalTextField(editor.organization, { value -> vm.update { it.copy(organization = value) } }, label = "Organization", singleLine = true)
            TerminalTextField(editor.notes, { value -> vm.update { it.copy(notes = value) } }, label = "Notes", minLines = 3)
            editor.error?.let { InlineError(it) }
        }
    }, confirmButton = { TextButton(onClick = vm::save, enabled = !state.busy) { Text(if (editor.imported) "Save reviewed contact" else "Save") } }, dismissButton = { TextButton(onClick = vm::dismissEditor, enabled = !state.busy) { Text("Cancel") } }) }
    state.importReview?.let { imported ->
        val candidates = state.contacts.filter { !it.archived && ContactValidation.hasCandidateMatch(imported.phones.map { field -> field.value }, imported.emails.map { field -> field.value }, it.phones.map { field -> field.value }, it.emails.map { field -> field.value }) }
        AlertDialog(onDismissRequest = vm::dismissImport, title = { Text("Review selected import") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(imported.displayName, style = MaterialTheme.typography.titleMedium)
                (imported.phones + imported.emails).forEach { Text(it.value) }
                if (imported.organization.isNotBlank()) Text(imported.organization)
                if (imported.notes.isNotBlank()) Text(imported.notes)
                Text("Only this selected contact is being copied into the app. No device contact is changed and nothing is sent to a server.")
                if (candidates.isNotEmpty()) {
                    Text("Possible matches · shared number or email", style = MaterialTheme.typography.titleSmall)
                    Text("Matching fields are only a suggestion. Review the person before merging.", style = MaterialTheme.typography.bodySmall)
                    candidates.forEach { candidate -> OutlinedButton(onClick = { vm.mergeInto(candidate) }) { Text("Review merge into ${candidate.displayName}") } }
                }
            }
        }, confirmButton = { TextButton(onClick = vm::importAsNew) { Text("Review as new") } }, dismissButton = { TextButton(onClick = vm::dismissImport) { Text("Cancel") } })
    }
    if (confirmUndo) ConfirmationSheet("Undo the import merge?", "Restore the app contact to its fields before the import. This does not change your device address book. Undo is only available if the contact has not been edited since the merge.", { vm.restorePreviousImport(); confirmUndo = false }, { confirmUndo = false }, confirmLabel = "Restore previous contact")
    state.pendingDelete?.let { contact -> ConfirmationSheet("Delete local contact?", "Delete “${contact.displayName}” from this app on this phone. This cannot be undone. Your device address book and any server copy are unchanged.", vm::delete, { vm.askDelete(null) }, confirmLabel = "Delete locally", destructive = true) }
    contextContact?.let { contact -> AlertDialog(onDismissRequest = { contextContact = null }, title = { Text("1 contact selected") }, text = { Column(Modifier.verticalScroll(rememberScrollState())) { Text(contact.displayName); Text(contact.organization); (contact.phones + contact.emails).forEach { Text(it.value) }; Text(contact.notes); Spacer(Modifier.height(12.dp)); Text("These contact fields will be included in the chat draft. Review the destination before sending.") } }, confirmButton = { TextButton(onClick = { onSelectContext(RecordRef(RecordKind.CONTACT, contact.id)); contextContact = null }) { Text("Add to draft") } }, dismissButton = { TextButton(onClick = { contextContact = null }) { Text("Cancel") } }) }
}
