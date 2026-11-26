package com.pocketbotwin.feature.meetings

import com.pocketbotwin.core.contracts.LiveTranscriptionSession
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.file.Files

class MeetingStreamDeliveryTest {
    @Test fun stalledSocketAndFailedFinishReplaySavedAudioExactlyOnce() = runBlocking {
        val root = Files.createTempDirectory("meeting-stream").toFile()
        try {
            val store = DurableMeetingAudioStore(root)
            val session = store.create("test", false)
            val writer = store.openSegment(session.id, 0, System.currentTimeMillis())
            val audio = ByteArray(48_000) { (it % 113).toByte() }
            writer.write(audio, 0, 3_200)
            val progress = MutableStateFlow(CapturedPcm(3_200))
            val entered = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            val first = async {
                runCatching {
                    deliverMeetingAudio(store, session.id, progress, { receive ->
                        object : LiveTranscriptionSession {
                            override suspend fun sendPcm(bytes: ByteArray) { entered.complete(Unit); resume.await() }
                            override suspend fun finish() { receive("partial"); error("Socket disconnected") }
                            override fun close() {}
                        }
                    }, {})
                }
            }
            withTimeout(5_000) { entered.await() }
            writer.write(audio, 3_200, audio.size - 3_200)
            store.commit(session.id, writer)
            progress.value = CapturedPcm(audio.size.toLong(), true)
            resume.complete(Unit)
            assertTrue(first.await().isFailure)
            assertEquals(0L, store.get(session.id)!!.transcribedPcmBytes)
            val received = ByteArrayOutputStream()
            deliverMeetingAudio(store, session.id, progress, { receive ->
                object : LiveTranscriptionSession {
                    override suspend fun sendPcm(bytes: ByteArray) { received.write(bytes) }
                    override suspend fun finish() { receive("complete") }
                    override fun close() {}
                }
            }, {})
            assertArrayEquals(audio, received.toByteArray())
            assertEquals("complete", store.get(session.id)!!.liveText)
            assertTrue(store.get(session.id)!!.streamComplete)
        } finally { root.deleteRecursively() }
    }
}
