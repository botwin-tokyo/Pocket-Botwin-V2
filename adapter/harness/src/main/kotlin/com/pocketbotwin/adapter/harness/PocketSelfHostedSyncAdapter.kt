package com.pocketbotwin.adapter.harness

import com.pocketbotwin.core.contracts.SecretStore
import com.pocketbotwin.core.contracts.SyncAdapter
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.HttpRequest
import com.pocketbotwin.core.network.TransportException
import com.pocketbotwin.core.network.HttpTransport
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import javax.net.ssl.SSLException

/** This is Pocket's optional, versioned companion protocol. It is NOT an actual harness adapter. */
class PocketSelfHostedSyncAdapter(
    private val destinationId: ConnectionId,
    private val deviceId: DeviceId,
    private val baseUrl: String,
    private val credential: CredentialBinding,
    private val secrets: SecretStore,
    private val http: HttpTransport,
) : SyncAdapter {
    private val endpoint = baseUrl.trimEnd('/')
    init {
        require(EndpointPolicy.validate(baseUrl) is ValidationResult.Valid) { "A verified HTTPS endpoint is required" }
        require(credential.protocol == CREDENTIAL_PROTOCOL)
        require(CredentialBindingValidator.mayUse(credential, CREDENTIAL_PROTOCOL, "$endpoint/pocket-sync/v1/capabilities", credential.endpoint.remoteProfile)) { "Credential is not bound to this endpoint" }
    }
    override suspend fun probe(selection: SyncSelection): Outcome<SyncProbe> = safely {
        validateSelection(selection)
        val value = json.decodeFromString<SyncProbe>(request("capabilities", null))
        require(value.protocolVersion == PROTOCOL && value.compatible) { "Unsupported protocol" }
        value
    }
    override suspend fun push(selection: SyncSelection, mutations: List<Mutation>): Outcome<PushResult> = safely {
        validateSelection(selection)
        require(mutations.size in 1..100 && mutations.map { it.operationId }.distinct().size == mutations.size)
        require(mutations.all { it.isValid() && it.deviceId == deviceId && it.destinationId == destinationId && it.collection in selection.collections })
        json.decodeFromString<PushResult>(request("push", json.encodeToString(PushRequest(selection, mutations))))
    }
    override suspend fun pull(selection: SyncSelection, cursor: SyncCursor?): Outcome<PullPage> = safely {
        validateSelection(selection)
        require(selection.collections.size == 1)
        require(cursor == null || cursor.destinationId == destinationId && cursor.collection in selection.collections)
        val page = json.decodeFromString<PullPage>(request("pull", json.encodeToString(PullRequest(selection, cursor))))
        require(page.mutations.size <= 100 && page.mutations.all { it.isValid() && it.destinationId == destinationId && it.collection in selection.collections })
        require(page.nextCursor?.let { it.destinationId == destinationId && it.collection in selection.collections && it.value.length in 1..4096 } == true)
        page
    }
    override suspend fun ack(cursor: SyncCursor): Outcome<Unit> = safely {
        require(cursor.destinationId == destinationId && cursor.value.length in 1..4096)
        val result = json.decodeFromString<AckResult>(request("ack", json.encodeToString(cursor)))
        require(result.ok)
    }
    private fun validateSelection(selection: SyncSelection) {
        require(selection.destinationId == destinationId && selection.collections.isNotEmpty())
        require(SyncCollection.CONTACTS !in selection.collections || selection.contactFields.isNotEmpty())
    }
    private suspend fun request(route: String, body: String?): String {
        val bytes = body?.toByteArray(Charsets.UTF_8)
        require(bytes == null || bytes.size <= MAX_BYTES) { "Request exceeds limit" }
        val url = "$endpoint/pocket-sync/v1/$route"
        check(CredentialBindingValidator.mayUse(credential, CREDENTIAL_PROTOCOL, url, credential.endpoint.remoteProfile))
        val material = when (val found = secrets.read(credential)) {
            is Outcome.Success -> found.value
            else -> throw SyncHttpFailure(401, "SYNC_CREDENTIAL_REQUIRED")
        }
        val response = material.use { secret ->
            require(secret.bytes.size in 16..4096)
            val token = secret.bytes.toString(Charsets.UTF_8)
            require(token.all { it.code in 33..126 })
            http.execute(HttpRequest(url, if (body == null) "GET" else "POST", mapOf("Authorization" to "Bearer $token", "Content-Type" to "application/json", "Accept" to "application/json"), bytes, timeoutMillis = 20_000, maxResponseBytes = MAX_BYTES))
        }
        if (response.status !in 200..299) {
            val code = runCatching { json.decodeFromString<JsonObject>(response.text())["code"]?.jsonPrimitive?.content }.getOrNull()
            throw SyncHttpFailure(response.status, code?.takeIf { it in SAFE_CODES } ?: "SYNC_HTTP_${response.status}")
        }
        return response.text()
    }
    private suspend fun <T> safely(block: suspend () -> T): Outcome<T> = try { Outcome.Success(block()) }
    catch (cancelled: CancellationException) { throw cancelled }
    catch (failure: SyncHttpFailure) {
        Outcome.Failure(AppError("sync", "replicate", failure.code, when (failure.status) {
            401, 403 -> "Sync authorization was rejected. Reauthorize this device; local data is unchanged."
            410 -> "The sync cursor expired. Review and explicitly request a retained-history replay."
            409 -> "The server rejected a reused operation identity. Pending changes were preserved."
            else -> "The sync server could not complete this request. Pending changes were preserved."
        }, retryable = failure.status in setOf(408, 429, 500, 502, 503, 504), remediation = if (failure.status in setOf(401, 403)) Remediation.REAUTHORIZE else Remediation.OPEN_SETTINGS))
    }
    catch (_: SSLException) { Outcome.Failure(AppError("sync", "replicate", "SYNC_TLS_FAILED", "Sync could not verify the server's secure connection. Review the endpoint and certificate.", remediation = Remediation.OPEN_SETTINGS)) }
    catch (failure: TransportException) { Outcome.Failure(AppError("sync", "replicate", "SYNC_TRANSPORT_REJECTED", "The sync connection violated its security or response limits. Review the endpoint before retrying.", remediation = Remediation.OPEN_SETTINGS)) }
    catch (_: IllegalArgumentException) { Outcome.Failure(AppError("sync", "replicate", "SYNC_CONTRACT_INVALID", "The selected sync contract or response is invalid. No unsafe change was applied.", remediation = Remediation.OPEN_SETTINGS)) }
    catch (_: Exception) { Outcome.Failure(AppError("sync", "replicate", "SYNC_UNREACHABLE", "The sync server could not be reached. Pending changes remain on this device.", retryable = true, remediation = Remediation.RETRY_SAFE_READ)) }
    private class SyncHttpFailure(val status: Int, val code: String) : Exception(code)
    @Serializable private data class PushRequest(val selection: SyncSelection, val mutations: List<Mutation>)
    @Serializable private data class PullRequest(val selection: SyncSelection, val cursor: SyncCursor?, val limit: Int = 100)
    @Serializable private data class AckResult(val ok: Boolean)
    companion object {
        const val PROTOCOL = "pocket-sync/1"
        const val CREDENTIAL_PROTOCOL = "pocket-sync-v1"
        private const val MAX_BYTES = 1024 * 1024
        private val SAFE_CODES = setOf("CURSOR_EXPIRED", "CURSOR_INVALID", "SCOPE_DENIED", "DEVICE_REVOKED", "SCHEMA_MISMATCH", "OPERATION_REUSED", "BODY_TOO_LARGE", "SERVER_BUSY", "INVALID_REQUEST", "SYNC_CREDENTIAL_REQUIRED")
        private val json = Json { encodeDefaults = true; ignoreUnknownKeys = false }
    }
}
