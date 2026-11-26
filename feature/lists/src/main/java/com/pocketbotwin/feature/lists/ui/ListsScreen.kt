package com.pocketbotwin.feature.lists.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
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
import com.pocketbotwin.core.contracts.ListsRepository
import com.pocketbotwin.core.designsystem.*
import com.pocketbotwin.core.model.*

@Composable
fun ListsScreen(repository: ListsRepository, selectedRecordId: RecordId? = null, onSelectContext: (RecordRef) -> Unit = {}, modifier: Modifier = Modifier) {
    val vm: ListsViewModel = viewModel(key = "lists-${System.identityHashCode(repository)}", factory = object : ViewModelProvider.Factory { @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>): T = ListsViewModel(repository) as T })
    val state by vm.state.collectAsStateWithLifecycle()
    var listSearch by rememberSaveable { mutableStateOf("") }
    var itemSearch by rememberSaveable { mutableStateOf("") }
    var archived by rememberSaveable { mutableStateOf(false) }
    var completion by rememberSaveable { mutableStateOf("All") }
    var contextReview by remember { mutableStateOf(false) }
    val selected = state.lists.firstOrNull { it.id == state.selected }
    LaunchedEffect(selectedRecordId) { selectedRecordId?.let(vm::open) }
    BackHandler(state.listEditor != null || state.itemEditor != null || selected != null) { when { state.itemEditor != null -> vm.dismissItemEditor(); state.listEditor != null -> vm.dismissListEditor(); else -> vm.closeList() } }
    Column(modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeader("LISTS", selected?.title ?: "Small steps, kept locally")
        state.error?.let { InlineError(it, vm::retry) }
        if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (selected == null) {
            TerminalTextField(listSearch, { listSearch = it }, Modifier.fillMaxWidth(), label = "Search lists", singleLine = true)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(archived, onClick = { archived = !archived }, label = { Text(if (archived) "Archived" else "Active") })
                Button(onClick = { vm.editList() }) { Text("New list") }
            }
            val shown = state.lists.filter { it.archived == archived && (listSearch.isBlank() || it.title.contains(listSearch, true)) }
            if (!state.loading && shown.isEmpty()) EmptyState(if (listSearch.isNotBlank()) "No matching lists" else if (archived) "No archived lists" else "Make room for your next step", "Create a list for errands, ideas, or a project.", if (archived) null else "Create list", if (archived) null else ({ vm.editList() }))
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                itemsIndexed(shown, key = { _, item -> item.id.value }) { _, list -> ClippedPanel(Modifier.fillMaxWidth(), onClick = { vm.open(list.id) }) {
                    Text(list.title, style = MaterialTheme.typography.titleMedium)
                    Text(if (list.archived) "Archived · retained on this phone" else "Local checklist", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { vm.open(list.id) }) { Text("Open list") }
                } }
            }
        } else {
            val shown = state.items.filter { (completion == "All" || (completion == "Done") == it.completed) && (itemSearch.isBlank() || it.title.contains(itemSearch, true) || it.notes.contains(itemSearch, true)) }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                item { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = vm::closeList) { Text("Back") }
                TextButton(onClick = { vm.editList(selected) }, enabled = !state.busy) { Text("Rename") }
                TextButton(onClick = { vm.archive(selected) }, enabled = !state.busy) { Text(if (selected.archived) "Restore" else "Archive") }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = { contextReview = true }) { Text("Use in chat") }
                TextButton(onClick = { vm.askDeleteList(selected) }) { Text("Delete list") }
                if (!selected.archived) Button(onClick = { vm.editItem() }) { Text("Add") }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) { listOf("All", "Open", "Done").forEach { mode -> FilterChip(completion == mode, { completion = mode }, label = { Text(mode) }) } }
            TerminalTextField(itemSearch, { itemSearch = it }, Modifier.fillMaxWidth(), label = "Search items", singleLine = true)
            Text("${state.items.count { it.completed }} of ${state.items.size} completed", style = MaterialTheme.typography.labelMedium)
            if (shown.isEmpty()) Text(if (state.items.isEmpty()) "No items yet. Add your first step." else "No items match this filter.")
                } }
                itemsIndexed(shown, key = { _, item -> item.id.value }) { _, item ->
                    val actualIndex = state.items.indexOfFirst { it.id == item.id }
                    ClippedPanel(Modifier.fillMaxWidth(), contentPadding = PaddingValues(10.dp)) {
                        Row {
                            Checkbox(item.completed, { vm.setCompleted(item, it) }, enabled = !state.busy && !selected.archived)
                            Column(Modifier.weight(1f).padding(top = 10.dp)) { Text(item.title, style = MaterialTheme.typography.bodyLarge); item.dueDate?.let { Text("Due $it", style = MaterialTheme.typography.bodySmall) }; if (item.notes.isNotBlank()) Text(item.notes, maxLines = 2, style = MaterialTheme.typography.bodySmall) }
                        }
                        if (!selected.archived) {
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                TextButton(onClick = { vm.editItem(item) }, enabled = !state.busy) { Text("Edit") }
                                TextButton(onClick = { vm.move(item, -1) }, enabled = !state.busy && actualIndex > 0) { Text("Up") }
                                TextButton(onClick = { vm.move(item, 1) }, enabled = !state.busy && actualIndex < state.items.lastIndex) { Text("Down") }
                            }
                            TextButton(onClick = { vm.askDeleteItem(item) }, enabled = !state.busy) { Text("Delete item") }
                        }
                    }
                }
            }
        }
    }
    state.listEditor?.let { editor -> AlertDialog(onDismissRequest = vm::dismissListEditor, title = { Text(if (editor.original == null) "New list" else "Rename list") }, text = { Column { TerminalTextField(editor.title, vm::updateListTitle, label = "List title", singleLine = true); editor.error?.let { InlineError(it) } } }, confirmButton = { TextButton(onClick = vm::saveList, enabled = !state.busy) { Text("Save") } }, dismissButton = { TextButton(onClick = vm::dismissListEditor, enabled = !state.busy) { Text("Cancel") } }) }
    state.itemEditor?.let { editor -> AlertDialog(onDismissRequest = vm::dismissItemEditor, title = { Text(if (editor.original == null) "New item" else "Edit item") }, text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TerminalTextField(editor.title, { value -> vm.updateItem { it.copy(title = value) } }, label = "Item", singleLine = true)
        TerminalTextField(editor.dueDate, { value -> vm.updateItem { it.copy(dueDate = value) } }, label = "Due date · YYYY-MM-DD · optional", singleLine = true)
        TerminalTextField(editor.notes, { value -> vm.updateItem { it.copy(notes = value) } }, label = "Notes", minLines = 3)
        editor.error?.let { InlineError(it) }
    } }, confirmButton = { TextButton(onClick = vm::saveItem, enabled = !state.busy) { Text("Save") } }, dismissButton = { TextButton(onClick = vm::dismissItemEditor, enabled = !state.busy) { Text("Cancel") } }) }
    state.deleteList?.let { list -> ConfirmationSheet("Delete local list?", "Delete “${list.title}” and all ${state.items.size} items from this phone. This cannot be undone and does not delete a server copy.", vm::deleteList, { vm.askDeleteList(null) }, confirmLabel = "Delete locally", destructive = true) }
    state.deleteItem?.let { item -> ConfirmationSheet("Delete local item?", "Delete “${item.title}” from this list on this phone. This cannot be undone.", vm::deleteItem, { vm.askDeleteItem(null) }, confirmLabel = "Delete item", destructive = true) }
    if (contextReview && selected != null) AlertDialog(onDismissRequest = { contextReview = false }, title = { Text("1 list selected · ${state.items.size} items") }, text = { Column(Modifier.verticalScroll(rememberScrollState())) { Text(selected.title); state.items.forEach { Text("${if (it.completed) "✓" else "○"} ${it.title}") }; Text("Only this list will be added to the chat draft. Review the destination before sending.") } }, confirmButton = { TextButton(onClick = { onSelectContext(RecordRef(RecordKind.TASK_LIST, selected.id)); contextReview = false }) { Text("Add to draft") } }, dismissButton = { TextButton(onClick = { contextReview = false }) { Text("Cancel") } })
}
