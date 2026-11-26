package com.pocketbotwin.app
import android.app.*
import android.content.Intent
import android.os.IBinder
class BloodPressureSyncService:Service() {
    override fun onBind(intent:Intent?):IBinder?=null
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        val root=(application as PocketApplication).root
        if(intent?.action=="stop"){root.bloodPressure.stop();stopSelf();return START_NOT_STICKY}
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("blood_pressure_sync","Blood-pressure sync",NotificationManager.IMPORTANCE_LOW))
        val open=PendingIntent.getActivity(this,61048,Intent(this,MainActivity::class.java).putExtra("open_health",true),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop=PendingIntent.getService(this,61049,Intent(this,BloodPressureSyncService::class.java).setAction("stop"),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        startForeground(61048,Notification.Builder(this,"blood_pressure_sync").setSmallIcon(android.R.drawable.ic_menu_info_details).setContentTitle("Blood-pressure sync in progress").setContentText("Reading saved measurements and checking the monitor clock").setContentIntent(open).setVisibility(Notification.VISIBILITY_PRIVATE).setOngoing(true).addAction(Notification.Action.Builder(null,"Stop",stop).build()).build())
        return START_NOT_STICKY
    }
    override fun onDestroy(){val controller=(application as PocketApplication).root.bloodPressure;if(controller.state.value.busy)controller.stop();super.onDestroy()}
}
