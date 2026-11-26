package com.pocketbotwin.adapter.stt.whisper

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class WhisperTranscriptionServiceTest {
    private val profile = SpeechProfile(SpeechProfileId("stt"), "STT", SpeechRoute.WHISPER_COMPATIBLE, "auto",
        EndpointIdentity("https://speech.example", "/v1"), WhisperProtocol.ID, "whisper-small")
    private val audio = java.nio.ByteBuffer.allocate(32_044).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()); putInt(32_036); put("WAVEfmt ".toByteArray()); putInt(16); putShort(1); putShort(1)
        putInt(16_000); putInt(32_000); putShort(2); putShort(16); put("data".toByteArray()); putInt(32_000)
    }.array()
    private fun input(approved: Boolean = true) = SpeechInput(ActionId("op"), profile.id, "private-ref", profile.audioFormat, audio.size.toLong(), 1_000, approved)
    private fun service(transport: HttpTransport, read: suspend (String, Int) -> ByteArray = { _, _ -> audio.copyOf() }, delete: suspend (String) -> Unit = {}) =
        WhisperTranscriptionService(Profiles(profile), NoSecrets, transport, read, delete)

    @Test fun multipartUsesDocumentedFieldsAndEndpoint() {
        val encoded=WhisperProtocol.multipart(profile, profile.audioFormat, audio)
        val body = encoded.bytes.toString(Charsets.UTF_8)
        assertTrue(body.contains("name=\"model\"")); assertTrue(body.contains("\r\n\r\nwhisper-small\r\n"))
        assertFalse(body.contains("name=\"response_format\""))
        assertFalse(body.contains("name=\"language\""))
        assertTrue(body.contains("filename=\"dictation.wav\""))
        assertTrue(body.endsWith("--${encoded.contentType.substringAfter("boundary=")}--\r\n"))
        assertEquals("https://speech.example/v1/audio/transcriptions", WhisperProtocol.url(profile))
    }
    @Test fun automaticLanguageDoesNotInventDetectedLanguage() = runTest {
        val result=service(HttpTransport { HttpResponse(200,mapOf("Content-Type" to listOf("application/json")),
            "{\"text\":\"??\",\"language_detection\":\"auto\",\"model\":\"whisper-small\"}".toByteArray()) }).start(input())
        assertEquals("??",(result as Outcome.Success).value.text)
        assertNull(result.value.languageTag)
        assertNotNull(WhisperProtocol.validate(profile.copy(languageTag="en-US")))
        assertNotNull(WhisperProtocol.validate(profile.copy(model="whisper-1")))
    }
    @Test fun busyDeviceRetriesAfterServerDelay()=runTest {
        var calls=0
        val result=service(HttpTransport {
            calls++
            if(calls==1)HttpResponse(429,mapOf("Retry-After" to listOf("3")),byteArrayOf())
            else HttpResponse(200,mapOf("Content-Type" to listOf("application/json")),"{\"text\":\"Ready\"}".toByteArray())
        }).start(input())
        assertTrue(result is Outcome.Success)
        assertEquals(2,calls)
        assertEquals(3000,testScheduler.currentTime)
    }
    @Test fun longRetryAfterDoesNotResendBeforeDeadline()=runTest {
        var calls=0
        val result=service(HttpTransport { calls++;HttpResponse(429,mapOf("Retry-After" to listOf("180")),byteArrayOf()) }).start(input())
        assertEquals("TIMEOUT",(result as Outcome.Failure).error.code)
        assertEquals(1,calls)
    }

    @Test fun arbitraryProtocolAndBadFormatsFailClosed() {
        assertNotNull(WhisperProtocol.validate(profile.copy(protocol = "whisper")))
        assertNotNull(WhisperProtocol.validate(profile.copy(audioFormat = AudioFormat("audio/unknown"))))
        assertNotNull(WhisperProtocol.validate(profile.copy(model = "oops\r\nInjected: yes")))
        assertNotNull(WhisperProtocol.validate(profile.copy(endpoint = EndpointIdentity("http://speech.example"))))
    }
    @Test fun noApprovalNeverReadsOrUploadsAudio() = runTest {
        var reads = 0; var sends = 0; var deletes = 0
        val result = service(HttpTransport { sends++; error("must not send") }, read = { _, _ -> reads++; audio }, delete = { deletes++ }).start(input(false))
        assertTrue(result is Outcome.Failure); assertEquals(0, reads); assertEquals(0, sends); assertEquals(0, deletes)
    }
    @Test fun transcriptMapsOnlyActualResponseAndDeletesPrivateAudio() = runTest {
        var deleted = false; var sent: HttpRequest? = null
        val result = service(HttpTransport { sent = it; HttpResponse(200, mapOf("Content-Type" to listOf("application/json")), "{\"text\":\"Reviewed words\",\"language\":\"en\"}".toByteArray()) }, delete = { deleted = true }).start(input())
        assertEquals("Reviewed words", (result as Outcome.Success).value.text)
        assertEquals("POST", sent!!.method); assertTrue(sent!!.headers["Content-Type"]!!.startsWith("multipart/form-data; boundary=")); assertTrue(deleted)
    }
    @Test fun malformedOrOversizedInputDoesNotSend() = runTest {
        var sends = 0
        val adapter = service(HttpTransport { sends++; error("must not send") })
        assertTrue(adapter.start(input().copy(sizeBytes = WhisperProtocol.MAX_AUDIO_BYTES + 1L)) is Outcome.Failure)
        assertTrue(adapter.start(input().copy(durationMillis = 120_001)) is Outcome.Failure)
        assertTrue(adapter.start(input().copy(sizeBytes = 1)) is Outcome.Failure)
        assertEquals(0, sends)
    }
    @Test fun httpFailuresAreTypedAndNeverReturnResponseSecrets() = runTest {
        for (code in listOf(401, 429, 500)) {
            val result = service(HttpTransport { HttpResponse(code, emptyMap(), "private provider details".toByteArray()) }).start(input())
            assertEquals("HTTP_$code", (result as Outcome.Failure).error.code)
            assertFalse(result.error.userMessage.contains("private provider"))
        }
    }
    @Test fun cancellationDoesNotProduceTranscriptAndDeletesAudio() = runTest {
        val entered = CompletableDeferred<Unit>(); var deleted = false
        val adapter = service(HttpTransport { entered.complete(Unit); awaitCancellation() }, delete = { deleted = true })
        val task = launch { adapter.start(input()); fail("Cancelled operation returned") }
        entered.await(); adapter.cancel(ActionId("op")); task.join()
        assertTrue(task.isCancelled); assertTrue(deleted)
    }
    @Test fun wavHeaderForgeryAndMetadataMismatchAreRejected() {
        assertFalse(WhisperProtocol.matchesContainer("audio/wav", "RIFFfakeWAVE".toByteArray()))
        assertTrue(WhisperProtocol.matchesWavFormat(audio, AudioFormat("audio/wav", 16_000, 1), 1_000))
        assertFalse(WhisperProtocol.matchesWavFormat(audio, AudioFormat("audio/wav", 48_000, 1), 1_000))
        assertFalse(WhisperProtocol.matchesWavFormat(audio, AudioFormat("audio/wav", 16_000, 2), 1_000))
        assertFalse(WhisperProtocol.matchesWavFormat(audio, AudioFormat("audio/wav", 16_000, 1), 9_000))
    }
    @Test fun malformedJsonMimeAndEmptyTranscriptAreRejected() = runTest {
        val mime = service(HttpTransport { HttpResponse(200, mapOf("Content-Type" to listOf("text/html")), "{\"text\":\"secret\"}".toByteArray()) }).start(input())
        assertEquals("BAD_RESPONSE", (mime as Outcome.Failure).error.code)
        val empty = service(HttpTransport { HttpResponse(200, mapOf("Content-Type" to listOf("application/json")), "{\"text\":\"\"}".toByteArray()) }).start(input())
        assertEquals("BAD_RESPONSE", (empty as Outcome.Failure).error.code)
    }
    @Test fun boundedTimeoutDoesNotScheduleRetry() = runTest {
        var sends = 0
        val result = service(HttpTransport { sends++; delay(120_001); error("late") }).start(input())
        assertEquals("TIMEOUT", (result as Outcome.Failure).error.code); assertEquals(1, sends)
    }
    @Test fun outerTimeoutRemainsCancellation() = runTest {
        var cancelled = false
        try { withTimeout(1) { service(HttpTransport { awaitCancellation() }).start(input()) } }
        catch (_: TimeoutCancellationException) { cancelled = true }
        assertTrue(cancelled)
    }

    @Test fun approvedProfileCannotBeRedirectedByChangedRepository() = runTest {
        var sent: String? = null
        val changed = profile.copy(endpoint = EndpointIdentity("https://changed.example", "/v1"))
        val adapter = WhisperTranscriptionService(Profiles(changed), NoSecrets, HttpTransport {
            sent = it.url; HttpResponse(200, mapOf("Content-Type" to listOf("application/json")), "{\"text\":\"Reviewed\"}".toByteArray())
        }, { _, _ -> audio.copyOf() }, {})
        val pinned = adapter.forApprovedProfile(profile)
        assertTrue(pinned.start(input()) is Outcome.Success)
        assertEquals("https://speech.example/v1/audio/transcriptions", sent)
        sent = null
        assertEquals("PROFILE_CHANGED", (pinned.start(input().copy(profileId = SpeechProfileId("other"))) as Outcome.Failure).error.code)
        assertNull(sent)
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
