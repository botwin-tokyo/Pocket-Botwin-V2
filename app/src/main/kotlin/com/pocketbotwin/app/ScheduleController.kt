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

@Serializable data class ScheduleConfiguration(val endpoint: EndpointIdentity, val readSecret: SecretRef, val writeSecret: SecretRef)
@Serializable private data class ScheduleReceipt(val key: String, val operation: String, val payloadHash: String,
    val state: ScheduleMutationState, val message: String, val uncertainRequest: JsonObject? = null)
@Serializable private data class ScheduleDiskState(val configuration: ScheduleConfiguration? = null,
    val window: ScheduleWindow? = null, val day: ScheduleDay? = null, val pending: ScheduleMutation? = null,
    val receipts: List<ScheduleReceipt> = emptyList(), val standaloneAlarms: List<ScheduleAlarm> = emptyList())

/** Owns durable intents and cached projections. Reads never replay mutations. */
class ScheduleController(context: Context, private val secrets: SecretStore, private val transport: HttpTransport = SafeHttpTransport()) : ScheduleService {
    private val file = AtomicFile(File(context.filesDir, "shared-schedule/state.json"))
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val mutex = Mutex()
    private var storageError = false
    private var disk = try {
        if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()) json.decodeFromString<ScheduleDiskState>(file.readFully().decodeToString()) else ScheduleDiskState()
    } catch (_: Exception) { storageError = true; ScheduleDiskState() }
    private val mutable = MutableStateFlow(SharedScheduleState(disk.configuration != null, window = disk.window, day = disk.day,
        pending = disk.pending, standaloneAlarms = disk.standaloneAlarms, message = if (storageError) "Saved schedule state is unreadable. It has not been reset." else if (unresolved()) "A saved write needs review. Refresh before retrying or acknowledging its outcome." else null))
    override val state = mutable.asStateFlow()
    fun configuration(): ScheduleConfiguration? = disk.configuration
    private fun adapter(config: ScheduleConfiguration = requireNotNull(disk.configuration)) = V2ScheduleAdapter(V2ScheduleConnection(config.endpoint, config.readSecret, config.writeSecret), transport, secrets)
    private fun receipt(pending: ScheduleMutation) = ScheduleReceipt(pending.key, pending.operation,
        java.security.MessageDigest.getInstance("SHA-256").digest(pending.payload.toString().toByteArray()).joinToString("") { "%02x".format(it) },
        pending.state, pending.message, if (pending.state in setOf(ScheduleMutationState.UNCERTAIN, ScheduleMutationState.SENDING, ScheduleMutationState.PREPARED)) pending.payload else null)
    private fun archive() = (disk.receipts + listOfNotNull(disk.pending?.let(::receipt))).takeLast(200)
    private fun unresolved() = disk.pending?.state in setOf(ScheduleMutationState.PREPARED, ScheduleMutationState.SENDING, ScheduleMutationState.UNCERTAIN)
    private suspend fun persist(value: ScheduleDiskState) = withContext(Dispatchers.IO + NonCancellable) {
        check(!storageError)
        file.baseFile.parentFile!!.mkdirs()
        val output = file.startWrite()
        try { output.write(json.encodeToString(value).toByteArray()); file.finishWrite(output) }
        catch (e: Exception) { file.failWrite(output); throw e }
        disk = value
        mutable.update { it.copy(configured = value.configuration != null, window = value.window, day = value.day, pending = value.pending, standaloneAlarms = value.standaloneAlarms) }
    }
    suspend fun configure(endpointText: String, readKey: String, writeKey: String): Outcome<Unit> = action {
        if (unresolved()) return@action Outcome.Unsupported("Review the pending write before changing its connection")
        val endpoint = EndpointPolicy.validate(endpointText.trim()).valueOrNull() ?: return@action Outcome.Unsupported("Enter an HTTPS base endpoint without query parameters")
        if (readKey.isBlank()) return@action Outcome.Unsupported("Enter the API key; an optional separate write key can be supplied")
        val read = SecretRef(UUID.randomUUID().toString()); val write = if (writeKey.isBlank()) read else SecretRef(UUID.randomUUID().toString())
        val config = ScheduleConfiguration(endpoint, read, write)
        suspend fun save(ref: SecretRef, key: String) = SecretMaterial(key.toByteArray()).use { secrets.store(CredentialBinding(ref, V2ScheduleAdapter.PROTOCOL, endpoint), it) }
        val r = save(read, readKey); if (r !is Outcome.Success) return@action r
        if (write != read) { val w = save(write, writeKey); if (w !is Outcome.Success) { secrets.delete(read); return@action w } }
        val tested = adapter(config).capabilities()
        if (tested !is Outcome.Success || tested.value["calendar"] != JsonPrimitive(true) || tested.value["todos"] != JsonPrimitive(true)) {
            secrets.delete(read); if (write != read) secrets.delete(write)
            return@action if (tested is Outcome.Failure) tested else Outcome.Unsupported("This endpoint did not confirm Calendar and To-do support")
        }
        val old = disk.configuration
        try { persist(if (old?.endpoint == endpoint) disk.copy(configuration = config) else ScheduleDiskState(configuration = config, receipts = archive())) }
        catch (e: Exception) { secrets.delete(read); if (write != read) secrets.delete(write); throw e }
        old?.let { secrets.delete(it.readSecret); if (it.writeSecret != it.readSecret) secrets.delete(it.writeSecret) }
        mutable.update { it.copy(message = "Connection saved; reads verified. Write permission is checked by the backend when an explicit change is sent.", cached = true) }
        Outcome.Success(Unit)
    }
    private suspend fun action(block: suspend () -> Outcome<Unit>): Outcome<Unit> = mutex.withLock {
        if (storageError) return@withLock Outcome.Unsupported("Saved schedule state is unreadable; restore it before making changes")
        mutable.update { it.copy(busy = true, message = null) }
        try {
            val result = block()
            when (result) { is Outcome.Failure -> mutable.update { it.copy(message = result.error.userMessage) }; is Outcome.Unsupported -> mutable.update { it.copy(message = result.reason) }; else -> Unit }
            result
        } catch (e: CancellationException) {
            withContext(NonCancellable) { markUncertain() }; throw e
        } catch (_: Exception) {
            markUncertain()
            Outcome.Failure(AppError("schedule", "operation", "LOCAL_OR_NETWORK_FAILURE", "The operation could not be confirmed. Your cached data and saved request are retained.")).also { result -> mutable.update { it.copy(message = result.error.userMessage) } }
        } finally { mutable.update { it.copy(busy = false) } }
    }
    private suspend fun markUncertain() {
        val pending = disk.pending ?: return
        if (pending.state == ScheduleMutationState.SENDING) try { persist(disk.copy(pending = pending.copy(state = ScheduleMutationState.UNCERTAIN, message = "The write may have reached the backend. Review before retrying."))) } catch (_: Exception) { /* durable SENDING remains uncertain on restore */ }
    }
    override suspend fun loadWindow(start: String, end: String, timezone: String, sync: Boolean): Outcome<Unit> = action {
        if (disk.configuration == null) return@action Outcome.Unsupported("Set up Schedule connection first")
        if (sync) return@action mutate("syncWindow", V2ScheduleAdapter.windowPayload(start, end, timezone))
        readWindow(start, end, timezone)
    }
    private suspend fun readWindow(start: String, end: String, timezone: String): Outcome<Unit> = when (val result = adapter().window(start, end, timezone)) {
        is Outcome.Success -> { persist(disk.copy(window = result.value)); mutable.update { it.copy(cached = false) }; Outcome.Success(Unit) }
        is Outcome.Failure -> result
        is Outcome.Unsupported -> result
    }
    override suspend fun loadDay(date: String): Outcome<Unit> = action {
        if (disk.configuration == null) return@action Outcome.Unsupported("Set up Schedule connection first")
        readDay(date)
    }
    override suspend fun loadStandaloneAlarms(): Outcome<Unit> = action {
        if(disk.configuration == null) return@action Outcome.Unsupported("Set up Schedule connection first")
        when(val r = adapter().standaloneAlarms()) {
            is Outcome.Success -> { persist(disk.copy(standaloneAlarms = r.value)); Outcome.Success(Unit) }
            is Outcome.Failure -> r
            is Outcome.Unsupported -> r
        }
    }
    private suspend fun readDay(date: String): Outcome<Unit> = when (val result = adapter().day(date)) {
        is Outcome.Success -> { persist(disk.copy(day = result.value)); mutable.update { it.copy(cached = false) }; Outcome.Success(Unit) }
        is Outcome.Failure -> result
        is Outcome.Unsupported -> result
    }
    private suspend fun checkEvent(event: ScheduleEvent): Outcome<Unit> {
        val window = disk.window ?: return Outcome.Unsupported("Load the event's calendar window first")
        // Cached reads may always be marked stale. An explicit edit/delete first
        // journals an upstream refresh, then compares that authoritative snapshot.
        val refreshed = mutate("syncWindow", V2ScheduleAdapter.windowPayload(window.start, window.end, window.timezone))
        if (refreshed !is Outcome.Success) return refreshed
        val checked = requireNotNull(disk.window)
        if (checked.stale || checked.events.firstOrNull { it.id == event.id }?.fingerprint != event.fingerprint)
            return Outcome.Unsupported("This event changed or the backend cache is stale. Refresh from server, then reopen the event; your editor is retained.")
        return Outcome.Success(Unit)
    }
    override suspend fun saveEvent(input: ScheduleEventInput, existing: ScheduleEvent?): Outcome<Unit> = action {
        input.validation()?.let { return@action Outcome.Unsupported(it) }
        if (disk.window?.calendars?.none { it.id == input.calendarId && it.writable } != false) return@action Outcome.Unsupported("Choose a writable calendar from the current window")
        if (existing != null) { val check = checkEvent(existing); if (check !is Outcome.Success) return@action check }
        val event = V2ScheduleAdapter.eventPayload(input)
        mutate(if (existing == null) "createEvent" else "updateEvent", if (existing == null) event else buildJsonObject { put("id", existing.id); put("input", event) })
    }
    override suspend fun deleteEvent(event: ScheduleEvent): Outcome<Unit> = action {
        val check = checkEvent(event); if (check !is Outcome.Success) return@action check
        mutate("deleteEvent", buildJsonObject { put("id", event.id) })
    }
    override suspend fun saveAlarm(event: ScheduleEvent, input: ScheduleAlarmInput, existing: ScheduleAlarm?): Outcome<Unit> = action {
        input.validation()?.let { return@action Outcome.Unsupported(it) }
        if (disk.window?.calendars?.none { it.id == event.calendarId && it.writable } != false)
            return@action Outcome.Unsupported("This calendar does not allow reminder changes")
        if (existing != null && (existing.input == null || !existing.removable || event.alarms.none { it == existing }))
            return@action Outcome.Unsupported("Reopen a supported reminder from this event before editing")
        val checked = checkEvent(event); if (checked !is Outcome.Success) return@action checked
        mutate(if (existing == null) "addEventAlarm" else "updateEventAlarm", V2ScheduleAdapter.alarmPayload(existing?.id ?: event.id, input))
    }
    override suspend fun removeAlarm(event: ScheduleEvent, alarm: ScheduleAlarm): Outcome<Unit> = action {
        if (!alarm.removable || event.alarms.none { it == alarm } || disk.window?.calendars?.none { it.id == event.calendarId && it.writable } != false)
            return@action Outcome.Unsupported("Reopen a reminder belonging to a writable event")
        val checked = checkEvent(event); if (checked !is Outcome.Success) return@action checked
        mutate("removeEventAlarm", V2ScheduleAdapter.removeAlarmPayload(event.id, alarm.id))
    }
    override suspend fun addTodo(day: ScheduleDay, text: String) = action { mutate("addTodo", todoPayload(day) { put("text", text.trim()) }) }
    override suspend fun updateTodo(day: ScheduleDay, item: ScheduleTodo, text: String, completed: Boolean) = action {
        mutate("updateTodo", todoPayload(day) { put("itemId", item.id); put("patch", buildJsonObject { put("text", text.trim()); put("completed", completed) }) })
    }
    override suspend fun deleteTodo(day: ScheduleDay, item: ScheduleTodo) = action { mutate("deleteTodo", todoPayload(day) { put("itemId", item.id) }) }
    override suspend fun reorder(day: ScheduleDay, ids: List<String>) = action {
        require(ids.size == day.items.size && ids.toSet() == day.items.map { it.id }.toSet())
        mutate("replaceTodos", todoPayload(day) { put("items", JsonArray(ids.map { id -> day.items.single { it.id == id }.let { item -> buildJsonObject { put("id", item.id); put("text", item.text); put("completed", item.completed) } } })) })
    }
    private fun todoPayload(day: ScheduleDay, body: JsonObjectBuilder.() -> Unit) = buildJsonObject { put("date", day.date); put("baseRevision", day.revision); body() }
    private suspend fun mutate(operation: String, payload: JsonObject): Outcome<Unit> {
        if (disk.configuration == null) return Outcome.Unsupported("Set up Schedule connection first")
        if (unresolved()) return Outcome.Unsupported("Resolve the saved write before sending another change")
        val pending = ScheduleMutation(UUID.randomUUID().toString(), operation, payload)
        persist(disk.copy(pending = pending, receipts = archive()))
        return sendPending()
    }
    private suspend fun sendPending(): Outcome<Unit> {
        val pending = requireNotNull(disk.pending)
        persist(disk.copy(pending = pending.copy(state = ScheduleMutationState.SENDING)))
        val response = adapter().dispatch(pending.operation, pending.payload, pending.key)
        when (response) {
            is Outcome.Success -> {
                val partial = V2ScheduleAdapter.requiresReview(response.value)
                persist(disk.copy(pending = pending.copy(state = if (partial) ScheduleMutationState.UNCERTAIN else ScheduleMutationState.SUCCEEDED,
                    result = response.value, message = if (partial) "The change may have been applied only in part. Refresh and review the saved request before retrying; do not create it again." else "Saved on the shared backend")))
                if (partial) return Outcome.Unsupported(disk.pending!!.message)
                // Refresh is a separate read. A failed refresh never changes a successful write to a retry.
                val refreshed = if (pending.operation.contains("Todo")) readDay(pending.payload["date"]!!.jsonPrimitive.content)
                    else if (pending.operation == "syncWindow") {
                        val snapshot = V2ScheduleAdapter.parseWindow(response.value, pending.payload["start"]!!.jsonPrimitive.content,
                            pending.payload["end"]!!.jsonPrimitive.content, pending.payload["timezone"]!!.jsonPrimitive.content)
                        persist(disk.copy(window = snapshot)); mutable.update { it.copy(cached = false) }; Outcome.Success(Unit)
                    }
                    else disk.window?.let { readWindow(it.start, it.end, it.timezone) } ?: Outcome.Success(Unit)
                mutable.update { it.copy(message = if (refreshed is Outcome.Success) "Saved on the shared backend" else "The change was saved, but refreshing failed. Refresh to see the latest records; do not repeat the write.") }
                return Outcome.Success(Unit)
            }
            is Outcome.Failure -> {
                val rejected = response.error.code in setOf("AUTH_REJECTED", "KEY_UNAVAILABLE", "INVALID_KEY", "CREDENTIAL_SCOPE", "CONFLICT", "VALIDATION")
                persist(disk.copy(pending = pending.copy(state = if (rejected) ScheduleMutationState.REJECTED else ScheduleMutationState.UNCERTAIN, message = response.error.userMessage)))
                return response
            }
            is Outcome.Unsupported -> return response
        }
    }
    override suspend fun retryPending(): Outcome<Unit> = action {
        if (!unresolved()) return@action Outcome.Unsupported("No uncertain write to retry")
        sendPending()
    }
    override suspend fun acknowledgePending(): Outcome<Unit> = action {
        persist(disk.copy(pending = null, receipts = archive()))
        Outcome.Success(Unit)
    }
}
