package com.pocketbotwin.adapter.companion

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.serialization.json.*

/** The existing messenger's read-only catalog, using its own saved app credential. */
class CompanionSkillsClient(private val transport: HttpTransport, private val secrets: SecretStore, private val now: () -> Long = System::currentTimeMillis) : SkillCatalogClient {
    override suspend fun fetch(profile: ConnectionProfile): SkillCatalogResult = try {
        when (val result = CompanionWire(profile, transport, secrets).request("skills", "/api/skills",
            headers = mapOf("Cache-Control" to "no-cache"), maxBytes = SkillCatalogLimits.MAX_BYTES)) {
            is Outcome.Success -> {
                val response = result.value
                when (response.status) {
                    200 -> decode(response)
                    401, 403 -> fail(SkillCatalogError.UNAUTHORIZED, "The messenger rejected access. Check this chat connection's saved key.")
                    404, 405 -> fail(SkillCatalogError.UNSUPPORTED, "This messenger does not expose a skills catalog.")
                    429 -> SkillCatalogResult.Failed(SkillCatalogError.RATE_LIMITED, "The messenger is rate limiting catalog requests. Wait before refreshing.", retryAfter(response))
                    in 300..399 -> fail(SkillCatalogError.REDIRECT, "Redirect refused. Use the final HTTPS messenger address.")
                    else -> fail(SkillCatalogError.SERVER, "The messenger could not return skills. Your saved catalog was kept.")
                }
            }
            is Outcome.Unsupported -> fail(SkillCatalogError.UNSUPPORTED, "This connection does not support the messenger catalog.")
            is Outcome.Failure -> when (result.error.code) {
                "PROFILE_MISMATCH" -> fail(SkillCatalogError.UNSUPPORTED, "Choose a supported chat connection.")
                "KEY_REQUIRED", "KEY_UNAVAILABLE", "INVALID_KEY", "CREDENTIAL_SCOPE" -> fail(SkillCatalogError.UNAUTHORIZED, "Check this chat connection's saved key.")
                "INVALID_ENDPOINT", "PROFILE_SCOPE" -> fail(SkillCatalogError.SETUP, "Check the saved messenger endpoint and profile.")
                "TLS_FAILURE" -> fail(SkillCatalogError.TLS, "The messenger's HTTPS certificate could not be verified.")
                "TIMEOUT" -> fail(SkillCatalogError.TIMEOUT, "The messenger timed out. Try again later.")
                "REDIRECT_REJECTED" -> fail(SkillCatalogError.REDIRECT, "Redirect refused. Use the final HTTPS messenger address.")
                "RESPONSE_TOO_LARGE" -> fail(SkillCatalogError.TOO_LARGE, "The catalog exceeds the supported size. Your saved catalog was kept.")
                "NETWORK_FAILURE" -> fail(SkillCatalogError.NETWORK, "Cannot reach the messenger. Saved skills remain available offline.")
                else -> fail(SkillCatalogError.INVALID_RESPONSE, "The messenger returned an incompatible catalog. Your saved catalog was kept.")
            }
        }
    } catch (_: TimeoutCancellationException) { fail(SkillCatalogError.TIMEOUT, "The messenger timed out. Try again later.") }
    catch (e: CancellationException) { throw e }

    private fun retryAfter(response: HttpResponse): Long {
        val value = response.headers.entries.firstOrNull { it.key.equals("Retry-After", true) }?.value?.firstOrNull()
        val seconds = value?.toLongOrNull()?.takeIf { it >= 0 }?.coerceAtMost(604800)
        if (seconds != null) return seconds * 1000
        return runCatching { (ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - now()).coerceIn(0, 604800000) }.getOrDefault(60000)
    }
    companion object {
        private fun fail(kind: SkillCatalogError, message: String) = SkillCatalogResult.Failed(kind, message)
        internal fun decode(response: HttpResponse): SkillCatalogResult = try {
            require(response.body.size <= SkillCatalogLimits.MAX_BYTES)
            val root = response.json()
            require(root["available"] == JsonPrimitive(true) || root["available"] == JsonPrimitive(false))
            if (root["available"] == JsonPrimitive(false)) fail(SkillCatalogError.UNSUPPORTED, "This agent's skills catalog is currently unavailable.")
            else {
                val rows = root["items"] as? JsonArray ?: error("items required")
                require(rows.size <= SkillCatalogLimits.MAX_ENTRIES)
                val occurrences = mutableMapOf<String, Int>()
                val entries = rows.map { element ->
                    val row = element.jsonObject
                    val name = row.string("name")
                    val description = row.string("description")
                    val category = row.optionalString("category")?.takeIf { it.isNotBlank() }
                    val identity = sha256(JsonArray(listOf(JsonPrimitive(name), JsonPrimitive(category), JsonPrimitive(description))).toString())
                    val ordinal = occurrences.getOrDefault(identity, 0); occurrences[identity] = ordinal + 1
                    AgentSkill("derived:$identity:$ordinal", name, description, category)
                }
                SkillCatalogLimits.validate(entries)
                SkillCatalogResult.Loaded(entries)
            }
        } catch (_: Exception) { fail(SkillCatalogError.INVALID_RESPONSE, "The messenger returned an incompatible catalog. Your saved catalog was kept.") }
    }
}
