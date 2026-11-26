package com.pocketbotwin.core.contracts
import com.pocketbotwin.core.model.*
/** Factories consume an acknowledged owning-store write, never a model-invented record identifier. */
object SavedRecordCards {
    fun note(saved:WriteResult.Saved<Note>):CardEnvelope = saved.value.let {require(it.revision>0);CardEnvelope(type="note",title=it.title,fallbackText=it.body.take(2000),recordRef=RecordRef(RecordKind.NOTE,it.id))}
    fun event(saved:WriteResult.Saved<CalendarEvent>):CardEnvelope = saved.value.let {
        require(it.revision>0)
        val text=when(val s=it.schedule){is EventSchedule.AllDay->"${s.startDate} through ${s.endDateExclusive} (exclusive)";is EventSchedule.Timed->java.time.Instant.ofEpochMilli(s.startEpochMillis).atZone(java.time.ZoneId.of(s.timeZoneId)).toString()}
        CardEnvelope(type="schedule",title=it.title,fallbackText=text,recordRef=RecordRef(RecordKind.CALENDAR_EVENT,it.id),fields=mapOf("schedule" to text))
    }
    fun list(saved:WriteResult.Saved<TaskList>):CardEnvelope = saved.value.let {require(it.revision>0);CardEnvelope(type="list",title=it.title,fallbackText=it.title,recordRef=RecordRef(RecordKind.TASK_LIST,it.id))}
    fun contact(saved:WriteResult.Saved<Contact>):CardEnvelope = saved.value.let {require(it.revision>0);CardEnvelope(type="contact",title=it.displayName,fallbackText=it.displayName,recordRef=RecordRef(RecordKind.CONTACT,it.id))}
}
