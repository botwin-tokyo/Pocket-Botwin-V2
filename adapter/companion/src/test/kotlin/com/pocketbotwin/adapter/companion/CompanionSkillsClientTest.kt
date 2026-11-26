package com.pocketbotwin.adapter.companion

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class CompanionSkillsClientTest {
    private val profile = ConnectionProfile(ConnectionId("chat"), "Chat server", ConnectionMode.COMPANION, EndpointIdentity("https://messenger.example", "/mount"), ModelConfig(CompanionGatewayAdapter.PROTOCOL), SecretRef("chat-key"))
    private var material: SecretMaterial? = null
    private val secrets = object : SecretStore {
        override suspend fun read(binding: CredentialBinding): Outcome<SecretMaterial> =
            if (binding == CredentialBinding(profile.secretRef!!, CompanionGatewayAdapter.PROTOCOL, profile.endpointIdentity))
                Outcome.Success(SecretMaterial("fixture-only-key".toByteArray()).also { material = it }) else Outcome.Unsupported("wrong binding")
        override suspend fun store(binding: CredentialBinding, material: SecretMaterial) = Outcome.Success(Unit)
        override suspend fun delete(ref: SecretRef) = Outcome.Success(Unit)
    }
    private fun response(body: String = valid, status: Int = 200, type: String = "application/json") = HttpResponse(status, mapOf("Content-Type" to listOf(type), "Retry-After" to listOf("120")), body.toByteArray())
    @Test fun usesExistingChatCredentialAndReadOnlyMessengerRoute() = runTest {
        var request: HttpRequest? = null
        val result = CompanionSkillsClient(HttpTransport { request = it; response() }, secrets).fetch(profile)
        val sent = request!!
        assertEquals("https://messenger.example/mount/api/skills", sent.url)
        assertEquals("GET", sent.method); assertNull(sent.body)
        assertEquals("PocketBotwin/0.1 Android", sent.headers["User-Agent"])
        assertEquals("no-cache", sent.headers["Cache-Control"])
        assertEquals("Bearer fixture-only-key", sent.headers["Authorization"])
        assertTrue(material!!.bytes.all { it == 0.toByte() })
        val entries = (result as SkillCatalogResult.Loaded).entries
        assertEquals(2, entries.size); assertEquals(2, entries.map { it.id }.distinct().size)
        assertEquals("Second description", entries[1].description)
    }
    @Test fun rejectsDifferentDestinationProtocolAndProfileBeforeSending() = runTest {
        val client = CompanionSkillsClient(HttpTransport { error("No request expected") }, secrets)
        for (changed in listOf(profile.copy(endpointIdentity = EndpointIdentity("https://other.example")), profile.copy(mode = ConnectionMode.HERMES), profile.copy(modelConfig = ModelConfig("other")), profile.copy(endpointIdentity = profile.endpointIdentity.copy(remoteProfile = "other"))))
            assertTrue(client.fetch(changed) is SkillCatalogResult.Failed)
    }
    @Test fun unavailableIsNotEmptyAndHtmlCannotBecomeCatalog() = runTest {
        for (body in listOf("{}", "[]", "{\"available\":\"true\",\"items\":[]}", "{\"available\":true}", valid.replace("\"name\":\"Same\"", "\"name\":123"))) {
            val result = CompanionSkillsClient(HttpTransport { response(body) }, secrets).fetch(profile) as SkillCatalogResult.Failed
            assertEquals(SkillCatalogError.INVALID_RESPONSE, result.kind)
        }
        val missing = CompanionSkillsClient(HttpTransport { response("{\"available\":false,\"items\":[]}") }, secrets).fetch(profile) as SkillCatalogResult.Failed
        assertEquals(SkillCatalogError.UNSUPPORTED, missing.kind)
        val empty = CompanionSkillsClient(HttpTransport { response("{\"available\":true,\"items\":[]}") }, secrets).fetch(profile) as SkillCatalogResult.Loaded
        assertTrue(empty.entries.isEmpty())
        val html = CompanionSkillsClient(HttpTransport { response("<html>login</html>", type = "text/html") }, secrets).fetch(profile) as SkillCatalogResult.Failed
        assertEquals(SkillCatalogError.INVALID_RESPONSE, html.kind)
    }
    @Test fun httpErrorsAreSanitizedAndRateLimitWaitIsReturned() = runTest {
        for ((status, kind) in mapOf(401 to SkillCatalogError.UNAUTHORIZED, 403 to SkillCatalogError.UNAUTHORIZED, 404 to SkillCatalogError.UNSUPPORTED, 405 to SkillCatalogError.UNSUPPORTED, 429 to SkillCatalogError.RATE_LIMITED, 302 to SkillCatalogError.REDIRECT, 500 to SkillCatalogError.SERVER)) {
            val result = CompanionSkillsClient(HttpTransport { response("PRIVATE BODY", status) }, secrets).fetch(profile) as SkillCatalogResult.Failed
            assertEquals(kind, result.kind); assertFalse(result.toString().contains("PRIVATE BODY"))
            if (status == 429) assertEquals(120000L, result.retryAfterMillis)
        }
    }
    @Test fun oversizedAndNetworkFailuresKeepTypedErrorsAndCancellationPropagates() = runTest {
        val large = CompanionSkillsClient(HttpTransport { HttpResponse(200, emptyMap(), ByteArray(SkillCatalogLimits.MAX_BYTES + 1)) }, secrets).fetch(profile) as SkillCatalogResult.Failed
        assertEquals(SkillCatalogError.TOO_LARGE, large.kind)
        val offline = CompanionSkillsClient(HttpTransport { throw IOException("PRIVATE") }, secrets).fetch(profile) as SkillCatalogResult.Failed
        assertEquals(SkillCatalogError.NETWORK, offline.kind)
        try { CompanionSkillsClient(HttpTransport { throw CancellationException("cancelled") }, secrets).fetch(profile); fail("Cancellation expected") }
        catch (_: CancellationException) { }
    }
    companion object { val valid = """{"available":true,"items":[{"name":"Same","description":"First description","category":"Writing"},{"name":"Same","description":"Second description","category":null}]}""" }
}
