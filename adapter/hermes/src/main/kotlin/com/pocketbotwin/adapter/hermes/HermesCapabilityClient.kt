package com.pocketbotwin.adapter.hermes

import com.pocketbotwin.core.contracts.SecretStore
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.HttpRequest
import com.pocketbotwin.core.network.HttpTransport
import com.pocketbotwin.core.network.TransportException
import java.io.IOException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.*

data class HermesDiscovery(
    val snapshot: CapabilitySnapshot,
    val advertisedModel: String?,
    val declaredFeatures: Set<String>,
    val unknownFeatures: Set<String>,
    val serverVersion: String = "unknown",
    val matchedEndpoints: Set<String> = emptySet(),
    val idempotencyRetentionSeconds: Long? = null,
)

/** Read-only discovery of the official /v1/capabilities schema. Never follows advertised URLs. */
class HermesCapabilityClient(
    private val transport: HttpTransport,
    private val secrets: SecretStore,
    private val now: () -> Long = System::currentTimeMillis,
) {
    companion object {
        const val PROTOCOL = "hermes-api-v1"
        const val MAX_RESPONSE_BYTES = 131_072
        const val UNVERIFIED_RUNS = "Hermes discovery succeeded, but this deployment's session, run and approval contracts have not passed execution tests. Remote turns remain disabled"
        private val recognizedFeatures = setOf("skills", "toolsets", "chat_completions", "responses_api", "run_submission", "run_status", "run_events_sse", "run_stop", "run_approval", "run_approval_response", "run_steer", "reasoning_streaming", "session_resources", "runs_idempotency", "session_continuity_header", "session_key_header", "browser_extension_control")
        internal val endpoints = mapOf(
            "skills" to ("GET" to "/v1/skills"), "toolsets" to ("GET" to "/v1/toolsets"),
            "runs" to ("POST" to "/v1/runs"), "run_status" to ("GET" to "/v1/runs/{run_id}"),
            "run_events" to ("GET" to "/v1/runs/{run_id}/events"), "run_stop" to ("POST" to "/v1/runs/{run_id}/stop"),
            "run_approval" to ("POST" to "/v1/runs/{run_id}/approval"), "run_steer" to ("POST" to "/v1/runs/{run_id}/steer"),
            "sessions" to ("GET" to "/api/sessions"), "session_create" to ("POST" to "/api/sessions"),
            "session" to ("GET" to "/api/sessions/{session_id}"), "session_messages" to ("GET" to "/api/sessions/{session_id}/messages"))
    }

    private val discoverySlots = Semaphore(1)
    suspend fun discover(profile: ConnectionProfile): Outcome<HermesDiscovery> =
        withTimeout(35_000) { discoverySlots.withPermit { discoverBound(profile) } }

    private suspend fun discoverBound(profile: ConnectionProfile): Outcome<HermesDiscovery> {
        if (profile.mode != ConnectionMode.HERMES || profile.modelConfig.protocol != PROTOCOL)
            return Outcome.Unsupported("Select the explicit $PROTOCOL protocol")
        val endpoint = EndpointPolicy.validate(profile.endpointIdentity.origin + profile.endpointIdentity.pathScope, profile.endpointIdentity.remoteProfile).valueOrNull()
            ?: return failure("INVALID_ENDPOINT", "Enter a valid HTTPS Hermes API mount URL")
        if (endpoint != profile.endpointIdentity) return failure("INVALID_ENDPOINT", "Save the normalized HTTPS endpoint before discovery")
        val remoteProfile = endpoint.remoteProfile
        if (remoteProfile != null && remoteProfile != "default" &&
            (!remoteProfile.matches(Regex("[A-Za-z0-9_-]{1,64}")) || !endpoint.pathScope.endsWith("/p/$remoteProfile")))
            return failure("PROFILE_SCOPE", "The selected Hermes profile must match its /p/profile URL prefix")
        val url = endpoint.origin + endpoint.pathScope.trimEnd('/') + "/v1/capabilities"
        val ref = profile.secretRef ?: return failure("KEY_REQUIRED", "Enter this Hermes profile's bearer key")
        val binding = CredentialBinding(ref, PROTOCOL, endpoint)
        if (!CredentialBindingValidator.mayUse(binding, PROTOCOL, url, remoteProfile))
            return failure("CREDENTIAL_SCOPE", "This credential is not bound to the selected Hermes profile")
        val secret = when (val result = secrets.read(binding)) {
            is Outcome.Success -> result.value
            else -> return failure("KEY_UNAVAILABLE", "Re-enter this Hermes profile's key")
        }
        return secret.use {
            if (it.bytes.isEmpty() || it.bytes.size > 8192 || it.bytes.any { byte -> byte.toInt() !in 33..126 })
                return@use failure("INVALID_KEY", "Re-enter a valid bearer key")
            try {
                val response = transport.execute(HttpRequest(url,
                    headers = mapOf("Authorization" to "Bearer ${it.bytes.toString(Charsets.US_ASCII)}", "Accept" to "application/json"),
                    maxResponseBytes = MAX_RESPONSE_BYTES))
                if (response.body.size > MAX_RESPONSE_BYTES) return@use failure("RESPONSE_TOO_LARGE", "Hermes discovery exceeded the safe response size")
                when (response.status) {
                    200 -> {
                        val type = response.headers.entries.firstOrNull { it.key.equals("Content-Type", true) }?.value?.firstOrNull()?.substringBefore(';')?.trim()?.lowercase()
                        if (type != null && type != "application/json" && !type.endsWith("+json")) failure("CAPABILITY_SCHEMA", "Hermes discovery must return the documented JSON capability object")
                        else decode(profile, response.body)
                    }
                    401, 403 -> failure("AUTH_REJECTED", "Hermes rejected this profile's credentials or access")
                    404 -> failure("CAPABILITIES_UNAVAILABLE", "This destination does not expose the documented Hermes discovery route. Check its mount URL and installed version")
                    429 -> {
                        val seconds = response.headers.entries.firstOrNull { it.key.equals("Retry-After", true) }?.value?.firstOrNull()?.toLongOrNull()?.takeIf { seconds -> seconds in 0..86_400 }
                        failure("RATE_LIMITED", if (seconds == null) "Hermes rate limit reached. Wait before testing again" else "Hermes rate limit reached. Wait at least $seconds seconds before testing again")
                    }
                    in 300..399 -> failure("REDIRECT_REJECTED", "Redirect refused. Configure the final Hermes HTTPS destination and re-enter its key")
                    else -> failure("DISCOVERY_REJECTED", "Hermes capability discovery was rejected. Check the configured destination")
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: SSLException) { failure("TLS_FAILURE", "Hermes's certificate could not be verified. Repair its HTTPS configuration") }
            catch (_: SocketTimeoutException) { failure("TIMEOUT", "Hermes discovery timed out. Check PC availability and test again") }
            catch (error: TransportException) { if (error.safeCode == "REDIRECT_REJECTED") failure("REDIRECT_REJECTED", "Redirect refused. Configure the final HTTPS destination") else failure("RESPONSE_TOO_LARGE", "Hermes discovery exceeded the safe response size") }
            catch (_: IOException) { failure("NETWORK_FAILURE", "Could not reach Hermes. Check PC availability and the configured destination") }
            catch (_: IllegalArgumentException) { failure("CAPABILITY_SCHEMA", "Hermes returned an incompatible capability response") }
        }
    }

    private fun decode(profile: ConnectionProfile, bytes: ByteArray): Outcome<HermesDiscovery> = try {
        val root = parseObject(bytes)
        require(root.strictString("object") == "hermes.api_server.capabilities")
        require(root.strictString("platform") == "hermes-agent")
        val auth = root["auth"]?.jsonObject ?: throw IllegalArgumentException("auth")
        require(auth.strictString("type") == "bearer" && auth["required"] == JsonPrimitive(true))
        val features = root["features"]?.jsonObject ?: throw IllegalArgumentException("features")
        require(features.size <= 256)
        require(features.keys.all { it.matches(Regex("[a-z][a-z0-9_]{0,99}")) })
        // Current official discovery deliberately mixes booleans, header strings and objects.
        // Validate known types; unknown metadata is inert and never grants a capability.
        val nonBooleans = setOf("runs_idempotency", "browser_extension_control", "session_continuity_header", "session_key_header")
        require(features.filterKeys { it in recognizedFeatures && it !in nonBooleans }.values.all { it == JsonPrimitive(true) || it == JsonPrimitive(false) })
        listOf("session_continuity_header", "session_key_header").forEach { key -> if (features[key] != null) require((features[key] as? JsonPrimitive)?.isString == true) }
        listOf("runs_idempotency", "browser_extension_control").forEach { key -> if (features[key] != null) require(features[key] is JsonObject) }
        val declared = features.filterValues { it == JsonPrimitive(true) }.keys.toSortedSet()
        val routes = root["endpoints"] as? JsonObject
        val matched = endpoints.filter { (key, expected) ->
            val route = routes?.get(key) as? JsonObject
            route?.get("method") == JsonPrimitive(expected.first) && route["path"] == JsonPrimitive(expected.second)
        }.keys
        val model = root["model"]?.let { root.strictString("model").also { require(it.isNotBlank() && it.length <= 200 && it.none(Char::isISOControl)) } }
        val version = root["version"]?.let { root.strictString("version").also { require(it.length in 1..100 && it.none(Char::isISOControl)) } } ?: "unknown"
        val nativeSessions = "session_resources" in declared && setOf("session", "session_create").all { it in matched }
        val textAvailable = nativeSessions && setOf("run_submission", "run_status").all { it in declared } && setOf("runs", "run_status").all { it in matched }
        val flags = Capability.entries.associateWith { capability ->
            val available = when (capability) {
                Capability.TEXT -> textAvailable
                Capability.STREAMING -> textAvailable && "run_events_sse" in declared && "run_events" in matched
                Capability.CANCELLATION -> textAvailable && "run_stop" in declared && "run_stop" in matched
                Capability.APPROVALS -> textAvailable && ("run_approval_response" in declared || "run_approval" in declared) && "run_approval" in matched
                Capability.SESSION_HISTORY -> nativeSessions && "session_messages" in matched
                // Steering and explicit idempotent replay require a separate user-visible runtime command.
                else -> false
            }
            if (available) CapabilityFlag(true, CapabilityEvidence.VERIFIED, "Live discovery matches the locally fixture-tested Hermes wire contract; execution on this deployment is not yet smoke-tested")
            else CapabilityFlag(false, if (declared.isNotEmpty()) CapabilityEvidence.DECLARED else CapabilityEvidence.UNAVAILABLE, "This capability's exact supported contract was not established")
        }
        val dedupe = features["runs_idempotency"] as? JsonObject
        val retention = if (dedupe?.get("supported") == JsonPrimitive(true) && dedupe["durable"] == JsonPrimitive(true))
            (dedupe["retention_seconds"] as? JsonPrimitive)?.longOrNull?.takeIf { it in 1..2_592_000 } else null
        val checkedAt = now()
        Outcome.Success(HermesDiscovery(CapabilitySnapshot(profile.id, checkedAt, flags,
            mapOf("protocol" to PROTOCOL, "server" to version, "discovery_schema" to "hermes.api_server.capabilities", "wire_fixture" to "95ee74db6468", "deployment_execution" to "not_tested"),
            AttachmentPolicy(acceptedMimeTypes = emptySet(), maxFiles = 0), checkedAt + 3_600_000L), model, declared, features.keys - recognizedFeatures, version, matched, retention))
    } catch (_: Exception) { failure("CAPABILITY_SCHEMA", "Hermes returned an incompatible capability response. No run features were enabled") }

    private fun JsonObject.strictString(name: String): String = (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content ?: throw IllegalArgumentException("Expected string")
    private fun failure(code: String, message: String) = Outcome.Failure(AppError("hermes", "discover", code, message,
        retryable = code in setOf("NETWORK_FAILURE", "TIMEOUT", "RATE_LIMITED"),
        remediation = if (code in setOf("AUTH_REJECTED", "KEY_REQUIRED", "KEY_UNAVAILABLE", "INVALID_KEY", "CREDENTIAL_SCOPE")) Remediation.REAUTHORIZE else Remediation.OPEN_SETTINGS))
}
