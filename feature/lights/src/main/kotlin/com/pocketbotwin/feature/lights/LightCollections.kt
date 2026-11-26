package com.pocketbotwin.feature.lights

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.contracts.LightsRepository
import com.pocketbotwin.core.designsystem.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import java.util.UUID

internal fun compatibleSettings(devices:List<LightDevice>,settings:List<LightSetting>):Boolean = devices.isNotEmpty() && settings.isNotEmpty() && devices.all {d->settings.all {s->
    val c=d.capabilities.firstOrNull {it.type==s.type&&it.instance==s.instance}
    c!=null && runCatching {LightValues.validate(c,s.value)}.isSuccess
}}

@Composable internal fun LightCollections(state:LightsState,repo:LightsRepository,onBack:()->Unit) {
    val scope=rememberCoroutineScope();var editing by remember {mutableStateOf<String?>(null)}
    var id by remember {mutableStateOf("")};var name by remember {mutableStateOf("")}
    var members by remember {mutableStateOf<List<String>>(emptyList())};var settings by remember {mutableStateOf<List<LightSetting>>(emptyList())}
    val available=state.disk.devices.filter {state.disk.local[it.key]?.selected==true}
    fun start(kind:String,existing:String="",title:String="",keys:List<String> = emptyList(),values:List<LightSetting> = emptyList()) {
        editing=kind;id=existing.ifBlank {UUID.randomUUID().toString()};name=title;members=keys;settings=values
    }
    fun label(key:String):String {val d=state.disk.devices.firstOrNull {it.key==key};return state.disk.local[key]?.alias?.takeIf {it.isNotBlank()}?:d?.deviceName?.takeIf {it.isNotBlank()}?:d?.sku?:"Unavailable light"}
    val chosen=available.filter {it.key in members}
    LazyColumn(Modifier.fillMaxSize().padding(horizontal=12.dp).testTag("light-collections"),verticalArrangement=Arrangement.spacedBy(12.dp),contentPadding=PaddingValues(bottom=24.dp)) {
        item {TextButton(onClick={if(editing!=null)editing=null else onBack()}){Text(if(editing!=null)"Cancel editing" else "Back to lights")}}
        item {SectionHeader(if(editing==null)"GROUPS & PRESETS" else "EDIT ${editing!!.uppercase()}","",compact=true);Text(state.message,style=MaterialTheme.typography.bodySmall)}
        if(editing!=null) {
            item {OutlinedTextField(name,{name=it.take(60)},label={Text("Name")},modifier=Modifier.fillMaxWidth())}
            item {Text("Choose lights",style=MaterialTheme.typography.titleLarge)}
            items(available,key={it.key}){d->FilterChip(selected=d.key in members,onClick={members=if(d.key in members)members-d.key else members+d.key;settings=emptyList()},label={Text(label(d.key))})}
            if(members.any {key->available.none {it.key==key}})item {Text("Some saved members are hidden or unavailable. Select the lights again before saving.")}
            if(editing=="preset" && chosen.isNotEmpty())item {SettingComposer(chosen,settings){settings=it}}
            item {Button(enabled=name.isNotBlank()&&members.isNotEmpty()&&chosen.size==members.size&&(editing=="group"||compatibleSettings(chosen,settings)),onClick={
                val kind=editing;scope.launch {if(kind=="group")repo.group(LightGroup(id,name.trim(),members)) else repo.preset(LightPreset(id,name.trim(),members,settings));editing=null}
            }){Text("Save ${editing}")}}
        } else {
            item {Row {Button(onClick={start("group")}){Text("New group")};Spacer(Modifier.width(8.dp));OutlinedButton(onClick={start("preset")}){Text("New preset")}}}
            if(state.disk.groups.isEmpty()&&state.disk.presets.isEmpty())item {ClippedPanel {Text("Your lighting, together",style=MaterialTheme.typography.titleLarge);Text("Group selected lights by room or save a named combination of power, brightness and color.")}}
            items(state.disk.groups,key={"group:${it.id}"}){g->
                val targets=available.filter {it.key in g.members};var draft by remember(g.id){mutableStateOf<List<LightSetting>>(emptyList())}
                ClippedPanel(Modifier.fillMaxWidth()) {
                    Text(g.name,style=MaterialTheme.typography.titleLarge);Text(g.members.joinToString {label(it)},style=MaterialTheme.typography.bodySmall)
                    Row {TextButton(onClick={start("group",g.id,g.name,g.members)}){Text("Edit")};TextButton(onClick={scope.launch {repo.group(null,g.id)}}){Text("Delete")}}
                    if(targets.size==g.members.size) {
                        SettingComposer(targets,draft){draft=it}
                        Button(enabled=compatibleSettings(targets,draft)&&state.activeCommands.intersect(g.members.toSet()).isEmpty(),onClick={scope.launch {repo.command(g.members,draft)}}){Text("Apply to group")}
                    } else Text("Select all group members in Manage lights to control this group.")
                    CollectionResults(g.members,state,repo)
                }
            }
            items(state.disk.presets,key={"preset:${it.id}"}){p->
                val targets=available.filter {it.key in p.targets}
                ClippedPanel(Modifier.fillMaxWidth()) {
                    Text(p.name,style=MaterialTheme.typography.titleLarge);Text(p.targets.joinToString {label(it)},style=MaterialTheme.typography.bodySmall)
                    Text(p.settings.joinToString {"${it.instance}: ${it.value}"},style=MaterialTheme.typography.bodySmall)
                    val valid=targets.size==p.targets.size&&compatibleSettings(targets,p.settings)
                    Button(enabled=valid&&state.activeCommands.intersect(p.targets.toSet()).isEmpty(),onClick={scope.launch {repo.command(p.targets,p.settings)}}){Text("Apply preset")}
                    if(!valid)Text("Capabilities or selected lights changed. Edit this preset before applying.")
                    Row {TextButton(onClick={start("preset",p.id,p.name,p.targets,p.settings)}){Text("Edit")};TextButton(onClick={scope.launch {repo.preset(null,p.id)}}){Text("Delete")};TextButton(onClick={scope.launch {repo.preset(p.copy(order=(state.disk.presets.minOfOrNull {it.order}?:0)-1))}}){Text("Move first")}}
                    CollectionResults(p.targets,state,repo)
                }
            }
        }
    }
}

