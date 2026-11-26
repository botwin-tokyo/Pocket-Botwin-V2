package com.pocketbotwin.adapter.companion

import com.pocketbotwin.core.contracts.SecretStore
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import java.io.IOException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*

internal fun companionFailure(operation: String, code: String, message: String) = Outcome.Failure(
    AppError("companion", operation, code, message, retryable = code in setOf("NETWORK_FAILURE", "TIMEOUT", "RATE_LIMITED"),
        remediation = if (code in setOf("AUTH_REJECTED", "KEY_REQUIRED", "KEY_UNAVAILABLE")) Remediation.REAUTHORIZE else Remediation.RECONCILE))
internal fun JsonObject.string(key: String): String = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content ?: error("Invalid string")
internal fun JsonObject.optionalString(key: String): String? = if (get(key) == null || get(key) == JsonNull) null else string(key)
internal fun safeId(value: String): String = value.also { require(it.matches(Regex("[A-Za-z0-9_-]{1,200}"))) }
internal fun sha256(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
internal fun canonicalJson(value: JsonElement): String = when (value) {
    is JsonObject -> value.toSortedMap().entries.joinToString(",", "{", "}") { JsonPrimitive(it.key).toString() + ":" + canonicalJson(it.value) }
    is JsonArray -> value.joinToString(",", "[", "]", transform = ::canonicalJson)
    else -> value.toString()
}
internal fun strictUtf8(bytes: ByteArray): String = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
internal fun parseObject(bytes: ByteArray): JsonObject {
    val text = strictUtf8(bytes)
    var depth = 0; var quoted = false; var escaped = false
    text.forEach { c ->
        if (quoted) { if (escaped) escaped = false else if (c == '\\') escaped = true else if (c == '"') quoted = false }
        else when (c) { '"' -> quoted = true; '{', '[' -> { depth++; require(depth <= 48) }; '}', ']' -> depth-- }
    }
    return Json.parseToJsonElement(text).jsonObject
}
internal fun HttpResponse.json(): JsonObject {
    val type = headers.entries.firstOrNull { it.key.equals("Content-Type", true) }?.value?.firstOrNull()?.substringBefore(';')?.trim()?.lowercase()
    require(type == null || type == "application/json" || type.endsWith("+json"))
    return parseObject(body)
}
internal fun httpFailure(operation: String, status: Int): Outcome.Failure = when (status) {
    401, 403 -> companionFailure(operation, "AUTH_REJECTED", "Companion rejected this profile's credentials or access")
    404 -> companionFailure(operation, "REMOTE_NOT_FOUND", "Companion no longer exposes this resource; its outcome remains unconfirmed")
    409 -> companionFailure(operation, "REMOTE_CONFLICT", "Companion rejected this operation because the remote state changed")
    429 -> companionFailure(operation, "RATE_LIMITED", "Companion is busy or rate limited. Wait before checking again")
    in 300..399 -> companionFailure(operation, "REDIRECT_REJECTED", "Redirect refused. Configure the final HTTPS destination")
    400, 422 -> companionFailure(operation, "REQUEST_REJECTED", "Companion rejected this request's schema or input")
    else -> companionFailure(operation, "REMOTE_UNAVAILABLE", "Companion could not confirm the request. Check status before any new operation")
}

/** Every call obtains this exact profile's credential afresh. No retries or server-advertised URLs. */
internal class CompanionWire(val profile: ConnectionProfile, val transport: HttpTransport, private val secrets: SecretStore) {
    private val slots = Semaphore(4)
    suspend fun <T> authorized(operation: String, path: String, action: suspend (String, Map<String, String>) -> T): Outcome<T> {
        if (profile.mode != ConnectionMode.COMPANION || profile.modelConfig.protocol != CompanionGatewayAdapter.PROTOCOL)
            return companionFailure(operation, "PROFILE_MISMATCH", "Select the explicit Companion protocol")
        val endpoint = profile.endpointIdentity
        if (EndpointPolicy.validate(endpoint.origin + endpoint.pathScope, endpoint.remoteProfile).valueOrNull() != endpoint)
            return companionFailure(operation, "INVALID_ENDPOINT", "Save a normalized HTTPS Companion API mount URL")
        val remote = endpoint.remoteProfile
        if (remote != null) return companionFailure(operation, "PROFILE_SCOPE", "Companion connections use the owner-scoped app key, without a remote profile")
        require(path.startsWith('/') && !path.contains("..") && !path.contains('#') && !path.contains('\\'))
        val url = endpoint.origin + endpoint.pathScope.trimEnd('/') + path
        val ref = profile.secretRef ?: return companionFailure(operation, "KEY_REQUIRED", "Enter this Companion profile's bearer key")
        val binding = CredentialBinding(ref, CompanionGatewayAdapter.PROTOCOL, endpoint)
        if (!CredentialBindingValidator.mayUse(binding, CompanionGatewayAdapter.PROTOCOL, url.substringBefore('?'), remote))
            return companionFailure(operation, "CREDENTIAL_SCOPE", "The credential is not bound to this Companion destination")
        val material = when (val secret = secrets.read(binding)) { is Outcome.Success -> secret.value; else -> return companionFailure(operation, "KEY_UNAVAILABLE", "Re-enter this Companion profile's key") }
        return material.use {
            if (it.bytes.isEmpty() || it.bytes.size > 8192 || it.bytes.any { byte -> byte.toInt() !in 33..126 })
                return@use companionFailure(operation, "INVALID_KEY", "Re-enter a valid bearer key")
            try {
                Outcome.Success(action(url, mapOf("Authorization" to "Bearer ${it.bytes.toString(Charsets.US_ASCII)}")))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: SSLException) { companionFailure(operation, "TLS_FAILURE", "Companion's HTTPS certificate could not be verified") }
            catch (_: SocketTimeoutException) { companionFailure(operation, "TIMEOUT", "Companion did not respond in time. Check the existing run before retrying") }
            catch (error: TransportException) { companionFailure(operation, error.safeCode.takeIf { code -> code in setOf("REDIRECT_REJECTED", "RESPONSE_TOO_LARGE") } ?: "TRANSPORT_FAILURE", "Companion transport refused the response") }
            catch (_: IOException) { companionFailure(operation, "NETWORK_FAILURE", "Could not reach Companion. Existing remote work may still be running") }
            catch (_: Exception) { companionFailure(operation, "PROTOCOL_SCHEMA", "Companion returned an incompatible response") }
        }
    }
    suspend fun request(operation: String, path: String, method: String = "GET", body: JsonObject? = null, headers: Map<String, String> = emptyMap(), maxBytes: Int = 1_048_576, queryParameters: Map<String, String> = emptyMap()): Outcome<HttpResponse> =
        withTimeout(35_000) { slots.withPermit {
            authorized(operation, path) { url, auth ->
                transport.execute(HttpRequest(url, method, auth + mapOf("Accept" to "application/json", "User-Agent" to "PocketBotwin/0.1 Android") + (if (body != null) mapOf("Content-Type" to "application/json") else emptyMap()) + headers,
                    body?.toString()?.toByteArray(), maxResponseBytes = maxBytes, queryParameters = queryParameters)).also { if (it.body.size > maxBytes) throw TransportException("RESPONSE_TOO_LARGE") }
            }
        } }
}

internal fun <T> Outcome<*>.castFailure(): Outcome<T> = when (this) { is Outcome.Failure -> this; is Outcome.Unsupported -> this; is Outcome.Success -> error("Expected failure") }
