package com.pocketbotwin.app
import android.content.Context
import androidx.work.*
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

class HealthServerSyncWorker(context:Context,params:WorkerParameters):CoroutineWorker(context,params) {
    override suspend fun doWork():Result=try {
        val day=inputData.getString("day")?:return Result.success()
        if(day=="all-history")HealthServerOutbox(applicationContext).use {
            if(it.setting("historyAuthorized")!="true")return Result.success()
        }
        if(inputData.getBoolean("automatic",false))HealthServerOutbox(applicationContext).use {
            if(it.setting("automatic")!="true")return Result.success()
        }
        val pending=kotlinx.coroutines.withTimeoutOrNull(8*60_000L) {(applicationContext as PocketApplication).root.healthServerSync.drain(day)}?:true
        if(pending) {
            Result.retry()
        } else Result.success()
    }catch(c:CancellationException){throw c}catch(_:Exception){Result.failure()}
}
object HealthServerSyncWork {
    const val IMMEDIATE="health-server-immediate"
    fun continueBackfill(context:Context,automatic:Boolean,day:String=com.pocketbotwin.adapter.healthserver.HealthExportDay.previous()) {
        val next=OneTimeWorkRequestBuilder<HealthServerSyncWorker>()
            .setInputData(workDataOf("automatic" to automatic,"day" to day))
            .addTag("health-day-$day")
            .setInitialDelay(30,TimeUnit.SECONDS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        val name=if(automatic)HealthServerSchedule.AUTOMATIC_DRAIN else IMMEDIATE
        WorkManager.getInstance(context).enqueueUniqueWork(name,ExistingWorkPolicy.APPEND_OR_REPLACE,next).result.get(10,TimeUnit.SECONDS)
    }
    fun enqueue(context:Context,allHistory:Boolean=false) {
        val work=OneTimeWorkRequestBuilder<HealthServerSyncWorker>()
            .setInputData(workDataOf("day" to if(allHistory)"all-history" else com.pocketbotwin.adapter.healthserver.HealthExportDay.previous()))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS).build()
        val manager=WorkManager.getInstance(context)
        val running=manager.getWorkInfosForUniqueWork(IMMEDIATE).get(10,TimeUnit.SECONDS).any {it.state==WorkInfo.State.RUNNING}
        // A manual retry can wake queued work; persisted server Retry-After still controls network dispatch.
        manager.enqueueUniqueWork(IMMEDIATE,if(running)ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE,work).result.get(10,TimeUnit.SECONDS)
    }
}
