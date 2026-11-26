package com.pocketbotwin.feature.meetings

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class MeetingRecordingTranscriberTest {
    private val profile = SpeechProfile(SpeechProfileId("stt"), "STT", SpeechRoute.WHISPER_COMPATIBLE, "auto",
        EndpointIdentity("https://speech.example", "/v1"), WhisperEndpoint.PROTOCOL, WhisperEndpoint.MODEL, audioFormat = MeetingAudioLimits.FORMAT)
    private class Profiles(profile: SpeechProfile) : SpeechProfileRepository {
        val values = MutableStateFlow(listOf(profile))
        override fun observeProfiles() = values
        override suspend fun save(profile: SpeechProfile) = WriteResult.Saved(profile).also { values.value = listOf(profile) }
        override suspend fun delete(id: SpeechProfileId) = WriteResult.Saved(Unit)
    }
    private class Adapter(private val action: suspend (SpeechInput) -> Outcome<Transcript>) : TranscriptionService {
        var starts = 0; var cancels = 0
        override suspend fun probe(profile: SpeechProfile) = Outcome.Unsupported("no probe")
        override suspend fun start(input: SpeechInput): Outcome<Transcript> { starts++; return action(input) }
        override suspend fun cancel(operationId: ActionId) = Outcome.Success(Unit).also { cancels++ }
    }
    private class Fixture(profile: SpeechProfile) : AutoCloseable {
        val root = Files.createTempDirectory("meeting-transcriber").toFile()
        val store = DurableMeetingAudioStore(root) { 1_000L }
        val profiles = Profiles(profile)
        var saved = 0; var deleted = 0
        val transcriber = MeetingRecordingTranscriber(store, profiles, { _, _, _ -> saved++; "temporary-$saved" }, { deleted++ })
        val session: RecordedMeetingSession
        init {
            val current = store.create("meeting", false)
            repeat(2) { ordinal -> val writer = store.openSegment(current.id, ordinal, 1_000L + ordinal * 1_000); writer.write(ByteArray(32_000), 0, 32_000); store.commit(current.id, writer) }
            session = store.finish(current.id, MeetingRecordingStatus.COMPLETE, "Stopped")
        }
        override fun close() { root.deleteRecursively() }
    }
    @Test fun unapprovedBatchDoesNotCopyOrTransmitAudio() = runTest {
        Fixture(profile).use { f ->
            val adapter = Adapter { error("must not upload") }
            val result = f.transcriber.transcribe(f.session, profile, adapter, false)
            assertEquals("CONSENT_REQUIRED", (result as Outcome.Failure).error.code)
            assertEquals(0, f.saved); assertEquals(0, adapter.starts)
        }
    }
    @Test fun profileChangeStopsRemainingSegmentsWithoutFallback() = runTest {
        Fixture(profile).use { f ->
            val adapter = Adapter { input ->
                f.profiles.values.value = listOf(profile.copy(endpoint = EndpointIdentity("https://changed.example")))
                Outcome.Success(Transcript(input.operationId, "First segment", "en", Provenance("whisper", "https://speech.example", 1_000)))
            }
            val result = f.transcriber.transcribe(f.session, profile, adapter, true)
            assertEquals("PROFILE_CHANGED", (result as Outcome.Failure).error.code)
            assertEquals(1, adapter.starts); assertEquals(1, f.deleted); assertEquals(1, f.store.get(f.session.id)!!.transcripts.size)
        }
    }
    @Test fun explicitRetryReusesCompletedSegmentsForSameProfileOnly() = runTest {
        Fixture(profile).use { f ->
            val adapter = Adapter { input -> Outcome.Success(Transcript(input.operationId, "Words", "en", Provenance("whisper", "https://speech.example", 1_000))) }
            assertTrue(f.transcriber.transcribe(f.session, profile, adapter, true) is Outcome.Success)
            assertEquals(2, adapter.starts); assertEquals(2, f.deleted)
            assertTrue(f.transcriber.transcribe(f.session, profile, adapter, true) is Outcome.Success)
            assertEquals(2, adapter.starts)
            assertEquals(2, f.store.get(f.session.id)!!.transcripts.size)
        }
    }
    @Test fun cancelledBatchDeletesTemporaryCopyAndNeverUploadsNextSegment() = runTest {
        Fixture(profile).use { f ->
            val entered = CompletableDeferred<Unit>()
            val adapter = Adapter { entered.complete(Unit); awaitCancellation() }
            val task = launch { f.transcriber.transcribe(f.session, profile, adapter, true) }
            entered.await(); task.cancelAndJoin()
            assertEquals(1, adapter.starts); assertEquals(1, adapter.cancels); assertEquals(1, f.deleted)
            assertNotNull(f.store.get(f.session.id))
        }
    }
}
