package com.pocketbotwin.adapter.hermes

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import java.io.IOException
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*

/** A read-only catalog call, independent of chat/run execution verification. */
class HermesSkillsClient(private val transport: HttpTransport, private val secrets: SecretStore, private val now: () -> Long = System::currentTimeMillis) : SkillCatalogClient {
    override suspend fun fetch(profile: ConnectionProfile): SkillCatalogResult {
        if (profile.mode != ConnectionMode.HERMES || profile.modelConfig.protocol != HermesCapabilityClient.PROTOCOL)
            return fail(SkillCatalogError.UNSUPPORTED, "Choose a Hermes API connection for this catalog.")
        val endpoint = profile.endpointIdentity
        if (EndpointPolicy.validate(endpoint.origin + endpoint.pathScope, endpoint.remoteProfile).valueOrNull() != endpoint)
            return fail(SkillCatalogError.SETUP, "Save a valid HTTPS Hermes API mount URL.")
        val remote = endpoint.remoteProfile
        if (remote != null && remote != "default" && (!remote.matches(Regex("[A-Za-z0-9_-]{1,64}")) || !endpoint.pathScope.endsWith("/p/$remote")))
            return fail(SkillCatalogError.SETUP, "Match the remote profile to its /p/profile URL prefix.")
        val ref = profile.secretRef ?: return fail(SkillCatalogError.SETUP, "Enter this Hermes connection's API key.")
        val url = endpoint.origin + endpoint.pathScope.trimEnd('/') + "/v1/skills"
        val binding = CredentialBinding(ref, HermesCapabilityClient.PROTOCOL, endpoint)
        if (!CredentialBindingValidator.mayUse(binding, HermesCapabilityClient.PROTOCOL, url, remote))
            return fail(SkillCatalogError.SETUP, "The credential does not belong to this destination.")
        return try {
            withTimeout(35_000) {
                val secret = (secrets.read(binding) as? Outcome.Success)?.value
                    ?: return@withTimeout fail(SkillCatalogError.UNAUTHORIZED, "Re-enter this Hermes connection's API key.")
                secret.use {
                    if (it.bytes.isEmpty() || it.bytes.size > 8192 || it.bytes.any { byte -> byte.toInt() !in 33..126 })
                        return@use fail(SkillCatalogError.UNAUTHORIZED, "Enter a valid Hermes bearer key.")
                    val response = transport.execute(HttpRequest(url, headers = mapOf("Authorization" to "Bearer ${it.bytes.toString(Charsets.US_ASCII)}", "Accept" to "application/json"), maxResponseBytes = SkillCatalogLimits.MAX_BYTES))
                    if (response.body.size > SkillCatalogLimits.MAX_BYTES) return@use fail(SkillCatalogError.TOO_LARGE, "The catalog exceeds the supported size; the saved catalog was kept.")
                    when (response.status) {
                        200 -> {
                            val type = response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()
                            if (type != null && type != "application/json" && !type.endsWith("+json")) fail(SkillCatalogError.INVALID_RESPONSE, "The skills route did not return JSON.")
                            else decode(response.body)
                        }
                        401, 403 -> fail(SkillCatalogError.UNAUTHORIZED, "Hermes rejected this API key or profile access. Check the connection.")
                        404, 405 -> fail(SkillCatalogError.UNSUPPORTED, "This connection does not expose /v1/skills. Check the API mount and Hermes version.")
                        429 -> SkillCatalogResult.Failed(SkillCatalogError.RATE_LIMITED, "Hermes is rate limiting requests. Try again after the wait.", retryAfter(response.header("Retry-After")))
                        in 300..399 -> fail(SkillCatalogError.REDIRECT, "Redirect refused. Enter the final HTTPS API endpoint.")
                        else -> fail(SkillCatalogError.SERVER, "Hermes could not return the catalog. Your saved catalog is still available.")
                    }
                }
            }
        } catch (_: TimeoutCancellationException) { fail(SkillCatalogError.TIMEOUT, "Hermes timed out. Try again when the computer is available.") }
        catch (e: CancellationException) { throw e }
        catch (_: SSLException) { fail(SkillCatalogError.TLS, "The server certificate could not be verified. Check its HTTPS setup.") }
        catch (_: SocketTimeoutException) { fail(SkillCatalogError.TIMEOUT, "Hermes timed out. Try again later.") }
        catch (e: TransportException) { if (e.safeCode == "REDIRECT_REJECTED") fail(SkillCatalogError.REDIRECT, "Redirect refused. Enter the final HTTPS endpoint.") else fail(SkillCatalogError.TOO_LARGE, "The catalog exceeds the supported response size.") }
        catch (_: IOException) { fail(SkillCatalogError.NETWORK, "Cannot reach Hermes. Saved skills remain available offline.") }
        catch (_: IllegalArgumentException) { fail(SkillCatalogError.INVALID_RESPONSE, "Hermes returned an incompatible catalog. The saved catalog was kept.") }
    }
    private fun retryAfter(value: String?): Long {
        val seconds = value?.toLongOrNull()?.takeIf { it >= 0 }?.coerceAtMost(604800)
        if (seconds != null) return seconds * 1000
        return runCatching { (ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - now()).coerceIn(0, 604800000) }.getOrDefault(60000)
    }
    private fun HttpResponse.header(name: String) = headers.entries.firstOrNull { it.key.equals(name, true) }?.value?.firstOrNull()
    private fun fail(kind: SkillCatalogError, message: String) = SkillCatalogResult.Failed(kind, message)

    companion object {
        /** Public for a local contract check; no network or model execution. */
        fun decode(bytes: ByteArray): SkillCatalogResult = try {
            require(bytes.size <= SkillCatalogLimits.MAX_BYTES)
            val root = Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject ?: error("object required")
            require(root.string("object") == "list")
            val data = root["data"] as? JsonArray ?: error("data required")
            require(data.size <= SkillCatalogLimits.MAX_ENTRIES)
            val occurrences = mutableMapOf<String, Int>()
            val entries = data.map { element ->
                val row = element as? JsonObject ?: error("entry required")
                val name = row.string("name") ?: error("name required")
                val description = row.string("description") ?: ""
                val category = row.string("category")?.takeIf { it.isNotBlank() }
                val explicit = row.string("id") ?: row.string("load_name")
                // Fallback includes category and description so equal display names remain distinct.
                val id = explicit ?: run {
                    val identity = JsonArray(listOf(JsonPrimitive(name), JsonPrimitive(category), JsonPrimitive(description))).toString()
                    val hash = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).joinToString("") { "%02x".format(it) }
                    val ordinal = occurrences.getOrDefault(hash, 0); occurrences[hash] = ordinal + 1
                    "derived:$hash:$ordinal"
                }
                AgentSkill(id, name, description, category)
            }
            SkillCatalogLimits.validate(entries)
            SkillCatalogResult.Loaded(entries)
        } catch (_: Exception) { SkillCatalogResult.Failed(SkillCatalogError.INVALID_RESPONSE, "Hermes returned an incompatible catalog. The saved catalog was kept.") }
        private fun JsonObject.string(key: String): String? {
            val value = get(key) ?: return null
            if (value == JsonNull) return null
            require(value is JsonPrimitive && value.isString)
            return value.content
        }
    }
}
