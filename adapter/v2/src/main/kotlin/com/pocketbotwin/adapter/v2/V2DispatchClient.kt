package com.pocketbotwin.adapter.v2

import com.pocketbotwin.core.contracts.SecretStore
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

/** Only module-owned fixed services/allowlists may construct this transport. */
internal class V2DispatchClient(private val connection: V2ScheduleConnection,
    private val transport: HttpTransport, private val secrets: SecretStore,
    private val protocol: String, private val service: String,
    private val reads: Set<String>, private val writes: Set<String>, private val maxBytes: Int = 4_000_000) {
    suspend fun dispatch(operation: String, payload: JsonObject, key: String? = null): Outcome<JsonElement> {
        require(operation in reads || operation in writes)
        if (operation in writes) require(key != null && key.matches(Regex("[A-Za-z0-9_-]{16,128}")))
        val endpoint = connection.endpoint
        require(EndpointPolicy.validate(endpoint.origin + endpoint.pathScope).valueOrNull() == endpoint && endpoint.remoteProfile == null)
        val url = endpoint.origin + endpoint.pathScope.trimEnd('/') + "/v1/$service/dispatch"
        val ref = if (operation in reads) connection.readSecret else connection.writeSecret
        val binding = CredentialBinding(ref, protocol, endpoint)
        if (!CredentialBindingValidator.mayUse(binding, protocol, url, null)) return error("CREDENTIAL_SCOPE", "The key is not bound to this V2 endpoint")
        val material = when (val result = secrets.read(binding)) { is Outcome.Success -> result.value; else -> return error("KEY_UNAVAILABLE", "Re-enter this service's connection key") }
        return material.use { secret ->
            if (secret.bytes.isEmpty() || secret.bytes.size > 8192 || secret.bytes.any { it.toInt() !in 33..126 }) return@use error("INVALID_KEY", "Enter a valid bearer key")
            try {
                val body = buildJsonObject { put("operation", operation); put("payload", payload); key?.let { put("key", it) } }
                val response = transport.execute(HttpRequest(url, "POST", mapOf("Authorization" to "Bearer ${secret.bytes.toString(Charsets.US_ASCII)}", "User-Agent" to "PocketBotwin/0.1 Android", "Content-Type" to "application/json", "Accept" to "application/json"), body.toString().toByteArray(), maxResponseBytes = maxBytes))
                require(response.body.size <= maxBytes)
                if (response.status in setOf(401, 403)) return@use error("AUTH_REJECTED", "The backend rejected this operation's key. Verify this service's connection settings.")
                val root = Json.parseToJsonElement(response.text()).jsonObject
                if (response.status !in 200..299 || root["error"] != null) {
                    val code = (root["error"] as? JsonObject)?.get("code")?.jsonPrimitive?.content.orEmpty().lowercase()
                    val mapped = when {
                        code.contains("uncertain") || code.contains("partial") || code.contains("unknown") || code.contains("pending") || code.contains("in_progress") -> "UNCERTAIN"
                        response.status == 409 && code in setOf("conflict", "revision_conflict", "stale_revision", "key_reuse") -> "CONFLICT"
                        response.status == 409 -> "UNCERTAIN"
                        response.status in setOf(400, 422) -> "VALIDATION"
                        else -> "UNCONFIRMED"
                    }
                    return@use error(mapped, when(mapped) {
                        "CONFLICT" -> "The record changed or this operation key conflicts. Refresh and review your retained draft before editing again."
                        "VALIDATION" -> "The backend rejected these fields. Review the entered values and required fields."
                        else -> "The operation could not be confirmed. It may have taken effect; refresh before any further write."
                    })
                }
                Outcome.Success(requireNotNull(root["result"]))
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error("UNCONFIRMED", "The backend response could not be confirmed. Saved data and pending requests are retained.") }
        }
    }
    private fun error(code: String, message: String) = Outcome.Failure(AppError("v2", "dispatch", code, message, remediation = Remediation.RECONCILE))
}