@Composable private fun CollectionResults(keys:List<String>,state:LightsState,repo:LightsRepository) {
    val scope=rememberCoroutineScope()
    keys.forEach {key->
        val results=state.disk.outcomes.filter {it.deviceKey==key}.groupBy {it.instance}.values.map {it.last()}
        val label=state.disk.local[key]?.alias?.takeIf {it.isNotBlank()}?:state.disk.devices.firstOrNull {it.key==key}?.deviceName?:"Light"
        results.forEach {r->
            Text("$label · ${r.instance}: ${r.status}",style=MaterialTheme.typography.bodySmall)
            if(r.status in listOf("Failed","Unknown"))TextButton(onClick={scope.launch {repo.refresh(listOf(key),true);repo.command(listOf(key),listOf(LightSetting(state.disk.devices.firstOrNull {it.key==key}?.capability(r.instance)?.type?:return@launch,r.instance,r.desired)))}}){Text("Refresh & retry $label ${r.instance}")}
        }
    }
}

@Composable private fun SettingComposer(devices:List<LightDevice>,values:List<LightSetting>,onChange:(List<LightSetting>)->Unit) {
    fun choose(c:LightCapability,v:JsonElement) {
        val incompatible=if(c.instance=="colorRgb")"colorTemperatureK" else if(c.instance=="colorTemperatureK")"colorRgb" else ""
        onChange(values.filterNot {it.instance==c.instance||it.instance==incompatible}+LightSetting(c.type,c.instance,v))
    }
    Text("Settings to apply",style=MaterialTheme.typography.titleMedium)
    val common=devices.firstOrNull()?.capabilities.orEmpty().filter {c->LightValues.supported(c)&&devices.all {d->d.capabilities.any {it.key==c.key}}}
    common.firstOrNull {it.instance=="powerSwitch"}?.let {c->Row {c.options.forEach {opt->val v=opt["value"]?:return@forEach;if(compatibleSettings(devices,listOf(LightSetting(c.type,c.instance,v))))FilterChip(selected=values.any {it.instance==c.instance&&it.value==v},onClick={choose(c,v)},label={Text(opt["name"]?.jsonPrimitive?.content?:v.toString())})}}}
    common.filter {it.instance in listOf("brightness","colorTemperatureK")}.forEach {c->
        val ranges=devices.mapNotNull {it.capability(c.instance)?.range};val min=ranges.maxOfOrNull {it.first};val max=ranges.minOfOrNull {it.last}
        if(ranges.size==devices.size&&min!=null&&max!=null&&min<=max) {
            var input by remember(c.key,devices.map {it.key}){mutableStateOf("")}
            OutlinedTextField(input,{input=it.filter(Char::isDigit).take(6)},label={Text("${if(c.instance=="brightness")"Brightness %" else "White temperature K"} ($min–$max)")},singleLine=true,modifier=Modifier.fillMaxWidth())
            val v=input.toIntOrNull();val valid=v!=null&&compatibleSettings(devices,listOf(LightSetting(c.type,c.instance,JsonPrimitive(v))))
            TextButton(enabled=valid,onClick={choose(c,JsonPrimitive(v!!))}){Text("Include ${if(c.instance=="brightness")"brightness" else "white temperature"}")}
        }
    }
    common.firstOrNull {it.instance=="colorRgb"}?.let {c->
        var hex by remember {mutableStateOf("")};OutlinedTextField(hex,{hex=it.uppercase().filter {it in "0123456789ABCDEF"}.take(6)},label={Text("Color hex (RRGGBB)")},singleLine=true,modifier=Modifier.fillMaxWidth())
        val rgb=hex.takeIf {it.length==6}?.toIntOrNull(16)
        TextButton(enabled=rgb!=null&&compatibleSettings(devices,listOf(LightSetting(c.type,c.instance,JsonPrimitive(rgb)))),onClick={choose(c,JsonPrimitive(rgb!!))}){Text("Include color")}
    }
    values.forEach {s->TextButton(onClick={onChange(values-s)}){Text("${s.instance}: ${s.value} · remove")}}
    Text("Only settings supported by every selected light can be included. Color replaces white temperature. Group changes apply one light at a time.",style=MaterialTheme.typography.bodySmall)
}
