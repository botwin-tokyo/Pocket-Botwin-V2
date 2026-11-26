package com.pocketbotwin.app

import android.content.*
import androidx.work.*
import kotlinx.coroutines.*
import java.time.*
import java.util.concurrent.TimeUnit

object HealthServerMidnight {
    val zone:ZoneId=ZoneId.of("UTC")
    fun dueDays(firstBoundary: Long, now: Long): Sequence<LocalDate> = sequence {
        var boundary = firstBoundary
        while (boundary <= now) {
            yield(Instant.ofEpochMilli(boundary).atZone(zone).toLocalDate().minusDays(1))
            boundary = next(boundary)
        }
    }
    fun next(now:Long):Long=Instant.ofEpochMilli(now).atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
}
object HealthServerSchedule {
    const val TIMER="health-server-midnight"
    const val RECOVERY="health-server-recovery"
    const val AUTOMATIC_DRAIN="health-server-automatic-drain"
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    fun restore(context:Context) {scope.launch {runCatching {reconcile(context)}}}
    @Synchronized fun reconcile(context:Context,now:Long=System.currentTimeMillis()) {
        HealthServerOutbox(context).use {q ->
            val manager=WorkManager.getInstance(context)
            if(q.setting("automatic")!="true") {
                val names=listOf(TIMER,RECOVERY,AUTOMATIC_DRAIN)
                names.forEach {manager.cancelUniqueWork(it).result.get(10,TimeUnit.SECONDS)}
                manager.cancelAllWorkByTag(AUTOMATIC_DRAIN).result.get(10,TimeUnit.SECONDS)
                return
            }
            val old=q.setting("nextMidnight")?.toLongOrNull()
            if (old != null) {
                for (day in HealthServerMidnight.dueDays(old, now)) {
                    enqueueAutomatic(context, day.toString())
                    val boundary = day.plusDays(1).atStartOfDay(HealthServerMidnight.zone).toInstant().toEpochMilli()
                    q.setting("lastScheduledBoundary", boundary.toString())
                    q.setting("nextMidnight", HealthServerMidnight.next(boundary).toString())
                }
            }
            val due=HealthServerMidnight.next(now)
            q.setting("nextMidnight",due.toString())
            val tick=OneTimeWorkRequestBuilder<HealthServerMidnightWorker>().setInitialDelay(due-now,TimeUnit.MILLISECONDS).build()
            manager.enqueueUniqueWork(TIMER,ExistingWorkPolicy.REPLACE,tick).result.get(10,TimeUnit.SECONDS)
            val recovery=PeriodicWorkRequestBuilder<HealthServerRecoveryWorker>(1,TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS).build()
            manager.enqueueUniquePeriodicWork(RECOVERY,ExistingPeriodicWorkPolicy.KEEP,recovery).result.get(10,TimeUnit.SECONDS)
        }
    }
    fun dayWork(day: String) = "$AUTOMATIC_DRAIN-$day"
    fun enqueueAutomatic(context:Context, day:String=com.pocketbotwin.adapter.healthserver.HealthExportDay.previous()) {
        val manager=WorkManager.getInstance(context)
        manager.enqueueUniqueWork(dayWork(day),ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<HealthServerSyncWorker>().setInputData(workDataOf("automatic" to true,"day" to day))
                .addTag(AUTOMATIC_DRAIN).addTag("health-day-$day")
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS).build()).result.get(10,TimeUnit.SECONDS)
    }

    fun enable(context:Context,enabled:Boolean) {
        HealthServerOutbox(context).use {q -> val wasEnabled = q.setting("automatic") == "true"
            q.setting("automatic",enabled.toString())
            if(enabled && (!wasEnabled || q.setting("nextMidnight")==null))q.setting("nextMidnight",HealthServerMidnight.next(System.currentTimeMillis()).toString())
        }
        reconcile(context)
    }
}
class HealthServerMidnightWorker(context:Context,params:WorkerParameters):CoroutineWorker(context,params) {
    override suspend fun doWork():Result {
        HealthServerSchedule.reconcile(applicationContext)
        return Result.success()
    }
}
class HealthServerRecoveryWorker(context:Context,params:WorkerParameters):CoroutineWorker(context,params) {
    override suspend fun doWork():Result {
        HealthServerOutbox(applicationContext).use {q ->
            if(q.setting("automatic")!="true")return Result.success()
            if(q.summary().pending>0)HealthServerSchedule.enqueueAutomatic(applicationContext)
        }
        HealthServerSchedule.reconcile(applicationContext)
        (applicationContext as PocketApplication).root.healthServerSync.pollCommands()
        return Result.success()
    }
}
class HealthServerScheduleReceiver:BroadcastReceiver() {
    override fun onReceive(context:Context,intent:Intent) {
        if(intent.action !in setOf(Intent.ACTION_BOOT_COMPLETED,Intent.ACTION_TIME_CHANGED,Intent.ACTION_TIMEZONE_CHANGED,Intent.ACTION_MY_PACKAGE_REPLACED))return
        val pending=goAsync()
        CoroutineScope(SupervisorJob()+Dispatchers.IO).launch {try {HealthServerSchedule.reconcile(context)}finally {pending.finish()}}
    }
}
