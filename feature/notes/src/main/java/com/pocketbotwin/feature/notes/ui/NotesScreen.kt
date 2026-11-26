package com.pocketbotwin.feature.notes.ui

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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.*
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pocketbotwin.core.contracts.NoteRepository
import com.pocketbotwin.core.designsystem.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.notes.domain.*

@Composable
fun NotesScreen(repository: NoteRepository, selectedRecordId: RecordId? = null, onSelectContext: (RecordRef) -> Unit = {}, modifier: Modifier = Modifier) {
    val vm: NotesViewModel = viewModel(key = "notes-${System.identityHashCode(repository)}", factory = object : ViewModelProvider.Factory { @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>): T = NotesViewModel(repository) as T })
    val state by vm.state.collectAsStateWithLifecycle()
    var search by rememberSaveable { mutableStateOf("") }
    var archived by rememberSaveable { mutableStateOf(false) }
    var preview by rememberSaveable { mutableStateOf(false) }
    var contextNote by remember { mutableStateOf<Note?>(null) }
    var discard by remember { mutableStateOf(false) }
    var useLatest by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, vm) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) vm.flush() }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); vm.flush() }
    }
    LaunchedEffect(selectedRecordId) { selectedRecordId?.let(vm::open) }
    BackHandler(state.editor != null) { vm.closeEditor() }
    Column(modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeader("NOTES", "Private by default · stored on this phone")
        state.error?.let { InlineError(it, vm::retry) }
        val editor = state.editor
        if (editor == null) {
            TerminalTextField(search, { search = it }, modifier = Modifier.fillMaxWidth(), label = "Search notes", singleLine = true)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(archived, { archived = !archived }, label = { Text(if (archived) "Archived" else "Active") })
                Button(onClick = { preview = false; vm.create() }) { Text("New note") }
            }
            if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            val notes = state.notes.filter { it.archived == archived && (search.isBlank() || it.title.contains(search, true) || it.body.contains(search, true)) }
            if (!state.loading && notes.isEmpty()) EmptyState(if (search.isNotBlank()) "No matching notes" else if (archived) "No archived notes" else "A place for the details", "Write a thought, keep a reference, or save a meeting summary.", if (search.isBlank() && !archived) "Write a note" else null, if (search.isBlank() && !archived) ({ vm.create() }) else null)
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                items(notes, key = { it.id.value }) { note -> ClippedPanel(Modifier.fillMaxWidth(), onClick = { preview = false; vm.open(note.id) }) {
                    Text(if (note.pinned) "PINNED / ${note.title}" else note.title, style = MaterialTheme.typography.titleMedium)
                    if (note.body.isNotBlank()) Text(note.body, maxLines = 3, style = MaterialTheme.typography.bodyMedium)
                    Text("Revision ${note.revision}${if (note.conflictOf != null) " · preserved conflict copy" else ""}", style = MaterialTheme.typography.labelSmall)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { vm.togglePinned(note) }) { Text(if (note.pinned) "Unpin" else "Pin") }
                        TextButton(onClick = { vm.toggleArchived(note) }) { Text(if (note.archived) "Restore" else "Archive") }
                        TextButton(onClick = { vm.askDelete(note) }) { Text("Delete") }
                    }
                    TextButton(onClick = { contextNote = note }) { Text("Use in chat") }
                } }
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = vm::closeEditor) { Text("Back") }
                FilterChip(preview, { preview = !preview }, label = { Text(if (preview) "Preview" else "Edit") })
                Spacer(Modifier.weight(1f))
                TextButton(onClick = vm::flush) { Text("Save") }
            }
            Text(when (editor.saveStatus) { SaveStatus.SAVED -> "Saved locally · revision ${editor.note.revision}"; SaveStatus.SAVING -> "Saving locally…"; SaveStatus.ERROR -> "Not saved · keep this editor open" }, style = MaterialTheme.typography.labelMedium, color = if (editor.saveStatus == SaveStatus.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            editor.error?.let { InlineError(it, if (editor.conflict == null) vm::flush else null) }
            if (editor.conflict != null) {
                Text("Saved revision ${editor.conflict.revision}: ${editor.conflict.title}", style = MaterialTheme.typography.bodySmall)
                Row { TextButton(onClick = vm::saveConflictCopy) { Text("Save my copy") }; TextButton(onClick = { useLatest = true }) { Text("Use latest") } }
            }
            if (editor.saveStatus == SaveStatus.ERROR) Row { TextButton(onClick = { clipboard.setText(AnnotatedString(editor.note.title + "\n\n" + editor.note.body)) }) { Text("Copy writing") }; TextButton(onClick = { discard = true }) { Text("Discard editor") } }
            TerminalTextField(editor.note.title, { value -> vm.edit { it.copy(title = value) } }, modifier = Modifier.fillMaxWidth(), label = "Title", singleLine = true)
            if (preview) NotePreview(editor.note.body, Modifier.weight(1f)) else {
                TerminalTextField(editor.note.body, { value -> vm.edit { it.copy(body = value) } }, modifier = Modifier.fillMaxWidth().weight(1f), label = "Note · plain text or Markdown", minLines = 8)
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = { vm.edit { it.copy(pinned = !it.pinned) } }) { Text(if (editor.note.pinned) "Unpin" else "Pin") }
                TextButton(onClick = { vm.edit { it.copy(archived = !it.archived) } }) { Text(if (editor.note.archived) "Restore" else "Archive") }
                TextButton(onClick = { contextNote = editor.note }, enabled = editor.saveStatus == SaveStatus.SAVED) { Text("Use in chat") }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
    state.pendingDelete?.let { note -> ConfirmationSheet("Delete local note?", "Delete “${note.title}” and its local revision history from this phone. This cannot be undone and does not delete a server copy.", vm::delete, { vm.askDelete(null) }, confirmLabel = "Delete locally", destructive = true) }
    if (discard) ConfirmationSheet("Discard unsaved writing?", "Changes that have not been saved will be lost. Copy them first if you need to keep them.", { vm.discardEditor(); discard = false }, { discard = false }, confirmLabel = "Discard", destructive = true)
    if (useLatest) ConfirmationSheet("Use the latest revision?", "This replaces the writing in your editor. Save your version as a separate copy first if you want to keep both.", { vm.useLatestRevision(); useLatest = false }, { useLatest = false }, confirmLabel = "Use latest", destructive = true)
    contextNote?.let { note -> AlertDialog(onDismissRequest = { contextNote = null }, title = { Text("1 note selected") }, text = { Column(Modifier.verticalScroll(rememberScrollState())) { Text(note.title); Text(note.body); Spacer(Modifier.height(12.dp)); Text("Only this note will be added to the chat draft. Review the destination before sending.") } }, confirmButton = { TextButton(onClick = { onSelectContext(RecordRef(RecordKind.NOTE, note.id)); contextNote = null }) { Text("Add to draft") } }, dismissButton = { TextButton(onClick = { contextNote = null }) { Text("Cancel") } }) }
}

@Composable
fun NotePreview(body: String, modifier: Modifier = Modifier) {
    val blocks = remember(body) { parseMarkdown(body) }
    SelectionContainer(modifier) {
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
            items(blocks.size) { index -> when (val block = blocks[index]) {
                is MarkdownBlock.Heading -> Text(block.text, style = if (block.level == 1) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium)
                is MarkdownBlock.Paragraph -> Text(block.text)
                is MarkdownBlock.Bullet -> Text("• ${block.text}")
                is MarkdownBlock.Code -> Surface(color = MaterialTheme.colorScheme.surfaceVariant) { Text(block.text, Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(12.dp), fontFamily = FontFamily.Monospace) }
            } }
        }
    }
}
