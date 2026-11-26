package com.pocketbotwin.adapter.tts.remote

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class RemoteSpeechSynthesisServiceTest {
    private val profile = SpeechProfile(SpeechProfileId("tts"), "TTS", SpeechRoute.VERIFIED_REMOTE, "en-US", EndpointIdentity("https://speech.example", "/v1"), RemoteSpeechProtocol.ID, "model-1", "voice_1", audioFormat = AudioFormat("audio/mpeg"))
    private fun service(transport: HttpTransport, save: suspend (ActionId, ByteArray, AudioFormat) -> String = { _, _, _ -> "private-output" }) = RemoteSpeechSynthesisService(Profiles(profile), NoSecrets, transport, save, {})
    private fun request(approved: Boolean = true) = SpeechOutputRequest(ActionId("op"), profile.id, "Reviewed sample", approved)
    @Test fun approvedProfileCannotBeRedirectedByChangedRepository() = runTest {
        var sent: HttpRequest? = null
        var sentBody: ByteArray? = null
        val reviewed = profile.copy(secretRef = SecretRef("reviewed-key"))
        val changed = profile.copy(endpoint = EndpointIdentity("https://changed.example", "/other"), model = "changed-model", voice = "changed_voice", secretRef = SecretRef("changed-key"))
        var usedBinding: CredentialBinding? = null
        val secrets = object : SecretStore {
            override suspend fun store(binding: CredentialBinding, material: SecretMaterial) = Outcome.Unsupported("unused")
            override suspend fun delete(ref: SecretRef) = Outcome.Success(Unit)
            override suspend fun read(binding: CredentialBinding): Outcome<SecretMaterial> {
                usedBinding = binding
                return Outcome.Success(SecretMaterial("dummy-reviewed-key".toByteArray()))
            }
        }
        val adapter = RemoteSpeechSynthesisService(Profiles(changed), secrets, HttpTransport {
            sent = it
            sentBody = it.body!!.copyOf()
            HttpResponse(200, mapOf("Content-Type" to listOf("audio/mpeg")), byteArrayOf(0xff.toByte(), 0xfb.toByte(), 0x90.toByte(), 0x64, 0, 0, 0, 0))
        }, { _, _, _ -> "private-output" }, {})
        val pinned = adapter.forApprovedProfile(reviewed)
        assertTrue(pinned.synthesize(request()) is Outcome.Success)
        assertEquals(RemoteSpeechProtocol.url(reviewed), sent!!.url)
        assertArrayEquals(RemoteSpeechProtocol.body(reviewed, request().text), sentBody)
        assertEquals(CredentialBinding(reviewed.secretRef!!, RemoteSpeechProtocol.ID, reviewed.endpoint!!), usedBinding)
        sent = null
        assertEquals("PROFILE_CHANGED", (pinned.synthesize(request().copy(profileId = SpeechProfileId("other"))) as Outcome.Failure).error.code)
        assertNull(sent)
    }
    @Test fun exactProtocolRequestMapping() {
        val body = Json.parseToJsonElement(RemoteSpeechProtocol.body(profile, "test").toString(Charsets.UTF_8)).jsonObject
        assertEquals("test", body["input"]!!.jsonPrimitive.content)
        assertEquals("voice_1", body["voice"]!!.jsonPrimitive.content)
        assertEquals("mp3", body["response_format"]!!.jsonPrimitive.content)
        assertEquals("https://speech.example/v1/audio/speech", RemoteSpeechProtocol.url(profile))
    }
    @Test fun invalidProtocolAndUnboundedFormatsRejected() {
        assertNotNull(RemoteSpeechProtocol.validate(profile.copy(protocol = "arbitrary-tts")))
        assertNotNull(RemoteSpeechProtocol.validate(profile.copy(voice = "../other")))
        assertNotNull(RemoteSpeechProtocol.validate(profile.copy(audioFormat = AudioFormat("audio/wav"))))
    }
    @Test fun unapprovedTextNeverLeavesDevice() = runTest {
        var sends = 0
        val result = service(HttpTransport { sends++; error("must not send") }).synthesize(request(false))
        assertEquals("CONSENT_REQUIRED", (result as Outcome.Failure).error.code); assertEquals(0, sends)
    }
    @Test fun validatesMimeAndMp3BeforePrivateSave() = runTest {
        var saved = false
        val good = service(HttpTransport { HttpResponse(200, mapOf("Content-Type" to listOf("audio/mpeg")), byteArrayOf(0xff.toByte(), 0xfb.toByte(), 0x90.toByte(), 0x64.toByte(), 0, 0, 0, 0)) }, { _, _, _ -> saved = true; "private-output" }).synthesize(request())
        assertTrue(good is Outcome.Success); assertTrue(saved)
        saved = false
        val bad = service(HttpTransport { HttpResponse(200, mapOf("Content-Type" to listOf("application/json")), "secret error body".toByteArray()) }, { _, _, _ -> saved = true; "private-output" }).synthesize(request())
        assertEquals("BAD_AUDIO", (bad as Outcome.Failure).error.code); assertFalse(saved)
    }
    @Test fun authAndRateLimitRemainTyped() = runTest {
        for (code in listOf(401, 429)) {
            val result = service(HttpTransport { HttpResponse(code, emptyMap(), "secret response".toByteArray()) }).synthesize(request())
            assertEquals("HTTP_$code", (result as Outcome.Failure).error.code)
            assertFalse(result.error.userMessage.contains("secret response"))
        }
    }
    @Test fun textLimitPrecedesTransmission() = runTest {
        var sends = 0
        val result = service(HttpTransport { sends++; error("must not send") }).synthesize(request().copy(text = "x".repeat(4097)))
        assertEquals("TEXT_LIMIT", (result as Outcome.Failure).error.code); assertEquals(0, sends)
    }
    @Test fun cancellationStopsPendingSynthesis() = runTest {
        val entered = CompletableDeferred<Unit>()
        val adapter = service(HttpTransport { entered.complete(Unit); awaitCancellation() })
        val task = launch { adapter.synthesize(request()); fail("cancelled synthesis returned") }
        entered.await(); adapter.stop(ActionId("op")); task.join(); assertTrue(task.isCancelled)
    }
    @Test fun truncatedId3AndInvalidMp3FramesAreRejected() {
        assertFalse(RemoteSpeechProtocol.isMp3(byteArrayOf(73, 68, 51, 0)))
        assertFalse(RemoteSpeechProtocol.isMp3(byteArrayOf(0xff.toByte(), 0xfb.toByte(), 0xf0.toByte(), 0x64, 0, 0)))
        assertFalse(RemoteSpeechProtocol.isMp3(byteArrayOf(0xff.toByte(), 0xf9.toByte(), 0x90.toByte(), 0x64, 0, 0)))
    }
    @Test fun boundedTimeoutDoesNotRetry() = runTest {
        var sends = 0
        val result = service(HttpTransport { sends++; delay(120_001); error("late") }).synthesize(request())
        assertEquals("TIMEOUT", (result as Outcome.Failure).error.code); assertEquals(1, sends)
    }
    @Test fun outerTimeoutRemainsCancellation() = runTest {
        var cancelled = false
        try { withTimeout(1) { service(HttpTransport { awaitCancellation() }).synthesize(request()) } }
        catch (_: TimeoutCancellationException) { cancelled = true }
        assertTrue(cancelled)
    }

    @Test fun credentialBindingAndInvalidHeaderAreCheckedBeforeTransport() = runTest {
        val authenticated = profile.copy(secretRef = SecretRef("tts-key"))
        var key = "separate-speech-key"; var binding: CredentialBinding? = null; var sends = 0
        val secrets = object : SecretStore {
            override suspend fun store(binding: CredentialBinding, material: SecretMaterial) = Outcome.Success(Unit)
            override suspend fun delete(ref: SecretRef) = Outcome.Success(Unit)
            override suspend fun read(value: CredentialBinding): Outcome<SecretMaterial> { binding = value; return Outcome.Success(SecretMaterial(key.toByteArray())) }
        }
        val adapter = RemoteSpeechSynthesisService(Profiles(authenticated), secrets, HttpTransport {
            sends++; assertEquals("Bearer separate-speech-key", it.headers["Authorization"])
            HttpResponse(429, emptyMap(), ByteArray(0))
        }, { _, _, _ -> error("not saved") }, {})
        assertEquals("HTTP_429", (adapter.synthesize(request()) as Outcome.Failure).error.code)
        assertEquals(CredentialBinding(authenticated.secretRef!!, RemoteSpeechProtocol.ID, authenticated.endpoint!!), binding)
        key = "bad\r\nheader"
        assertEquals("CREDENTIAL_INVALID", (adapter.synthesize(request()) as Outcome.Failure).error.code)
        assertEquals(1, sends)
    }

}
private class Profiles(private val value: SpeechProfile) : SpeechProfileRepository {
    override fun observeProfiles() = flowOf(listOf(value))
    override suspend fun save(profile: SpeechProfile) = WriteResult.Saved(profile)
    override suspend fun delete(id: SpeechProfileId) = WriteResult.Saved(Unit)
}
private object NoSecrets : SecretStore {
    override suspend fun store(binding: CredentialBinding, material: SecretMaterial) = Outcome.Unsupported("none")
    override suspend fun read(binding: CredentialBinding) = Outcome.Unsupported("none")
    override suspend fun delete(ref: SecretRef) = Outcome.Success(Unit)
}
