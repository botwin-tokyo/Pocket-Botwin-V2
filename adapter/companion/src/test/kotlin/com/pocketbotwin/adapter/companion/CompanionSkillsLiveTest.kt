package com.pocketbotwin.adapter.companion

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Explicit opt-in read-only check using a private handoff. Never prints credentials/catalog text. */
class CompanionSkillsLiveTest {
    @Test fun fetchRemoteCatalogWithProductionTransport() = runBlocking {
        val path = System.getenv("POCKET_COMPANION_HANDOFF")
        assumeTrue("Private handoff required for live acceptance", !path.isNullOrBlank())
        val config = Json.parseToJsonElement(File(path!!).readText()).jsonObject["companion"]!!.jsonObject
        val endpoint = EndpointPolicy.validate(config["baseUrl"]!!.jsonPrimitive.content).valueOrNull()!!
        val profile = ConnectionProfile(ConnectionId("live-skills-check"), "Remote agent", ConnectionMode.COMPANION, endpoint, ModelConfig(CompanionGatewayAdapter.PROTOCOL), SecretRef("live-read-only"))
        val binding = CredentialBinding(profile.secretRef!!, CompanionGatewayAdapter.PROTOCOL, endpoint)
        val secrets = object : SecretStore {
            override suspend fun read(request: CredentialBinding): Outcome<SecretMaterial> = if (request == binding) Outcome.Success(SecretMaterial(config["appBearer"]!!.jsonPrimitive.content.toByteArray())) else Outcome.Unsupported("binding mismatch")
            override suspend fun store(binding: CredentialBinding, material: SecretMaterial) = Outcome.Unsupported("Read only")
            override suspend fun delete(ref: SecretRef) = Outcome.Unsupported("Read only")
        }
        val delegate = SafeHttpTransport()
        var status = 0; var calls = 0
        val client = CompanionSkillsClient(HttpTransport { request ->
            require(request.method == "GET" && request.url == endpoint.origin + endpoint.pathScope.trimEnd('/') + "/api/skills")
            calls++
            delegate.execute(request).also { status = it.status }
        }, secrets)
        val result = client.fetch(profile)
        assertEquals("One read-only HTTP request", 1, calls)
        assertEquals("Remote HTTP status", 200, status)
        assertTrue("Live catalog must decode (private body withheld)", result is SkillCatalogResult.Loaded)
        val entries = (result as SkillCatalogResult.Loaded).entries
        assertTrue("Remote catalog has entries", entries.isNotEmpty())
        println("Remote skills acceptance: HTTP $status; ${entries.size} entries; one GET; production transport and decoder")
    }
}
