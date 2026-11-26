package com.pocketbotwin.app
import android.app.*
import android.content.Intent
import android.os.IBinder
class BreathCaptureService:Service() {
    override fun onBind(intent:Intent?):IBinder?=null
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        val root=(application as PocketApplication).root
        if(intent?.action=="stop"){root.breathing.action {root.breathing.stop()};stopSelf();return START_NOT_STICKY}
        val manager=getSystemService(NotificationManager::class.java);manager.createNotificationChannel(NotificationChannel("breathing_capture","Breathing test capture",NotificationManager.IMPORTANCE_LOW))
        val open=PendingIntent.getActivity(this,740,Intent(this,MainActivity::class.java).putExtra("open_breathing",true),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop=PendingIntent.getService(this,741,Intent(this,BreathCaptureService::class.java).setAction("stop"),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        startForeground(740,Notification.Builder(this,"breathing_capture").setSmallIcon(android.R.drawable.ic_menu_info_details).setContentTitle("Breathing test in progress").setContentText("Open the test or stop recording").setContentIntent(open).setOngoing(true).addAction(Notification.Action.Builder(null,"Stop",stop).build()).build())
        return START_NOT_STICKY
    }
}
