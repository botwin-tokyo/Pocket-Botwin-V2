package com.pocketbotwin.app

import android.content.Context
import androidx.work.*
import java.util.concurrent.TimeUnit

class PhoneStepsWorker(context:Context,params:WorkerParameters):CoroutineWorker(context,params) {
    override suspend fun doWork():Result = if((applicationContext as PocketApplication).root.phoneSteps.refresh())Result.retry() else Result.success()
    companion object {
        private const val NAME="phone-steps-import"
        fun schedule(context:Context) {
            // Recording runs in Play services. This job only imports its local history; no network constraint.
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(NAME,ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<PhoneStepsWorker>(15,TimeUnit.MINUTES)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS).build())
        }
        fun cancel(context:Context) {WorkManager.getInstance(context).cancelUniqueWork(NAME)}
    }
}
