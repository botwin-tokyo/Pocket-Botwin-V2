package com.pocketbotwin.feature.passwordmanager

import com.pocketbotwin.core.contracts.PasswordVaultProvider
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class VaultUiState(val entries: List<VaultSummary> = emptyList(), val selected: VaultSummary? = null,
    val credential: VaultCredential? = null, val loading: Boolean = false, val failure: VaultFailure? = null)
/** UI-thread owned, in-memory only. Generation checks reject late results after navigation/lock. */
class VaultSession(val provider: PasswordVaultProvider) {
    private var generation = 0
    private val mutable = MutableStateFlow(VaultUiState())
    val state = mutable.asStateFlow()
    fun clear() { generation++; mutable.value = VaultUiState() }
    fun back() { generation++; mutable.value = VaultUiState(entries = mutable.value.entries) }
    private suspend fun <T> guarded(block: suspend () -> VaultResult<T>): VaultResult<T> = try { block() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { VaultResult.Failed(VaultFailure.UNAVAILABLE) }
    suspend fun refresh() {
        val ticket = ++generation
        mutable.value = VaultUiState(loading = true)
        val result = guarded { provider.list() }
        if (ticket != generation) return
        mutable.value = when (result) {
            is VaultResult.Ready -> if (result.value.size <= 5000 && result.value.map { it.id }.distinct().size == result.value.size)
                VaultUiState(entries = result.value) else VaultUiState(failure = VaultFailure.INVALID_RESPONSE)
            is VaultResult.Failed -> VaultUiState(failure = result.reason)
        }
    }
    suspend fun select(id: String) {
        val entry = mutable.value.entries.firstOrNull { it.id == id } ?: return
        val ticket = ++generation
        mutable.value = mutable.value.copy(selected = entry, credential = null, loading = true, failure = null)
        val result = guarded { provider.detail(id) }
        if (ticket != generation) return
        mutable.value = when (result) {
            is VaultResult.Ready -> if (result.value.id == id) mutable.value.copy(credential = result.value, loading = false)
                else mutable.value.copy(loading = false, failure = VaultFailure.INVALID_RESPONSE)
            is VaultResult.Failed -> mutable.value.copy(loading = false, failure = result.reason)
        }
    }
}
