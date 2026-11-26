package com.pocketbotwin.app
import android.app.*
import android.content.*
import android.net.Uri
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.contracts.BreathingRepository
import com.pocketbotwin.core.platform.*
import com.pocketbotwin.feature.breathing.BreathingStore
import kotlinx.coroutines.*
import java.time.*

/** Recurring rules live in the respiratory store; reuses the app's local reminder channel/permission policy. */
class BreathReminders(private val context:Context,private val store:BreathingRepository) {
    private val alarms=context.getSystemService(AlarmManager::class.java)
    private val manager=context.getSystemService(NotificationManager::class.java)
    private val prefs=context.getSharedPreferences("breathing_reminders",Context.MODE_PRIVATE)
    fun deliveryStatus():String {
        val center=OwnNotificationCenter(context);center.createChannels()
        if(!center.allowed(OwnNoticeKind.REMINDER))return "Notifications are disabled for reminders. Enable app notifications and the reminder channel in Android Settings."
        if(context.getSystemService(ActivityManager::class.java).isBackgroundRestricted)return "Android restricts this app in the background; reminders may not arrive until you open it."
        return "Reminder notifications enabled. Times follow your phone's timezone; Android uses an approximate delivery window."
    }
    private fun pending(id:String,action:String="deliver")=PendingIntent.getBroadcast(context,0,Intent(context,BreathReminderReceiver::class.java).setAction(action).setData(Uri.parse("pocketbotwin://breathing-reminder/$action/$id")).putExtra("rule",id),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    suspend fun refresh() {
        store.load();val center=OwnNotificationCenter(context);center.createChannels()
        val previous=prefs.getStringSet("scheduled",emptySet()).orEmpty();previous.forEach {alarms.cancel(pending(it))}
        val enabled=store.reminders.value.filter {it.enabled};prefs.edit().putStringSet("scheduled",enabled.map {it.id}.toSet()).apply()
        previous.filter {id->enabled.none {it.id==id}}.forEach {alarms.cancel(pending(it,"snoozed"));manager.cancel(("breathing:$it").hashCode())}
        if(!center.allowed(OwnNoticeKind.REMINDER))return
        enabled.forEach {schedule(it.id,it.next(System.currentTimeMillis(),ZoneId.systemDefault()))}
    }
    private fun schedule(id:String,at:Long){alarms.setWindow(AlarmManager.RTC_WAKEUP,at,10*60_000,pending(id))}
    suspend fun receive(id:String,action:String) {
        store.load();val rule=store.reminders.value.firstOrNull {it.id==id&&it.enabled}?:return
        val now=System.currentTimeMillis();val zone=ZoneId.systemDefault();val today=LocalDate.now(zone).toString();val noticeId=("breathing:$id").hashCode()
        if(action=="skip"){store.reminder(rule.copy(skippedDate=today));manager.cancel(noticeId);alarms.cancel(pending(id,"snoozed"));refresh();return}
        if(action=="snooze"){alarms.setWindow(AlarmManager.RTC_WAKEUP,now+rule.snoozeMinutes*60000L,10*60000,pending(id,"snoozed"));manager.cancel(noticeId);return}
        if(action !in setOf("deliver","snoozed"))return
        val tested=rule.skipAfterTest&&store.sessions.value.any {it.source=="MIR_BLE"&&it.status=="SAVED"&&Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate().toString()==today}
        if(rule.skippedDate==today||tested||action=="deliver"&&prefs.getString("delivered:$id",null)==today){refresh();return}
        val center=OwnNotificationCenter(context);center.createChannels();if(!center.allowed(OwnNoticeKind.REMINDER)){refresh();return}
        val open=PendingIntent.getActivity(context,0,Intent(context,MainActivity::class.java).setData(Uri.parse("pocketbotwin://breathing/$id")).putExtra("open_breathing",true),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification=Notification.Builder(context,"pocket_reminder_v1").setSmallIcon(android.R.drawable.ic_menu_recent_history).setContentTitle("Time for your breathing test").setContentText("Open Breathing when you are ready").setContentIntent(open).setAutoCancel(true).setVisibility(Notification.VISIBILITY_PRIVATE)
            .addAction(Notification.Action.Builder(null,"Snooze",pending(id,"snooze")).build()).addAction(Notification.Action.Builder(null,"Skip today",pending(id,"skip")).build()).build()
        manager.notify(noticeId,notification);prefs.edit().putString("delivered:$id",today).apply();refresh()
    }
}
class BreathReminderReceiver:BroadcastReceiver() {
    override fun onReceive(context:Context,intent:Intent) {
        val pending=goAsync();CoroutineScope(SupervisorJob()+Dispatchers.IO).launch {try {val scheduler=BreathReminders(context.applicationContext,BreathingStore(context.applicationContext));val id=intent.getStringExtra("rule");if(id!=null&&id.length<=200)scheduler.receive(id,intent.action.orEmpty()) else if(intent.action in setOf(Intent.ACTION_BOOT_COMPLETED,Intent.ACTION_TIME_CHANGED,Intent.ACTION_TIMEZONE_CHANGED,Intent.ACTION_MY_PACKAGE_REPLACED))scheduler.refresh()}catch(e:Exception){context.getSharedPreferences("breathing_reminders",Context.MODE_PRIVATE).edit().putString("last_error","Reminder scheduling failed; reopen Breathing to retry").apply()}finally {pending.finish()}}
    }
}
