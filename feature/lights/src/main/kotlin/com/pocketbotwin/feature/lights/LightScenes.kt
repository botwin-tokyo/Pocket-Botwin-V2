package com.pocketbotwin.feature.lights

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.contracts.LightsRepository
import com.pocketbotwin.core.designsystem.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*

internal data class SceneChoice(val capability:LightCapability,val label:String,val value:JsonElement) {
    val key:String get()="${capability.key}:$value"
}
internal fun sceneChoices(d:LightDevice,cache:LightSceneCache?):List<SceneChoice> = (d.capabilities+cache?.capabilities.orEmpty())
    .filter {it.instance in listOf("lightScene","diyScene","snapshot")&&LightValues.supported(it)}
    .flatMap {c->c.options.mapNotNull {o->o["value"]?.let {SceneChoice(c,(o["name"] as? JsonPrimitive)?.content?:"Unnamed scene",it)}}}.distinctBy {it.key}

@Composable internal fun LightScenes(d:LightDevice,state:LightsState,repo:LightsRepository,onBack:()->Unit) {
    val scope=rememberCoroutineScope();var search by remember {mutableStateOf("")};var favorites by remember {mutableStateOf(false)}
    LaunchedEffect(d.key){repo.scenes(d.key)}
    val cache=state.disk.scenes[d.key];val choices=sceneChoices(d,cache)
    val enabled=state.configured&&!state.disk.authBlocked&&!state.broken&&state.disk.observations[d.key]?.online!=false&&d.key !in state.activeCommands
    LazyColumn(Modifier.fillMaxSize().padding(horizontal=12.dp),verticalArrangement=Arrangement.spacedBy(12.dp),contentPadding=PaddingValues(bottom=24.dp)) {
        item {TextButton(onClick=onBack){Text("Back to controls")};SectionHeader("SCENES","",compact=true)}
        item {Text(state.message,style=MaterialTheme.typography.bodySmall);OutlinedButton(onClick={scope.launch {repo.scenes(d.key,true)}}){Text("Refresh scenes")}}
        item {OutlinedTextField(search,{search=it},label={Text("Find a scene")},modifier=Modifier.fillMaxWidth());FilterChip(selected=favorites,onClick={favorites=!favorites},label={Text("Favorites")})}
        if(cache!=null)item {Text("Saved scene list · ${java.time.Instant.ofEpochMilli(cache.savedAt).atZone(java.time.ZoneId.systemDefault()).toLocalDate()}",style=MaterialTheme.typography.labelSmall)}
        val filtered=choices.filter {it.label.contains(search,true)&&(!favorites||it.key in cache?.favorites.orEmpty())}
        if(filtered.isEmpty())item {ClippedPanel {Text("No matching scenes",style=MaterialTheme.typography.titleLarge);Text("Only scenes exposed by this light's API capabilities are available. Refresh after making changes in Govee Home.")}}
        items(filtered,key={it.key}) {s->ClippedPanel(Modifier.fillMaxWidth()) {
            Text(s.label,style=MaterialTheme.typography.titleLarge);Text(if(s.capability.instance=="diyScene")"Saved DIY effect" else "${s.capability.instance} · Govee Cloud",style=MaterialTheme.typography.bodySmall)
            Row {Button(enabled=enabled,onClick={scope.launch {repo.command(listOf(d.key),listOf(LightSetting(s.capability.type,s.capability.instance,s.value)))}}){Text("Apply scene")}
                TextButton(onClick={scope.launch {repo.sceneFavorite(d.key,s.key,s.key !in cache?.favorites.orEmpty())}}){Text(if(s.key in cache?.favorites.orEmpty())"Favorited" else "Favorite")}}
        }}
        item {Text("Scene acceptance may not include a queryable active-scene state. Accepted is shown separately from confirmed. Music streaming and DIY editing are not available here.",style=MaterialTheme.typography.bodySmall)}
    }
}

/** A segment widget is possible only for an explicitly bounded array and a known numeric field. */
internal fun segmentFields(c:LightCapability):Pair<JsonObject,JsonObject>? {
    if(!LightValues.supported(c)||c.instance !in listOf("segmentedBrightness","segmentedColorRgb"))return null
    val fields=(c.parameters["fields"] as? JsonArray)?.mapNotNull {it as? JsonObject}?:return null
    if(fields.size!=2)return null
    val array=fields.singleOrNull {(it["dataType"] as? JsonPrimitive)?.content.equals("ARRAY",true)}?:return null
    val number=fields.singleOrNull {(it["dataType"] as? JsonPrimitive)?.content.equals("INTEGER",true)}?:return null
    if((array["options"] as? JsonArray).isNullOrEmpty()||array["fieldName"] !is JsonPrimitive||number["fieldName"] !is JsonPrimitive)return null
    return array to number
}

@Composable internal fun SegmentControl(c:LightCapability,enabled:Boolean,onApply:(JsonElement)->Unit) {
    val (array,number)=segmentFields(c)?:return
    val options=(array["options"] as JsonArray).mapNotNull {it as? JsonObject}
    var selected by remember(c.key){mutableStateOf<Set<JsonElement>>(emptySet())};var input by remember(c.key){mutableStateOf("")}
    val color=c.instance=="segmentedColorRgb"
    val parsed=if(color)input.takeIf {it.length==6}?.toIntOrNull(16) else input.toIntOrNull()
    val value=parsed?.let {buildJsonObject {put(array["fieldName"]!!.jsonPrimitive.content,JsonArray(selected.toList()));put(number["fieldName"]!!.jsonPrimitive.content,it)}}
    val valid=value!=null&&runCatching {LightValues.validate(c,value)}.isSuccess
    ClippedPanel(Modifier.fillMaxWidth()) {
        Text(if(color)"SEGMENT COLORS" else "SEGMENT BRIGHTNESS",style=MaterialTheme.typography.labelLarge)
        Text("Choose the segments exposed by this device.",style=MaterialTheme.typography.bodySmall)
        LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {items(options){o->val v=o["value"]?:return@items;FilterChip(selected=v in selected,onClick={selected=if(v in selected)selected-v else selected+v},label={Text((o["name"] as? JsonPrimitive)?.content?:v.toString())})}}
        OutlinedTextField(input,{input=if(color)it.uppercase().filter {ch->ch in "0123456789ABCDEF"}.take(6) else it.filter(Char::isDigit).take(6)},label={Text(if(color)"RGB hex (RRGGBB)" else "Brightness ${number["range"]?.jsonObject?.let {"${it["min"]}–${it["max"]}"}.orEmpty()}")},singleLine=true,modifier=Modifier.fillMaxWidth())
        Button(enabled=enabled&&valid,onClick={onApply(value!!)}){Text("Apply to selected segments")}
    }
}
