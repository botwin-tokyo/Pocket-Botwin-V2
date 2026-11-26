package com.pocketbotwin.feature.meetings

import android.content.Context
import androidx.work.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

class MeetingAudioRetentionWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val store = DurableMeetingAudioStore(applicationContext)
            val recording = MeetingRecordingService.state.value
            val activeId = recording.sessionId.takeIf { recording.active }
            val id = inputData.getString("session")
            if (id == null) {
                for (session in store.sessions()) {
                    if (!store.deleteIfExpired(session.id, activeId)) schedule(applicationContext, session)
                }
                Result.success()
            } else if (store.deleteIfExpired(id, activeId)) Result.success() else Result.retry()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        fun restore(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork("meeting-audio-retention-restore", ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<MeetingAudioRetentionWorker>().build())
        }

        internal fun schedule(context: Context, session: RecordedMeetingSession) {
            val work = OneTimeWorkRequestBuilder<MeetingAudioRetentionWorker>()
                .setInputData(workDataOf("session" to session.id))
                .setInitialDelay((session.retainUntilMillis - System.currentTimeMillis()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("meeting-audio-expiry-${session.id}", ExistingWorkPolicy.KEEP, work)
                .result.get(10, TimeUnit.SECONDS)
        }
    }
}
