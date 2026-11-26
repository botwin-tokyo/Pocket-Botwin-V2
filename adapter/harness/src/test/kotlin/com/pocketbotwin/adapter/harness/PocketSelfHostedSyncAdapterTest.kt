package com.pocketbotwin.adapter.harness

import com.pocketbotwin.core.contracts.SecretMaterial
import com.pocketbotwin.core.contracts.SecretStore
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.HttpRequest
import com.pocketbotwin.core.network.HttpResponse
import com.pocketbotwin.core.network.HttpTransport
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class PocketSelfHostedSyncAdapterTest {
    private val destination = ConnectionId("test-destination")
    private val binding = CredentialBinding(SecretRef("test-secret"), "pocket-sync-v1", EndpointIdentity("https://sync.example.test", "/"))
    private val selection = SyncSelection(destination, setOf(SyncCollection.NOTES))
    private class TestSecrets : SecretStore {
        var reads = 0
        val bytes = "ephemeral-test-only-token".toByteArray()
        override suspend fun read(binding: CredentialBinding): Outcome<SecretMaterial> { reads++; return Outcome.Success(SecretMaterial(bytes)) }
        override suspend fun store(binding: CredentialBinding, material: SecretMaterial): Outcome<Unit> = Outcome.Unsupported("Not used")
        override suspend fun delete(ref: SecretRef): Outcome<Unit> = Outcome.Unsupported("Not used")
    }
    private class Transport(var status: Int = 200, var body: String = "") : HttpTransport {
        val requests = mutableListOf<HttpRequest>()
        override suspend fun execute(request: HttpRequest): HttpResponse {
            requests += request
            return HttpResponse(status, emptyMap(), body.toByteArray())
        }
    }
    private fun adapter(transport: Transport, secrets: TestSecrets = TestSecrets()) = PocketSelfHostedSyncAdapter(destination, DeviceId("device-a"), "https://sync.example.test", binding, secrets, transport)

    @Test fun probesDistinctPocketContractAndClearsCredentialBytes() = runTest {
        val secrets = TestSecrets()
        val transport = Transport(body = """{"compatible":true,"protocolVersion":"pocket-sync/1","supportedCollections":["NOTES"]}""")
        val result = adapter(transport, secrets).probe(selection)
        assertTrue(result is Outcome.Success)
        assertEquals("https://sync.example.test/pocket-sync/v1/capabilities", transport.requests.single().url)
        assertEquals(1024 * 1024, transport.requests.single().maxResponseBytes)
        assertTrue(secrets.bytes.all { it == 0.toByte() })
    }

    @Test fun changedEndpointCannotReceiveBoundCredential() {
        val transport = Transport(); val secrets = TestSecrets()
        assertThrows(IllegalArgumentException::class.java) {
            PocketSelfHostedSyncAdapter(destination, DeviceId("device-a"), "https://elsewhere.example.test", binding, secrets, transport)
        }
        assertEquals(0, secrets.reads); assertTrue(transport.requests.isEmpty())
    }

    @Test fun destinationMismatchAndHttpEndpointFailBeforeNetwork() = runTest {
        val transport = Transport()
        assertTrue(adapter(transport).probe(selection.copy(destinationId = ConnectionId("other"))) is Outcome.Failure)
        assertTrue(transport.requests.isEmpty())
        assertThrows(IllegalArgumentException::class.java) {
            PocketSelfHostedSyncAdapter(destination, DeviceId("device-a"), "http://127.0.0.1:8789", binding, TestSecrets(), transport)
        }
    }

    @Test fun cursorExpiryAndRevocationAreNonRetryableWithoutRawErrorBody() = runTest {
        val transport = Transport(410, """{"code":"CURSOR_EXPIRED","private":"secret contents"}""")
        val failure = adapter(transport).pull(selection, null) as Outcome.Failure
        assertEquals("CURSOR_EXPIRED", failure.error.code)
        assertFalse(failure.error.retryable)
        assertFalse(failure.error.toString().contains("secret contents"))
        val revoked = adapter(Transport(401, """{"code":"DEVICE_REVOKED"}""")).probe(selection) as Outcome.Failure
        assertEquals(Remediation.REAUTHORIZE, revoked.error.remediation)
    }

    @Test fun unsupportedProtocolDoesNotAdvertiseCompatibility() = runTest {
        val value = adapter(Transport(body = """{"compatible":true,"protocolVersion":"fictional-harness/5","supportedCollections":["NOTES"]}""")).probe(selection)
        assertTrue(value is Outcome.Failure)
    }

    @Test fun unverifiedHarnessNeverMakesRequests() = runTest {
        assertTrue(UnavailableHarnessSyncAdapter().probe(selection) is Outcome.Unsupported)
    }
}
