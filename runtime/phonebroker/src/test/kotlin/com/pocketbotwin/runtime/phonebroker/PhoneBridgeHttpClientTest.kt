package com.pocketbotwin.runtime.phonebroker

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class PhoneBridgeHttpClientTest {
    private var now = 1000L
    private val clock = object : Clock { override fun nowEpochMillis() = now }
    private val config = PhoneBridgeEndpoint(ConnectionId("phone"), EndpointIdentity("https://phone.example", "/pocket/v1/phone"), SecretRef("phone-secret"),
        DeviceId("device-a"), RemotePrincipal(NodeId("node-a"), "profile-a", "session-a"), 1_000_000)
    private var secretReads = 0
    private var material: SecretMaterial? = null
    private val secrets = object : SecretStore {
        override suspend fun read(binding: CredentialBinding): Outcome<SecretMaterial> {
            secretReads++; assertEquals(CredentialBinding(config.secretRef, PhoneBridgeHttpClient.CREDENTIAL_PROTOCOL, config.endpoint), binding)
            return Outcome.Success(SecretMaterial("fixture-only-phone-token".toByteArray()).also { material = it })
        }
        override suspend fun store(binding: CredentialBinding, material: SecretMaterial) = Outcome.Success(Unit)
        override suspend fun delete(ref: SecretRef) = Outcome.Success(Unit)
    }
    private fun response(body: String, status: Int = 200) = HttpResponse(status, mapOf("Content-Type" to listOf("application/json")), body.toByteArray())
    private val capabilityReply = """{"protocolVersion":"pocket-phone-bridge/1","schemaVersion":1,"operations":["READ_SELECTED_RECORDS"],"sensorRequests":false,"role":"phone","deviceId":"device-a","connectionId":"phone","principal":{"nodeId":"node-a","remoteProfile":"profile-a","remoteSessionId":"session-a"},"destination":{"origin":"https://phone.example","pathScope":"/pocket/v1/phone"},"validUntilEpochMillis":1000000}"""
    @Test fun explicitProbeBindsSeparateCredentialAndExpiresLease() = runTest {
        var calls = 0
        val client = PhoneBridgeHttpClient(config, HttpTransport { request ->
            calls++; assertEquals("https://phone.example/pocket/v1/phone/capabilities", request.url)
            response(capabilityReply)
        }, secrets, clock)
        assertNull(client.authenticatedSession()); assertEquals(0, calls)
        assertTrue(client.refreshAuthentication() is Outcome.Success)
        assertEquals(config.principal, client.authenticatedSession()?.trust?.principal)
        assertTrue(material!!.bytes.all { it == 0.toByte() })
        now += 60_000; assertNull(client.authenticatedSession())
    }
    @Test fun wrongProtocolAndUnauthorizedResponseNeverAuthenticateOrLeakBody() = runTest {
        val client = PhoneBridgeHttpClient(config, HttpTransport { response("private-key-prompt", 401) }, secrets, clock)
        val failed = client.refreshAuthentication() as Outcome.Failure
        assertNull(client.authenticatedSession()); assertFalse(failed.toString().contains("private-key-prompt"))
        assertTrue(PhoneBridgeHttpClient(config, HttpTransport { response("""{"protocolVersion":"stock-hermes"}""") }, secrets, clock).refreshAuthentication() is Outcome.Failure)
    }
    @Test fun pendingPageRejectsForgedDeviceBeforeReturningRequest() = runTest {
        val forged = """{"schemaVersion":1,"items":[{"request":{"schemaVersion":1,"deviceId":"forged","requestDigest":"${"a".repeat(64)}","proposal":{"schemaVersion":1,"actionId":"a","requestId":"r","connectionId":"phone","principal":{"nodeId":"node-a","remoteProfile":"profile-a","remoteSessionId":"session-a"},"operation":"READ_SELECTED_RECORDS","scope":{"records":[{"kind":"NOTE","id":"n"}],"fields":["title"],"maxBytes":1000},"purpose":"Selected title","destination":{"origin":"https://phone.example","pathScope":"/pocket/v1/phone"},"expiresAtEpochMillis":20000,"immutableDigest":""}},"cancelled":false}]}"""
        val client = PhoneBridgeHttpClient(config, HttpTransport { if (it.url.endsWith("/capabilities")) response(capabilityReply) else response(forged) }, secrets, clock)
        assertTrue(client.refreshAuthentication() is Outcome.Success)
        assertTrue(client.fetchPending() is Outcome.Failure); assertNull(client.authenticatedSession())
    }
    @Test fun wrongTokenRoleOrPrincipalCannotCreateAuthenticationLease() = runTest {
        for (body in listOf(capabilityReply.replace("\"phone\",\"deviceId", "\"orchestrator\",\"deviceId"), capabilityReply.replace("session-a", "different-session"))) {
            val client = PhoneBridgeHttpClient(config, HttpTransport { response(body) }, secrets, clock)
            assertTrue(client.refreshAuthentication() is Outcome.Failure); assertNull(client.authenticatedSession())
        }
    }
    @Test fun disconnectedAndExpiredPairingDoNotReadSecretsOrResumeSilently() = runTest {
        val client = PhoneBridgeHttpClient(config, HttpTransport { error("No request") }, secrets, clock)
        client.disconnect(); assertTrue(client.fetchPending() is Outcome.Failure); assertEquals(0, secretReads)
        now = config.pairingExpiresAtEpochMillis
        assertTrue(PhoneBridgeHttpClient(config, HttpTransport { error("No request") }, secrets, clock).refreshAuthentication() is Outcome.Failure)
        assertEquals(0, secretReads)
    }
}
