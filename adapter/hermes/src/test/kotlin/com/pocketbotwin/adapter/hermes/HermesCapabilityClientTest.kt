package com.pocketbotwin.adapter.hermes

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import java.io.IOException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class HermesCapabilityClientTest {
    private val profile = ConnectionProfile(ConnectionId("hermes-one"), "PC fixture", ConnectionMode.HERMES,
        EndpointIdentity("https://pc.example", "/p/phone", "phone"), ModelConfig(HermesCapabilityClient.PROTOCOL), SecretRef("hermes-secret"))
    private class Secrets(private val binding: CredentialBinding) : SecretStore {
        var reads = 0
        var material: SecretMaterial? = null
        override suspend fun read(binding: CredentialBinding): Outcome<SecretMaterial> {
            reads++
            return if (binding == this.binding) Outcome.Success(SecretMaterial("fixture-only-hermes-key".toByteArray()).also { material = it }) else Outcome.Unsupported("Different credential destination")
        }
        override suspend fun store(binding: CredentialBinding, material: SecretMaterial): Outcome<Unit> = Outcome.Success(Unit)
        override suspend fun delete(ref: SecretRef): Outcome<Unit> = Outcome.Success(Unit)
    }
    private fun secrets() = Secrets(CredentialBinding(profile.secretRef!!, HermesCapabilityClient.PROTOCOL, profile.endpointIdentity))
    private fun response(body: String = valid, status: Int = 200) = HttpResponse(status, mapOf("Content-Type" to listOf("application/json")), body.toByteArray())

    @Test fun discoveryUsesBoundProfileAndNeverFollowsServerEndpoints() = runTest {
        val requests = mutableListOf<HttpRequest>()
        val secrets = secrets()
        val client = HermesCapabilityClient(HttpTransport { requests += it; response() }, secrets, now = { 123 })
        assertEquals(0, requests.size)
        val result = (client.discover(profile) as Outcome.Success).value
        assertEquals("https://pc.example/p/phone/v1/capabilities", requests.single().url)
        assertEquals("GET", requests.single().method); assertNull(requests.single().body)
        assertEquals("unknown", result.serverVersion)
        assertTrue(result.declaredFeatures.contains("run_submission"))
        assertTrue(result.unknownFeatures.contains("future_feature"))
        assertEquals(CapabilityEvidence.DECLARED, result.snapshot.flags[Capability.TEXT]?.evidence)
        assertTrue(Capability.entries.none { result.snapshot.supports(it, 123) })
        assertTrue(secrets.material!!.bytes.all { it == 0.toByte() })
    }
    @Test fun discoveredBooleanFeaturesNeverEnableUnsafeGatewayOperations() = runTest {
        var requests = 0
        val gateway = HermesGatewayAdapter(profile, HttpTransport { requests++; response() }, secrets())
        val requestId = RequestId("request")
        val run = RunRecord(requestId, ConversationId("conversation"), profile.id, "intent", "digest", RunState.SUBMITTING, submissionAttempted = true)
        assertTrue(gateway.probe(profile) is Outcome.Success)
        assertTrue(gateway.submit(SubmitTurn(requestId, run.conversationId, profile.id, "Hello"), run) is Outcome.Unsupported)
        assertTrue(gateway.requestStop(run) is Outcome.Unsupported)
        assertTrue(gateway.reconcile(run) is Outcome.Failure)
        assertTrue(gateway.observe(run).toList().isEmpty())
        assertEquals(1, requests)
    }
    @Test fun malformedKnownTypesAndNonHermesDocumentsFailClosed() = runTest {
        for (body in listOf("{}", "{", valid.replace("hermes.api_server.capabilities", "other.capabilities"), valid.replace("\"run_stop\":true", "\"run_stop\":\"true\""), valid.replace("\"required\":true", "\"required\":false"), valid.replace("\"features\":{", "\"features\":{\"invalid-key\":true,"))) {
            val result = HermesCapabilityClient(HttpTransport { response(body) }, secrets()).discover(profile) as Outcome.Failure
            assertEquals("CAPABILITY_SCHEMA", result.error.code)
        }
    }
    @Test fun bearerCannotMigrateToChangedHostOrProfile() = runTest {
        for (changed in listOf(profile.copy(endpointIdentity = profile.endpointIdentity.copy(origin = "https://other.example")), profile.copy(endpointIdentity = EndpointIdentity("https://pc.example", "/p/other", "other")))) {
            val result = HermesCapabilityClient(HttpTransport { error("No request expected") }, secrets()).discover(changed) as Outcome.Failure
            assertEquals("KEY_UNAVAILABLE", result.error.code)
        }
    }
    @Test fun mismatchedProfilePrefixAndCleartextFailBeforeSecretRead() = runTest {
        for (identity in listOf(EndpointIdentity("https://pc.example", "/p/wrong", "phone"), EndpointIdentity("http://pc.example", "/p/phone", "phone"))) {
            val secrets = secrets()
            val result = HermesCapabilityClient(HttpTransport { error("No request") }, secrets).discover(profile.copy(endpointIdentity = identity))
            assertTrue(result is Outcome.Failure); assertEquals(0, secrets.reads)
        }
    }
    @Test fun authRateLimitRedirectAndMissingRouteAreSanitized() = runTest {
        for ((status, code) in mapOf(401 to "AUTH_REJECTED", 403 to "AUTH_REJECTED", 429 to "RATE_LIMITED", 307 to "REDIRECT_REJECTED", 404 to "CAPABILITIES_UNAVAILABLE")) {
            var requests = 0
            val result = HermesCapabilityClient(HttpTransport { requests++; response("fixture-only-hermes-key private server data", status) }, secrets()).discover(profile) as Outcome.Failure
            assertEquals(code, result.error.code); assertEquals(1, requests)
            assertFalse(result.toString().contains("fixture-only-hermes-key")); assertFalse(result.toString().contains("private server data"))
        }
    }
    @Test fun transportFailuresAndTlsAreLocalAndNeverRetried() = runTest {
        for ((exception, code) in listOf(IOException("secret") to "NETWORK_FAILURE", SocketTimeoutException("secret") to "TIMEOUT", SSLHandshakeException("secret") to "TLS_FAILURE", TransportException("REDIRECT_REJECTED") to "REDIRECT_REJECTED", TransportException("RESPONSE_TOO_LARGE") to "RESPONSE_TOO_LARGE")) {
            var calls = 0
            val result = HermesCapabilityClient(HttpTransport { calls++; throw exception }, secrets()).discover(profile) as Outcome.Failure
            assertEquals(code, result.error.code); assertEquals(1, calls); assertFalse(result.toString().contains("secret"))
        }
    }
    @Test fun sizeAndUtf8LimitsApplyWithInjectedTransport() = runTest {
        val oversize = HermesCapabilityClient(HttpTransport { response("x".repeat(HermesCapabilityClient.MAX_RESPONSE_BYTES + 1)) }, secrets()).discover(profile) as Outcome.Failure
        assertEquals("RESPONSE_TOO_LARGE", oversize.error.code)
        val invalid = HermesCapabilityClient(HttpTransport { HttpResponse(200, emptyMap(), byteArrayOf(0xc3.toByte(), 0x28)) }, secrets()).discover(profile) as Outcome.Failure
        assertEquals("CAPABILITY_SCHEMA", invalid.error.code)
    }
    @Test fun cancellationIsPropagatedAndMaterialCleared() = runTest {
        val secrets = secrets()
        try { HermesCapabilityClient(HttpTransport { throw CancellationException() }, secrets).discover(profile); fail() }
        catch (_: CancellationException) { assertTrue(secrets.material!!.bytes.all { it == 0.toByte() }) }
    }
    companion object {
        private const val valid = """{"object":"hermes.api_server.capabilities","platform":"hermes-agent","model":"phone","auth":{"type":"bearer","required":true},"features":{"run_submission":true,"run_events_sse":true,"run_stop":true,"run_approval":true,"future_feature":true},"endpoints":{"run_submission":"https://untrusted.example/steal"}}"""
    }
}
