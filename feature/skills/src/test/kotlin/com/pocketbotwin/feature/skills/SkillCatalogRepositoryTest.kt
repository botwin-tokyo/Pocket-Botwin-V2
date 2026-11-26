package com.pocketbotwin.feature.skills

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SkillCatalogRepositoryTest {
    private val a = ConnectionProfile(ConnectionId("a"), "A", ConnectionMode.HERMES, EndpointIdentity("https://a.example"), ModelConfig("hermes-api-v1"), SecretRef("a1"))
    private val b = a.copy(id = ConnectionId("b"), endpointIdentity = EndpointIdentity("https://b.example"))
    private val entries = listOf(AgentSkill("one", "Research", "Find sources", "Research"))
    private class MemoryStore : SkillCatalogStore {
        val snapshots = mutableMapOf<SkillCatalogSource, SkillCatalogSnapshot>()
        var failWrite = false
        override suspend fun read(source: SkillCatalogSource) = snapshots[source]
        override suspend fun write(snapshot: SkillCatalogSnapshot) { if (failWrite) error("disk full"); snapshots[snapshot.source] = snapshot }
        override suspend fun retain(sources: Set<SkillCatalogSource>) { snapshots.keys.retainAll(sources) }
    }
    @Test fun cacheFirstFreshnessManualCooldownAndOfflineRetention() = runTest {
        var now = 100000L; var calls = 0
        var response: SkillCatalogResult = SkillCatalogResult.Loaded(entries)
        val store = MemoryStore()
        val repo = SkillCatalogRepository(store, SkillCatalogClient { calls++; response }, { now })
        val source = SkillCatalogSource.from(a)
        repo.bind(a, setOf(source)); repo.refresh()
        assertEquals(1, calls); assertEquals(entries, repo.state.value.snapshot!!.entries)
        repo.refresh(true); assertEquals(1, calls)
        now += 10001; repo.refresh(); assertEquals(1, calls)
        repo.refresh(true); assertEquals(2, calls)
        now += SkillCatalogRepository.FRESH_MILLIS
        response = SkillCatalogResult.Failed(SkillCatalogError.NETWORK, "Offline")
        repo.refresh(); assertEquals(3, calls)
        assertEquals(entries, repo.state.value.snapshot!!.entries)
        assertEquals(SkillCatalogError.NETWORK, repo.state.value.error!!.kind)
        val restarted = SkillCatalogRepository(store, SkillCatalogClient { response }, { now })
        restarted.bind(a, setOf(source))
        assertEquals(entries, restarted.state.value.snapshot!!.entries)
    }
    @Test fun parallelRefreshCoalescesAndLateResponseCannotReplaceSelectedSource() = runTest {
        val deferred = CompletableDeferred<SkillCatalogResult>(); var calls = 0
        val store = MemoryStore()
        val repo = SkillCatalogRepository(store, SkillCatalogClient { calls++; deferred.await() }, { 100000 })
        val allowed = setOf(SkillCatalogSource.from(a), SkillCatalogSource.from(b))
        repo.bind(a, allowed)
        val first = launch { repo.refresh() }; runCurrent()
        repo.refresh(true); assertEquals(1, calls)
        repo.bind(b, allowed)
        deferred.complete(SkillCatalogResult.Loaded(entries)); first.join()
        assertEquals(SkillCatalogSource.from(b), repo.state.value.source)
        assertNull(repo.state.value.snapshot); assertTrue(store.snapshots.isEmpty())
    }
    @Test fun switchingAwayAndBackDoesNotStartConcurrentRequestsForSameSource() = runTest {
        var now = 100000L; var calls = 0
        val deferred = CompletableDeferred<SkillCatalogResult>()
        val repo = SkillCatalogRepository(MemoryStore(), SkillCatalogClient { calls++; deferred.await() }, { now })
        val allowed = setOf(SkillCatalogSource.from(a), SkillCatalogSource.from(b))
        repo.bind(a, allowed); val pending = launch { repo.refresh() }; runCurrent()
        repo.bind(b, allowed); now += 20000; repo.bind(a, allowed); repo.refresh(true)
        assertEquals(1, calls)
        deferred.complete(SkillCatalogResult.Loaded(entries)); pending.join()
        assertFalse(repo.state.value.refreshing); assertNull(repo.state.value.snapshot)
        repo.refresh(true); assertEquals(2, calls); assertNotNull(repo.state.value.snapshot)
    }
    @Test fun deletionAndCredentialRotationRejectInFlightResponse() = runTest {
        for (replacement in listOf(null, a.copy(secretRef = SecretRef("a2")))) {
            val deferred = CompletableDeferred<SkillCatalogResult>()
            val store = MemoryStore()
            val repo = SkillCatalogRepository(store, SkillCatalogClient { deferred.await() }, { 100000 })
            repo.bind(a, setOf(SkillCatalogSource.from(a)))
            val fetch = launch { repo.refresh() }; runCurrent()
            repo.bind(replacement, setOfNotNull(replacement?.let(SkillCatalogSource::from)))
            deferred.complete(SkillCatalogResult.Loaded(entries)); fetch.join()
            assertNull(repo.state.value.snapshot); assertTrue(store.snapshots.isEmpty())
        }
    }
    @Test fun retryAfterSurvivesSourceSwitchAndValidEmptyReplacesOldCatalog() = runTest {
        var now = 100000L; var calls = 0
        var response: SkillCatalogResult = SkillCatalogResult.Loaded(entries)
        val store = MemoryStore()
        val repo = SkillCatalogRepository(store, SkillCatalogClient { calls++; response }, { now })
        val allowed = setOf(SkillCatalogSource.from(a), SkillCatalogSource.from(b))
        repo.bind(a, allowed); repo.refresh()
        now += 11000
        response = SkillCatalogResult.Failed(SkillCatalogError.RATE_LIMITED, "Wait", 120000)
        repo.refresh(true)
        repo.bind(b, allowed); repo.bind(a, allowed)
        now += 60000; repo.refresh(true); assertEquals(2, calls)
        now += 60001; response = SkillCatalogResult.Loaded(emptyList()); repo.refresh(true)
        assertEquals(3, calls); assertTrue(repo.state.value.snapshot!!.entries.isEmpty())
        assertNull(repo.state.value.error)
    }
    @Test fun storageFailureKeepsSnapshotAndCancellationClearsSpinner() = runTest {
        var now = 100000L
        val store = MemoryStore()
        val repo = SkillCatalogRepository(store, SkillCatalogClient { SkillCatalogResult.Loaded(entries) }, { now })
        val source = SkillCatalogSource.from(a)
        repo.bind(a, setOf(source)); repo.refresh()
        val original = repo.state.value.snapshot
        store.failWrite = true; now += 11000; repo.refresh(true)
        assertEquals(original, repo.state.value.snapshot); assertEquals(SkillCatalogError.STORAGE, repo.state.value.error!!.kind)
        val waiting = SkillCatalogRepository(store, SkillCatalogClient { awaitCancellation() }, { now })
        waiting.bind(a, setOf(source)); val job = launch { waiting.refresh(true) }; runCurrent()
        assertTrue(waiting.state.value.refreshing); job.cancelAndJoin(); assertFalse(waiting.state.value.refreshing)
    }
}
