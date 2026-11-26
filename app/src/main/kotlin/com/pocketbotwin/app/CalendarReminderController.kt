package com.pocketbotwin.app
import android.content.Context
import com.pocketbotwin.core.contracts.CalendarRepository
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.platform.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/** Notifications are an independently failing side effect; a reminder failure never rolls back a local event. */
class CalendarReminderController(context:Context,private val calendar:CalendarRepository) {
    private val scheduler=OwnReminderScheduler(context.applicationContext)
    private val store=FileOwnReminderStore(File(context.applicationContext.noBackupFilesDir,"own-notifications/reminders.json"))
    private val mutable=MutableStateFlow<Map<RecordId,String>>(emptyMap())
    val status:StateFlow<Map<RecordId,String>> = mutable.asStateFlow()
    suspend fun schedule(event:CalendarEvent,allDayZone:String)=withContext(Dispatchers.IO) {
        val minutes=event.reminderMinutesBefore ?: return@withContext
        val start=when(val s=event.schedule){is EventSchedule.Timed->s.startEpochMillis;is EventSchedule.AllDay->LocalDate.parse(s.startDate).atTime(9,0).atZone(ZoneId.of(allDayZone)).toInstant().toEpochMilli()}
        val current=try {calendar.get(event.id)}catch(c:kotlinx.coroutines.CancellationException){throw c}catch(_:Exception){mutable.update {it+(event.id to "Calendar storage is unavailable; the event and reminder state were preserved")};return@withContext}
        if(current!=event){mutable.update {it+(event.id to "Event changed. Review it before scheduling")};return@withContext}
        val result=runCatching {scheduler.schedule(OwnReminderPlanner.forTimedEvent(event.id.value,event.title.take(200),start,minutes))}.getOrElse {OwnNoticeResult.Unavailable("Reminder could not be saved; the event is still local")}
        mutable.update {it+(event.id to describe(result))}
    }
    suspend fun cancel(id:RecordId)=withContext(Dispatchers.IO) {
        scheduler.cancel("calendar:${id.value}");mutable.update {it+(id to "Reminder cancelled locally")}
    }
    /** User returns to Calendar; reconcile existing opted-in reminders only, no new opt-in is inferred. */
    suspend fun refresh(zone:String)=withContext(Dispatchers.IO) {
        val events=calendar.observeEvents().first().associateBy {it.id.value}
        store.all().filter {it.notice.kind==OwnNoticeKind.REMINDER && !it.cancelled && it.deliveredAtEpochMillis==null}.forEach {reminder->
            val id=reminder.notice.recordId ?: return@forEach;val event=events[id]
            if(event==null || event.archived || event.reminderMinutesBefore==null)cancel(RecordId(id)) else schedule(event,zone)
        }
    }
    fun wrap():CalendarRepository=object:CalendarRepository by calendar {
        override suspend fun save(event:CalendarEvent,expectedRevision:Long):WriteResult<CalendarEvent> {
            val scheduled=withContext(Dispatchers.IO){runCatching {store.get("calendar:${event.id.value}")?.let {!it.cancelled && it.deliveredAtEpochMillis==null}==true}.getOrDefault(false)}
            val result=calendar.save(event,expectedRevision)
            if(result is WriteResult.Saved && scheduled){
                // A changed event invalidates its prior exact-time review; reschedule explicitly.
                cancel(event.id);mutable.update {it+(event.id to "Event saved; schedule its updated reminder when ready")}
            }
            return result
        }
        override suspend fun delete(id:RecordId,expectedRevision:Long):WriteResult<Unit> {
            val result=calendar.delete(id,expectedRevision);if(result is WriteResult.Saved)cancel(id);return result
        }
    }
    private fun describe(result:OwnNoticeResult)=when(result){OwnNoticeResult.ScheduledInexactly->"Scheduled locally · Android may delay delivery (10-minute window)";OwnNoticeResult.PermissionRequired->"Notification permission/channel is off. Enable it and schedule again";OwnNoticeResult.AlreadyFinished->"Reminder already finished or cancelled";OwnNoticeResult.Posted->"Reminder posted";is OwnNoticeResult.Unavailable->result.reason}
}
