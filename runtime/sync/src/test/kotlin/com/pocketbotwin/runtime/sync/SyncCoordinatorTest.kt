package com.pocketbotwin.runtime.sync

import com.pocketbotwin.core.contracts.SyncAdapter
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class SyncCoordinatorTest {
    private val destination = ConnectionId("sync-test")
    private val device = DeviceId("device-a")
    private fun mutation(operation: String = "op-1", base: Long = 0, sequence: Long = 0, origin: DeviceId = device, title: String = "Local") = Mutation(
        destinationId = destination, collection = SyncCollection.NOTES, record = RecordRef(RecordKind.NOTE, RecordId("note-1")), operationId = ActionId(operation),
        baseRevision = base, deviceId = origin, localSequence = sequence, changedFields = setOf("title"), payload = buildJsonObject { put("id", "note-1"); put("title", title) },
    )
    private fun authorization() = SyncAuthorization(destination, setOf(SyncCollection.NOTES), 1)
    private fun journal() = FileSyncJournal(Files.createTempDirectory("sync-journal-test").resolve("state.json").toFile())

    private inner class FakePort(val mutations: MutableList<Mutation> = mutableListOf()) : SyncFeaturePort {
        override val collection = SyncCollection.NOTES
        val seen = mutableSetOf<String>()
        var applied = 0
        var failAfterApply = false
        var failAfterAcknowledgement = false
        var acknowledgementAttempts = 0
        val lineage = mutableMapOf<ActionId, Long>()
        override suspend fun readLocalJournal(destinationId: ConnectionId, deviceId: DeviceId, afterSequence: Long, limit: Int) = mutations.filter { it.localSequence > afterSequence }.take(limit)
        override suspend fun acknowledgeLocal(mutation: Mutation, remoteRevision: Long) {
            acknowledgementAttempts++
            lineage[mutation.operationId] = remoteRevision
            if (failAfterAcknowledgement) { failAfterAcknowledgement = false; throw IllegalStateException("Injected crash after feature lineage commit") }
        }
        override suspend fun applyRemote(mutation: Mutation): SyncApplyResult {
            val key = mutation.deviceId.value + ":" + mutation.operationId.value
            if (!seen.add(key)) return SyncApplyResult(SyncApplyDisposition.ALREADY_APPLIED, localRevision = 5)
            applied++
            if (failAfterApply) { failAfterApply = false; throw IllegalStateException("Injected crash after durable feature commit") }
            return SyncApplyResult(SyncApplyDisposition.APPLIED, localRevision = 5)
        }
    }
    private inner class FakeAdapter : SyncAdapter {
        var calls = 0
        var offline = false
        var rejectPush = false
        var conflict = false
        var failAckOnce = false
        var pullPageSize = 100
        val pushes = mutableListOf<List<Mutation>>()
        val accepted = mutableMapOf<ActionId, Mutation>()
        val incoming = mutableListOf<Mutation>()
        val acks = mutableListOf<SyncCursor>()
        override suspend fun probe(selection: SyncSelection): Outcome<SyncProbe> {
            calls++
            return Outcome.Success(SyncProbe(true, "pocket-sync/1", setOf(SyncCollection.NOTES)))
        }
        override suspend fun push(selection: SyncSelection, mutations: List<Mutation>): Outcome<PushResult> {
            calls++; pushes += mutations
            if (rejectPush) return Outcome.Failure(AppError("sync", "push", "DEVICE_REVOKED", "Revoked"))
            if (conflict) return Outcome.Success(PushResult(emptySet(), mutations.map { SyncConflict(it.operationId, it.record, it.baseRevision, it.baseRevision + 1, 7, it.payload, buildJsonObject { put("title", "Remote") }, it.changedFields) }))
            mutations.forEach { prior ->
                val old = accepted[prior.operationId]
                require(old == null || old == prior)
                if (old == null) { accepted[prior.operationId] = prior; incoming += prior }
            }
            if (offline) return Outcome.Failure(AppError("sync", "push", "SYNC_UNREACHABLE", "Offline", retryable = true))
            return Outcome.Success(PushResult(mutations.map { it.operationId }.toSet()))
        }
        override suspend fun pull(selection: SyncSelection, cursor: SyncCursor?): Outcome<PullPage> {
            calls++
            val after = cursor?.value?.toInt() ?: 0
            val page = incoming.drop(after).take(pullPageSize)
            return Outcome.Success(PullPage(page, SyncCursor(destination, SyncCollection.NOTES, (after + page.size).toString()), after + page.size < incoming.size))
        }
        override suspend fun ack(cursor: SyncCursor): Outcome<Unit> {
            calls++; acks += cursor
            if (failAckOnce) { failAckOnce = false; return Outcome.Failure(AppError("sync", "ack", "OFFLINE", "Offline", retryable = true)) }
            return Outcome.Success(Unit)
        }
    }

    @Test fun disabledSyncDoesNotReadOrContactServer() = runTest {
        val adapter = FakeAdapter()
        val coordinator = SyncCoordinator(adapter, journal(), device, listOf(FakePort()))
        assertEquals(SyncPhase.LOCAL_ONLY, coordinator.syncOnce().phase)
        assertEquals(0, adapter.calls)
    }

    @Test fun acceptedButLostAckRetriesIdenticalFrozenOperationAfterRestart() = runTest {
        val adapter = FakeAdapter().apply { offline = true }
        val state = journal()
        val port = FakePort(mutableListOf(mutation(base = 23)))
        val first = SyncCoordinator(adapter, state, device, listOf(port)).apply { activate(authorization()) }
        assertEquals(SyncPhase.OFFLINE, first.syncOnce().phase)
        assertEquals(1, state.read(destination, SyncCollection.NOTES).outbox.size)
        adapter.offline = false
        val restarted = SyncCoordinator(adapter, state, device, listOf(port)).apply { activate(authorization()) }
        assertEquals(SyncPhase.IDLE, restarted.syncOnce().phase)
        assertEquals(adapter.pushes[0], adapter.pushes[1])
        assertEquals(0L, adapter.pushes[0].single().baseRevision)
        assertEquals(1, adapter.accepted.size)
        assertEquals(0, port.applied) // Own acknowledged event must not overwrite newer local edits.
        assertEquals(1L, state.read(destination, SyncCollection.NOTES).revisionMappings.find { it.localRevision == 24L }?.remoteRevision)
    }

    @Test fun featureLineageAcknowledgementRetriesAfterCrashWithoutAnotherPost() = runTest {
        val adapter = FakeAdapter(); val state = journal()
        val port = FakePort(mutableListOf(mutation())).apply { failAfterAcknowledgement = true }
        val coordinator = SyncCoordinator(adapter, state, device, listOf(port)).apply { activate(authorization()) }
        assertEquals(SyncPhase.DEGRADED, coordinator.syncOnce().phase)
        assertFalse(state.read(destination, SyncCollection.NOTES).outbox.single().featureAcknowledged)
        assertEquals(SyncPhase.IDLE, coordinator.syncOnce().phase)
        assertEquals(1, adapter.pushes.size)
        assertEquals(2, port.acknowledgementAttempts)
        assertEquals(1, port.lineage.size)
        assertTrue(state.read(destination, SyncCollection.NOTES).outbox.single().featureAcknowledged)
    }

    @Test fun laterLocalEditsUseAcknowledgedRemoteLineage() = runTest {
        val adapter = FakeAdapter(); val state = journal()
        val port = FakePort(mutableListOf(mutation(base = 9), mutation("op-2", 10, 1, title = "Second")))
        val coordinator = SyncCoordinator(adapter, state, device, listOf(port)).apply { activate(authorization()) }
        coordinator.syncOnce(); coordinator.syncOnce()
        assertEquals(listOf(0L, 1L), adapter.pushes.map { it.single().baseRevision })
        assertEquals(2, adapter.accepted.size)
    }

    @Test fun featureCrashBeforeCoordinatorReceiptReplaysWithFeatureInboxDedupe() = runTest {
        val remote = mutation(origin = DeviceId("device-b"))
        val adapter = FakeAdapter().apply { incoming += remote }
        val state = journal(); val port = FakePort().apply { failAfterApply = true }
        val coordinator = SyncCoordinator(adapter, state, device, listOf(port)).apply { activate(authorization()) }
        assertEquals(SyncPhase.DEGRADED, coordinator.syncOnce().phase)
        assertNull(state.read(destination, SyncCollection.NOTES).cursor)
        assertTrue(adapter.acks.isEmpty())
        assertEquals(SyncPhase.IDLE, coordinator.syncOnce().phase)
        assertEquals(1, port.applied)
        assertNotNull(state.read(destination, SyncCollection.NOTES).cursor)
        assertEquals(1, state.read(destination, SyncCollection.NOTES).appliedOperationIds.size)
    }

    @Test fun acknowledgementFailureRetainsDurableCursorAndRetriesAck() = runTest {
        val adapter = FakeAdapter().apply { incoming += mutation(origin = DeviceId("other")); failAckOnce = true }
        val state = journal(); val port = FakePort()
        val coordinator = SyncCoordinator(adapter, state, device, listOf(port)).apply { activate(authorization()) }
        assertEquals(SyncPhase.OFFLINE, coordinator.syncOnce().phase)
        assertNotNull(state.read(destination, SyncCollection.NOTES).pendingAck)
        assertEquals(SyncPhase.IDLE, coordinator.syncOnce().phase)
        assertNull(state.read(destination, SyncCollection.NOTES).pendingAck)
        assertEquals(1, port.applied)
    }

    @Test fun preservedConflictBlocksLaterEditsOfThatRecordAndNeverReplaysAsNew() = runTest {
        val adapter = FakeAdapter().apply { conflict = true }
        val state = journal(); val port = FakePort(mutableListOf(mutation(), mutation("second", 1, 1)))
        val coordinator = SyncCoordinator(adapter, state, device, listOf(port)).apply { activate(authorization()) }
        assertEquals(SyncPhase.CONFLICT, coordinator.syncOnce().phase)
        coordinator.syncOnce()
        assertEquals(1, adapter.pushes.size)
        val saved = state.read(destination, SyncCollection.NOTES)
        assertEquals(1, saved.conflicts.size)
        assertEquals(OutboxDisposition.CONFLICT, saved.outbox[0].disposition)
        assertEquals(OutboxDisposition.PENDING, saved.outbox[1].disposition)
        assertNotNull(saved.conflicts.single().local)
        assertNotNull(saved.conflicts.single().remote)
    }

    @Test fun revokedDevicePausesCollectionWithoutDroppingOutbox() = runTest {
        val adapter = FakeAdapter().apply { rejectPush = true }; val state = journal()
        val coordinator = SyncCoordinator(adapter, state, device, listOf(FakePort(mutableListOf(mutation())))).apply { activate(authorization()) }
        coordinator.syncOnce()
        val calls = adapter.calls
        coordinator.syncOnce()
        assertEquals(calls, adapter.calls)
        assertEquals("DEVICE_REVOKED", state.read(destination, SyncCollection.NOTES).pausedCode)
        assertEquals(OutboxDisposition.PENDING, state.read(destination, SyncCollection.NOTES).outbox.single().disposition)
    }

    @Test fun contactsAndHistoryDoNotBecomeAuthorizedByCollectionSelectionAlone() {
        val scope = SyncAuthorization(destination, setOf(SyncCollection.CONTACTS, SyncCollection.HISTORY), 1)
        assertFalse(scope.permits(SyncCollection.CONTACTS, true))
        assertFalse(scope.permits(SyncCollection.HISTORY, false))
        assertFalse(scope.copy(contacts = ContactSyncConsent("device_contacts", setOf("phones"), SyncDirection.BIDIRECTIONAL, SyncDeletePolicy.NO_DELETES, 1)).permits(SyncCollection.CONTACTS, true))
    }

    @Test fun fullLocalJournalPageReportsUnseenContinuationAndBatchesIndependentRecords() = runTest {
        val adapter = FakeAdapter(); val state = journal()
        val changes = (0L..50L).map { sequence -> mutation("op-$sequence", sequence = sequence).copy(record = RecordRef(RecordKind.NOTE, RecordId("note-$sequence"))) }.toMutableList()
        val coordinator = SyncCoordinator(adapter, state, device, listOf(FakePort(changes))).apply { activate(authorization()) }
        val first = coordinator.syncOnce()
        assertTrue(first.hasMoreLocalChanges)
        assertTrue(adapter.pushes.single().size > 1)
        assertEquals(50 - adapter.pushes.single().size, first.pendingCount)
        assertTrue(state.read(destination, SyncCollection.NOTES).hasMoreLocalChanges)
        val second = coordinator.syncOnce()
        assertFalse(second.hasMoreLocalChanges)
        assertEquals(51, state.read(destination, SyncCollection.NOTES).outbox.size)
        assertTrue(second.pendingCount > 0)
    }

    @Test fun maximumPayloadsUseOneOperationToKeepConflictResponseUnderOneMiB() = runTest {
        val adapter = FakeAdapter(); val state = journal()
        val large = "x".repeat(250_000)
        val changes = (0L..1L).map { sequence -> mutation("op-$sequence", sequence = sequence, title = large).copy(record = RecordRef(RecordKind.NOTE, RecordId("note-$sequence"))) }.toMutableList()
        val coordinator = SyncCoordinator(adapter, state, device, listOf(FakePort(changes))).apply { activate(authorization()) }
        coordinator.syncOnce()
        assertEquals(1, adapter.pushes.single().size)
    }

    @Test fun exhaustedPullBudgetReportsRemoteContinuationUntilNextPass() = runTest {
        val adapter = FakeAdapter().apply {
            pullPageSize = 1
            (0L..4L).forEach { sequence -> incoming += mutation("remote-$sequence", sequence = sequence, origin = DeviceId("other")).copy(record = RecordRef(RecordKind.NOTE, RecordId("note-$sequence"))) }
        }
        val state = journal()
        val coordinator = SyncCoordinator(adapter, state, device, listOf(FakePort()), pageBudget = 2).apply { activate(authorization()) }
        assertTrue(coordinator.syncOnce().hasMoreRemoteChanges)
        assertTrue(state.read(destination, SyncCollection.NOTES).hasMoreRemoteChanges)
        assertTrue(coordinator.syncOnce().hasMoreRemoteChanges)
        assertFalse(coordinator.syncOnce().hasMoreRemoteChanges)
        assertEquals(5, state.read(destination, SyncCollection.NOTES).appliedOperationIds.size)
    }

    @Test fun corruptOrFullJournalIsNeverSilentlyReset() = runTest {
        val file = Files.createTempFile("corrupt-sync", ".json").toFile().apply { writeText("{corrupt") }
        val state = FileSyncJournal(file)
        val adapter = FakeAdapter()
        val coordinator = SyncCoordinator(adapter, state, device, listOf(FakePort(mutableListOf(mutation())))).apply { activate(authorization()) }
        assertEquals(SyncPhase.DEGRADED, coordinator.syncOnce().phase)
        assertEquals("{corrupt", file.readText())
        assertEquals(0, adapter.calls)
    }
}
