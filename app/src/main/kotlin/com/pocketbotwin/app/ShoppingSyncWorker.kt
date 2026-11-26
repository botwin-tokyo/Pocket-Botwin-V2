package com.pocketbotwin.app

import android.content.Context
import androidx.work.*
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException

class ShoppingSyncWorker(context:Context,params:WorkerParameters):CoroutineWorker(context,params) {
    override suspend fun doWork():Result = try {
        if((applicationContext as PocketApplication).root.shopping.syncNow())Result.retry() else Result.success()
    } catch(c:CancellationException){throw c}catch(_:Exception){Result.retry()}
    companion object {
        private const val ONCE="shopping-pending-sync"
        private const val PERIODIC="shopping-refresh"
        fun schedule(context:Context) {
            val constraints=Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            val manager=WorkManager.getInstance(context)
            manager.enqueueUniqueWork(ONCE,ExistingWorkPolicy.KEEP,OneTimeWorkRequestBuilder<ShoppingSyncWorker>().setConstraints(constraints).setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS).build())
            manager.enqueueUniquePeriodicWork(PERIODIC,ExistingPeriodicWorkPolicy.KEEP,PeriodicWorkRequestBuilder<ShoppingSyncWorker>(15,TimeUnit.MINUTES).setConstraints(constraints).setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS).build())
        }
        fun cancel(context:Context) {WorkManager.getInstance(context).apply {cancelUniqueWork(ONCE);cancelUniqueWork(PERIODIC)}}
    }
}
