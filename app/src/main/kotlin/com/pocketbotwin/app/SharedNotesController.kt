package com.pocketbotwin.app

import android.content.Context
import android.util.AtomicFile
import com.pocketbotwin.adapter.v2.*
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.io.File
import java.util.UUID

@Serializable private data class NoteReceipt(val key: String, val operation: String, val digest: String, val state: NoteWriteState, val uncertainRequest: JsonObject? = null)
@Serializable private data class NotesDisk(val configuration: ScheduleConfiguration? = null, val notes: List<SharedNote> = emptyList(),
    val filter: SharedNoteFilter = SharedNoteFilter(), val draft: SharedNoteDraft? = null, val pending: NoteWrite? = null, val receipts: List<NoteReceipt> = emptyList())

class SharedNotesController(context: Context, private val secrets: SecretStore, private val transport: HttpTransport = SafeHttpTransport()) : SharedNotesService {
    private val file = AtomicFile(File(context.filesDir, "shared-notes/state.json"))
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var broken = false
    private var disk = try { if(file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()) json.decodeFromString<NotesDisk>(file.readFully().decodeToString()) else NotesDisk() }
        catch (_: Exception) { broken = true; NotesDisk() }
    private val mutable = MutableStateFlow(SharedNotesState(disk.configuration != null, filter = disk.filter, notes = disk.notes,
        draft = disk.draft, detail = disk.draft?.base, pending = disk.pending,
        message = if(broken) "Saved Notes state is unreadable. It has not been reset." else if(unresolved()) "A saved Notes write needs review before another change." else null))
    override val state = mutable.asStateFlow()
    fun configuration() = disk.configuration
    private fun unresolved() = disk.pending?.state in setOf(NoteWriteState.PREPARED, NoteWriteState.SENDING, NoteWriteState.UNCERTAIN)
    private fun dirty() = mutable.value.draft?.let { it.base == null || it.values != it.base?.values } == true
    private fun adapter(c: ScheduleConfiguration = requireNotNull(disk.configuration)) = V2NotesAdapter(V2ScheduleConnection(c.endpoint, c.readSecret, c.writeSecret), transport, secrets)
    private fun archive() = (disk.receipts + listOfNotNull(disk.pending?.let { p -> NoteReceipt(p.key, p.operation,
        java.security.MessageDigest.getInstance("SHA-256").digest(p.payload.toString().toByteArray()).joinToString("") { "%02x".format(it) }, p.state,
        if(unresolved()) p.payload else null) })).takeLast(200)
    private suspend fun persist(value: NotesDisk) = withContext(Dispatchers.IO + NonCancellable) {
        check(!broken); file.baseFile.parentFile!!.mkdirs(); val out = file.startWrite()
        try { out.write(json.encodeToString(value).toByteArray()); file.finishWrite(out) } catch(e: Exception) { file.failWrite(out); throw e }
        disk = value
        mutable.update { it.copy(configured = value.configuration != null, notes = value.notes, filter = value.filter, pending = value.pending, draftSaved = it.draft == value.draft) }
    }
    private suspend fun setDraft(draft: SharedNoteDraft?) {
        persist(disk.copy(draft = draft)); mutable.update { it.copy(draft = draft, detail = draft?.base, draftSaved = true) }
    }
    private suspend fun action(block: suspend () -> Outcome<Unit>): Outcome<Unit> = mutex.withLock {
        if(broken) return@withLock Outcome.Unsupported("Restore unreadable Notes storage before making changes")
        mutable.update { it.copy(busy = true, message = null) }
        try {
            val r = block()
            when(r) { is Outcome.Failure -> mutable.update { it.copy(message = r.error.userMessage) }; is Outcome.Unsupported -> mutable.update { it.copy(message = r.reason) }; else -> Unit }
            r
        } catch(e: CancellationException) { withContext(NonCancellable) { uncertain() }; throw e }
        catch (_: Exception) { uncertain(); Outcome.Failure(AppError("notes", "operation", "UNCONFIRMED", "The operation could not be confirmed. Your draft and saved request are retained.")).also { r -> mutable.update { it.copy(message = r.error.userMessage) } } }
        finally { mutable.update { it.copy(busy = false) } }
    }
    private suspend fun uncertain() {
        disk.pending?.takeIf { it.state == NoteWriteState.SENDING }?.let { p ->
            try { persist(disk.copy(pending = p.copy(state = NoteWriteState.UNCERTAIN))) } catch (_: Exception) { }
        }
    }
    suspend fun configure(endpointText: String, readKey: String, writeKey: String = ""): Outcome<Unit> = action {
        if(unresolved() || dirty()) return@action Outcome.Unsupported("Save or discard the draft and review any pending write before changing connection")
        val endpoint = EndpointPolicy.validate(endpointText.trim()).valueOrNull() ?: return@action Outcome.Unsupported("Enter a valid HTTPS base URL")
        if(readKey.isBlank()) return@action Outcome.Unsupported("Enter the API key")
        val r = SecretRef(UUID.randomUUID().toString()); val w = if(writeKey.isBlank()) r else SecretRef(UUID.randomUUID().toString())
        suspend fun store(ref: SecretRef, value: String) = SecretMaterial(value.toByteArray()).use { secrets.store(CredentialBinding(ref, V2NotesAdapter.PROTOCOL, endpoint), it) }
        val sr = store(r, readKey); if(sr !is Outcome.Success) return@action sr
        if(w != r) { val sw = store(w, writeKey); if(sw !is Outcome.Success) { secrets.delete(r); return@action sw } }
        val c = ScheduleConfiguration(endpoint, r, w)
        var saved = false
        try {
            val cap = adapter(c).dispatch("capabilities")
            if(cap !is Outcome.Success || (cap.value as? JsonObject)?.get("local") != JsonPrimitive(true)) return@action Outcome.Unsupported("This endpoint did not confirm shared Notes support")
            val old = disk.configuration
            persist(if(old?.endpoint == endpoint) disk.copy(configuration = c) else NotesDisk(configuration = c, receipts = archive()))
            if(old?.endpoint != endpoint) mutable.update { it.copy(draft = null, detail = null) }
            saved = true
            old?.let { secrets.delete(it.readSecret); if(it.writeSecret != it.readSecret) secrets.delete(it.writeSecret) }
            mutable.update { it.copy(message = "Notes connection saved; read access verified.") }
            Outcome.Success(Unit)
        } finally { if(!saved) { secrets.delete(r); if(w != r) secrets.delete(w) } }
    }
    suspend fun useScheduleConnection(c: ScheduleConfiguration): Outcome<Unit> {
        suspend fun read(ref: SecretRef) = secrets.read(CredentialBinding(ref, V2ScheduleAdapter.PROTOCOL, c.endpoint))
        val r = read(c.readSecret); if(r !is Outcome.Success) return Outcome.Unsupported("Re-enter the V2 key in Notes connection")
        return r.value.use { rm ->
            if(c.writeSecret == c.readSecret) configure(c.endpoint.origin + c.endpoint.pathScope, rm.bytes.toString(Charsets.UTF_8))
            else { val w = read(c.writeSecret); if(w !is Outcome.Success) return@use Outcome.Unsupported("Re-enter the write key in Notes connection")
                w.value.use { wm -> configure(c.endpoint.origin + c.endpoint.pathScope, rm.bytes.toString(Charsets.UTF_8), wm.bytes.toString(Charsets.UTF_8)) } }
        }
    }
    private suspend fun readList(filter: SharedNoteFilter): Outcome<Unit> = when(val r = adapter().list(filter)) {
        is Outcome.Success -> { persist(disk.copy(notes = r.value, filter = filter)); mutable.update { it.copy(cached = false) }; Outcome.Success(Unit) }
        is Outcome.Failure -> r
        is Outcome.Unsupported -> r
    }
    override suspend fun refresh(filter: SharedNoteFilter) = action {
        if(disk.configuration == null) Outcome.Unsupported("Set up Notes connection first") else readList(filter)
    }
    override suspend fun open(id: String) = action {
        if(dirty()) return@action Outcome.Unsupported("Your draft is retained. Save it or explicitly discard it before opening another note.")
        when(val r = adapter().get(id)) {
            is Outcome.Success -> { setDraft(SharedNoteDraft(UUID.randomUUID().toString(), r.value)); Outcome.Success(Unit) }
            is Outcome.Failure -> { val cached = disk.notes.firstOrNull { it.id == id }; if(cached != null) setDraft(SharedNoteDraft(UUID.randomUUID().toString(), cached)); r }
            is Outcome.Unsupported -> r
        }
    }
    override suspend fun newDraft() = action {
        if(dirty()) return@action Outcome.Unsupported("Save or discard the existing draft first")
        setDraft(SharedNoteDraft(UUID.randomUUID().toString())); Outcome.Success(Unit)
    }
    override fun edit(values: SharedNoteValues) {
        if(broken || mutable.value.busy || mutable.value.draft == null) return
        mutable.update { it.copy(draft = it.draft?.copy(values = values), draftSaved = false) }
        scope.launch { mutex.withLock {
            try { persist(disk.copy(draft = mutable.value.draft)) } catch (_: Exception) { mutable.update { it.copy(draftSaved = false, message = "Draft is in memory but could not be saved on this device. Keep the editor open and retry.") } }
        } }
    }
    override suspend fun checkpoint() = action { persist(disk.copy(draft = mutable.value.draft)); Outcome.Success(Unit) }
    override suspend fun discardDraft() = action {
        if(unresolved()) return@action Outcome.Unsupported("Review the pending write before discarding its draft")
        setDraft(null); Outcome.Success(Unit)
    }
    override suspend fun save() = action {
        val draft = mutable.value.draft ?: return@action Outcome.Unsupported("Open a note first")
        draft.values.validation()?.let { return@action Outcome.Unsupported(it) }
        if(draft.base?.trashed == true) return@action Outcome.Unsupported("Restore this note before editing it")
        persist(disk.copy(draft = draft))
        mutate(if(draft.base == null) "createNote" else "updateNote", V2NotesAdapter.save(draft.values, draft.base), draft.identity)
    }
    override suspend fun change(operation: String, note: SharedNote, value: Boolean?) = action {
        if(operation !in setOf("setPinned", "setArchived", "trashNote", "restoreNote")) return@action Outcome.Unsupported("Unsupported Notes action")
        if(dirty()) return@action Outcome.Unsupported("Save or discard the edited text before changing note status")
        mutate(operation, V2NotesAdapter.change(note, value))
    }
    override suspend fun status(id: String) = action {
        when(val r = adapter().get(id, true)) {
            is Outcome.Success -> { mutable.update { it.copy(detail = r.value) }; Outcome.Success(Unit) }
            is Outcome.Failure -> r
            is Outcome.Unsupported -> r
        }
    }
    override suspend fun retrySync(id: String, channel: String) = action {
        if(channel !in setOf("backup", "memory")) return@action Outcome.Unsupported("Unknown delivery channel")
        mutate("retrySync", JsonObject(V2NotesAdapter.identity(id) + ("channel" to JsonPrimitive(channel))))
    }
    override suspend fun importFromPi() = action {
        if(dirty()) return@action Outcome.Unsupported("Save or discard the draft before importing backup notes")
        mutate("refreshFromPi", buildJsonObject {})
    }
    private suspend fun mutate(op: String, payload: JsonObject, draftIdentity: String? = null): Outcome<Unit> {
        if(unresolved()) return Outcome.Unsupported("Review the saved Notes write before sending another change")
        if(disk.configuration == null) return Outcome.Unsupported("Set up Notes connection first")
        persist(disk.copy(pending = NoteWrite(UUID.randomUUID().toString(), op, payload, draftIdentity = draftIdentity), receipts = archive(), draft = mutable.value.draft))
        return sendPending()
    }
    private suspend fun sendPending(): Outcome<Unit> {
        val p = requireNotNull(disk.pending)
        persist(disk.copy(pending = p.copy(state = NoteWriteState.SENDING)))
        when(val r = adapter().dispatch(p.operation, p.payload, p.key)) {
            is Outcome.Success -> {
                val result = r.value
                // Delivery channels are independent of the authoritative Notes save.
                val partial = (result as? JsonObject)?.let { obj -> V2ScheduleAdapter.requiresReview(JsonObject(obj.filterKeys { it in setOf("ok", "status", "state", "outcome", "code") })) } ?: false
                if(partial) { persist(disk.copy(pending = p.copy(state = NoteWriteState.UNCERTAIN, result = result))); return Outcome.Unsupported("The backend reported an incomplete change. Review the saved request before retrying.") }
                val canonical = if(p.operation in setOf("createNote", "updateNote", "setPinned", "setArchived", "trashNote", "restoreNote")) {
                    V2NotesAdapter.parseNote(result.jsonObject).also { note ->
                        p.payload["id"]?.let { require(note.id == it.jsonPrimitive.content) }
                        p.payload["expectedRevision"]?.let { require(note.revision > it.jsonPrimitive.long) }
                    }
                } else null
                val draft = mutable.value.draft
                val updatedDraft = if(canonical != null && draft != null && (p.draftIdentity == draft.identity || (p.draftIdentity == null && draft.base?.id == canonical.id && draft.values == draft.base?.values))) {
                    draft.copy(base = canonical, values = if(p.draftIdentity == draft.identity && json.encodeToJsonElement(draft.values) != p.payload["values"]) draft.values else canonical.values)
                } else draft
                persist(disk.copy(pending = p.copy(state = NoteWriteState.SUCCEEDED, result = result), draft = updatedDraft))
                mutable.update { it.copy(draft = updatedDraft, draftSaved = true, detail = canonical ?: it.detail) }
                val refreshed = readList(disk.filter)
                mutable.update { it.copy(message = if(refreshed is Outcome.Success) "Saved to shared Notes. Backup and memory delivery run separately." else "Saved to shared Notes, but refreshing failed. Do not repeat the write; refresh the list.") }
                return Outcome.Success(Unit)
            }
            is Outcome.Failure -> {
                val rejected = r.error.code in setOf("AUTH_REJECTED", "KEY_UNAVAILABLE", "INVALID_KEY", "CREDENTIAL_SCOPE", "CONFLICT", "VALIDATION")
                persist(disk.copy(pending = p.copy(state = if(rejected) NoteWriteState.REJECTED else NoteWriteState.UNCERTAIN, message = r.error.userMessage)))
                return r
            }
            is Outcome.Unsupported -> return r
        }
    }
    override suspend fun retryPending() = action { if(!unresolved()) Outcome.Unsupported("No uncertain Notes write to retry") else sendPending() }
    override suspend fun acknowledgePending() = action { persist(disk.copy(pending = null, receipts = archive())); Outcome.Success(Unit) }
}
