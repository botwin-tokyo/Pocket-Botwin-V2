package com.pocketbotwin.core.model

/** Ephemeral domain types, deliberately not serializable. Never log credential values. */
data class VaultSummary(val id: String, val name: String, val domain: String? = null, val accountLabel: String? = null)
class VaultCredential(val id: String, val username: String, val password: String) {
    override fun toString() = "VaultCredential([redacted])"
}
enum class VaultFailure { UNCONFIGURED, OFFLINE, UNAUTHORIZED, RATE_LIMITED, UNAVAILABLE, INVALID_RESPONSE, NOT_FOUND }
sealed interface VaultResult<out T> {
    data class Ready<T>(val value: T) : VaultResult<T>
    data class Failed(val reason: VaultFailure) : VaultResult<Nothing>
}
