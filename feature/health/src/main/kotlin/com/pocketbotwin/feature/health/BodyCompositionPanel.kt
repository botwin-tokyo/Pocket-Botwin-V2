package com.pocketbotwin.feature.health

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.designsystem.ClippedPanel
import com.pocketbotwin.core.designsystem.LocalPocketPreferences
import com.pocketbotwin.core.model.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

class BodyActions(val profile:(BiometricProfile)->Unit,val preferences:(ScalePreferences)->Unit,
    val goals:(BodyGoals)->Unit,val circumference:(Circumference)->Unit,val deleteCircumference:(String)->Unit,
    val notes:(String,String)->Unit,val delete:(String)->Unit,val manual:(Double)->Unit,
    val connect:()->Unit,val stop:()->Unit,val export:(Boolean)->Unit)

@OptIn(ExperimentalLayoutApi::class)
@Composable fun BodyCompositionPanel(state:BodyCompositionState,connection:String,busy:Boolean,notice:String,actions:BodyActions) {
    val profile=state.profile;val prefs=state.preferences;val rows=state.selectedMeasurements
    var today by remember {mutableStateOf(LocalDate.now())};com.pocketbotwin.core.designsystem.CurrentDayEffect {today=it}
    val zone=ZoneId.systemDefault();val latest=rows.firstOrNull();val latestDate=latest?.let {Instant.ofEpochMilli(it.observation.at).atZone(zone).toLocalDate()}
    var days by remember {mutableIntStateOf(30)};var chartMetric by remember {mutableStateOf(BodyMetric.WEIGHT)}
    var dialog by remember {mutableStateOf<String?>(null)};var editProfile by remember {mutableStateOf<BiometricProfile?>(null)}
    var noteId by remember {mutableStateOf<String?>(null)};var deleteId by remember {mutableStateOf<String?>(null)}
    val visible=rows.filter {Instant.ofEpochMilli(it.observation.at).atZone(zone).toLocalDate() in today.minusDays(days-1L)..today}
    val secondary=if(LocalPocketPreferences.current.navigationLabelLanguage==NavigationLabelLanguage.CHINESE_SIMPLIFIED)"\u8eab\u4f53\u6210\u5206" else "\u4f53\u7d44\u6210"
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        ClippedPanel(Modifier.fillMaxWidth()) {
            Text("BODY COMPOSITION  $secondary",style=MaterialTheme.typography.titleLarge,color=MaterialTheme.colorScheme.primary)
            Text(profile?.name?:"Set up your scale profile",style=MaterialTheme.typography.titleMedium)
            Text(connection,style=MaterialTheme.typography.bodySmall)
            if(notice.isNotBlank())Text(notice,color=MaterialTheme.colorScheme.primary)
            if(latestDate==today)Text("Today's latest weigh-in",style=MaterialTheme.typography.labelLarge)
            else Text("No weigh-in today",style=MaterialTheme.typography.labelLarge)
            latest?.let {Text("Latest: "+bodyStamp(it.observation.at)+" \u00b7 "+it.observation.source.name.lowercase().replace('_',' '),style=MaterialTheme.typography.bodySmall)}
            FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Button(enabled=profile!=null&&!busy,onClick=actions.connect){Text("Weigh in")}
                if(busy)OutlinedButton(onClick=actions.stop){Text("Stop")}
                OutlinedButton(onClick={editProfile=profile;dialog="profile"}){Text(if(profile==null)"Create profile" else "Edit profile")}
            }
            Text("Tap Weigh in, then step on barefoot. Stay still until your result is saved.",style=MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                state.profiles.forEach {p->FilterChip(selected=profile?.id==p.id,onClick={if(!busy)actions.preferences(prefs.copy(selectedProfile=p.id))},label={Text(p.name)},enabled=!busy)}
                TextButton(enabled=!busy,onClick={editProfile=null;dialog="profile"}){Text("Add profile")}
                FilterChip(selected=prefs.pounds,onClick={actions.preferences(prefs.copy(pounds=!prefs.pounds))},label={Text(if(prefs.pounds)"Pounds" else "Kilograms")})
            }
            Row {Checkbox(prefs.autoConnect,{actions.preferences(prefs.copy(autoConnect=it))},enabled=!busy);Text("Find my scale when Health opens",Modifier.padding(top=12.dp))}
            Text("The app waits up to 90 seconds for your scale to wake and connects automatically. Active capture can continue with the screen off.",style=MaterialTheme.typography.bodySmall)
            if(profile!=null)Text("${profile.heightCm} cm \u00b7 ${profile.age(System.currentTimeMillis(),zone)} years \u00b7 ${profile.sex} \u00b7 athlete mode ${if(profile.athlete)"on" else "off"}",style=MaterialTheme.typography.bodySmall)
        }
        listOf(BodyMetric.WEIGHT,BodyMetric.BODY_FAT).forEach {metric->
            BodyMetricCard(metric,latest,visible,prefs.pounds,today,zone,hero=true)
        }
        Text("ALL MEASUREMENTS",style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.primary)
        BodyMetric.entries.filter {it !in setOf(BodyMetric.WEIGHT,BodyMetric.BODY_FAT)}.chunked(2).forEach {pair->
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp),modifier=Modifier.fillMaxWidth()) {
                pair.forEach {metric->Box(Modifier.weight(1f)){BodyMetricCard(metric,latest,visible,prefs.pounds,today,zone)}}
                if(pair.size==1)Spacer(Modifier.weight(1f))
            }
        }
        latest?.let {Text(it.status,style=MaterialTheme.typography.bodySmall)}
        ClippedPanel(Modifier.fillMaxWidth()) {
            Text("Your trends",style=MaterialTheme.typography.titleLarge)
            FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){listOf(7,30,90).forEach {n->FilterChip(selected=days==n,onClick={days=n},label={Text("$n days")})}}
            var expanded by remember {mutableStateOf(false)}
            Box {OutlinedButton(onClick={expanded=true}){Text("Chart: ${chartMetric.label}")};DropdownMenu(expanded,onDismissRequest={expanded=false}){BodyMetric.entries.forEach {m->DropdownMenuItem(text={Text(m.label)},onClick={chartMetric=m;expanded=false})}}}
            BodyTrend(visible,chartMetric,prefs.pounds,today,days,zone,180)
            Text("Last reading per day; gaps remain missing. ${bodyDisplayUnit(chartMetric,prefs.pounds)}",style=MaterialTheme.typography.bodySmall)
        }
        if(profile!=null) {
            val goal=state.goals.firstOrNull {it.profileId==profile.id}
            ClippedPanel(Modifier.fillMaxWidth()) {
                Text("Goals & routine",style=MaterialTheme.typography.titleLarge)
                Text("Weight goal: "+(goal?.weightKg?.let {"%.1f %s".format(Locale.ROOT,bodyDisplayValue(BodyMetric.WEIGHT,it,prefs.pounds),bodyDisplayUnit(BodyMetric.WEIGHT,prefs.pounds))}?:"Not set"))
                Text("Body fat goal: "+(goal?.fatPercent?.let {"%.1f%%".format(Locale.ROOT,it)}?:"Not set"))
                goal?.weightKg?.let {target->latest?.values?.get(BodyMetric.WEIGHT)?.let {v->Text("Difference from weight goal: %+.1f %s".format(Locale.ROOT,bodyDisplayValue(BodyMetric.WEIGHT,v.value-target,prefs.pounds),bodyDisplayUnit(BodyMetric.WEIGHT,prefs.pounds)))}}
                Text("Daily reminder: ${prefs.reminderTime ?: "Off"} (phone local time)")
                FlowRow {TextButton(onClick={dialog="goals"}){Text("Set goals")};TextButton(onClick={dialog="reminder"}){Text("Reminder")};TextButton(onClick={dialog="manual"}){Text("Log manual weight")}}
            }
            ClippedPanel(Modifier.fillMaxWidth()) {
                Text("Circumference",style=MaterialTheme.typography.titleLarge)
                val measures=state.circumferences.filter {it.profileId==profile.id}.sortedByDescending {it.at}
                if(measures.isEmpty())Text("Optional tape measurements, entered by you")
                measures.take(10).forEach {c->Row(Modifier.fillMaxWidth()) {Text("${c.site}: ${c.cm} cm \u00b7 ${bodyStamp(c.at)}",Modifier.weight(1f));TextButton(onClick={actions.deleteCircumference(c.id)}){Text("Remove")}}}
                val waist=measures.firstOrNull {it.site=="waist"};val hip=measures.firstOrNull {it.site=="hip"}
                if(waist!=null&&hip!=null&&Instant.ofEpochMilli(waist.at).atZone(zone).toLocalDate()==Instant.ofEpochMilli(hip.at).atZone(zone).toLocalDate())Text("Waist / hip: %.2f \u00b7 calculated from same-day entries".format(Locale.ROOT,waist.cm/hip.cm))
                TextButton(onClick={dialog="circumference"}){Text("Add tape measurement")}
            }
        }
        ClippedPanel(Modifier.fillMaxWidth()) {
            Text("Weigh-in history & notes",style=MaterialTheme.typography.titleLarge)
            if(visible.isEmpty())Text("No readings in this range")
            visible.take(30).forEach {m->
                HorizontalDivider();Text(bodyStamp(m.observation.at),style=MaterialTheme.typography.labelLarge)
                Text("%.1f %s \u00b7 %s".format(Locale.ROOT,bodyDisplayValue(BodyMetric.WEIGHT,m.observation.weightKg,prefs.pounds),bodyDisplayUnit(BodyMetric.WEIGHT,prefs.pounds),m.observation.source.name.lowercase()))
                m.values[BodyMetric.BODY_FAT]?.let {Text("Body fat %.1f%%".format(Locale.ROOT,it.value))}
                if(m.notes.isNotBlank())Text(m.notes)
                FlowRow {TextButton(onClick={noteId=m.id}){Text("Notes")};TextButton(onClick={deleteId=m.id}){Text("Delete")}}
            }
            if(visible.size>30)Text("Showing latest 30 of ${visible.size}; export for complete history")
            FlowRow {TextButton(enabled=rows.isNotEmpty(),onClick={actions.export(true)}){Text("Export CSV")};TextButton(enabled=rows.isNotEmpty(),onClick={actions.export(false)}){Text("Export JSON")}}
        }
    }
    if(dialog=="profile")BodyProfileEditor(editProfile,{dialog=null}){actions.profile(it);dialog=null}
    if(dialog=="manual")BodyNumericDialog("Manual body weight",listOf("Weight (${if(prefs.pounds)"lb" else "kg"})"),emptyList(),{dialog=null}) {v->val n=v[0].toDouble();require(n.isFinite()&&n>0);actions.manual(if(prefs.pounds)n/2.20462262185 else n);dialog=null}
    if(dialog=="goals"&&profile!=null) {
        val old=state.goals.firstOrNull {it.profileId==profile.id}
        BodyNumericDialog("Goals (blank clears)",listOf("Weight (${if(prefs.pounds)"lb" else "kg"})","Body fat (%)"),listOf(old?.weightKg?.let {bodyDisplayValue(BodyMetric.WEIGHT,it,prefs.pounds).toString()}.orEmpty(),old?.fatPercent?.toString().orEmpty()),{dialog=null}) {v->
            val kg=v[0].takeIf {it.isNotBlank()}?.toDouble()?.let {if(prefs.pounds)it/2.20462262185 else it}
            val g=BodyGoals(profile.id,kg,v[1].takeIf {it.isNotBlank()}?.toDouble(),System.currentTimeMillis()).also {it.validate()};actions.goals(g);dialog=null
        }
    }
    if(dialog=="reminder")BodyNumericDialog("Daily reminder (blank turns off)",listOf("Local time HH:mm"),listOf(prefs.reminderTime.orEmpty()),{dialog=null}) {v->val time=v[0].takeIf {it.isNotBlank()}?.let {LocalTime.parse(it).toString()};actions.preferences(prefs.copy(reminderTime=time));dialog=null}
    if(dialog=="circumference"&&profile!=null)BodyNumericDialog("Tape measurement",listOf("Site: waist, hip, chest, arm, thigh","Centimeters","Notes"),emptyList(),{dialog=null}) {v->val c=Circumference(UUID.randomUUID().toString(),profile.id,System.currentTimeMillis(),zone.id,v[0].trim().lowercase(),v[1].toDouble(),v[2]).also {it.validate()};actions.circumference(c);dialog=null}
    noteId?.let {id->BodyNumericDialog("Personal notes",listOf("Notes"),listOf(rows.firstOrNull {it.id==id}?.notes.orEmpty()),{noteId=null}){v->require(v[0].length<=4000);actions.notes(id,v[0]);noteId=null}}
    deleteId?.let {id->AlertDialog(onDismissRequest={deleteId=null},title={Text("Delete this weigh-in?")},text={Text("Its measurements, raw data and notes will be removed. A replay marker prevents the same record being restored.")},confirmButton={TextButton(onClick={actions.delete(id);deleteId=null}){Text("Delete")}},dismissButton={TextButton(onClick={deleteId=null}){Text("Keep")}})}
}
private fun bodyStamp(at:Long)=Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("MMM d, yyyy HH:mm"))
@Composable private fun BodyMetricCard(metric:BodyMetric,latest:BodyMeasurement?,rows:List<BodyMeasurement>,pounds:Boolean,today:LocalDate,zone:ZoneId,hero:Boolean=false) {
    val value=latest?.values?.get(metric)
    ClippedPanel(Modifier.fillMaxWidth()) {
        Text(metric.label,style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.primary)
        Text(value?.let {"%.1f %s".format(Locale.ROOT,bodyDisplayValue(metric,it.value,pounds),bodyDisplayUnit(metric,pounds))}?:"Not available",style=if(hero)MaterialTheme.typography.headlineLarge else MaterialTheme.typography.titleLarge)
        Text(if(value==null)"Awaiting a supported reading" else if(value.estimated)"Calculated estimate" else latest!!.observation.source.name.lowercase().replace('_',' '),style=MaterialTheme.typography.labelSmall)
        if(value!=null)Text(bodyStamp(latest!!.observation.at),style=MaterialTheme.typography.labelSmall)
        if(value!=null && metric==BodyMetric.METABOLIC_AGE && value.qualification.isNotBlank())Text(value.qualification,style=MaterialTheme.typography.bodySmall)
        BodyTrend(rows,metric,pounds,today,7,zone,if(hero)85 else 42)
        bodyWeeklyMean(rows,metric,today,zone)?.let {(mean,n)->Text("7-day mean %.1f %s \u00b7 %d days".format(Locale.ROOT,bodyDisplayValue(metric,mean,pounds),bodyDisplayUnit(metric,pounds),n),style=MaterialTheme.typography.labelSmall)}
    }
}
@Composable private fun BodyTrend(rows:List<BodyMeasurement>,metric:BodyMetric,pounds:Boolean,today:LocalDate,days:Int,zone:ZoneId,height:Int) {
    val start=today.minusDays(days-1L);val points=bodyDailyValues(rows,metric,zone).filter {it.first in start..today}.map {it.first to bodyDisplayValue(metric,it.second,pounds)}
    if(points.isEmpty()){Text("No trend data",style=MaterialTheme.typography.labelSmall);return}
    val lo=points.minOf {it.second};val hi=points.maxOf {it.second};val spread=(hi-lo).coerceAtLeast(1.0);val color=MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxWidth().height(height.dp).semantics {contentDescription=metric.label+" chart: "+points.joinToString {"${it.first}: ${it.second}"}}) {
        points.forEach {(date,v)->val x=8.dp.toPx()+((date.toEpochDay()-start.toEpochDay()).toFloat()/(days-1).coerceAtLeast(1))*(size.width-16.dp.toPx());val y=size.height-8.dp.toPx()-((v-lo)/spread).toFloat()*(size.height-16.dp.toPx());drawCircle(color,3.dp.toPx(),Offset(x,y))}
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text(start.toString(),style=MaterialTheme.typography.labelSmall);Text(today.toString(),style=MaterialTheme.typography.labelSmall)}
    if(height>100)Text("Range %.1f - %.1f %s".format(Locale.ROOT,lo,hi,bodyDisplayUnit(metric,pounds)),style=MaterialTheme.typography.labelSmall)
}
@Composable private fun BodyNumericDialog(title:String,labels:List<String>,initial:List<String>,close:()->Unit,save:(List<String>)->Unit) {
    val values=remember {mutableStateListOf<String>().apply {addAll(labels.indices.map {initial.getOrNull(it).orEmpty()})}};var error by remember {mutableStateOf("")}
    AlertDialog(onDismissRequest=close,title={Text(title)},text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){labels.forEachIndexed {i,l->OutlinedTextField(values[i],{values[i]=it},label={Text(l)})};if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)}},confirmButton={TextButton(onClick={try {save(values.toList())}catch(e:Exception){error="Check the values and format."}}){Text("Save")}},dismissButton={TextButton(onClick=close){Text("Cancel")}})
}
@OptIn(ExperimentalLayoutApi::class)
@Composable private fun BodyProfileEditor(old:BiometricProfile?,close:()->Unit,save:(BiometricProfile)->Unit) {
    var name by remember {mutableStateOf(old?.name.orEmpty())};var height by remember {mutableStateOf(old?.heightCm?.toString().orEmpty())};var birth by remember {mutableStateOf(old?.birthDate.orEmpty())};var sex by remember {mutableStateOf(old?.sex.orEmpty())};var athlete by remember {mutableStateOf(old?.athlete?:false)};var error by remember {mutableStateOf("")}
    AlertDialog(onDismissRequest=close,title={Text("Biometric profile")},text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(name,{name=it},label={Text("Name")});OutlinedTextField(height,{height=it},label={Text("Height (cm)")});OutlinedTextField(birth,{birth=it},label={Text("Birth date YYYY-MM-DD")})
        Text("Sex input used by the composition algorithm")
        FlowRow{listOf("female","male").forEach {s->FilterChip(selected=sex==s,onClick={sex=s},label={Text(s)})}}
        Row{Checkbox(athlete,{athlete=it});Text("Athlete mode")};Text("Profile changes apply to new readings. Previous readings keep their original inputs.",style=MaterialTheme.typography.bodySmall)
        if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
    }},confirmButton={TextButton(onClick={try {val p=BiometricProfile(old?.id?:UUID.randomUUID().toString(),(old?.revision?:0)+1,name.trim(),height.toDouble(),birth,sex,athlete,System.currentTimeMillis());p.validate();save(p)}catch(e:Exception){error="Enter a name, height, valid birth date and sex input."}}){Text("Save profile")}},dismissButton={TextButton(onClick=close){Text("Cancel")}})
}
