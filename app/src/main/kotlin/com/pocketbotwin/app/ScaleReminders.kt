package com.pocketbotwin.app
import android.app.*
import android.content.*
import android.net.Uri
import com.pocketbotwin.core.contracts.BodyCompositionRepository
import com.pocketbotwin.core.platform.*
import com.pocketbotwin.feature.health.*
import kotlinx.coroutines.*
import java.time.*

/** A reminder opens Health; it never starts a Bluetooth measurement in the background. */
class ScaleReminders(private val context:Context,private val store:BodyCompositionRepository) {
    private val alarms=context.getSystemService(AlarmManager::class.java)
    private fun pending()=PendingIntent.getBroadcast(context,0,Intent(context,ScaleReminderReceiver::class.java).setAction("deliver").setData(Uri.parse("pocketbotwin://scale/reminder")),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    suspend fun refresh() {
        alarms.cancel(pending());val time=store.snapshot().preferences.reminderTime?.let(LocalTime::parse)?:return
        val center=OwnNotificationCenter(context);center.createChannels();if(!center.allowed(OwnNoticeKind.REMINDER))return
        val now=ZonedDateTime.now();var next=now.toLocalDate().atTime(time).atZone(now.zone);if(!next.isAfter(now))next=now.toLocalDate().plusDays(1).atTime(time).atZone(now.zone)
        alarms.setWindow(AlarmManager.RTC_WAKEUP,next.toInstant().toEpochMilli(),10*60000,pending())
    }
    suspend fun deliver() {
        val state=store.snapshot();if(state.preferences.reminderTime==null)return
        val today=LocalDate.now();val already=state.selectedMeasurements.any {it.observation.source==com.pocketbotwin.core.model.BodySource.DIRECT_SCALE&&Instant.ofEpochMilli(it.observation.at).atZone(ZoneId.systemDefault()).toLocalDate()==today}
        val center=OwnNotificationCenter(context);center.createChannels()
        if(!already&&center.allowed(OwnNoticeKind.REMINDER)) {
            val open=PendingIntent.getActivity(context,0,Intent(context,MainActivity::class.java).setData(Uri.parse("pocketbotwin://scale/health")).putExtra("open_health",true),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val notification=Notification.Builder(context,"pocket_reminder_v1").setSmallIcon(android.R.drawable.ic_menu_recent_history).setContentTitle("Time for your weigh-in").setContentText("Open Health when you're ready").setContentIntent(open).setAutoCancel(true).setVisibility(Notification.VISIBILITY_PRIVATE).build()
            context.getSystemService(NotificationManager::class.java).notify(61037,notification)
        };refresh()
    }
}
class ScaleReminderReceiver:BroadcastReceiver() {
    override fun onReceive(context:Context,intent:Intent) {
        val pending=goAsync();CoroutineScope(SupervisorJob()+Dispatchers.IO).launch {
            val store=BodyCompositionStore.open(context)
            try {val r=ScaleReminders(context,store);if(intent.action=="deliver")r.deliver() else r.refresh()}
            catch(e:Exception){context.getSharedPreferences("scale_reminders",Context.MODE_PRIVATE).edit().putString("last_error","Reopen Health to check reminders").apply()}
            finally {store.close();pending.finish()}
        }
    }
}
