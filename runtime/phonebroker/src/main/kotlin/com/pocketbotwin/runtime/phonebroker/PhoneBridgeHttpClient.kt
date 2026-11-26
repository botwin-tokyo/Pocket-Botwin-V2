package com.pocketbotwin.runtime.phonebroker

import com.pocketbotwin.core.contracts.Clock
import com.pocketbotwin.core.contracts.SecretStore
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

/** A separate explicitly paired companion profile; never inferred from a Hermes run URL/token. */
data class PhoneBridgeEndpoint(val connectionId: ConnectionId, val endpoint: EndpointIdentity, val secretRef: SecretRef,
    val deviceId: DeviceId, val principal: RemotePrincipal, val pairingExpiresAtEpochMillis: Long)
@Serializable data class PhoneBridgeDelivery(val request: PhoneBridgeRequest, val cancelled: Boolean = false)
@Serializable private data class PhoneBridgePage(val schemaVersion: Int, val items: List<PhoneBridgeDelivery>)

/** No listener/polling is started by construction. Owner calls refresh/fetch only while enabled. */
class PhoneBridgeHttpClient(private val config: PhoneBridgeEndpoint, private val transport: HttpTransport, private val secrets: SecretStore, private val clock: Clock) {
    private val json = Json { ignoreUnknownKeys = false; encodeDefaults = true }
    @Volatile private var authenticatedUntil = 0L
    @Volatile private var enabled = true
    /** Revalidate with refreshAuthentication immediately before a consequential local decision. */
    fun authenticatedSession(): AuthenticatedPhoneBridgeSession? {
        val now = clock.nowEpochMillis()
        if (!enabled || now >= authenticatedUntil || now >= config.pairingExpiresAtEpochMillis) return null
        return AuthenticatedPhoneBridgeSession(config.deviceId, PhoneTrustContext(config.principal, config.connectionId, config.endpoint), minOf(authenticatedUntil, config.pairingExpiresAtEpochMillis))
    }
    suspend fun refreshAuthentication(): Outcome<Unit> = when (val response = call("capabilities", null)) {
        is Outcome.Success -> try {
            val root = json.parseToJsonElement(response.value).jsonObject
            require(root["protocolVersion"] == JsonPrimitive(PROTOCOL) && root["schemaVersion"] == JsonPrimitive(1) && root["sensorRequests"] == JsonPrimitive(false))
            require(root["role"] == JsonPrimitive("phone") && root["deviceId"] == JsonPrimitive(config.deviceId.value) && root["connectionId"] == JsonPrimitive(config.connectionId.value))
            require(json.decodeFromJsonElement<RemotePrincipal>(root.getValue("principal")) == config.principal &&
                json.decodeFromJsonElement<EndpointIdentity>(root.getValue("destination")) == config.endpoint)
            val serverExpiry = root.getValue("validUntilEpochMillis").jsonPrimitive.long
            require(serverExpiry >= config.pairingExpiresAtEpochMillis && serverExpiry > clock.nowEpochMillis())
            authenticatedUntil = minOf(clock.nowEpochMillis() + 60_000, config.pairingExpiresAtEpochMillis, serverExpiry)
            Outcome.Success(Unit)
        } catch (_: Exception) { authenticatedUntil = 0; failure("INCOMPATIBLE_PROTOCOL", "This endpoint does not implement the selected Pocket phone protocol") }
        is Outcome.Failure -> response
        is Outcome.Unsupported -> response
    }
    suspend fun fetchPending(): Outcome<List<PhoneBridgeDelivery>> {
        if (authenticatedSession() == null) return failure("AUTHENTICATION_REQUIRED", "Verify this exact phone identity before reading its queue")
        return when (val response = call("pending", null)) {
        is Outcome.Success -> try {
            val page = json.decodeFromString<PhoneBridgePage>(response.value)
            require(page.schemaVersion == 1 && page.items.size <= 20 && page.items.map { it.request.proposal.actionId }.distinct().size == page.items.size)
            require(page.items.all { it.request.deviceId == config.deviceId && it.request.proposal.principal == config.principal &&
                it.request.proposal.connectionId == config.connectionId && it.request.proposal.destination == config.endpoint })
            Outcome.Success(page.items)
        } catch (_: Exception) { authenticatedUntil = 0; failure("INVALID_PHONE_PAGE", "The phone queue returned invalid or differently scoped requests") }
        is Outcome.Failure -> response
        is Outcome.Unsupported -> response
    }
    }
    suspend fun sendResult(request: PhoneBridgeRequest, result: PhoneBridgeResult): Outcome<Unit> {
        if (result.deviceId != config.deviceId || request.deviceId != config.deviceId || request.requestDigest != result.requestDigest ||
            request.proposal.actionId != result.receipt.actionId || request.proposal.destination != config.endpoint ||
            request.proposal.connectionId != config.connectionId || request.proposal.principal != config.principal) return failure("AUTHORITY_MISMATCH", "This phone receipt belongs to a different device")
        if (authenticatedSession() == null) return failure("AUTHENTICATION_REQUIRED", "Verify this exact phone identity before transmitting its saved receipt")
        return when (val response = call("receipts", json.encodeToString(result).toByteArray())) {
            is Outcome.Success -> try {
                require(json.parseToJsonElement(response.value).jsonObject["accepted"] == JsonPrimitive(true)); Outcome.Success(Unit)
            } catch (_: Exception) { invalidateAuthentication(); failure("RECEIPT_UNCONFIRMED", "The companion did not confirm this exact saved receipt. Keep it for reconciliation") }
            is Outcome.Failure -> response
            is Outcome.Unsupported -> response
        }
    }
    fun disconnect() { enabled = false; invalidateAuthentication() }
    private fun invalidateAuthentication() { authenticatedUntil = 0 }
    private suspend fun call(route: String, body: ByteArray?): Outcome<String> {
        if (!enabled) return failure("PHONE_DISABLED", "This phone companion was disconnected; explicitly pair or enable it before access")
        if (clock.nowEpochMillis() >= config.pairingExpiresAtEpochMillis) { invalidateAuthentication(); return failure("PAIRING_EXPIRED", "Re-pair this specific phone companion before continuing") }
        val base = config.endpoint
        if (EndpointPolicy.validate(base.origin + base.pathScope, base.remoteProfile).valueOrNull() != base) return failure("INVALID_ENDPOINT", "Select the canonical HTTPS phone companion base URL")
        val url = base.origin + base.pathScope.trimEnd('/') + "/" + route
        val binding = CredentialBinding(config.secretRef, CREDENTIAL_PROTOCOL, base)
        if (!CredentialBindingValidator.mayUse(binding, CREDENTIAL_PROTOCOL, url, base.remoteProfile)) return failure("CREDENTIAL_SCOPE", "The phone token is not bound to that exact destination")
        val secret = when (val read = secrets.read(binding)) { is Outcome.Success -> read.value; else -> return failure("KEY_UNAVAILABLE", "The separate phone companion credential is unavailable") }
        return secret.use {
            if (it.bytes.isEmpty() || it.bytes.size > 8192 || it.bytes.any { b -> b.toInt() !in 33..126 }) return@use failure("INVALID_KEY", "Re-enter the phone companion token")
            if (body != null && body.size > 1_100_000) return@use failure("OUTPUT_TOO_LARGE", "This selected result exceeds the phone reply limit")
            try {
                val response = transport.execute(HttpRequest(url, if (body == null) "GET" else "POST",
                    mapOf("Authorization" to "Bearer ${it.bytes.toString(Charsets.US_ASCII)}", "Accept" to "application/json", "Content-Type" to "application/json"), body,
                    timeoutMillis = 15_000, maxResponseBytes = 1_100_000))
                if (response.status != 200) {
                    invalidateAuthentication()
                    return@use failure(when (response.status) { 401, 403 -> "AUTH_REJECTED"; 409 -> "REQUEST_CHANGED"; 429 -> "RATE_LIMITED"; else -> "PHONE_REQUEST_FAILED" },
                        "The phone companion rejected this request. Nothing was automatically retried")
                }
                require(response.body.size <= 1_100_000)
                val type = response.headers.entries.firstOrNull { entry -> entry.key.equals("Content-Type", true) }?.value?.firstOrNull()?.substringBefore(';')?.trim()
                require(type == "application/json")
                Outcome.Success(Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(response.body)).toString())
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { invalidateAuthentication(); failure("PHONE_CONNECTION_FAILED", "The configured phone companion could not be reached or verified. Its saved requests and receipts remain local") }
        }
    }
    private fun failure(code: String, message: String) = Outcome.Failure(AppError("phonebridge", "transport", code, message))
    companion object {
        const val PROTOCOL = "pocket-phone-bridge/1"
        const val CREDENTIAL_PROTOCOL = "pocket-phone-bridge-v1"
    }
}
