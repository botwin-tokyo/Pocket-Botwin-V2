package com.pocketbotwin.adapter.hermes

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class HermesSkillsClientTest {
    private val profile = ConnectionProfile(ConnectionId("one"), "Fixture", ConnectionMode.HERMES, EndpointIdentity("https://pc.example", "/api/p/test", "test"), ModelConfig(HermesCapabilityClient.PROTOCOL), SecretRef("key"))
    private val material = SecretMaterial("fixture-key".toByteArray())
    private val secrets = object : SecretStore {
        override suspend fun read(binding: CredentialBinding): Outcome<SecretMaterial> = if (binding == CredentialBinding(profile.secretRef!!, HermesCapabilityClient.PROTOCOL, profile.endpointIdentity)) Outcome.Success(material) else Outcome.Unsupported("wrong binding")
        override suspend fun store(binding: CredentialBinding, material: SecretMaterial) = Outcome.Success(Unit)
        override suspend fun delete(ref: SecretRef) = Outcome.Success(Unit)
    }
    @Test fun usesBoundReadOnlyRouteAndErasesSecret() = runTest {
        var request: HttpRequest? = null
        val result = HermesSkillsClient(HttpTransport { request = it; HttpResponse(200, emptyMap(), valid.toByteArray()) }, secrets).fetch(profile)
        assertEquals("https://pc.example/api/p/test/v1/skills", request!!.url)
        assertEquals("GET", request!!.method); assertNull(request!!.body)
        assertEquals(2, (result as SkillCatalogResult.Loaded).entries.size)
        assertEquals(2, result.entries.map { it.id }.distinct().size)
        assertTrue(material.bytes.all { it == 0.toByte() })
    }
    @Test fun rejectsWrongCredentialDestinationAndCleartext() = runTest {
        val client = HermesSkillsClient(HttpTransport { error("No network expected") }, secrets)
        assertEquals(SkillCatalogError.UNAUTHORIZED, (client.fetch(profile.copy(endpointIdentity = profile.endpointIdentity.copy(origin = "https://other.example"))) as SkillCatalogResult.Failed).kind)
        assertEquals(SkillCatalogError.SETUP, (client.fetch(profile.copy(endpointIdentity = EndpointIdentity("http://pc.example"))) as SkillCatalogResult.Failed).kind)
    }
    @Test fun decodeIsStrictAndDoesNotCollapseDuplicateNames() {
        assertTrue(HermesSkillsClient.decode("{\"object\":\"list\",\"data\":[]}".toByteArray()) is SkillCatalogResult.Loaded)
        for (body in listOf("[]", "{}", valid.replace("\"description\":\"First\"", "\"description\":123"), valid.replace("\"name\":\"same\"", "\"name\":\"\"")))
            assertTrue(HermesSkillsClient.decode(body.toByteArray()) is SkillCatalogResult.Failed)
        assertTrue(HermesSkillsClient.decode(ByteArray(SkillCatalogLimits.MAX_BYTES + 1)) is SkillCatalogResult.Failed)
    }
    @Test fun errorsAreSanitizedAndRetryAfterIsPreserved() = runTest {
        for ((status, kind) in mapOf(401 to SkillCatalogError.UNAUTHORIZED, 404 to SkillCatalogError.UNSUPPORTED, 429 to SkillCatalogError.RATE_LIMITED, 307 to SkillCatalogError.REDIRECT, 500 to SkillCatalogError.SERVER)) {
            val fresh = object : SecretStore by secrets { override suspend fun read(binding: CredentialBinding) = Outcome.Success(SecretMaterial("fixture-key".toByteArray())) }
            val result = HermesSkillsClient(HttpTransport { HttpResponse(status, mapOf("Retry-After" to listOf("120")), "PRIVATE BODY".toByteArray()) }, fresh).fetch(profile) as SkillCatalogResult.Failed
            assertEquals(kind, result.kind); assertFalse(result.toString().contains("PRIVATE BODY"))
            if (status == 429) assertEquals(120000L, result.retryAfterMillis)
        }
    }
    @Test fun networkFailureDoesNotExposeException() = runTest {
        val result = HermesSkillsClient(HttpTransport { throw IOException("PRIVATE") }, secrets).fetch(profile) as SkillCatalogResult.Failed
        assertEquals(SkillCatalogError.NETWORK, result.kind); assertFalse(result.toString().contains("PRIVATE"))
    }
    companion object { val valid = """{"object":"list","data":[{"name":"same","description":"First","category":"tools"},{"name":"same","description":"Second","category":null}],"future":true}""" }
}
