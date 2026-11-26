package com.pocketbotwin.feature.lights

import androidx.activity.compose.BackHandler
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.pocketbotwin.core.contracts.LightsRepository
import com.pocketbotwin.core.designsystem.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

@OptIn(FlowPreview::class)
@Composable fun LightsScreen(repository:LightsRepository,startConnection:Boolean=false,onBack:(()->Unit)?=null) {
    val state by repository.state.collectAsStateWithLifecycle();val scope=rememberCoroutineScope()
    var page by rememberSaveable {mutableStateOf(if(startConnection)"connection" else "home")}
    var selected by rememberSaveable {mutableStateOf<String?>(null)}
    var query by rememberSaveable {mutableStateOf("")};var filter by rememberSaveable {mutableStateOf("All")}
    val list=rememberLazyListState();val lifecycle=LocalLifecycleOwner.current.lifecycle
    val visible by remember {derivedStateOf {list.layoutInfo.visibleItemsInfo.mapNotNull {(it.key as? String)?.takeIf {it.startsWith("device:")}?.removePrefix("device:")}}}
    val currentKeys by rememberUpdatedState(if(selected!=null)listOf(selected!!) else if(page in listOf("home","manage"))visible else emptyList())
    LaunchedEffect(repository,lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            try {
                repository.discover()
                launch {snapshotFlow {currentKeys}.distinctUntilChanged().debounce(350).collect {repository.refresh(it)}}
                while(isActive){delay(60_000);repository.refresh(currentKeys)}
            }finally {repository.leave()}
        }
    }
    DisposableEffect(repository){onDispose {repository.leave()}}
    fun back(){if(selected!=null)selected=null else if(page!="home"){if(startConnection && onBack!=null)onBack() else page="home"}else onBack?.invoke()}
    BackHandler(selected!=null || page!="home"){back()}
    if(page=="connection") {LightsConnection(repository,state,::back);return}
    if(page=="collections") {LightCollections(state,repository){page="home"};return}
    val devices=state.disk.devices
    if(selected!=null) {
        val d=devices.firstOrNull {it.key==selected}
        if(d!=null) {
            LightDetail(d,state,repository){selected=null}
            return
        }
    }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal=12.dp).testTag("lights-list"),state=list,verticalArrangement=Arrangement.spacedBy(12.dp),contentPadding=PaddingValues(bottom=24.dp)) {
        item {SectionHeader(if(page=="manage")"MANAGE LIGHTS" else "LIGHTS",TerminalDestination.Lights.secondaryLabel(LocalPocketPreferences.current.navigationLabelLanguage),compact=true)}
        item {Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text(state.message,style=MaterialTheme.typography.bodySmall,color=PocketTheme.colors.inkMuted)
            if(state.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                item {OutlinedButton(onClick={page=if(page=="manage")"home" else "manage";scope.launch {repository.discover(true)}}){Text(if(page=="manage")"Done" else "Add / Discover lights")}}
                item {TextButton(onClick={page="connection"}){Text("Connection")}}
                item {TextButton(onClick={scope.launch {repository.refresh(currentKeys,true)}}){Text("Refresh state")}}
            }
            OutlinedButton(onClick={page="collections"},modifier=Modifier.fillMaxWidth()){Text("Groups & presets")}
            if(!state.configured)ClippedPanel {Text("Connect your Govee account",style=MaterialTheme.typography.titleLarge);Text("Enter your Govee Developer API key to discover lights. New lights are first set up in Govee Home.");Button(onClick={page="connection"}){Text("Set up connection")}}
            OutlinedTextField(query,{query=it},Modifier.fillMaxWidth(),singleLine=true,label={Text("Find a light")})
            if(page=="manage")Text("Select lights to show in Pocket Botwin. Hiding a light does not unpair it from Govee.",style=MaterialTheme.typography.bodySmall)
            else LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {items(listOf("All","Favorites")+state.disk.local.values.map {it.room}.filter {it.isNotBlank()}.distinct().sorted()){f->FilterChip(selected=filter==f,onClick={filter=f},label={Text(f)})}}
        }}
        val shown=devices.filter {d->val l=state.disk.local[d.key]?:LightLocal();(page=="manage"||l.selected)&&(query.isBlank()||"${d.deviceName} ${l.alias} ${d.sku}".contains(query,true))&&(page=="manage"||filter=="All"||filter=="Favorites"&&l.favorite||l.room==filter)}.sortedBy {state.disk.local[it.key]?.order?:0}
        if(shown.isEmpty())item {ClippedPanel {Text(if(page=="manage")"No lights discovered yet" else "Your lights will appear here",style=MaterialTheme.typography.titleLarge);Text("Use Add / Discover lights after setup. Compatible new models use their own supported controls.")}}
        items(shown,key={"device:${it.key}"}) {d->
            val l=state.disk.local[d.key]?:LightLocal()
            if(page=="manage")ManageLight(d,l,state.disk.local.values.minOfOrNull {it.order}?:0){scope.launch {repository.local(d.key,it)}}
            else LightCard(d,state,false,{selected=d.key},{scope.launch {repository.local(d.key,l.copy(favorite=!l.favorite))}})
        }
    }
}

