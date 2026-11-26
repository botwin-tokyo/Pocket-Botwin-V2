package com.pocketbotwin.feature.passwordmanager
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

class VaultSessionTest {
    private val entry = VaultSummary("one", "Example", "example.invalid", "Test account")
    @Test fun lateDetailCannotRestoreAfterBackgroundClear() = runTest {
        val pending = CompletableDeferred<VaultResult<VaultCredential>>()
        val provider = object : PasswordVaultProvider {
            override val configured = true
            override suspend fun list() = VaultResult.Ready(listOf(entry))
            override suspend fun detail(id: String) = pending.await()
        }
        val session = VaultSession(provider); session.refresh()
        val job = launch(start = CoroutineStart.UNDISPATCHED) { session.select("one") }
        session.clear()
        pending.complete(VaultResult.Ready(VaultCredential("one", "fake", "fake-secret")))
        job.join()
        assertNull(session.state.value.credential)
        assertNull(session.state.value.selected)
        assertTrue(session.state.value.entries.isEmpty())
    }
    @Test fun mismatchedDetailNeverDisplayedAndExceptionsAreSanitized() = runTest {
        val provider = object : PasswordVaultProvider {
            override val configured = true
            override suspend fun list() = VaultResult.Ready(listOf(entry))
            override suspend fun detail(id: String) = VaultResult.Ready(VaultCredential("wrong", "fake", "fake-secret"))
        }
        val session = VaultSession(provider); session.refresh(); session.select("one")
        assertEquals(VaultFailure.INVALID_RESPONSE, session.state.value.failure)
        assertNull(session.state.value.credential)
        session.back(); assertNull(session.state.value.selected)
        assertEquals(1, session.state.value.entries.size)
    }
    @Test fun unconfiguredAndDuplicateEntriesAreExplicitErrors() = runTest {
        val session = VaultSession(UnconfiguredPasswordVault); session.refresh()
        assertEquals(VaultFailure.UNCONFIGURED, session.state.value.failure)
        val duplicate = object : PasswordVaultProvider {
            override val configured = true
            override suspend fun list() = VaultResult.Ready(listOf(entry, entry))
            override suspend fun detail(id: String) = error("not called")
        }
        val other = VaultSession(duplicate); other.refresh()
        assertEquals(VaultFailure.INVALID_RESPONSE, other.state.value.failure)
        assertFalse(VaultCredential("id", "user", "secret").toString().contains("secret"))
        assertEquals(listOf(entry), filterVault(listOf(entry), "EXAMPLE.INVALID"))
    }
}
