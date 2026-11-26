package com.pocketbotwin.app

import android.Manifest
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.*
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException

object TransferWork {
    private const val PERIODIC="transfer-inbox-periodic"
    private const val ONCE="transfer-inbox-once"
    private const val DOWNLOAD="transfer-downloads"
    fun schedule(context:Context) {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC,ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<TransferSyncWorker>(15,TimeUnit.MINUTES).setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS).build())
        once(context)
    }
    fun once(context:Context) {WorkManager.getInstance(context).enqueueUniqueWork(ONCE,ExistingWorkPolicy.KEEP,
        OneTimeWorkRequestBuilder<TransferSyncWorker>().setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS).build())}
    fun download(context:Context,binding:String,wifi:Boolean) {WorkManager.getInstance(context).enqueueUniqueWork(DOWNLOAD,ExistingWorkPolicy.APPEND_OR_REPLACE,
        OneTimeWorkRequestBuilder<TransferDownloadWorker>().setInputData(workDataOf("binding" to binding)).setConstraints(Constraints.Builder().setRequiredNetworkType(if(wifi)NetworkType.UNMETERED else NetworkType.CONNECTED).build()).build())}
    fun cancel(context:Context) {val m=WorkManager.getInstance(context);listOf(PERIODIC,ONCE,DOWNLOAD).forEach(m::cancelUniqueWork)}
    fun notifyArrival(context:Context,scope:String,delivery:String,count:Int) {
        if(Build.VERSION.SDK_INT>=33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)return
        val manager=context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("transfer-arrivals","Transfer inbox",NotificationManager.IMPORTANCE_DEFAULT).apply {lockscreenVisibility=Notification.VISIBILITY_PRIVATE})
        val intent=Intent(context,MainActivity::class.java).putExtra("open_transfer",true).putExtra("transfer_scope",scope).putExtra("transfer_delivery",delivery).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pending=PendingIntent.getActivity(context,8431,intent,PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        try {manager.notify("transfer-$scope",8431,Notification.Builder(context,"transfer-arrivals").setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Pocket Botwin Transfer").setContentText(if(count==1)"New transfer available" else "$count new transfers available").setContentIntent(pending).setAutoCancel(true).setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_PRIVATE).build())}catch(_:SecurityException){}
    }
    fun foreground(context:Context):ForegroundInfo {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("transfer-downloads","Transfer downloads",NotificationManager.IMPORTANCE_LOW))
        val n=Notification.Builder(context,"transfer-downloads").setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle("Downloading Transfer files").setContentText("Open Transfer to pause or view progress").setOngoing(true).build()
        return ForegroundInfo(8432,n,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }
}
class TransferSyncWorker(context:Context,params:WorkerParameters):CoroutineWorker(context,params) {
    override suspend fun doWork():Result = try {
        if((applicationContext as PocketApplication).root.transfer.sync() && runAttemptCount<5)Result.retry() else Result.success()
    }catch(c:CancellationException){throw c}catch(_:Exception){if(runAttemptCount<5)Result.retry() else Result.failure()}
}
class TransferDownloadWorker(context:Context,params:WorkerParameters):CoroutineWorker(context,params) {
    override suspend fun getForegroundInfo()=TransferWork.foreground(applicationContext)
    override suspend fun doWork():Result = try {
        val binding=inputData.getString("binding") ?: return Result.failure()
        setForeground(getForegroundInfo())
        val controller=(applicationContext as PocketApplication).root.transfer
        var count=0
        while(count++<100 && controller.downloadOne(binding)) { }
        Result.success()
    }catch(c:CancellationException){throw c}catch(_:Exception){if(runAttemptCount<3)Result.retry() else Result.failure()}
}
