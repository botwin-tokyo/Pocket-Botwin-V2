package com.pocketbotwin.app

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import com.pocketbotwin.runtime.sync.*
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SyncControllerTest {
    private val json = Json { encodeDefaults = true }
    private class Secrets : SecretStore {
        val values = mutableMapOf<CredentialBinding, ByteArray>()
        override suspend fun store(binding: CredentialBinding, material: SecretMaterial): Outcome<Unit> { values[binding] = material.bytes.copyOf(); return Outcome.Success(Unit) }
        override suspend fun read(binding: CredentialBinding): Outcome<SecretMaterial> = values[binding]?.let { Outcome.Success(SecretMaterial(it.copyOf())) } ?: Outcome.Unsupported("Missing credential")
        override suspend fun delete(ref: SecretRef): Outcome<Unit> { values.keys.filter { it.secretRef == ref }.forEach(values::remove); return Outcome.Success(Unit) }
    }
    private class Feature(override val collection: SyncCollection = SyncCollection.NOTES) : ReplicatedFeatureStore {
        val rows = mutableListOf<LocalJournalMutation>()
        val acknowledgements = mutableListOf<Pair<Mutation, Long>>()
        val preserved = mutableListOf<SyncConflict>()
        override suspend fun journal(after: Long, limit: Int) = rows.filter { it.sequence > after }.take(limit)
        override suspend fun journalSelected(after: Long, limit: Int, recordIds: Set<String>) = rows.filter { it.sequence > after && it.record.id.value in recordIds }.take(limit)
        override suspend fun applyRemote(mutation: Mutation) = ReplicaApplyResult("APPLIED", localRevision = 1)
        override suspend fun acknowledgeLocal(mutation: Mutation, remoteRevision: Long) { acknowledgements += mutation to remoteRevision }
        override suspend fun conflicts() = preserved.toList()
    }
    private inner class Network : HttpTransport {
        val requests = mutableListOf<HttpRequest>()
        var afterRequest: (() -> Unit)? = null
        override suspend fun execute(request: HttpRequest): HttpResponse {
            requests += request
            afterRequest?.invoke()
            val result = when (request.url.substringAfterLast('/')) {
                "capabilities" -> json.encodeToString(SyncProbe(true, "pocket-sync/1", SyncCollection.entries.toSet()))
                "push" -> {
                    val root = json.parseToJsonElement(requireNotNull(request.body).toString(Charsets.UTF_8)).jsonObject
                    val mutations = json.decodeFromJsonElement<List<Mutation>>(root.getValue("mutations"))
                    json.encodeToString(PushResult(mutations.map { it.operationId }.toSet()))
                }
                "pull" -> {
                    val root = json.parseToJsonElement(requireNotNull(request.body).toString(Charsets.UTF_8)).jsonObject
                    val selection = json.decodeFromJsonElement<SyncSelection>(root.getValue("selection"))
                    json.encodeToString(PullPage(emptyList(), SyncCursor(selection.destinationId, selection.collections.single(), "fixture-cursor"), false))
                }
                "ack" -> "{\"ok\":true}"
                else -> error("Unknown route")
            }
            return HttpResponse(200, emptyMap(), result.toByteArray())
        }
    }
    private fun row(record: String = "note", sequence: Long = 1, revision: Long = 24) = LocalJournalMutation(sequence, ActionId("operation-$sequence"), RecordRef(RecordKind.NOTE, RecordId(record)), 0, revision,
        buildJsonObject { put("id", record); put("title", "Fixture"); put("body", "Private body"); put("revision", revision) }, false, 1)

    @Test fun loadingAndEnablingNeverAutomaticallyTransmitRecords() = runTest {
        val directory = Files.createTempDirectory("sync-controller-test").toFile(); val secrets = Secrets(); val network = Network(); val feature = Feature()
        feature.rows += row()
        val controller = SyncController(directory, secrets, { feature }, network)
        controller.load()
        assertEquals(0, network.requests.size)
        val token = "ephemeral-test-only-bearer".toCharArray()
        controller.saveAndTest("https://sync.example.test", "destination", "device", token)
        assertTrue(token.all { it == '\u0000' }); assertTrue(controller.state.value.verified)
        assertEquals(1, network.requests.size)
        assertEquals("pocket-sync-v1", secrets.values.keys.single().protocol)
        val consent = SyncAuthorization(ConnectionId("destination"), setOf(SyncCollection.NOTES), 1)
        controller.enable(consent)
        assertTrue(controller.state.value.active); assertEquals(1, network.requests.size)
        controller.syncNow()
        assertEquals(23L, feature.acknowledgements.single().first.baseRevision)
        assertEquals(1L, feature.acknowledgements.single().second)
        val push = network.requests.single { it.url.endsWith("/push") }
        assertEquals(0L, json.parseToJsonElement(push.body!!.toString(Charsets.UTF_8)).jsonObject["mutations"]!!.jsonArray[0].jsonObject["baseRevision"]!!.jsonPrimitive.long)
        val calls = network.requests.size
        val restored = SyncController(directory, secrets, { feature }, network)
        restored.load()
        assertFalse(restored.state.value.active); assertFalse(restored.state.value.verified)
        assertEquals(calls, network.requests.size)
        assertFalse(directory.resolve("configuration.json").readText().contains("ephemeral-test-only-bearer"))
    }

    @Test fun invalidEndpointNeverStoresOrTransmitsCredentialAndDisconnectRetainsJournal() = runTest {
        val directory = Files.createTempDirectory("sync-controller-test").toFile(); val secrets = Secrets(); val network = Network(); val feature = Feature().apply { rows += row() }
        val controller = SyncController(directory, secrets, { feature }, network)
        controller.saveAndTest("http://sync.example.test", "destination", "device", "ephemeral-test-only-bearer".toCharArray())
        assertTrue(secrets.values.isEmpty()); assertTrue(network.requests.isEmpty()); assertNotNull(controller.state.value.error)
        controller.saveAndTest("https://sync.example.test", "destination", "device", "ephemeral-test-only-bearer".toCharArray())
        controller.enable(SyncAuthorization(ConnectionId("destination"), setOf(SyncCollection.NOTES), 1))
        controller.syncNow()
        val journals = directory.listFiles()!!.filter { it.name.startsWith("journal-") }.associate { it.name to it.readText() }
        controller.disconnect()
        assertTrue(secrets.values.isEmpty()); assertFalse(controller.state.value.active)
        assertEquals(journals, directory.listFiles()!!.filter { it.name.startsWith("journal-") }.associate { it.name to it.readText() })
        assertTrue(controller.state.value.message.contains("revocation"))
    }

    @Test fun contactSelectionUsesExactIdsAndProjectsOnlyApprovedFields() = runTest {
        val feature = Feature(SyncCollection.CONTACTS)
        feature.rows += row("unselected").copy(record = RecordRef(RecordKind.CONTACT, RecordId("unselected")))
        feature.rows += row("selected", 2, 1).copy(record = RecordRef(RecordKind.CONTACT, RecordId("selected")), payload = buildJsonObject { put("id", "selected"); put("displayName", "Selected"); put("phones", "private phone must not travel"); put("notes", "private note must not travel") })
        val network = Network()
        val controller = SyncController(Files.createTempDirectory("sync-selected-test").toFile(), Secrets(), { feature }, network)
        controller.saveAndTest("https://sync.example.test", "destination", "device", "ephemeral-test-only-bearer".toCharArray())
        controller.enable(SyncAuthorization(ConnectionId("destination"), setOf(SyncCollection.CONTACTS), 1, contacts = ContactSyncConsent("selected_app_contacts", setOf("displayName"), SyncDirection.PUSH_ONLY, SyncDeletePolicy.NO_DELETES, 1, recordIds = setOf("selected"))))
        controller.syncNow()
        val sent = network.requests.single { it.url.endsWith("/push") }.body!!.toString(Charsets.UTF_8)
        assertFalse(sent.contains("private phone")); assertFalse(sent.contains("private note")); assertFalse(sent.contains("unselected"))
        assertTrue(sent.contains("Selected"))
    }

    @Test fun explicitDeferredPermitExecutesOnceAndDoesNotScheduleOnLoadOrEnable() = runTest {
        val network = Network(); val feature = Feature().apply { rows += row() }
        val scheduled = mutableListOf<String>()
        val scheduler = object : DeferredSyncScheduler { override suspend fun enqueue(jobId: String) { scheduled += jobId }; override fun cancel() = Unit }
        val controller = SyncController(Files.createTempDirectory("sync-deferred-test").toFile(), Secrets(), { feature }, network, now = { 1000 }, deferredScheduler = scheduler)
        controller.load()
        controller.saveAndTest("https://sync.example.test", "destination", "device", "ephemeral-test-only-bearer".toCharArray())
        controller.enable(SyncAuthorization(ConnectionId("destination"), setOf(SyncCollection.NOTES), 1000))
        assertTrue(scheduled.isEmpty())
        val calls = network.requests.size
        controller.scheduleDeferredPass(DeferredSyncConsentPolicy.fingerprint(controller.state.value.configuration!!))
        assertEquals(1, scheduled.size)
        assertEquals(calls, network.requests.size)
        controller.pause() // Leaving the route pauses only foreground; explicit later consent remains.
        assertEquals(DeferredSyncOutcome.FINISHED, controller.runApprovedDeferredPass(scheduled.single()))
        assertEquals(DeferredSyncPhase.FINISHED, controller.state.value.deferredPermit!!.phase)
        val completedCalls = network.requests.size
        assertEquals(DeferredSyncOutcome.CANCELLED, controller.runApprovedDeferredPass(scheduled.single()))
        assertEquals(completedCalls, network.requests.size)
    }

    @Test fun cancellationDuringCoordinatorConstructionRevokesBeforeMutexAndSurvivesRestart() = runBlocking {
        val directory = Files.createTempDirectory("sync-cancel-publication-race").toFile()
        val network = Network(); val feature = Feature().apply { rows += row() }; val secrets = Secrets()
        val scheduled = mutableListOf<String>()
        val scheduler = object : DeferredSyncScheduler {
            override suspend fun enqueue(jobId: String) { scheduled += jobId }
            override fun cancel() = Unit // Deliberately no platform cancellation: local barrier must suffice.
        }
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        var blockConstruction = false
        val controller = SyncController(directory, secrets, {
            if (blockConstruction) { entered.countDown(); check(release.await(10, TimeUnit.SECONDS)) }
            feature
        }, network, now = { 1000 }, deferredScheduler = scheduler)
        controller.saveAndTest("https://sync.example.test", "destination", "device", "ephemeral-test-only-bearer".toCharArray())
        controller.enable(SyncAuthorization(ConnectionId("destination"), setOf(SyncCollection.NOTES), 1000))
        controller.scheduleDeferredPass(DeferredSyncConsentPolicy.fingerprint(controller.state.value.configuration!!))
        val callsBefore = network.requests.size
        blockConstruction = true
        val running = async(Dispatchers.Default) { controller.runApprovedDeferredPass(scheduled.single()) }
        try {
            withContext(Dispatchers.IO) { check(entered.await(10, TimeUnit.SECONDS)) }
            val cancelling = async(Dispatchers.Default) { controller.cancelDeferredPass() }
            withTimeout(10_000) { controller.state.first { it.deferredPermit?.phase == DeferredSyncPhase.CANCELLED } }
            assertFalse(running.isCompleted) // Durable revocation did not wait for the held UI mutex.
            assertEquals(DeferredSyncPhase.CANCELLED, FileDeferredSyncPermitStore(directory.resolve("deferred-permit.json")).read()!!.phase)
            release.countDown()
            assertEquals(DeferredSyncOutcome.CANCELLED, running.await())
            cancelling.await()
            assertEquals(callsBefore, network.requests.size)
            val restarted = SyncController(directory, secrets, { feature }, network, now = { 1000 }, deferredScheduler = scheduler)
            assertEquals(DeferredSyncOutcome.CANCELLED, restarted.runApprovedDeferredPass(scheduled.single()))
            assertEquals(callsBefore, network.requests.size)
        } finally { release.countDown() }
    }

    @Test fun cancellationDuringEnqueueCannotRearmTheSameApproval() = runBlocking {
        val directory = Files.createTempDirectory("sync-cancel-enqueue-race").toFile()
        val network = Network(); val feature = Feature(); val scheduled = mutableListOf<String>()
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val scheduler = object : DeferredSyncScheduler {
            override suspend fun enqueue(jobId: String) { scheduled += jobId; entered.complete(Unit); release.await() }
            override fun cancel() = Unit
        }
        val controller = SyncController(directory, Secrets(), { feature }, network, now = { 1000 }, deferredScheduler = scheduler)
        controller.saveAndTest("https://sync.example.test", "destination", "device", "ephemeral-test-only-bearer".toCharArray())
        controller.enable(SyncAuthorization(ConnectionId("destination"), setOf(SyncCollection.NOTES), 1000))
        val callsBefore = network.requests.size
        val scheduling = launch(Dispatchers.Default) { controller.scheduleDeferredPass(DeferredSyncConsentPolicy.fingerprint(controller.state.value.configuration!!)) }
        try {
            withTimeout(10_000) { entered.await() }
            val cancelling = async(Dispatchers.Default) { controller.cancelDeferredPass() }
            withTimeout(10_000) { controller.state.first { it.deferredPermit?.phase == DeferredSyncPhase.CANCELLED } }
            release.complete(Unit)
            scheduling.join(); cancelling.await()
            assertEquals(DeferredSyncPhase.CANCELLED, FileDeferredSyncPermitStore(directory.resolve("deferred-permit.json")).read()!!.phase)
            assertEquals(DeferredSyncOutcome.CANCELLED, controller.runApprovedDeferredPass(scheduled.single()))
            assertEquals(callsBefore, network.requests.size)
        } finally { release.complete(Unit) }
    }

    @Test fun exhaustedUnclaimedWorkerTerminatesOnlyItsMatchingWaitingPermit() = runTest {
        val directory = Files.createTempDirectory("sync-exhausted-unclaimed-worker").toFile()
        val network = Network(); val feature = Feature(); val scheduled = mutableListOf<String>()
        val scheduler = object : DeferredSyncScheduler { override suspend fun enqueue(jobId: String) { scheduled += jobId }; override fun cancel() = Unit }
        val controller = SyncController(directory, Secrets(), { feature }, network, now = { 1000 }, deferredScheduler = scheduler)
        controller.saveAndTest("https://sync.example.test", "destination", "device", "ephemeral-test-only-bearer".toCharArray())
        controller.enable(SyncAuthorization(ConnectionId("destination"), setOf(SyncCollection.NOTES), 1000))
        val fingerprint = DeferredSyncConsentPolicy.fingerprint(controller.state.value.configuration!!)
        controller.scheduleDeferredPass(fingerprint)
        val oldId = scheduled.single()
        val callsBefore = network.requests.size
        controller.recordDeferredWorkerExhausted(oldId)
        val store = FileDeferredSyncPermitStore(directory.resolve("deferred-permit.json"))
        assertEquals(DeferredSyncPhase.FAILED, store.read()!!.phase)
        assertEquals(0, store.read()!!.attempts) // The worker timed out before claiming a controller pass.
        assertEquals(DeferredSyncOutcome.CANCELLED, controller.runApprovedDeferredPass(oldId))
        assertEquals(callsBefore, network.requests.size)
        controller.scheduleDeferredPass(fingerprint)
        val replacement = store.read()!!
        assertNotEquals(oldId, replacement.jobId)
        controller.recordDeferredWorkerExhausted(oldId)
        assertEquals(replacement, store.read())
        store.write(replacement.copy(phase = DeferredSyncPhase.RUNNING))
        controller.recordDeferredWorkerExhausted(replacement.jobId)
        assertEquals(DeferredSyncPhase.RUNNING, store.read()!!.phase)
        store.write(replacement.copy(phase = DeferredSyncPhase.CANCELLED))
        controller.recordDeferredWorkerExhausted(replacement.jobId)
        assertEquals(DeferredSyncPhase.CANCELLED, store.read()!!.phase)
    }

    @Test fun deferredExpiryBetweenProbeAndPushBlocksRecordTransmission() = runTest {
        var clock = 1000L
        val network = Network(); val feature = Feature().apply { rows += row() }; val scheduled = mutableListOf<String>()
        val scheduler = object : DeferredSyncScheduler { override suspend fun enqueue(jobId: String) { scheduled += jobId }; override fun cancel() = Unit }
        val controller = SyncController(Files.createTempDirectory("sync-expiring-deferred-test").toFile(), Secrets(), { feature }, network, now = { clock }, deferredScheduler = scheduler)
        controller.saveAndTest("https://sync.example.test", "destination", "device", "ephemeral-test-only-bearer".toCharArray())
        controller.enable(SyncAuthorization(ConnectionId("destination"), setOf(SyncCollection.NOTES), clock))
        controller.scheduleDeferredPass(DeferredSyncConsentPolicy.fingerprint(controller.state.value.configuration!!))
        network.afterRequest = { clock = 1000 + DeferredSyncConsentPolicy.MAX_LIFETIME_MILLIS }
        assertEquals(DeferredSyncOutcome.FAILED, controller.runApprovedDeferredPass(scheduled.single()))
        assertTrue(network.requests.none { it.url.endsWith("/push") })
        assertEquals(DeferredSyncPhase.FAILED, controller.state.value.deferredPermit!!.phase)
    }

    @Test fun disconnectRevokesDeferredPermitBeforeAnyFutureRequest() = runTest {
        val network = Network(); val feature = Feature(); val scheduled = mutableListOf<String>()
        val scheduler = object : DeferredSyncScheduler { override suspend fun enqueue(jobId: String) { scheduled += jobId }; override fun cancel() = Unit }
        val controller = SyncController(Files.createTempDirectory("sync-cancel-deferred-test").toFile(), Secrets(), { feature }, network, now = { 1000 }, deferredScheduler = scheduler)
        controller.saveAndTest("https://sync.example.test", "destination", "device", "ephemeral-test-only-bearer".toCharArray())
        controller.enable(SyncAuthorization(ConnectionId("destination"), setOf(SyncCollection.NOTES), 1000))
        controller.scheduleDeferredPass(DeferredSyncConsentPolicy.fingerprint(controller.state.value.configuration!!))
        controller.disconnect()
        val calls = network.requests.size
        assertEquals(DeferredSyncOutcome.CANCELLED, controller.runApprovedDeferredPass(scheduled.single()))
        assertEquals(calls, network.requests.size)
        assertEquals(DeferredSyncPhase.CANCELLED, controller.state.value.deferredPermit!!.phase)
    }

    @Test fun selectingLocalRecordOptionsIsReadOnlyAndDoesNotContactServer() = runTest {
        val network = Network()
        val controller = SyncController(Files.createTempDirectory("sync-options-test").toFile(), Secrets(), { Feature() }, network,
            availableRecords = { listOf(SyncRecordOption("stable-id", "Same display name")) })
        controller.loadRecordOptions(SyncCollection.CONTACTS)
        assertEquals("stable-id", controller.state.value.recordOptions[SyncCollection.CONTACTS]!!.single().id)
        assertTrue(network.requests.isEmpty())
        assertFalse(controller.state.value.active)
    }

    @Test fun aSeparateConflictNoteIsAnIdempotentNonDestructiveAction() = runTest {
        val feature = Feature()
        val note = Note(RecordId("original"), "Original", "Preserved body", revision = 1)
        val payload = json.encodeToJsonElement(note).jsonObject
        val conflict = SyncConflict(ActionId("conflict-op"), RecordRef(RecordKind.NOTE, note.id), 0, 1, 2, payload, payload, setOf("body"))
        feature.preserved += conflict
        val copies = mutableMapOf<RecordId, Note>()
        val notes = object : NoteRepository {
            override fun observeNotes() = flowOf(copies.values.toList())
            override suspend fun get(id: RecordId) = copies[id]
            override suspend fun save(note: Note, expectedRevision: Long): WriteResult<Note> { copies[note.id] = note; return WriteResult.Saved(note) }
            override suspend fun delete(id: RecordId, expectedRevision: Long): WriteResult<Unit> = error("Must not delete")
        }
        val controller = SyncController(Files.createTempDirectory("sync-copy-test").toFile(), Secrets(), { feature }, Network(), noteRepository = { notes })
        controller.saveAndTest("https://sync.example.test", "destination", "device", "ephemeral-test-only-bearer".toCharArray())
        controller.enable(SyncAuthorization(ConnectionId("destination"), setOf(SyncCollection.NOTES), 1))
        controller.syncNow()
        controller.preserveNoteConflict(conflict, local = true)
        controller.preserveNoteConflict(conflict, local = true)
        assertEquals(1, copies.size)
        assertEquals(note.id, copies.values.single().conflictOf)
        assertEquals(note.body, copies.values.single().body)
        assertNotEquals(note.id, copies.keys.single())
        assertEquals(1, feature.preserved.size)
    }
}
