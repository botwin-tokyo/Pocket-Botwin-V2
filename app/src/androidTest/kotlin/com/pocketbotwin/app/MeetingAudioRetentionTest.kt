package com.pocketbotwin.app

import androidx.test.core.app.ApplicationProvider
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkInfo
import com.pocketbotwin.feature.meetings.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class MeetingAudioRetentionTest {
    @Test fun workerDeletesExpiredInterruptedRecordingAndSchedulesFutureExpiry() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<PocketApplication>()
        val directory = File(app.noBackupFilesDir, "meeting-audio")
        val store = DurableMeetingAudioStore(directory) { System.currentTimeMillis() - 2 * MeetingAudioLimits.PENDING_RETENTION_MILLIS }
        val expired = store.create("retention-fixture", false)
        val writer = store.openSegment(expired.id, 0, expired.startedAtMillis)
        writer.write(ByteArray(320), 0, 320)
        writer.close()
        val manager = WorkManager.getInstance(app)
        suspend fun reconcile() {
            val work = OneTimeWorkRequestBuilder<MeetingAudioRetentionWorker>().build()
            manager.enqueue(work).result.get()
            withTimeout(30_000) {
                while (manager.getWorkInfoById(work.id).get()?.state?.isFinished != true) delay(100)
            }
            assertEquals(WorkInfo.State.SUCCEEDED, manager.getWorkInfoById(work.id).get()!!.state)
        }
        reconcile()
        assertFalse(File(directory, expired.id).exists())
        val freshStore = DurableMeetingAudioStore(app)
        val retained = freshStore.create("retention-fixture", true)
        freshStore.finish(retained.id, MeetingRecordingStatus.COMPLETE, "test complete")
        try {
            reconcile()
            assertNotNull(freshStore.get(retained.id))
            assertTrue(manager.getWorkInfosForUniqueWork("meeting-audio-expiry-${retained.id}").get().any { !it.state.isFinished })
        } finally { freshStore.delete(retained.id) }
    }
}
