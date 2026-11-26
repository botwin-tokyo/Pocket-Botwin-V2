package com.pocketbotwin.feature.contacts.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pocketbotwin.core.contracts.ContactsRepository
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.contacts.domain.ContactValidation
import com.pocketbotwin.feature.contacts.domain.ContactImportHistory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.util.UUID

data class ContactEditorState(val original: Contact? = null, val name: String = "", val phones: String = "", val emails: String = "", val organization: String = "", val notes: String = "", val sourceLinks: List<ContactSourceLink> = emptyList(), val imported: Boolean = false, val error: String? = null, val phoneLabels: List<ContactField> = emptyList(), val emailLabels: List<ContactField> = emptyList())
data class ContactsUiState(val contacts: List<Contact> = emptyList(), val loading: Boolean = true, val error: String? = null, val editor: ContactEditorState? = null, val detail: Contact? = null, val importReview: Contact? = null, val pendingDelete: Contact? = null, val busy: Boolean = false, val undoImport: Contact? = null)

class ContactsViewModel(private val repository: ContactsRepository) : ViewModel() {
    private val mutable = MutableStateFlow(ContactsUiState())
    val state = mutable.asStateFlow()
    private var observation: Job? = null
    init { retry() }
    fun retry() {
        observation?.cancel(); mutable.update { it.copy(loading = true, error = null) }
        observation = viewModelScope.launch { repository.observeContacts().catch { error -> if (error is CancellationException) throw error; mutable.update { it.copy(loading = false, error = "Contacts cannot read its local store. Retry to reopen it; no data has been reset.") } }.collect { contacts -> mutable.update { state -> state.copy(contacts = contacts, loading = false, detail = state.detail?.let { detail -> contacts.firstOrNull { it.id == detail.id } }) } } }
    }
    fun open(id: RecordId) { viewModelScope.launch { try { val contact = repository.get(id); val previous = if (contact != null) (repository as? ContactImportHistory)?.previousImport(id) else null; mutable.update { it.copy(detail = contact, undoImport = previous, error = if (contact == null) "This contact is no longer available locally." else null) } } catch (e: CancellationException) { throw e } catch (_: Exception) { mutable.update { it.copy(error = "This contact could not be opened. Retry without leaving Contacts.") } } } }
    fun closeDetail() { mutable.update { it.copy(detail = null, undoImport = null) } }
    fun restorePreviousImport() {
        val detail = mutable.value.detail ?: return
        val history = repository as? ContactImportHistory ?: return
        operation { when (val result = history.restorePreviousImport(detail.id, detail.revision)) {
            is WriteResult.Saved -> mutable.update { it.copy(detail = result.value, undoImport = null) }
            else -> mutable.update { it.copy(error = result.message()) }
        } }
    }
    fun edit(contact: Contact? = null) { mutable.update { it.copy(editor = ContactEditorState(contact, contact?.displayName.orEmpty(), contact?.phones?.joinToString("\n") { field -> field.value }.orEmpty(), contact?.emails?.joinToString("\n") { field -> field.value }.orEmpty(), contact?.organization.orEmpty(), contact?.notes.orEmpty(), contact?.sourceLinks.orEmpty())) } }
    fun update(change: (ContactEditorState) -> ContactEditorState) { if (mutable.value.busy) return; mutable.update { it.copy(editor = it.editor?.let(change)?.copy(error = null)) } }
    fun dismissEditor() { if (!mutable.value.busy) mutable.update { it.copy(editor = null) } }
    fun reviewImport(contact: Contact) { mutable.update { it.copy(importReview = contact) } }
    fun dismissImport() { mutable.update { it.copy(importReview = null) } }
    fun importAsNew() {
        val imported = mutable.value.importReview ?: return
        mutable.update { it.copy(importReview = null, editor = ContactEditorState(name = imported.displayName, phones = imported.phones.joinToString("\n") { field -> field.value }, emails = imported.emails.joinToString("\n") { field -> field.value }, organization = imported.organization, notes = imported.notes, sourceLinks = imported.sourceLinks, imported = true, phoneLabels=imported.phones, emailLabels=imported.emails)) }
    }
    fun mergeInto(existing: Contact) {
        val imported = mutable.value.importReview ?: return
        val phones = (existing.phones + imported.phones).distinctBy { ContactValidation.normalizePhone(it.value) }
        val emails = (existing.emails + imported.emails).distinctBy { ContactValidation.normalizeEmail(it.value) }
        val notes = listOf(existing.notes, imported.notes.takeIf { it.isNotBlank() && it != existing.notes }?.let { "Imported notes:\n$it" }.orEmpty()).filter(String::isNotBlank).joinToString("\n\n")
        mutable.update { it.copy(importReview = null, editor = ContactEditorState(existing, existing.displayName, phones.joinToString("\n") { field -> field.value }, emails.joinToString("\n") { field -> field.value }, existing.organization.ifBlank { imported.organization }, notes, (existing.sourceLinks + imported.sourceLinks).distinctBy { link -> link.provider to link.lookupKey }, imported = true, phoneLabels=phones, emailLabels=emails)) }
    }
    fun save() {
        val editor = mutable.value.editor ?: return
        val phones = ContactValidation.splitValues(editor.phones)
        val emails = ContactValidation.splitValues(editor.emails)
        ContactValidation.error(editor.name, phones, emails, editor.notes)?.let { message -> mutable.update { it.copy(editor = editor.copy(error = message)) }; return }
        fun fields(values: List<String>, previous: List<ContactField>) = values.map { value -> ContactField(value, previous.firstOrNull { it.value == value }?.label.orEmpty()) }
        val value = (editor.original ?: Contact(RecordId(UUID.randomUUID().toString()), editor.name)).copy(displayName = editor.name.trim(), phones = fields(phones, editor.original?.phones.orEmpty()+editor.phoneLabels), emails = fields(emails, editor.original?.emails.orEmpty()+editor.emailLabels), organization = editor.organization.trim(), notes = editor.notes, sourceLinks = editor.sourceLinks)
        operation { when (val result = if (editor.imported && repository is ContactImportHistory) repository.saveReviewedImport(value, editor.original?.revision ?: 0) else repository.save(value, editor.original?.revision ?: 0)) { is WriteResult.Saved -> mutable.update { it.copy(editor = null, detail = result.value, undoImport = if (editor.imported) editor.original else null) }; else -> mutable.update { it.copy(editor = it.editor?.copy(error = result.message())) } } }
    }
    fun askDelete(contact: Contact?) { mutable.update { it.copy(pendingDelete = contact) } }
    fun delete() { val value = mutable.value.pendingDelete ?: return; operation { val result = repository.delete(value.id, value.revision); mutable.update { it.copy(pendingDelete = null, detail = if (result is WriteResult.Saved) null else it.detail, error = if (result is WriteResult.Saved) null else result.message()) } } }
    fun archive(contact: Contact) = operation { val result = repository.save(contact.copy(archived = !contact.archived), contact.revision); if (result !is WriteResult.Saved) mutable.update { it.copy(error = result.message()) } }
    private fun operation(block: suspend () -> Unit) { if (mutable.value.busy) return; mutable.update { it.copy(busy = true, error = null) }; viewModelScope.launch { try { block() } catch (e: CancellationException) { throw e } catch (_: Exception) { mutable.update { it.copy(error = "The contact could not be saved. Proposed changes remain in the editor; retry or copy them.") } } finally { mutable.update { it.copy(busy = false) } } } }
    private fun WriteResult<*>.message(): String = when (this) { is WriteResult.Conflict -> "This contact changed. Your proposed edit is kept; reopen it to review the latest version before applying changes."; is WriteResult.Rejected -> issues.joinToString("\n") { it.message }; is WriteResult.Failed -> error.userMessage; WriteResult.Missing -> "The original contact was removed. Copy your proposed changes into a new contact."; is WriteResult.Saved -> "Saved" }
}
