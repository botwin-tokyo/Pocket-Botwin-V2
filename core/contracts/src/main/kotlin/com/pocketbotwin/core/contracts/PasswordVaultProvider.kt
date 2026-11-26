package com.pocketbotwin.core.contracts

import com.pocketbotwin.core.model.*

/** Read-only boundary. The Archive wire contract will be supplied separately. */
interface PasswordVaultProvider {
    val configured: Boolean
    suspend fun list(): VaultResult<List<VaultSummary>>
    suspend fun detail(id: String): VaultResult<VaultCredential>
}
object UnconfiguredPasswordVault : PasswordVaultProvider {
    override val configured = false
    override suspend fun list() = VaultResult.Failed(VaultFailure.UNCONFIGURED)
    override suspend fun detail(id: String) = VaultResult.Failed(VaultFailure.UNCONFIGURED)
}
