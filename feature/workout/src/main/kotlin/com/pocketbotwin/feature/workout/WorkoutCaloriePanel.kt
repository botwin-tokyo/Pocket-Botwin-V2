package com.pocketbotwin.feature.workout

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.designsystem.ClippedPanel
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.launch
import java.time.*

@Composable internal fun WorkoutCaloriePanel(workout:Workout,store:WorkoutLibraryStore,elapsed:Long,onCommand:(WorkoutCommand)->Unit,health:com.pocketbotwin.core.contracts.WorkoutHealthSource?=null) {
    val estimate=workout.details?.estimate
    var open by remember {mutableStateOf(false)}
    ClippedPanel(Modifier.fillMaxWidth()) {
        Text("Energy & effort",style=MaterialTheme.typography.titleLarge)
        if(estimate==null)Text("Add your body weight and intensity, or a console reading, to estimate energy.")
        else {
            Text(estimate.status)
            estimate.grossKcal?.let {Text("%.0f kcal · %s".format(it,if(estimate.method=="met")"gross estimate" else "distance estimate"),style=MaterialTheme.typography.headlineSmall)}
            estimate.activeKcal?.let {Text("%.0f kcal above rest (alternative, not additive)".format(it))}
            estimate.consoleKcal?.let {Text("Console: %.0f kcal · manually entered".format(it))}
            Text("${estimate.method} v${estimate.version} · ${estimate.activeMillis/60000} modeled minutes · ${if(estimate.includeRest)"rest included" else "rest excluded"}",style=MaterialTheme.typography.bodySmall)
        }
        OutlinedButton(onClick={open=true}){Text(if(estimate==null)"Add calculation inputs" else "Review / recalculate")}
    }
    if(open)CalorieInputs(workout,store,elapsed,health,{open=false}) {onCommand(it);open=false}
}

