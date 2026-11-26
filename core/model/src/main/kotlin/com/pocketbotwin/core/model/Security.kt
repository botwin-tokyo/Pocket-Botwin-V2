package com.pocketbotwin.core.model

import kotlinx.serialization.Serializable

@Serializable enum class Remediation { NONE, RETRY_SAFE_READ, RECONCILE, EDIT_INPUT, REAUTHORIZE, OPEN_SETTINGS, RESTORE_BACKUP }
@Serializable data class AppError(
    val feature: String,
    val operation: String,
    val code: String,
    val userMessage: String,
    val retryable: Boolean = false,
    val traceId: String? = null,
    val requestId: RequestId? = null,
    val remediation: Remediation = Remediation.NONE,
)
sealed interface Outcome<out T> {
    data class Success<T>(val value: T) : Outcome<T>
    data class Failure(val error: AppError) : Outcome<Nothing>
    data class Unsupported(val reason: String) : Outcome<Nothing>
}
@Serializable enum class Severity { INFO, WARNING, ERROR }
/** Deliberately has no arbitrary attributes, payload, Throwable or free-form body field. */
@Serializable data class DiagnosticEvent(
    val schemaVersion: Int = CONTRACT_VERSION,
    val timestampEpochMillis: Long,
    val feature: String,
    val operation: String,
    val severity: Severity,
    val outcomeCode: String,
    val traceId: String,
    val durationMillis: Long? = null,
)
@Serializable data class CredentialBinding(
    val secretRef: SecretRef,
    val protocol: String,
    val endpoint: EndpointIdentity,
)
object CredentialBindingValidator {
    fun mayUse(binding: CredentialBinding, protocol: String, destination: String, remoteProfile: String?): Boolean {
        if (protocol != binding.protocol || remoteProfile != binding.endpoint.remoteProfile) return false
        val target = EndpointPolicy.validate(destination, remoteProfile).valueOrNull() ?: return false
        val bound = EndpointPolicy.validate(binding.endpoint.origin + binding.endpoint.pathScope, remoteProfile).valueOrNull() ?: return false
        return target.origin == bound.origin && (bound.pathScope == "/" || target.pathScope == bound.pathScope || target.pathScope.startsWith(bound.pathScope + "/"))
    }
}
@Serializable enum class AccountStatus { DISCONNECTED, CONNECTING, CONNECTED, EXPIRED, REVOKED, ERROR }
@Serializable data class AccountLink(val id: String, val provider: String, val scopes: List<String>, val status: AccountStatus, val lastError: AppError? = null)
@Serializable data class DisconnectResult(val localCredentialsRemoved: Boolean, val remoteRevocationConfirmed: Boolean)
object ExportRedactionPolicy {
    val excludedCategories: Set<String> = setOf("credentials", "authentication", "signing_material", "temporary_audio", "raw_diagnostics")
    fun isSafe(manifest: ExportManifest): Boolean = manifest.schemaVersion == CONTRACT_VERSION && manifest.exclusions.containsAll(excludedCategories)
}
