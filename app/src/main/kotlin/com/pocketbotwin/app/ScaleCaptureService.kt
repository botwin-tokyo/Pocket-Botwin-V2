package com.pocketbotwin.app
import android.app.*
import android.content.Intent
import android.os.IBinder
class ScaleCaptureService:Service() {
    override fun onBind(intent:Intent?):IBinder?=null
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        val root=(application as PocketApplication).root
        if(intent?.action=="stop"){root.scale.stop();stopSelf();return START_NOT_STICKY}
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("scale_capture","Scale weigh-in",NotificationManager.IMPORTANCE_LOW))
        val open=PendingIntent.getActivity(this,61038,Intent(this,MainActivity::class.java).putExtra("open_health",true),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop=PendingIntent.getService(this,61039,Intent(this,ScaleCaptureService::class.java).setAction("stop"),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        startForeground(61038,Notification.Builder(this,"scale_capture").setSmallIcon(android.R.drawable.ic_menu_info_details).setContentTitle("Scale weigh-in in progress").setContentText("Keep still until your result is saved").setContentIntent(open).setVisibility(Notification.VISIBILITY_PRIVATE).setOngoing(true).addAction(Notification.Action.Builder(null,"Stop",stop).build()).build())
        return START_NOT_STICKY
    }
    override fun onDestroy(){super.onDestroy()}
}
