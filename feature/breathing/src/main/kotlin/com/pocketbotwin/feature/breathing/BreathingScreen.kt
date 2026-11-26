package com.pocketbotwin.feature.breathing

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.contracts.BreathingRepository
import com.pocketbotwin.core.designsystem.*
import kotlinx.coroutines.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.UUID

internal fun breathDate(at:Long,zone:ZoneId=ZoneId.systemDefault())=Instant.ofEpochMilli(at).atZone(zone).format(DateTimeFormatter.ofPattern("MMM d, yyyy  HH:mm"))
internal fun tags(text:String)=text.split(',').map {it.trim()}.filter {it.isNotBlank()}.distinct().take(30)

@Composable fun BreathingScreen(repo:BreathingRepository,notice:String="",openSession:String?=null,onOpened:()->Unit={},onImport:()->Unit,onExport:(List<String>,Boolean,String)->Unit,onRemindersChanged:()->Unit,reminderStatus:String="",live:@Composable ()->Unit) {
    val sessions by repo.sessions.collectAsState();val notes by repo.notes.collectAsState();val rules by repo.reminders.collectAsState()
    val scope=rememberCoroutineScope();var error by remember {mutableStateOf("")}
    fun action(block:suspend ()->Unit){scope.launch {try {block()}catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?:"Operation failed; saved data retained"}}}
    LaunchedEffect(repo){try {repo.load()}catch(e:Exception){error=e.message?:"Storage could not be opened"}}
    var page by rememberSaveable {mutableStateOf("Overview")};var selected by remember {mutableStateOf<BreathSession?>(null)}
    LaunchedEffect(openSession){openSession?.let {id->action {selected=repo.get(id);onOpened()}}}
    var selectedIds by rememberSaveable {mutableStateOf(listOf<String>())};var query by rememberSaveable {mutableStateOf("")}
    var from by rememberSaveable {mutableStateOf("")};var to by rememberSaveable {mutableStateOf("")}
    var note by remember {mutableStateOf<BreathNote?>(null)};var manual by remember {mutableStateOf(false)};var reminder by remember {mutableStateOf<BreathReminder?>(null)}
    var includeNotes by rememberSaveable {mutableStateOf(false)};var comparison by remember {mutableStateOf<List<BreathSession>>(emptyList())}
    var today by remember {mutableStateOf(LocalDate.now())};CurrentDayEffect {today=it}
    val filtered=sessions.filter {s->val day=Instant.ofEpochMilli(s.at).atZone(ZoneId.systemDefault()).toLocalDate().toString();(query.isBlank()||("${s.title} ${s.tags.joinToString()} ${s.source} ${s.context}").contains(query,true)||notes.any {s.id in it.sessionIds&&it.text.contains(query,true)})&&(from.isBlank()||day>=from)&&(to.isBlank()||day<=to)}
    Column(Modifier.fillMaxSize().padding(horizontal=12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        SectionHeader("BREATHING",if(LocalPocketPreferences.current.navigationLabelLanguage==NavigationLabelLanguage.JAPANESE)"呼吸" else "呼吸",compact=true)
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){listOf("Overview","Test","History","Journal","Reminders").forEach {label->FilterChip(selected=page==label,onClick={page=label},label={Text(label)})}}
        if(notice.isNotBlank())Text(notice,style=MaterialTheme.typography.bodySmall)
        if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
        when(page) {
            "Test" -> Box(Modifier.weight(1f)){live()}
            "Overview" -> LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                item {ClippedPanel(Modifier.fillMaxWidth()){Text("Your breathing, over time",style=MaterialTheme.typography.headlineSmall);Text("$today • ${sessions.count {it.status=="SAVED"&&Instant.ofEpochMilli(it.at).atZone(ZoneId.systemDefault()).toLocalDate()==today}} saved sessions today");Button(onClick={page="Test"},modifier=Modifier.fillMaxWidth()){Text("Connect & start test")}}}
                sessions.firstOrNull()?.let {s->item {SummaryCard(s){action {selected=repo.get(s.id)}}}}
                item {OutlinedButton(onClick=onImport,modifier=Modifier.fillMaxWidth()){Text("Import MIR CSV")};OutlinedButton(onClick={manual=true},modifier=Modifier.fillMaxWidth()){Text("Enter a reading manually")};OutlinedButton(onClick={note=BreathNote(UUID.randomUUID().toString(),System.currentTimeMillis(),"")},modifier=Modifier.fillMaxWidth()){Text("Write a personal note")}}
                item {Text("Measurements and notes stay on this phone until you choose to export. Imported, manual and device-captured results keep their source labels.",style=MaterialTheme.typography.bodySmall)}
            }
            "History" -> {
                OutlinedTextField(query,{query=it},label={Text("Search title, tag, source or notes")},modifier=Modifier.fillMaxWidth())
                Row {OutlinedTextField(from,{from=it},label={Text("From YYYY-MM-DD")},modifier=Modifier.weight(1f));OutlinedTextField(to,{to=it},label={Text("To YYYY-MM-DD")},modifier=Modifier.weight(1f))}
                Row {TextButton(onClick={selectedIds=filtered.map {it.id}}){Text("Select range (${filtered.size})")};TextButton(onClick={selectedIds=emptyList()}){Text("Clear")};TextButton(enabled=selectedIds.size in 2..8,onClick={action {comparison=selectedIds.mapNotNull {repo.get(it)}}}){Text("Compare")}}
                Row {Checkbox(includeNotes,{includeNotes=it});Text("Include personal notes in export",Modifier.padding(top=12.dp))}
                Row(Modifier.horizontalScroll(rememberScrollState())) {listOf("PDF","PNG ZIP","Data ZIP").forEach {format->OutlinedButton(enabled=selectedIds.isNotEmpty(),onClick={onExport(selectedIds,includeNotes,format)}){Text("$format (${selectedIds.size})")}}}
                LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)){items(filtered,key={it.id}) {s->Row {Checkbox(s.id in selectedIds,{selectedIds=if(it)(selectedIds+s.id).distinct() else selectedIds-s.id});Box(Modifier.weight(1f)){SummaryCard(s){action {selected=repo.get(s.id)}}}}};if(filtered.isEmpty())item {Text("No sessions in this range")}}
            }
            "Journal" -> {
                Button(onClick={note=BreathNote(UUID.randomUUID().toString(),System.currentTimeMillis(),"")}){Text("New personal note")}
                LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)){items(notes,key={it.id}) {n->ClippedPanel(Modifier.fillMaxWidth()){Text(breathDate(n.at));Text(n.text);Text(n.tags.joinToString(" • "));TextButton(onClick={note=n}){Text("Edit / link tests")}}}}
            }
            "Reminders" -> {
                if(reminderStatus.isNotBlank())Text(reminderStatus,style=MaterialTheme.typography.bodyMedium)
                Button(onClick={reminder=BreathReminder(UUID.randomUUID().toString(),9,0)}){Text("Add daily reminder")}
                Text("Local-time reminders open this page. They never start a test. Android may delay delivery; reminders resume after opening the app if it was force-stopped.",style=MaterialTheme.typography.bodySmall)
                LazyColumn(Modifier.weight(1f)){items(rules,key={it.id}) {r->ClippedPanel(Modifier.fillMaxWidth()){Text("%02d:%02d".format(r.hour,r.minute),style=MaterialTheme.typography.headlineSmall);Text(r.weekdays.sorted().joinToString {DayOfWeek.of(it).name.take(3)});Switch(r.enabled,{action {repo.reminder(r.copy(enabled=it));onRemindersChanged()}});TextButton(onClick={reminder=r}){Text("Edit reminder")}}}}
            }
        }
    }
    selected?.let {session->SessionDetail(session,repo,{selected=null},onUpdate={selected=it})}
    if(comparison.isNotEmpty())Dialog(onDismissRequest={comparison=emptyList()},properties=DialogProperties(usePlatformDefaultWidth=false)){Surface(Modifier.fillMaxSize()){LazyColumn(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){item {TextButton(onClick={comparison=emptyList()}){Text("Close comparison")};Text("Selected sessions • same chart scales",style=MaterialTheme.typography.titleLarge);BreathCharts(comparison.mapNotNull {s->s.trials.filter {it.complete}.maxByOrNull {(it.metrics["fvc"]?:0.0)+(it.metrics["fev1"]?:0.0)}?:s.trials.firstOrNull()},expanded=true)};itemsIndexed(comparison){index,s->Text("Trace ${index+1}: ${breathDate(s.at)} • ${s.source} • ${s.title}");Text(s.notes);MetricsTable(s.summary().metrics)}}}}
    note?.let {n->NoteEditor(n,sessions,{note=null},onDraft={v->repo.note(v)},onSave={v->action {repo.note(v);note=null}},onDelete={action {repo.deleteNote(n.id);note=null}})}
    if(manual)ManualBreathEditor({manual=false}){s->action {repo.save(s);manual=false}}
    reminder?.let {r->ReminderEditor(r,{reminder=null},onSave={v->action {repo.reminder(v);onRemindersChanged();reminder=null}},onDelete={action {repo.deleteReminder(r.id);onRemindersChanged();reminder=null}})}
}

