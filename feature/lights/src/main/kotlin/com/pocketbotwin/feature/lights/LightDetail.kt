package com.pocketbotwin.feature.lights

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.contracts.LightsRepository
import com.pocketbotwin.core.designsystem.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*

@Composable internal fun LightDetail(d:LightDevice,state:LightsState,repo:LightsRepository,onBack:()->Unit) {
    var scenes by remember(d.key){mutableStateOf(false)}
    androidx.activity.compose.BackHandler(scenes){scenes=false}
    if(scenes){LightScenes(d,state,repo){scenes=false};return}
    val scope=rememberCoroutineScope();val o=state.disk.observations[d.key]
    val local=state.disk.local[d.key]?:LightLocal()
    val binding=state.disk.bindings.firstOrNull {it.deviceKey==d.key&&it.route==LightRoute.BLUETOOTH}
    val localOnly=local.route==LightRoute.BLUETOOTH
    val controls=if(localOnly)d.copy(capabilities=binding?.capabilities.orEmpty()) else d
    val enabled=!state.broken&&(local.route!=LightRoute.CLOUD&&binding!=null || state.configured&&!state.disk.authBlocked&&o?.online!=false)
    fun send(c:LightCapability,v:JsonElement){scope.launch {repo.command(listOf(d.key),listOf(LightSetting(c.type,c.instance,v)))}}
    LazyColumn(Modifier.fillMaxSize().padding(horizontal=12.dp).testTag("light-detail"),verticalArrangement=Arrangement.spacedBy(12.dp),contentPadding=PaddingValues(bottom=24.dp)) {
        item {Row {TextButton(onClick=onBack){Text("Back to lights")};TextButton(onClick={scope.launch {repo.refresh(listOf(d.key),true)}}){Text("Refresh state")}}}
        item {LightCard(d,state,true,{},{})}
        item {LightConnectionOptions(d,state,repo)}
        if(d.key in state.activeCommands)item {LinearProgressIndicator(Modifier.fillMaxWidth())}
        item {Text(state.message,style=MaterialTheme.typography.bodySmall,color=PocketTheme.colors.inkMuted)}
        controls.capability("powerSwitch")?.takeIf {LightValues.supported(it)}?.let {c->item {
            ClippedPanel(Modifier.fillMaxWidth()) {
                Text("POWER",style=MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    c.options.forEach {opt->val v=opt["value"]?:return@forEach;val label=opt["name"]?.jsonPrimitive?.content?:v.toString()
                        Button(onClick={send(c,v)},enabled=enabled,modifier=Modifier.weight(1f)){Text(label.replaceFirstChar {it.uppercase()})}
                    }
                }
            }
        }}
        controls.capability("brightness")?.takeIf {LightValues.supported(it)&&it.range!=null}?.let {c->item {LightRange("Brightness",c,o?.number(c.instance),"%",enabled){send(c,JsonPrimitive(it))}}}
        controls.capability("colorTemperatureK")?.takeIf {LightValues.supported(it)&&it.range!=null}?.let {c->item {LightRange("White temperature",c,o?.number(c.instance),"K",enabled){send(c,JsonPrimitive(it))}}}
        controls.capability("colorRgb")?.takeIf {LightValues.supported(it)}?.let {c->item {LightColor(o?.number("colorRgb")?.takeIf {(o.number("colorTemperatureK")?:0)==0},enabled){send(c,JsonPrimitive(it))}}}
        if(controls.capabilities.any {it.instance in listOf("lightScene","diyScene","snapshot")&&LightValues.supported(it)})item {OutlinedButton(onClick={scenes=true},modifier=Modifier.fillMaxWidth()){Text("Browse scenes")}}
        controls.capabilities.filter {segmentFields(it)!=null}.forEach {c->item {SegmentControl(c,enabled){send(c,it)}}}
        if(controls.capabilities.none {LightValues.supported(it)})item {Text("No supported controls were exposed for this light. You can still keep it in your device list.")}
    }
}

