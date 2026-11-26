package com.pocketbotwin.feature.skills

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Serializes cache commits with source invalidation; network calls never hold the mutex. */
class SkillCatalogRepository(private val store: SkillCatalogStore, private val client: SkillCatalogClient, private val now: () -> Long = System::currentTimeMillis) {
    private val mutable = MutableStateFlow(SkillCatalogState())
    val state = mutable.asStateFlow()
    private val mutex = Mutex()
    private var profile: ConnectionProfile? = null
    private var generation = 0L
    private val inFlight = mutableSetOf<SkillCatalogSource>()
    private val nextAttempts = mutableMapOf<SkillCatalogSource, Long>()

    suspend fun bind(selected: ConnectionProfile?, allowed: Set<SkillCatalogSource>) = mutex.withLock {
        val source = selected?.let(SkillCatalogSource::from)?.takeIf { it in allowed }
        val previous = mutable.value.source
        if (previous != source) { generation++; profile = selected; mutable.value = SkillCatalogState(source = source) }
        else profile = selected
        nextAttempts.keys.retainAll(allowed)
        try { store.retain(allowed) } catch (e: CancellationException) { throw e } catch (_: Exception) {
            mutable.value = mutable.value.copy(error = storageError())
        }
        if (source != null && previous != source) {
            try { mutable.value = SkillCatalogState(source, store.read(source), refreshing = source in inFlight, retryAt = nextAttempts[source] ?: 0) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { mutable.value = SkillCatalogState(source = source, error = storageError()) }
        }
    }

    suspend fun refresh(manual: Boolean = false) {
        val ticket = mutex.withLock {
            val current = mutable.value
            val selected = profile ?: return
            val source = current.source ?: return
            val time = now()
            if (current.refreshing || source in inFlight || time < current.retryAt) return
            if (!manual && current.snapshot?.let { time >= it.fetchedAt && time - it.fetchedAt < FRESH_MILLIS } == true) return
            inFlight += source
            nextAttempts[source] = time + COOLDOWN_MILLIS
            mutable.value = current.copy(refreshing = true, error = null, retryAt = time + COOLDOWN_MILLIS)
            Triple(selected, source, generation)
        }
        try {
            val result = client.fetch(ticket.first)
            mutex.withLock {
                if (generation != ticket.third || mutable.value.source != ticket.second) return@withLock
                when (result) {
                    is SkillCatalogResult.Loaded -> {
                        val snapshot = SkillCatalogSnapshot(ticket.second, now(), result.entries)
                        try {
                            store.write(snapshot)
                            mutable.value = mutable.value.copy(snapshot = snapshot, refreshing = false, error = null)
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { mutable.value = mutable.value.copy(refreshing = false, error = storageError()) }
                    }
                    is SkillCatalogResult.Failed -> {
                        val wait = maxOf(COOLDOWN_MILLIS, result.retryAfterMillis ?: COOLDOWN_MILLIS)
                        val retry = now() + wait
                        nextAttempts[ticket.second] = retry
                        mutable.value = mutable.value.copy(refreshing = false, error = result, retryAt = retry)
                    }
                }
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) { mutex.withLock { if (generation == ticket.third) mutable.value = mutable.value.copy(refreshing = false) } }
            throw e
        } catch (_: Exception) {
            mutex.withLock { if (generation == ticket.third) mutable.value = mutable.value.copy(refreshing = false, error = SkillCatalogResult.Failed(SkillCatalogError.NETWORK, "The catalog could not be refreshed. Try again later.")) }
        } finally {
            withContext(NonCancellable) { mutex.withLock {
                inFlight -= ticket.second
                if (mutable.value.source == ticket.second) mutable.value = mutable.value.copy(refreshing = false)
            } }
        }
    }
    companion object {
        const val FRESH_MILLIS = 24 * 60 * 60 * 1000L
        const val COOLDOWN_MILLIS = 10_000L
        private fun storageError() = SkillCatalogResult.Failed(SkillCatalogError.STORAGE, "The saved catalog could not be read or updated. Retry refresh; other app data is unchanged.")
    }
}