@Composable internal fun SummaryCard(s:BreathSummary,onClick:()->Unit) {ClippedPanel(Modifier.fillMaxWidth(),onClick=onClick){Text(s.title,style=MaterialTheme.typography.titleLarge);Text("${breathDate(s.at)} • ${s.source} • ${s.status}",style=MaterialTheme.typography.bodySmall);Row(horizontalArrangement=Arrangement.spacedBy(14.dp)){listOf("fvc","fev1","pef").forEach {key->Column {Text(breathLabel(key),style=MaterialTheme.typography.labelSmall);Text(s.metrics[key]?.let {"%.2f".format(it)}?:"—",style=MaterialTheme.typography.headlineSmall);Text(breathUnits[key].orEmpty())}}};Text("${s.trialCount} trials • Open charts",style=MaterialTheme.typography.labelSmall)}}
@Composable fun MetricsTable(metrics:Map<String,Double>) {breathUnits.forEach {(key,unit)->Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text(breathLabel(key));Text(metrics[key]?.let {"%.2f %s".format(it,unit)}?:"Not recorded")}}}

@Composable private fun SessionDetail(original:BreathSession,repo:BreathingRepository,onClose:()->Unit,onUpdate:(BreathSession)->Unit) {
    var current by remember(original.id){mutableStateOf(original)};var trial by remember {mutableIntStateOf(0)};var overlay by remember {mutableStateOf(true)};var expanded by remember {mutableStateOf(false)};var delete by remember {mutableStateOf(false)};var error by remember {mutableStateOf("")}
    var titleText by rememberSaveable(original.id){mutableStateOf(original.title)}
    var revisions by remember {mutableStateOf<List<BreathContextRevision>?>(null)}
    val scope=rememberCoroutineScope();var noteText by remember {mutableStateOf(original.notes)};var tagText by remember {mutableStateOf(original.tags.joinToString(", "))}
    LaunchedEffect(noteText,tagText,titleText){delay(700);if(titleText.isNotBlank()&&(noteText!=current.notes||tags(tagText)!=current.tags||titleText!=current.title))try {val next=current.copy(title=titleText,notes=noteText,tags=tags(tagText),updatedAt=System.currentTimeMillis());repo.updateContext(next.id,next.notes,next.tags,next.title);current=next;onUpdate(next)}catch(e:Exception){error="Notes not saved: ${e.message}"}}
    fun close(){scope.launch {try {repo.updateContext(current.id,noteText,tags(tagText),titleText);onClose()}catch(e:Exception){error="Could not save notes"}}}
    Dialog(onDismissRequest={close()},properties=DialogProperties(usePlatformDefaultWidth=false)){Surface(Modifier.fillMaxSize()){LazyColumn(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        item {TextButton(onClick={close()}){Text("Back to breathing")};Text(current.title,style=MaterialTheme.typography.headlineSmall);Text("${breathDate(current.at)} • ${current.source}");Text("${current.device} ${current.firmware}");if(error.isNotBlank())Text(error)}
        item {Row(Modifier.horizontalScroll(rememberScrollState())){current.trials.forEachIndexed {index,_->FilterChip(selected=trial==index,onClick={trial=index},label={Text("Trial ${index+1}")})}};Row{Checkbox(overlay,{overlay=it});Text("Overlay trials",Modifier.padding(top=12.dp));TextButton(onClick={expanded=!expanded}){Text(if(expanded)"Compact" else "Expand charts")}}}
        item {BreathCharts(if(overlay)current.trials else listOfNotNull(current.trials.getOrNull(trial)),if(overlay)trial else 0,expanded)}
        current.trials.getOrNull(trial)?.let {t->item {TrialNoteEditor(current.id,t,repo);Text(t.quality);t.warnings.forEach {Text(it,style=MaterialTheme.typography.bodySmall)};MetricsTable(t.metrics);if(t.volumeTime.isNotEmpty()){var point by remember(trial){mutableFloatStateOf(0f)};Slider(point,{point=it},valueRange=0f..t.volumeTime.lastIndex.toFloat().coerceAtLeast(1f));val p=t.volumeTime[point.toInt().coerceIn(t.volumeTime.indices)];Text("Curve sample: %.2f s, %.3f L".format(p.x,p.y))}}}
        item {OutlinedTextField(titleText,{titleText=it.take(200)},label={Text("Session title")},modifier=Modifier.fillMaxWidth());OutlinedTextField(noteText,{noteText=it.take(20000)},label={Text("Personal notes • autosaved")},modifier=Modifier.fillMaxWidth());OutlinedTextField(tagText,{tagText=it},label={Text("Tags, comma separated")},modifier=Modifier.fillMaxWidth());TextButton(onClick={scope.launch {try {revisions=if(revisions==null)repo.get(current.id)?.contextHistory.orEmpty() else null}catch(e:Exception){error="Could not load note history"}}}){Text(if(revisions==null)"View previous note versions" else "Hide note history")};TextButton(onClick={delete=true}){Text("Delete session")}}
        revisions?.let {history->item {Text("Previous context versions (up to 50)")};items(history.reversed()){revision->ClippedPanel(Modifier.fillMaxWidth()){Text(breathDate(revision.at));Text(if(revision.trialId==null)revision.title?:"Session context" else "Trial note");Text(revision.notes.ifBlank {"No note text in this version"});Text(revision.tags.joinToString(", "))}}}
    }}}
    if(delete)AlertDialog(onDismissRequest={delete=false},title={Text("Delete test and curves?")},text={Text("Linked journal entries remain. Health references update with this deletion.")},confirmButton={Button(onClick={scope.launch {try {repo.delete(current.id);onClose()}catch(e:Exception){error=e.message.orEmpty()}}}){Text("Delete")}},dismissButton={TextButton(onClick={delete=false}){Text("Cancel")}})
}