@Composable internal fun LightCard(d:LightDevice,state:LightsState,detail:Boolean=false,onOpen:()->Unit,onFavorite:()->Unit) {
    val local=state.disk.local[d.key]?:LightLocal();val o=state.disk.observations[d.key]
    val fresh=o!=null && System.currentTimeMillis()-o.observedAt<90_000 && o.online==true
    val power=when(o?.number("powerSwitch")){1->"On";0->"Off";else->"Unknown"}
    val rgb=o?.number("colorRgb")
    ClippedPanel(Modifier.fillMaxWidth(),onClick=if(detail)null else onOpen) {
        Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            val swatch=if((o?.number("colorTemperatureK")?:0)>0)Color.White else rgb?.let {Color(0xFF000000L or it.toLong())}?:PocketTheme.colors.accent
            Canvas(Modifier.size(42.dp)){drawCircle(swatch)}
            Column(Modifier.weight(1f)) {Text(local.alias.ifBlank {d.deviceName.ifBlank {d.sku}},style=MaterialTheme.typography.titleLarge);Text("${d.sku}${local.room.takeIf {it.isNotBlank()}?.let {" • $it"}.orEmpty()}",style=MaterialTheme.typography.labelSmall)}
        }
        Text("${if(fresh)"Reported" else "Last known"}: $power${o?.number("brightness")?.let {" • $it%"}.orEmpty()}",style=MaterialTheme.typography.titleMedium)
        Text(when {local.missing->"Not in latest discovery";o?.online==false->"Device offline • historical values";o==null->"State not read yet";!fresh->"State may be stale";else->"${o.source.label()} connected"},style=MaterialTheme.typography.bodySmall,color=PocketTheme.colors.inkMuted)
        if(o!=null)Text("Checked ${java.time.Instant.ofEpochMilli(o.observedAt).atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("MMM d, h:mm a"))}",style=MaterialTheme.typography.labelSmall)
        state.disk.outcomes.lastOrNull {it.deviceKey==d.key}?.let {Text("${it.route.label()} / ${it.instance}: ${it.status}${it.message.takeIf {it.isNotBlank()}?.let {" • $it"}.orEmpty()}",style=MaterialTheme.typography.bodySmall)}
        if(!detail)Row {TextButton(onClick=onOpen){Text("Controls")};TextButton(onClick=onFavorite){Text(if(local.favorite)"Favorited" else "Favorite")}}
    }
}

@Composable private fun ManageLight(d:LightDevice,local:LightLocal,firstOrder:Int,onSave:(LightLocal)->Unit) {
    var edit by remember {mutableStateOf(false)}
    var alias by remember(local.alias){mutableStateOf(local.alias)};var room by remember(local.room){mutableStateOf(local.room)}
    ClippedPanel(Modifier.fillMaxWidth()) {
        Row {Column(Modifier.weight(1f)){Text(d.deviceName.ifBlank {d.sku},style=MaterialTheme.typography.titleLarge);Text(d.sku,style=MaterialTheme.typography.labelSmall)};Switch(checked=local.selected,onCheckedChange={onSave(local.copy(selected=it))},modifier=Modifier.semantics {contentDescription="Show ${d.deviceName.ifBlank {d.sku}} in Pocket Botwin"})}
        Text(if(local.missing)"Not in latest discovery • saved locally" else "${d.capabilities.count {LightValues.supported(it)}} supported control types",style=MaterialTheme.typography.bodySmall)
        TextButton(onClick={edit=!edit}){Text("Name & room")}
        TextButton(onClick={onSave(local.copy(order=firstOrder-1))}){Text("Move first")}
        if(edit){OutlinedTextField(alias,{alias=it.take(100)},label={Text("Local nickname")},modifier=Modifier.fillMaxWidth());OutlinedTextField(room,{room=it.take(60)},label={Text("Room")},modifier=Modifier.fillMaxWidth());Button(onClick={onSave(local.copy(alias=alias.trim(),room=room.trim()));edit=false}){Text("Save")}}
    }
}