@Composable private fun CalorieInputs(workout:Workout,store:WorkoutLibraryStore,elapsed:Long,health:com.pocketbotwin.core.contracts.WorkoutHealthSource?,onClose:()->Unit,onCommand:(WorkoutCommand)->Unit) {
    val old=workout.details?.estimate;val d=workout.details
    var method by remember {mutableStateOf(old?.method ?: "met")};var weight by remember {mutableStateOf(old?.weightKg?.toString().orEmpty())}
    var unit by remember {mutableStateOf("kg")};var date by remember {mutableStateOf(old?.weightMeasuredAt?.let {Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate().toString()} ?: LocalDate.now().toString())}
    var intensitySource by remember {mutableStateOf(old?.intensitySource ?: "user-entered")}
    var met by remember {mutableStateOf(old?.met?.toString().orEmpty())};var console by remember {mutableStateOf(old?.consoleKcal?.toString().orEmpty())}
    var distance by remember {mutableStateOf((d?.distanceMeters ?: d?.let {summarizeWorkoutRoute(it.route,it.intervals,workout.activity).meters}?.takeIf {it>0})?.div(1000)?.toString().orEmpty())}
    var cadence by remember {mutableStateOf(d?.cadence?.toString().orEmpty())};var power by remember {mutableStateOf(d?.powerWatts?.toString().orEmpty())};var effort by remember {mutableStateOf(d?.effort?.toString().orEmpty())}
    var rest by remember {mutableStateOf(old?.includeRest ?: true)};var error by remember {mutableStateOf("")};var savedWeight by remember {mutableStateOf<String?>(null)}
    var scaleWeight by remember {mutableStateOf<BodyMeasurement?>(null)}
    var selectedScale by remember {mutableStateOf<BodyMeasurement?>(null)}
    LaunchedEffect(workout.id){scaleWeight=health?.latestBodyWeight(workout.startedAt)}
    val scope=rememberCoroutineScope()
    LaunchedEffect(Unit){savedWeight=store.preference("body-weight")}
    AlertDialog(onDismissRequest=onClose,title={Text("Energy calculation inputs")},text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Text("Estimates are not ring-measured calories. Your entered values are saved with this workout.")
        Choice("Method",method,listOf("met","console")+if(workout.activity=="running")listOf("running-argus") else emptyList()){if(it.isNotBlank())method=it}
        if(method!="console") {
            scaleWeight?.let {reading->TextButton(onClick={selectedScale=reading;weight=reading.observation.weightKg.toString();unit="kg";date=Instant.ofEpochMilli(reading.observation.at).atZone(ZoneId.systemDefault()).toLocalDate().toString()}){Text("Use scale weight: %.1f kg (%s)".format(reading.observation.weightKg,Instant.ofEpochMilli(reading.observation.at).atZone(ZoneId.systemDefault()).toLocalDate()))}}
            selectedScale?.let {Text("Measured ${Instant.ofEpochMilli(it.observation.at).atZone(ZoneId.systemDefault()).toLocalDate()} ? ${it.observation.model}; confirm this is still appropriate.")}
            savedWeight?.let {saved->TextButton(onClick={val parts=saved.split('|');if(parts.size==2){selectedScale=null;weight=parts[0];date=parts[1];unit="kg"}}){Text("Use previously confirmed weight")}}
            OutlinedTextField(weight,{selectedScale=null;weight=it},label={Text("Your body weight ($unit)")})
            Choice("Unit",unit,listOf("kg","lb")){if(it.isNotBlank() && it!=unit){weight=weight.toDoubleOrNull()?.let {v->(if(it=="lb")v/0.45359237 else v*0.45359237).toString()}.orEmpty();unit=it}}
            OutlinedTextField(date,{selectedScale=null;date=it},label={Text("Weight measurement date (YYYY-MM-DD)")})
            if(method=="met") {
                if(workout.activity=="strength")Choice("Intensity","",listOf("Varied resistance · 3.5 MET","Vigorous lifting · 6 MET")){met=if(it.startsWith("Varied"))"3.5" else if(it.startsWith("Vigorous"))"6" else met;intensitySource=if(it.startsWith("Varied"))"2024 Compendium 02054" else "2024 Compendium 02050"}
                if(workout.activity=="strength")Text("Selectable 2024 Compendium references: 02054 / 02050. These are population estimates, not personal calibration.",style=MaterialTheme.typography.bodySmall)
                OutlinedTextField(met,{met=it;intensitySource="user-entered"},label={Text("MET (explicit intensity)")})
                if(workout.activity=="assault_bike")Text("No default air-bike intensity is assumed. Enter your chosen MET or use console calories.")
                Row {Checkbox(rest,{rest=it});Text("Include rest intervals",Modifier.padding(top=12.dp))}
            }
        }
        OutlinedTextField(console,{console=it},label={Text("Console kcal (optional unless console method)")})
        OutlinedTextField(distance,{distance=it},label={Text("Distance (km)")})
        OutlinedTextField(cadence,{cadence=it},label={Text("Cadence / rpm (manual, optional)")})
        OutlinedTextField(power,{power=it},label={Text("Power / watts (manual, optional)")})
        OutlinedTextField(effort,{effort=it},label={Text("Effort / RPE 1–10 (optional)")})
        if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
    }},confirmButton={Button(onClick={try {
        fun number(text:String)=text.takeIf {it.isNotBlank()}?.toDouble()?.also {require(it.isFinite() && it>=0)}
        val kg=number(weight)?.let {if(unit=="lb")it*0.45359237 else it}
        val measured=if(method!="console")LocalDate.parse(date).also {require(!it.isAfter(LocalDate.now()))}.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() else null
        val meters=number(distance)?.times(1000);val rpm=number(cadence);val watts=number(power);val rpe=effort.takeIf {it.isNotBlank()}?.toInt()?.also {require(it in 1..10)}
        val input=WorkoutEstimate(method,weightKg=kg,weightMeasuredAt=selectedScale?.observation?.at ?: measured,weightSource=selectedScale?.let {"direct-scale:${it.id}/${it.profile.id}"} ?: "user-confirmed",met=number(met),distanceMeters=meters,activeMillis=workoutModeledMillis(workout,elapsed,rest),consoleKcal=number(console),includeRest=rest,calculatedAt=System.currentTimeMillis(),intensitySource=intensitySource,revision=(old?.revision ?: 0)+1)
        val result=estimateWorkoutCalories(workout.activity,input)
        if(result.grossKcal==null && !(method=="console" && result.consoleKcal!=null))error=result.status
        else {scope.launch {if(kg!=null && measured!=null)store.preference("body-weight","$kg|$date");onCommand(WorkoutCommand.Calculation(WorkoutCommand.ActivityInputs(meters,rpm,watts,rpe),result))}}
    }catch(e:Exception){error="Check positive numbers, units and measurement date."}}){Text("Confirm and calculate")}},dismissButton={TextButton(onClick=onClose){Text("Cancel")}})
}
