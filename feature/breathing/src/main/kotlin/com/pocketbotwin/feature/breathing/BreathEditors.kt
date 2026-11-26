package com.pocketbotwin.feature.breathing
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.model.*
import java.time.*
import java.util.UUID

internal fun localStamp(at:Long)=Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDateTime().withNano(0).toString()
internal fun parseStamp(s:String)=LocalDateTime.parse(s).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
@Composable internal fun TrialNoteEditor(sessionId:String,trial:BreathTrial,repo:com.pocketbotwin.core.contracts.BreathingRepository) {
    var text by rememberSaveable(sessionId,trial.id){mutableStateOf(trial.notes)}
    var status by remember {mutableStateOf("")}
    LaunchedEffect(text) {
        if(text!=trial.notes) {
            status="Saving…";kotlinx.coroutines.delay(700)
            try {repo.updateTrialNote(sessionId,trial.id,text);status="Saved"}
            catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:Exception){status="Note not saved: ${e.message}"}
        }
    }
    OutlinedTextField(text,{text=it.take(20000)},label={Text("Note for this trial · autosaved")},modifier=Modifier.fillMaxWidth())
    if(status.isNotBlank())Text(status,style=MaterialTheme.typography.bodySmall)
}
@Composable internal fun NoteEditor(original:BreathNote,sessions:List<BreathSummary>,onClose:()->Unit,onDraft:suspend (BreathNote)->Unit,onSave:(BreathNote)->Unit,onDelete:()->Unit) {
    var text by rememberSaveable(original.id) {mutableStateOf(original.text)};var tag by rememberSaveable(original.id) {mutableStateOf(original.tags.joinToString(", "))};var at by rememberSaveable(original.id) {mutableStateOf(localStamp(original.at))};var links by remember {mutableStateOf(original.sessionIds)};var error by remember {mutableStateOf("")};var delete by remember {mutableStateOf(false)}
    var saving by remember {mutableStateOf(false)}
    LaunchedEffect(text,tag,at,links) {
        if(text.isNotBlank()) {
            saving=true
            kotlinx.coroutines.delay(700)
            try {onDraft(original.copy(at=parseStamp(at),text=text,tags=tags(tag),sessionIds=links,updatedAt=System.currentTimeMillis()));error=""}
            catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:Exception){error="Draft not saved: check the date and time"}
            finally {saving=false}
        }
    }
    AlertDialog(onDismissRequest=onClose,title={Text("Personal breathing note")},text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Text(if(saving)"Saving draft…" else "Nonempty notes autosave to Journal")
        Text("Write your own context, symptoms or how your breathing feels. Linking a test is optional.")
        OutlinedTextField(text,{text=it.take(20000)},label={Text("Your note")});OutlinedTextField(at,{at=it},label={Text("Occurred at: YYYY-MM-DDTHH:MM")});OutlinedTextField(tag,{tag=it},label={Text("Tags, comma separated")})
        Text("Link tests")
        sessions.take(100).forEach {s->Row {Checkbox(s.id in links,{links=if(it)(links+s.id).distinct() else links-s.id});Text("${breathDate(s.at)} • ${s.title}",Modifier.padding(top=12.dp))}}
        if(error.isNotBlank())Text(error)
        TextButton(onClick={delete=true}){Text("Delete note")}
    }},confirmButton={Button(enabled=text.isNotBlank(),onClick={try {onSave(original.copy(at=parseStamp(at),text=text,tags=tags(tag),sessionIds=links,updatedAt=System.currentTimeMillis()))}catch(e:Exception){error="Check the date and time"}}){Text("Save note")}},dismissButton={TextButton(onClick=onClose){Text("Cancel")}})
    if(delete)AlertDialog(onDismissRequest={delete=false},title={Text("Delete this note?")},confirmButton={TextButton(onClick=onDelete){Text("Delete")}},dismissButton={TextButton(onClick={delete=false}){Text("Keep")}})
}
@Composable internal fun ManualBreathEditor(onClose:()->Unit,onSave:(BreathSession)->Unit) {
    var title by remember {mutableStateOf("Manual breathing reading")};var at by remember {mutableStateOf(localStamp(System.currentTimeMillis()))};var notes by remember {mutableStateOf("")};val values=remember {mutableStateMapOf<String,String>()};var error by remember {mutableStateOf("")}
    AlertDialog(onDismissRequest=onClose,title={Text("Manual reading")},text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Text("Enter only recorded values. No curve is generated.")
        OutlinedTextField(title,{title=it},label={Text("Title")});OutlinedTextField(at,{at=it},label={Text("Occurred at: YYYY-MM-DDTHH:MM")})
        breathUnits.forEach {(key,unit)->OutlinedTextField(values[key].orEmpty(),{values[key]=it},label={Text("${breathLabel(key)} ($unit)")})};OutlinedTextField(notes,{notes=it},label={Text("Context / notes")});if(error.isNotBlank())Text(error)
    }},confirmButton={Button(onClick={try {val metrics=values.filterValues {it.isNotBlank()}.mapValues {it.value.toDouble().also {v->require(v.isFinite()&&v>=0)}};require(metrics.isNotEmpty());val time=parseStamp(at);val id=UUID.randomUUID().toString();onSave(BreathSession(id,time,title=title,source="MANUAL",trials=listOf(BreathTrial(id,time,metrics,quality="User-entered; device quality unavailable")),notes=notes).also {it.validate()})}catch(e:Exception){error="Enter a title, valid local date/time and at least one nonnegative numeric reading"}}){Text("Save manual reading")}},dismissButton={TextButton(onClick=onClose){Text("Cancel")}})
}
@Composable internal fun ReminderEditor(rule:BreathReminder,onClose:()->Unit,onSave:(BreathReminder)->Unit,onDelete:()->Unit) {
    var time by remember {mutableStateOf("%02d:%02d".format(rule.hour,rule.minute))};var days by remember {mutableStateOf(rule.weekdays)};var snooze by remember {mutableStateOf(rule.snoozeMinutes.toString())};var skip by remember {mutableStateOf(rule.skipAfterTest)};var error by remember {mutableStateOf("")}
    AlertDialog(onDismissRequest=onClose,title={Text("Daily test reminder")},text={Column(Modifier.verticalScroll(rememberScrollState())) {
        OutlinedTextField(time,{time=it},label={Text("Local time HH:MM")});(1..7).forEach {day->Row {Checkbox(day in days,{days=if(it)days+day else days-day});Text(DayOfWeek.of(day).name,Modifier.padding(top=12.dp))}}
        OutlinedTextField(snooze,{snooze=it},label={Text("Snooze minutes (1–120)")});Row {Checkbox(skip,{skip=it});Text("Skip after a completed device test today",Modifier.weight(1f).padding(top=12.dp))};TextButton(onClick=onDelete){Text("Delete reminder")};if(error.isNotBlank())Text(error)
    }},confirmButton={Button(onClick={try {val t=LocalTime.parse(time);val r=rule.copy(hour=t.hour,minute=t.minute,weekdays=days,snoozeMinutes=snooze.toInt(),skipAfterTest=skip);r.next(System.currentTimeMillis(),ZoneId.systemDefault());onSave(r)}catch(e:Exception){error="Choose a valid time, weekdays and snooze duration"}}){Text("Save reminder")}},dismissButton={TextButton(onClick=onClose){Text("Cancel")}})
}
