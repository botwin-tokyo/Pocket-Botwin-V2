package com.pocketbotwin.runtime.sync

import com.pocketbotwin.core.contracts.SyncAdapter
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString

/** Bounded replication only. No chat submission, background activation or credential creation. */
class SyncCoordinator(
    private val adapter: SyncAdapter,
    private val journal: SyncJournal,
    private val deviceId: DeviceId,
    ports: List<SyncFeaturePort>,
    private val now: () -> Long = System::currentTimeMillis,
    private val batchSize: Int = 50,
    private val pageBudget: Int = 4,
) {
    private val portsByCollection = ports.associateBy { it.collection }
    private val gate = Mutex()
    @Volatile private var authorization: SyncAuthorization? = null
    @Volatile private var activeJob: Job? = null
    init {
        require(batchSize in 1..100 && pageBudget in 1..20)
        require(ports.size == portsByCollection.size) { "One feature port per collection" }
    }
    /** Call only after actual owner consent. Merely granting Android Contacts permission is insufficient. */
    fun activate(value: SyncAuthorization) { authorization = value }
    /** Stops new requests immediately; cancellation may race a request already accepted by the server. */
    fun disconnect() { authorization = null; activeJob?.cancel() }

    /** Unique foreground/deferred callers share the same gate. Failed collections do not block others. */
    suspend fun syncOnce(): SyncStatus = gate.withLock {
        val approved = authorization ?: return@withLock SyncStatus()
        activeJob = currentCoroutineContext()[Job]
        val errors = mutableMapOf<SyncCollection, AppError>()
        var pending = 0; var conflictCount = 0
        var moreLocal = false; var moreRemote = false
        try {
            for (collection in approved.collections.sortedBy { it.name }) {
                checkActive(approved)
                val port = portsByCollection[collection]
                if (port == null || (!approved.permits(collection, true) && !approved.permits(collection, false))) {
                    errors[collection] = error("CONSENT_OR_PORT_REQUIRED", "Enable an implemented collection with an explicit data-sharing scope.")
                    continue
                }
                try {
                    var state = journal.read(approved.destinationId, collection)
                    if (state.pausedCode != null) throw SyncFailure(error(state.pausedCode, "This collection is paused. Review its configuration before resuming."))
                    val selection = approved.selection(collection)
                    val probe = outcome(adapter.probe(selection))
                    checkActive(approved)
                    if (!probe.compatible || probe.protocolVersion != "pocket-sync/1" || collection !in probe.supportedCollections)
                        throw SyncFailure(error("SYNC_PROTOCOL_UNSUPPORTED", "The server does not support this Pocket sync contract."))
                    if (approved.permits(collection, true)) {
                        importJournal(approved, port)
                        state = journal.read(approved.destinationId, collection)
                        // Freeze wire bytes before any POST. One unacknowledged mutation per record; conflicts
                        // block that record rather than allowing later local edits to overwrite remote text.
                        state = journal.update(approved.destinationId, collection) { old ->
                            val firstByRecord = old.outbox.filter { it.disposition != OutboxDisposition.ACKNOWLEDGED }.groupBy { it.mutation.record }.mapValues { it.value.first() }
                            var count = 0
                            old.copy(outbox = old.outbox.map { entry ->
                                if (entry.disposition == OutboxDisposition.PENDING && firstByRecord[entry.mutation.record] == entry && count++ < batchSize) {
                                    val remoteBase = old.revisionMappings.findLast { it.record == entry.mutation.record && it.localRevision == entry.mutation.baseRevision }?.remoteRevision ?: 0L
                                    entry.copy(wireMutation = entry.wireMutation ?: entry.mutation.copy(baseRevision = remoteBase, tombstone = entry.mutation.tombstone?.copy(revision = remoteBase + 1)))
                                } else entry
                            })
                        }
                        val batch = boundedPushBatch(state.outbox.filter { it.disposition == OutboxDisposition.PENDING && it.wireMutation != null }.map { requireNotNull(it.wireMutation) })
                        if (batch.isNotEmpty()) {
                            checkActive(approved)
                            batch.forEach { validateMutation(it, approved, collection, pushing = true) }
                            val result = outcome(adapter.push(selection, batch))
                            checkActive(approved)
                            validatePushResult(batch, result)
                            journal.update(approved.destinationId, collection) { old ->
                                old.copy(outbox = old.outbox.map { entry ->
                                    val conflict = result.conflicts.find { it.operationId == entry.mutation.operationId }
                                    when {
                                        conflict != null -> entry.copy(disposition = OutboxDisposition.CONFLICT, conflict = conflict)
                                        entry.mutation.operationId in result.acknowledgedOperationIds -> entry.copy(disposition = OutboxDisposition.ACKNOWLEDGED)
                                        else -> entry
                                    }
                                }, conflicts = (old.conflicts + result.conflicts).distinctBy { it.operationId },
                                    revisionMappings = old.revisionMappings + old.outbox.filter { it.mutation.operationId in result.acknowledgedOperationIds }.map {
                                        SyncRevisionMapping(it.mutation.record, it.mutation.baseRevision + 1, requireNotNull(it.wireMutation).baseRevision + 1)
                                    })
                            }
                        }
                    }
                    // Acceptance and feature lineage use separate stores. Retry this idempotent bridge
                    // after restart before any remote apply; never acknowledge a preserved conflict.
                    val accepted = journal.read(approved.destinationId, collection).outbox.filter { it.disposition == OutboxDisposition.ACKNOWLEDGED && !it.featureAcknowledged }
                    for (entry in accepted) {
                        checkActive(approved)
                        port.acknowledgeLocal(entry.mutation, requireNotNull(entry.wireMutation).baseRevision + 1)
                        journal.update(approved.destinationId, collection) { old -> old.copy(outbox = old.outbox.map { if (it.mutation.operationId == entry.mutation.operationId) it.copy(featureAcknowledged = true) else it }) }
                    }
                    if (approved.permits(collection, false)) pull(approved, port)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: SyncFailure) {
                    errors[collection] = failure.error
                    if (!failure.error.retryable) pauseIfWritable(approved.destinationId, collection, failure.error.code)
                } catch (_: IllegalArgumentException) {
                    errors[collection] = error("SYNC_CONTRACT_INVALID", "This collection is paused because a record, scope or server response failed validation. Review it before retrying.")
                    pauseIfWritable(approved.destinationId, collection, "SYNC_CONTRACT_INVALID")
                } catch (_: Exception) {
                    errors[collection] = error("SYNC_STORAGE_OR_CONTRACT_FAILED", "Sync could not safely update this collection. Local records and pending changes were retained.")
                }
                try {
                    val state = journal.read(approved.destinationId, collection)
                    pending += state.outbox.count { it.disposition == OutboxDisposition.PENDING }
                    conflictCount += state.conflicts.size
                    moreLocal = moreLocal || state.hasMoreLocalChanges
                    moreRemote = moreRemote || state.hasMoreRemoteChanges
                } catch (_: Exception) { errors[collection] = error("SYNC_STORAGE_FAILED", "Sync storage needs review. Local records remain available.") }
            }
            SyncStatus(
                phase = when { errors.isNotEmpty() -> if (errors.values.all { it.retryable }) SyncPhase.OFFLINE else SyncPhase.DEGRADED; conflictCount > 0 -> SyncPhase.CONFLICT; else -> SyncPhase.IDLE },
                destinationId = approved.destinationId,
                lastSuccessfulAtEpochMillis = if (errors.isEmpty()) now() else null,
                pendingCount = pending, conflictCount = conflictCount, collectionErrors = errors,
                hasMoreLocalChanges = moreLocal, hasMoreRemoteChanges = moreRemote,
            )
        } finally { activeJob = null }
    }

    /** Manual resume after corrected auth/scope/schema; an expired cursor is never silently cleared. */
    suspend fun resumeCollection(destinationId: ConnectionId, collection: SyncCollection) {
        journal.update(destinationId, collection) { it.copy(pausedCode = null) }
    }
    /** Explicit owner-reviewed full retained-log replay. Feature receipts still suppress duplicates. */
    suspend fun resetCursorForReplay(destinationId: ConnectionId, collection: SyncCollection) = gate.withLock {
        journal.update(destinationId, collection) { state ->
            require(state.pendingPage == null) { "Finish the staged page before reset" }
            state.copy(cursor = null, pendingAck = null, pausedCode = null)
        }
    }
    private suspend fun pauseIfWritable(destinationId: ConnectionId, collection: SyncCollection, code: String) {
        try { journal.update(destinationId, collection) { it.copy(pausedCode = code) } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* Corrupt/full storage is preserved, never reset just to save an error. */ }
    }

    private suspend fun importJournal(approved: SyncAuthorization, port: SyncFeaturePort) {
        val state = journal.read(approved.destinationId, port.collection)
        val mutations = port.readLocalJournal(approved.destinationId, deviceId, state.journalSequence, batchSize)
        checkActive(approved)
        require(mutations.size <= batchSize)
        var previous = state.journalSequence
        mutations.forEach { mutation ->
            require(mutation.localSequence > previous && mutation.deviceId == deviceId)
            validateMutation(mutation, approved, port.collection, pushing = true)
            previous = mutation.localSequence
        }
        journal.update(approved.destinationId, port.collection) { old ->
            require(old.journalSequence == state.journalSequence)
            val existing = old.outbox.associateBy { it.mutation.operationId }
            mutations.forEach { mutation -> require(existing[mutation.operationId]?.mutation?.let { it == mutation } != false) { "Operation identity reused" } }
            old.copy(journalSequence = previous, hasMoreLocalChanges = mutations.size == batchSize, outbox = old.outbox + mutations.filter { it.operationId !in existing }.map(::SyncOutboxEntry))
        }
    }
    private suspend fun pull(approved: SyncAuthorization, port: SyncFeaturePort) {
        repeat(pageBudget) {
            checkActive(approved)
            var state = journal.read(approved.destinationId, port.collection)
            state.pendingAck?.let { cursor ->
                outcome(adapter.ack(cursor)); checkActive(approved)
                state = journal.update(approved.destinationId, port.collection) { it.copy(pendingAck = null) }
            }
            if (state.pendingPage == null) {
                val page = outcome(adapter.pull(approved.selection(port.collection), state.cursor))
                checkActive(approved)
                require(page.mutations.size <= 100)
                val cursor = requireNotNull(page.nextCursor) { "Missing cursor" }
                require(cursor.destinationId == approved.destinationId && cursor.collection == port.collection && cursor.value.length in 1..4096)
                if (page.hasMore) require(cursor != state.cursor) { "Cursor did not advance" }
                page.mutations.forEach { validateMutation(it, approved, port.collection, pushing = false) }
                state = journal.update(approved.destinationId, port.collection) { old ->
                    require(old.pendingPage == null)
                    old.copy(pendingPage = SyncPendingPage(page.mutations.map(::SyncInboxEntry), cursor, page.hasMore))
                }
            }
            val page = requireNotNull(state.pendingPage)
            for (entry in page.entries) {
                checkActive(approved)
                validateMutation(entry.mutation, approved, port.collection, pushing = false)
                val key = receiptKey(entry.mutation)
                if (entry.applied || key in state.appliedOperationIds) continue
                val ownAck = state.outbox.find { it.disposition == OutboxDisposition.ACKNOWLEDGED && it.mutation.deviceId == entry.mutation.deviceId && it.mutation.operationId == entry.mutation.operationId }
                val result = if (ownAck != null) SyncApplyResult(SyncApplyDisposition.ALREADY_APPLIED, localRevision = ownAck.mutation.baseRevision + 1) else port.applyRemote(entry.mutation)
                checkActive(approved)
                result.conflict?.let { require(it.operationId == entry.mutation.operationId && it.record == entry.mutation.record) }
                state = journal.update(approved.destinationId, port.collection) { old ->
                    old.copy(
                        pendingPage = requireNotNull(old.pendingPage).copy(entries = old.pendingPage.entries.map { if (receiptKey(it.mutation) == key) it.copy(applied = true, conflict = result.conflict) else it }),
                        appliedOperationIds = old.appliedOperationIds + key,
                        conflicts = (old.conflicts + listOfNotNull(result.conflict)).distinctBy { it.operationId },
                        revisionMappings = if (result.localRevision != null && result.disposition != SyncApplyDisposition.CONFLICT_PRESERVED)
                            old.revisionMappings + SyncRevisionMapping(entry.mutation.record, result.localRevision, entry.mutation.baseRevision + 1) else old.revisionMappings,
                    )
                }
            }
            state = journal.update(approved.destinationId, port.collection) { old ->
                val ready = requireNotNull(old.pendingPage)
                require(ready.entries.all { it.applied || receiptKey(it.mutation) in old.appliedOperationIds })
                old.copy(cursor = ready.cursor, pendingAck = ready.cursor, pendingPage = null, hasMoreRemoteChanges = ready.hasMore)
            }
            checkActive(approved)
            outcome(adapter.ack(requireNotNull(state.pendingAck))); checkActive(approved)
            journal.update(approved.destinationId, port.collection) { it.copy(pendingAck = null) }
            if (!page.hasMore) return
        }
    }
    /** Bound both encoded request and a worst-case reply containing a full remote conflict snapshot. */
    private fun boundedPushBatch(candidates: List<Mutation>): List<Mutation> {
        val selected = mutableListOf<Mutation>()
        var requestBytes = 0L
        var responseBytes = 0L
        for (mutation in candidates.take(batchSize)) {
            val encodedBytes = FileSyncJournal.json.encodeToString(mutation).toByteArray(Charsets.UTF_8).size
            val payloadBytes = mutation.payload?.toString()?.toByteArray(Charsets.UTF_8)?.size ?: 0
            val conflictBytes = payloadBytes.toLong() + 262_144 + 8_192
            if (requestBytes + encodedBytes > 983_040 || responseBytes + conflictBytes > 983_040) break
            selected += mutation
            requestBytes += encodedBytes
            responseBytes += conflictBytes
        }
        require(candidates.isEmpty() || selected.isNotEmpty()) { "One mutation exceeds the bounded wire budget" }
        return selected
    }

    private fun validatePushResult(batch: List<Mutation>, result: PushResult) {
        val byId = batch.associateBy { it.operationId }
        require(byId.size == batch.size)
        val conflictIds = result.conflicts.map { it.operationId }
        require(conflictIds.distinct().size == conflictIds.size)
        require(result.acknowledgedOperationIds.intersect(conflictIds.toSet()).isEmpty())
        require((result.acknowledgedOperationIds + conflictIds) == byId.keys)
        result.conflicts.forEach { conflict ->
            val sent = requireNotNull(byId[conflict.operationId])
            require(conflict.record == sent.record && conflict.baseRevision == sent.baseRevision && conflict.local == sent.payload && conflict.remoteRevision >= 0)
        }
    }
    private fun validateMutation(m: Mutation, approved: SyncAuthorization, collection: SyncCollection, pushing: Boolean) {
        require(m.isValid() && m.destinationId == approved.destinationId && m.collection == collection)
        require(m.baseRevision < Long.MAX_VALUE && m.payload.toString().toByteArray().size <= 262_144)
        require(approved.permits(collection, pushing))
        val kinds = when (collection) {
            SyncCollection.NOTES -> setOf(RecordKind.NOTE)
            SyncCollection.LISTS -> setOf(RecordKind.TASK_LIST, RecordKind.LIST_ITEM)
            SyncCollection.CALENDAR -> setOf(RecordKind.CALENDAR_EVENT)
            SyncCollection.CONTACTS -> setOf(RecordKind.CONTACT)
            SyncCollection.HISTORY -> setOf(RecordKind.CONVERSATION)
        }
        require(m.record.kind in kinds)
        if (collection == SyncCollection.CONTACTS) {
            val consent = requireNotNull(approved.contacts)
            require(m.record.id.value in consent.recordIds)
            require(m.changedFields.all { it in consent.fields || it in setOf("id", "revision", "createdAtEpochMillis", "updatedAtEpochMillis") })
            require(m.tombstone == null || consent.deletionPolicy == SyncDeletePolicy.PROPAGATE_TOMBSTONES)
            require(m.payload?.keys?.all { it in consent.fields || it in setOf("id", "revision", "createdAtEpochMillis", "updatedAtEpochMillis") } != false)
        }
        if (collection == SyncCollection.HISTORY) {
            require(m.record.id.value in requireNotNull(approved.history).conversationIds)
            // A display-only archive envelope; no drafts, approval requests, tool calls, or run status.
            require(m.payload?.keys?.all { it in setOf("id", "title", "messages", "revision", "createdAtEpochMillis", "updatedAtEpochMillis", "origin") } != false)
        }
    }
    private suspend fun checkActive(approved: SyncAuthorization) {
        currentCoroutineContext().ensureActive()
        if (authorization != approved) throw CancellationException("Sync scope disconnected or changed")
    }
    private fun <T> outcome(value: Outcome<T>): T = when (value) {
        is Outcome.Success -> value.value
        is Outcome.Failure -> throw SyncFailure(value.error)
        is Outcome.Unsupported -> throw SyncFailure(error("SYNC_UNAVAILABLE", "This sync adapter is unavailable. Local records remain available."))
    }
    private class SyncFailure(val error: AppError) : Exception(error.code)
    private fun error(code: String, message: String) = AppError("sync", "replicate", code, message, remediation = Remediation.OPEN_SETTINGS)
    private fun receiptKey(mutation: Mutation) = "${mutation.deviceId.value.length}:${mutation.deviceId.value}${mutation.operationId.value}"
}