@Composable internal fun LightRange(label:String,c:LightCapability,reported:Int?,unit:String,enabled:Boolean,onApply:(Int)->Unit) {
    val range=c.range?:return;val step=(c.parameters["range"]?.jsonObject?.get("precision") as? JsonPrimitive)?.intOrNull?.coerceAtLeast(1)?:1
    val current=reported?.takeIf {it in range}
    var dragging by remember {mutableStateOf(false)};var value by remember(c.key){mutableFloatStateOf((current?:range.first).toFloat())}
    var exact by remember(c.key){mutableStateOf("")}
    LaunchedEffect(current){if(!dragging&&current!=null)value=current.toFloat()}
    fun snapped()=(range.first+((value-range.first)/step).toInt()*step).coerceIn(range)
    ClippedPanel(Modifier.fillMaxWidth()) {
        Text(label.uppercase(),style=MaterialTheme.typography.labelLarge)
        Text("${snapped()} $unit${if(current==null)" • preview, current value unavailable" else ""}",style=MaterialTheme.typography.headlineSmall)
        if(range.first<range.last)Slider(value=value,onValueChange={dragging=true;value=it},onValueChangeFinished={dragging=false;onApply(snapped())},valueRange=range.first.toFloat()..range.last.toFloat(),enabled=enabled,modifier=Modifier.semantics {contentDescription=label})
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            TextButton(enabled=enabled&&value>range.first,onClick={value=(snapped()-step).coerceIn(range).toFloat();onApply(snapped())}){Text("− $step")}
            Text("${range.first}–${range.last} $unit",style=MaterialTheme.typography.labelSmall)
            TextButton(enabled=enabled&&value<range.last,onClick={value=(snapped()+step).coerceIn(range).toFloat();onApply(snapped())}){Text("+ $step")}
        }
        OutlinedTextField(exact,{exact=it.filter(Char::isDigit).take(8)},label={Text("Exact $label ($unit)")},singleLine=true,keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(keyboardType=androidx.compose.ui.text.input.KeyboardType.Number),modifier=Modifier.fillMaxWidth())
        val number=exact.toIntOrNull();val valid=number!=null&&runCatching {LightValues.validate(c,JsonPrimitive(number))}.isSuccess
        TextButton(enabled=enabled&&valid,onClick={value=number!!.toFloat();onApply(number);exact=""}){Text("Set $label")}
    }
}

@Composable internal fun LightColor(reported:Int?,enabled:Boolean,onApply:(Int)->Unit) {
    var value by rememberSaveable {mutableIntStateOf(reported?:0xFFFFFF)};var hex by rememberSaveable {mutableStateOf("%06X".format(value))}
    LaunchedEffect(reported){if(reported!=null){value=reported;hex="%06X".format(value)}}
    ClippedPanel(Modifier.fillMaxWidth()) {
        Text("COLOR",style=MaterialTheme.typography.labelLarge)
        if(reported==null)Text("Color preview · no active RGB value reported",style=MaterialTheme.typography.bodySmall)
        Canvas(Modifier.fillMaxWidth().height(52.dp).semantics {contentDescription="Color preview #$hex"}){drawRect(Color(0xFF000000L or value.toLong()))}
        LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {items(listOf("Red" to 0xFF0000,"Green" to 0x00FF00,"Blue" to 0x0000FF,"Purple" to 0xAA00FF,"Warm" to 0xFFAA55,"White" to 0xFFFFFF)){(name,rgb)->OutlinedButton(onClick={value=rgb;hex="%06X".format(rgb)},enabled=enabled){Text(name)}}}
        listOf("Red" to 16,"Green" to 8,"Blue" to 0).forEach {(name,shift)->
            Text("$name ${(value shr shift) and 255}",style=MaterialTheme.typography.labelMedium)
            Slider(value=((value shr shift) and 255).toFloat(),onValueChange={v->value=(value and (255 shl shift).inv()) or (v.toInt() shl shift);hex="%06X".format(value)},valueRange=0f..255f,enabled=enabled,modifier=Modifier.semantics {contentDescription=name})
        }
        OutlinedTextField(hex,{hex=it.uppercase().filter {c->c in "0123456789ABCDEF"}.take(6);if(hex.length==6)value=hex.toInt(16)},singleLine=true,label={Text("RGB hex")},modifier=Modifier.fillMaxWidth())
        Button(onClick={onApply(value)},enabled=enabled&&hex.length==6){Text("Apply color")}
        Text("Color and white temperature are separate modes. Changing one replaces the other.",style=MaterialTheme.typography.bodySmall)
    }
}
