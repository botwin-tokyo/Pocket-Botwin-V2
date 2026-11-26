package com.pocketbotwin.feature.meetings

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

class DurableMeetingAudioStoreTest {
    private fun withStore(test: (DurableMeetingAudioStore, File) -> Unit) {
        val root = Files.createTempDirectory("meeting-audio-test").toFile()
        try { test(DurableMeetingAudioStore(root) { 1_000L }, root) } finally { root.deleteRecursively() }
    }
    private fun assertRejected(action: () -> Unit) { try { action(); fail("Expected rejection") } catch (_: IllegalArgumentException) {} catch (_: IllegalStateException) {} }
    @Test fun liveTranscriptSurvivesServiceDeathAndRemainsPartial() = withStore { store, root ->
        val session = store.create("meeting", false)
        store.appendLiveText(session.id, "First sentence")
        store.appendLiveText(session.id, "\u7b2c\u4e8c\u53e5")
        val reopened = DurableMeetingAudioStore(root) { 2000L }
        reopened.recoverInterrupted()
        val saved = reopened.get(session.id)!!
        assertEquals("First sentence\n\u7b2c\u4e8c\u53e5", saved.liveText)
        assertFalse(saved.streamComplete)
        assertEquals(MeetingRecordingStatus.INTERRUPTED, saved.status)
    }
    @Test fun wavHeaderAndDurationUseSampleCountNotWallClock() {
        val header = MeetingAudioLimits.wavHeader(32_000)
        val view = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(44, header.size); assertEquals(32_036, view.getInt(4)); assertEquals(16_000, view.getInt(24)); assertEquals(32_000, view.getInt(40))
        assertEquals(60_000L, MeetingAudioLimits.duration(MeetingAudioLimits.SEGMENT_PCM_BYTES.toLong()))
        assertRejected { MeetingAudioLimits.wavHeader(3) }
        assertRejected { MeetingAudioLimits.wavHeader(MeetingAudioLimits.SEGMENT_PCM_BYTES + 2) }
    }
    @Test fun segmentsAreDurableOrderedAndByteExactAcrossReopen() = withStore { store, root ->
        val session = store.create("meeting", false)
        val first = store.openSegment(session.id, 0, 1_000)
        val audio = ByteArray(MeetingAudioLimits.SEGMENT_PCM_BYTES) { (it % 127).toByte() }
        first.write(audio, 0, audio.size); store.commit(session.id, first)
        val second = store.openSegment(session.id, 1, 61_000); second.write(audio, 0, 32_000); store.commit(session.id, second)
        store.finish(session.id, MeetingRecordingStatus.COMPLETE, "Stopped")
        val reopened = DurableMeetingAudioStore(root) { 2_000L }
        val saved = reopened.get(session.id)!!
        assertEquals(listOf(0, 1), saved.segments.map { it.ordinal }); assertEquals(61_000L, saved.durationMillis)
        assertArrayEquals(audio, reopened.readSegment(session.id, saved.segments.first().id).copyOfRange(44, audio.size + 44))
        assertEquals(64, saved.segments.first().sha256.length)
        assertRejected { reopened.openSegment(session.id, 2, 62_000) }
    }
    @Test fun crashRecoversPartialPcmAndNeverRestartsRecording() = withStore { store, root ->
        val session = store.create("meeting", false)
        val writer = store.openSegment(session.id, 0, 1_000)
        writer.write(ByteArray(32_000) { 7 }, 0, 32_000); writer.close() // simulate process death before WAV header/manifest commit
        val reopened = DurableMeetingAudioStore(root) { 2_000L }
        reopened.recoverInterrupted()
        val recovered = reopened.get(session.id)!!
        assertEquals(MeetingRecordingStatus.INTERRUPTED, recovered.status)
        assertEquals(1_000L, recovered.durationMillis)
        assertEquals(32_044, reopened.readSegment(session.id, recovered.segments.single().id).size)
        reopened.recoverInterrupted(); assertEquals(1, reopened.get(session.id)!!.segments.size)
    }
    @Test fun crashBetweenAudioRenameAndManifestIsRecoveredExactlyOnce() = withStore { store, root ->
        val session = store.create("meeting", false)
        val writer = store.openSegment(session.id, 0, 1_000)
        writer.write(ByteArray(100), 0, 100); writer.finish()
        val reopened = DurableMeetingAudioStore(root) { 2_000L }
        reopened.recoverInterrupted(); reopened.recoverInterrupted()
        assertEquals(1, reopened.get(session.id)!!.segments.size)
    }
    @Test fun activeSessionCannotBeDeletedOrRecoveredByAnObserver() = withStore { store, _ ->
        val session = store.create("meeting", false)
        assertRejected { store.delete(session.id) }
        assertRejected { store.create("second-meeting", false) }
        store.recoverInterrupted(session.id)
        assertEquals(MeetingRecordingStatus.RECORDING, store.get(session.id)!!.status)
        assertRejected { store.openSegment(session.id, 1, 1_000) }
    }
    @Test fun changedAudioFailsIntegrityCheckAndPathTraversalIsRejected() = withStore { store, root ->
        val session = store.create("meeting", false)
        val writer = store.openSegment(session.id, 0, 1_000)
        writer.write(ByteArray(100), 0, 100); val segment = store.commit(session.id, writer)!!
        store.finish(session.id, MeetingRecordingStatus.COMPLETE, "Stopped")
        RandomAccessFile(File(root, "${session.id}/${segment.id}.wav"), "rw").use { it.seek(50); it.write(99) }
        assertRejected { store.readSegment(session.id, segment.id) }
        assertRejected { store.get("../../etc/passwd") }
    }
    @Test fun retentionExpiresReadAccessAndCleansOnlyStoppedSessions() = withStore { store, root ->
        val session = store.create("meeting", false)
        val writer = store.openSegment(session.id, 0, 1_000); writer.write(ByteArray(100), 0, 100); val segment = store.commit(session.id, writer)!!
        store.finish(session.id, MeetingRecordingStatus.COMPLETE, "Stopped")
        val future = DurableMeetingAudioStore(root) { session.retainUntilMillis }
        assertRejected { future.readSegment(session.id, segment.id) }
        future.cleanupExpired(); assertNull(future.get(session.id))
        val retained = store.create("other", true)
        assertFalse(retained.deleteAfterTranscription)
        assertEquals(MeetingAudioLimits.RETAINED_MILLIS, retained.retainUntilMillis - retained.startedAtMillis)
    }
    @Test fun fullTranscriptSaveDeletesDefaultAudioButPartialDoesNot() = withStore { store, _ ->
        val session = store.create("meeting", false)
        val writer = store.openSegment(session.id, 0, 1_000); writer.write(ByteArray(100), 0, 100); val segment = store.commit(session.id, writer)!!
        var finished = store.finish(session.id, MeetingRecordingStatus.COMPLETE, "Stopped")
        store.deleteProcessedRecording(MeetingDraft("meeting", "Title", "partial", source = finished.transcriptSource()))
        assertNotNull(store.get(session.id))
        finished = store.saveTranscript(session.id, SegmentTranscript(segment.id, "Reviewed", "whisper", "https://speech.example", 2_000))
        val provenance = finished.transcriptSource()
        assertTrue(provenance.contains(segment.sha256)); assertTrue(provenance.contains("https://speech.example"))
        store.deleteProcessedRecording(MeetingDraft("meeting", "Title", "Reviewed", source = provenance))
        assertNull(store.get(session.id))
    }
    @Test fun storageBudgetRejectsBeforeOpeningAnotherSegment() = withStore { store, root ->
        val session = store.create("meeting", false)
        RandomAccessFile(File(root, "${session.id}/budget.bin"), "rw").use { it.setLength(MeetingAudioLimits.MAX_STORE_BYTES) }
        assertRejected { store.openSegment(session.id, 0, 1_000) }
    }
    @Test fun incompleteFrameOverflowAndDuplicateCommitAreRejected() = withStore { store, _ ->
        val session = store.create("meeting", false); val writer = store.openSegment(session.id, 0, 1_000)
        assertRejected { writer.write(ByteArray(3), 0, 3) }
        assertRejected { writer.write(ByteArray(MeetingAudioLimits.SEGMENT_PCM_BYTES + 2), 0, MeetingAudioLimits.SEGMENT_PCM_BYTES + 2) }
        writer.write(ByteArray(2), 0, 2); store.commit(session.id, writer)
        assertRejected { store.commit(session.id, writer) }
    }
}
