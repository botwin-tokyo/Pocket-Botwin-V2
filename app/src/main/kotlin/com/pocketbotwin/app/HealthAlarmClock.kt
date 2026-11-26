package com.pocketbotwin.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/** Wakes only an already registered owner. A cold receiver never starts BLE/service. */
class HealthAlarmClock(private val context:Context):HealthWakeScheduler {
    private val alarms=context.getSystemService(AlarmManager::class.java)
    private val handler=Handler(Looper.getMainLooper())
    private var ownedToken:String?=null
    override fun schedule(token:String,dueElapsed:Long,awakeFallback:Boolean,callback:()->Unit) {
        cancel()
        ownedToken=token
        synchronized(lock){owner=token to callback}
        val intent=Intent(context,HealthAlarmReceiver::class.java).setAction(ACTION).putExtra("token",token)
        val pending=PendingIntent.getBroadcast(context,ID,intent,PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,dueElapsed,pending)
        if(awakeFallback)handler.postDelayed({dispatch(token)},(dueElapsed-SystemClock.elapsedRealtime()).coerceAtLeast(0))
    }
    override fun cancel() {
        handler.removeCallbacksAndMessages(null)
        synchronized(lock){if(owner?.first==ownedToken)owner=null}
        ownedToken=null
        val pending=PendingIntent.getBroadcast(context,ID,Intent(context,HealthAlarmReceiver::class.java).setAction(ACTION),PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
        if(pending!=null){alarms.cancel(pending);pending.cancel()}
    }
    companion object {
        const val ACTION="com.pocketbotwin.app.HEALTH_DUE"
        private const val ID=7147
        private val lock=Any()
        private var owner:Pair<String,()->Unit>?=null
        fun dispatch(token:String) {
            val callback=synchronized(lock){owner?.takeIf{it.first==token}?.second.also {if(it!=null)owner=null}}
            callback?.invoke()
        }
    }
}

class HealthAlarmReceiver:BroadcastReceiver() {
    override fun onReceive(context:Context,intent:Intent) {
        if(intent.action==HealthAlarmClock.ACTION)intent.getStringExtra("token")?.let(HealthAlarmClock::dispatch)
    }
}
