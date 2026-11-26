package com.pocketbotwin.adapter.archive
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ArchiveVaultClientTest {
    private val endpoint = EndpointIdentity("https://archive.example", "/vault/v1")
    private val ref = SecretRef("fixture")
    private var secretBytes: ByteArray? = null
    private val secrets = object : SecretStore {
        override suspend fun read(binding: CredentialBinding): Outcome<SecretMaterial> {
            assertEquals(CredentialBinding(ref, ArchiveVaultClient.PROTOCOL, endpoint), binding)
            return Outcome.Success(SecretMaterial("fixture-key".toByteArray().also { secretBytes = it }))
        }
        override suspend fun store(binding: CredentialBinding, material: SecretMaterial) = Outcome.Success(Unit)
        override suspend fun delete(ref: SecretRef) = Outcome.Success(Unit)
    }
    private fun response(result: String, status: Int = 200) = HttpResponse(status, emptyMap(), ("{\"ok\":true,\"result\":" + result + "}").toByteArray())
    @Test fun paginatesWithoutRevealingAndUsesScopedCredential() = runTest {
        var count = 0
        val client = ArchiveVaultClient(endpoint, ref, secrets, HttpTransport { r ->
            assertEquals("https://archive.example/vault/v1/entries/search", r.url)
            assertEquals("POST", r.method); assertEquals("Bearer fixture-key", r.headers["Authorization"])
            val body = Json.parseToJsonElement(r.body!!.toString(Charsets.UTF_8)).jsonObject
            assertEquals(JsonPrimitive(false), body["trashed"])
            count++
            if (count == 1) response("""{"items":[{"id":"a","displayName":"Example","url":"https://example.invalid"}],"nextCursor":"opaque"}""")
            else { assertEquals(JsonPrimitive("opaque"), body["cursor"]); response("""{"items":[{"id":"b","displayName":"Example"}],"nextCursor":null}""") }
        })
        val result = client.list() as VaultResult.Ready
        assertEquals(2, result.value.size); assertTrue(secretBytes!!.all { it == 0.toByte() })
    }
    @Test fun revealPreservesExactUnicodeWhitespaceNulAndNewlines() = runTest {
        val login = "  synthetic\nlogin\u0000 "
        val password = "  synthetic\nsecret\u0000? "
        val result = buildJsonObject { put("id", "entry"); put("login", login); put("password", password) }
        val client = ArchiveVaultClient(endpoint, ref, secrets, HttpTransport { r ->
            assertEquals("https://archive.example/vault/v1/entries/entry/reveal", r.url)
            assertEquals("{}", r.body!!.toString(Charsets.UTF_8)); response(result.toString())
        })
        val value = (client.detail("entry") as VaultResult.Ready).value
        assertEquals(login, value.username); assertEquals(password, value.password)
    }
    @Test fun duplicateCursorAndWrongDetailIdentityFailClosed() = runTest {
        val client = ArchiveVaultClient(endpoint, ref, secrets, HttpTransport { response("""{"items":[],"nextCursor":"same"}""") })
        assertEquals(VaultFailure.INVALID_RESPONSE, (client.list() as VaultResult.Failed).reason)
        val wrong = ArchiveVaultClient(endpoint, ref, secrets, HttpTransport { response("""{"id":"other","login":"x","password":"y"}""") })
        assertEquals(VaultFailure.INVALID_RESPONSE, (wrong.detail("entry") as VaultResult.Failed).reason)
    }
    @Test fun authErrorsAndRateLimitsNeverExposeResponseOrRetryEarly() = runTest {
        var calls = 0
        val client = ArchiveVaultClient(endpoint, ref, secrets, HttpTransport {
            calls++; HttpResponse(429, mapOf("Retry-After" to listOf("120")), "PRIVATE".toByteArray())
        }, now = { 1000 })
        assertEquals(VaultFailure.RATE_LIMITED, (client.list() as VaultResult.Failed).reason)
        client.list(); assertEquals(1, calls)
        val denied = ArchiveVaultClient(endpoint, ref, secrets, HttpTransport { response("{}", 403) })
        assertEquals(VaultFailure.UNAUTHORIZED, (denied.list() as VaultResult.Failed).reason)
    }
    @Test fun missingWrongTypedAndOversizedCredentialsAreRejected() = runTest {
        for (payload in listOf("{}", """{"login":5,"password":"x"}""", buildJsonObject { put("login", "x"); put("password", "x".repeat(16385)) }.toString())) {
            val c = ArchiveVaultClient(endpoint, ref, secrets, HttpTransport { response(payload) })
            assertEquals(VaultFailure.INVALID_RESPONSE, (c.detail("entry") as VaultResult.Failed).reason)
        }
    }
}
