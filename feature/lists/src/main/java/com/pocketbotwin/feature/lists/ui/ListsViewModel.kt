package com.pocketbotwin.feature.lists.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pocketbotwin.core.contracts.ListsRepository
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.lists.domain.ListValidation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.util.UUID

data class ListEditorState(val original: TaskList? = null, val title: String = "", val error: String? = null)
data class ItemEditorState(val original: ListItem? = null, val title: String = "", val dueDate: String = "", val notes: String = "", val error: String? = null)
data class ListsUiState(val lists: List<TaskList> = emptyList(), val items: List<ListItem> = emptyList(), val selected: RecordId? = null, val loading: Boolean = true, val error: String? = null, val listEditor: ListEditorState? = null, val itemEditor: ItemEditorState? = null, val deleteList: TaskList? = null, val deleteItem: ListItem? = null, val busy: Boolean = false)

class ListsViewModel(private val repository: ListsRepository) : ViewModel() {
    private val mutable = MutableStateFlow(ListsUiState())
    val state = mutable.asStateFlow()
    private var listJob: Job? = null
    private var itemJob: Job? = null
    init { retry() }
    fun retry() {
        listJob?.cancel(); mutable.update { it.copy(loading = true, error = null) }
        listJob = viewModelScope.launch { repository.observeLists().catch { e -> if (e is CancellationException) throw e; mutable.update { it.copy(loading = false, error = "Lists cannot read its local store. Retry to reopen it; no data has been reset.") } }.collect { values -> mutable.update { it.copy(lists = values, loading = false) } } }
        mutable.value.selected?.let(::open)
    }
    fun open(id: RecordId) {
        itemJob?.cancel(); mutable.update { it.copy(selected = id, items = emptyList(), error = null) }
        itemJob = viewModelScope.launch {
            try {
                if (repository.getList(id) == null) { mutable.update { it.copy(selected = null, error = "This list is no longer available locally.") }; return@launch }
                repository.observeItems(id).catch { e -> if (e is CancellationException) throw e; mutable.update { it.copy(error = "The items could not be read. Retry to reopen this list.") } }.collect { values -> mutable.update { it.copy(items = values) } }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { mutable.update { it.copy(error = "This list could not be opened. Retry without leaving Lists.") } }
        }
    }
    fun closeList() { itemJob?.cancel(); mutable.update { it.copy(selected = null, items = emptyList()) } }
    fun editList(list: TaskList? = null) { mutable.update { it.copy(listEditor = ListEditorState(list, list?.title.orEmpty())) } }
    fun updateListTitle(value: String) { if (mutable.value.busy) return; mutable.update { it.copy(listEditor = it.listEditor?.copy(title = value, error = null)) } }
    fun dismissListEditor() { if (!mutable.value.busy) mutable.update { it.copy(listEditor = null) } }
    fun editItem(item: ListItem? = null) { mutable.update { it.copy(itemEditor = ItemEditorState(item, item?.title.orEmpty(), item?.dueDate.orEmpty(), item?.notes.orEmpty())) } }
    fun updateItem(change: (ItemEditorState) -> ItemEditorState) { if (mutable.value.busy) return; mutable.update { it.copy(itemEditor = it.itemEditor?.let(change)?.copy(error = null)) } }
    fun dismissItemEditor() { if (!mutable.value.busy) mutable.update { it.copy(itemEditor = null) } }
    fun askDeleteList(list: TaskList?) { mutable.update { it.copy(deleteList = list) } }
    fun askDeleteItem(item: ListItem?) { mutable.update { it.copy(deleteItem = item) } }
    fun saveList() {
        val editor = mutable.value.listEditor ?: return
        ListValidation.titleError(editor.title)?.let { message -> mutable.update { it.copy(listEditor = editor.copy(error = message)) }; return }
        val value = (editor.original ?: TaskList(RecordId(UUID.randomUUID().toString()), editor.title)).copy(title = editor.title.trim())
        operation { when (val result = repository.saveList(value, editor.original?.revision ?: 0)) { is WriteResult.Saved -> { mutable.update { it.copy(listEditor = null) }; open(result.value.id) }; else -> mutable.update { it.copy(listEditor = it.listEditor?.copy(error = result.message())) } } }
    }
    fun saveItem() {
        val editor = mutable.value.itemEditor ?: return
        val listId = mutable.value.selected ?: return
        val issue = ListValidation.titleError(editor.title) ?: ListValidation.dueDateError(editor.dueDate)
        if (issue != null) { mutable.update { it.copy(itemEditor = editor.copy(error = issue)) }; return }
        val value = (editor.original ?: ListItem(RecordId(UUID.randomUUID().toString()), listId, editor.title)).copy(title = editor.title.trim(), dueDate = editor.dueDate.trim().ifBlank { null }, notes = editor.notes)
        operation { when (val result = repository.saveItem(value, editor.original?.revision ?: 0)) { is WriteResult.Saved -> mutable.update { it.copy(itemEditor = null) }; else -> mutable.update { it.copy(itemEditor = it.itemEditor?.copy(error = result.message())) } } }
    }
    fun setCompleted(item: ListItem, value: Boolean) = operation { val result = repository.saveItem(item.copy(completed = value), item.revision); if (result !is WriteResult.Saved) mutable.update { it.copy(error = result.message()) } }
    fun archive(list: TaskList) = operation { val result = repository.saveList(list.copy(archived = !list.archived), list.revision); if (result !is WriteResult.Saved) mutable.update { it.copy(error = result.message()) } }
    fun move(item: ListItem, delta: Int) {
        val items = mutable.value.items
        val index = items.indexOfFirst { it.id == item.id }
        if (index !in items.indices || index + delta !in items.indices) return
        val ids = ListValidation.move(items, index, index + delta).map { it.id }
        operation { val result = repository.reorder(item.listId, ids, items.associate { it.id to it.revision }); if (result !is WriteResult.Saved) mutable.update { it.copy(error = result.message()) } }
    }
    fun deleteList() {
        val value = mutable.value.deleteList ?: return
        operation { val result = repository.deleteList(value.id, value.revision); if (result is WriteResult.Saved) { closeList(); mutable.update { it.copy(deleteList = null) } } else mutable.update { it.copy(error = result.message(), deleteList = null) } }
    }
    fun deleteItem() {
        val value = mutable.value.deleteItem ?: return
        operation { val result = repository.deleteItem(value.id, value.revision); mutable.update { it.copy(deleteItem = null, error = if (result is WriteResult.Saved) null else result.message()) } }
    }
    private fun operation(block: suspend () -> Unit) { if (mutable.value.busy) return; mutable.update { it.copy(busy = true, error = null) }; viewModelScope.launch { try { block() } catch (e: CancellationException) { throw e } catch (_: Exception) { mutable.update { it.copy(error = "The change could not be saved. Proposed edits remain in the editor; retry or copy them.") } } finally { mutable.update { it.copy(busy = false) } } } }
    private fun WriteResult<*>.message(): String = when (this) { is WriteResult.Conflict -> "This record changed. Your proposed edit is kept; reopen it to review the latest version before applying changes."; is WriteResult.Rejected -> issues.joinToString("\n") { it.message }; is WriteResult.Failed -> error.userMessage; WriteResult.Missing -> "This local record was removed. Your proposed changes have not been saved."; is WriteResult.Saved -> "Saved" }
}
