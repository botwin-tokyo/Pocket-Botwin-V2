package com.pocketbotwin.feature.transfer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.designsystem.*
import com.pocketbotwin.core.model.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

fun transferTime(value:String):String=runCatching {DateTimeFormatter.ofPattern("MMM d, h:mm a").withZone(ZoneId.systemDefault()).format(Instant.parse(value))}.getOrDefault(value)
fun transferSize(bytes:Long)=when {bytes>=1024*1024->"%.1f MiB".format(bytes/1048576.0);bytes>=1024->"%.1f KiB".format(bytes/1024.0);else->"$bytes B"}
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TransferScreen(state:TransferUiState,selectedId:String?,onSelect:(String)->Unit,onBack:()->Unit,onRefresh:()->Unit,
    onConnection:()->Unit,onOptions:()->Unit,onFile:(String,TransferAttachment,String)->Unit,onLink:(String)->Unit,onDelete:(String)->Unit) {
    var query by rememberSaveable {mutableStateOf("")};var filter by rememberSaveable {mutableStateOf("All")}
    var confirm by remember {mutableStateOf(false)}
    val list=rememberLazyListState()
    val disk=state.disk
    BackHandler(selectedId!=null,onBack=onBack)
    Surface(Modifier.fillMaxSize(),color=PocketTheme.colors.canvas,contentColor=PocketTheme.colors.ink) {
        Column(Modifier.fillMaxSize().padding(horizontal=12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            SectionHeader("TRANSFER",TerminalDestination.Transfer.secondaryLabel(LocalPocketPreferences.current.navigationLabelLanguage),compact=true)
            LazyColumn(state=list,verticalArrangement=Arrangement.spacedBy(12.dp),contentPadding=PaddingValues(bottom=24.dp)) {
                item {
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        if(selectedId!=null)TextButton(onClick=onBack){Text("Inbox")}
                        TextButton(onClick=onConnection){Text("Connection")}
                        TextButton(onClick=onOptions){Text("Options")}
                        if(state.configured)TextButton(onClick=onRefresh,enabled=!state.syncing){Text("Refresh")}
                    }
                    if(state.syncing)LinearProgressIndicator(Modifier.fillMaxWidth())
                    if(disk.syncedAt>0)Text("Last sync "+transferTime(Instant.ofEpochMilli(disk.syncedAt).toString()),style=MaterialTheme.typography.bodySmall)
                    state.message?.let {Text(it,color=PocketTheme.colors.accentStrong)}
                }
                if(!state.configured)item {ClippedPanel(Modifier.fillMaxWidth()) {
                    TerminalDestinationIcon(TerminalDestination.Transfer,Modifier.size(42.dp),PocketTheme.colors.accentStrong)
                    Text("A place for your agents to deliver",style=MaterialTheme.typography.titleLarge)
                    Text("Receive research, PDFs, images, links and logs here. Connect Archive Transfer Hold when its API is ready.")
                    OutlinedButton(onClick=onConnection){Text("Connect Archive")}
                }}
                else if(selectedId==null) {
                    item {OutlinedTextField(query,{query=it},label={Text("Search title or sender")},singleLine=true,modifier=Modifier.fillMaxWidth())}
                    item {FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {listOf("All","Unread","Files","Links","Offline").forEach {name->FilterChip(selected=filter==name,onClick={filter=name},label={Text(name)})}}}
                    val visible=disk.items.filter {item->
                        (item.title.contains(query,true)||item.senderLabel.contains(query,true)) && when(filter){
                            "Unread"->item.id !in disk.opened;"Files"->item.attachmentCount>0;"Links"->item.linkCount>0
                            "Offline"->item.id in disk.details && (item.attachmentCount==0 || disk.downloads.values.count {it.deliveryId==item.id && it.status=="ready"}==item.attachmentCount)
                            else->true}
                    }
                    if(visible.isEmpty())item {ClippedPanel(Modifier.fillMaxWidth()){Text(if(disk.items.isEmpty())"Your inbox is clear" else "No matching transfers",style=MaterialTheme.typography.titleLarge);Text("Background checks are best effort. Open this page or tap Refresh to catch up.")}}
                    var day=""
                    visible.forEach {entry->
                        val nextDay=runCatching {Instant.parse(entry.publishedAt).atZone(ZoneId.systemDefault()).toLocalDate().toString()}.getOrDefault("")
                        if(day!=nextDay){day=nextDay;item(key="date-$day"){Text(nextDay,style=MaterialTheme.typography.labelLarge,color=PocketTheme.colors.inkMuted)}}
                        item(key=entry.id){OutlinedCard(onClick={onSelect(entry.id)},modifier=Modifier.fillMaxWidth()) {Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                            Text(if(entry.id !in disk.opened)"NEW / ${entry.senderLabel}" else entry.senderLabel,style=MaterialTheme.typography.labelMedium,color=PocketTheme.colors.accentStrong)
                            Text(entry.title,style=MaterialTheme.typography.titleLarge)
                            Text(transferTime(entry.publishedAt),style=MaterialTheme.typography.bodySmall)
                            Text("${entry.attachmentCount} files \u00b7 ${entry.linkCount} links \u00b7 ${transferSize(entry.totalBytes)}",style=MaterialTheme.typography.bodySmall)
                            if(entry.id in disk.deletes)Text("Deletion queued",style=MaterialTheme.typography.labelMedium)
                            else if(disk.downloads.values.any {it.deliveryId==entry.id && it.status=="ready"})Text("Files available offline",style=MaterialTheme.typography.labelMedium)
                        }}}
                    }
                }else {
                    val summary=disk.items.firstOrNull {it.id==selectedId};val detail=disk.details[selectedId]
                    if(summary==null)item {Text("This delivery is no longer in your inbox.")}
                    else {
                        item {Text(summary.title,style=MaterialTheme.typography.headlineSmall);Text("${summary.senderLabel} \u00b7 ${transferTime(summary.publishedAt)}");Text("Held until ${transferTime(summary.expiresAt)}. Save a copy to keep it permanently.",style=MaterialTheme.typography.bodySmall)}
                        if(detail==null)item {Text("Details are not available offline yet.");OutlinedButton(onClick={onSelect(selectedId)}){Text("Load details")}}
                        else {
                            if(detail.message.isNotEmpty())item {ClippedPanel(Modifier.fillMaxWidth()){SelectionContainer {Text(detail.message)}}}
                            items(detail.links){link->OutlinedButton(onClick={onLink(link.url)},modifier=Modifier.fillMaxWidth()){Text(link.label.ifBlank {link.url})}}
                            if(detail.attachments.isNotEmpty())item {TextButton(onClick={detail.attachments.forEach {onFile(selectedId,it,"download")}}){Text("Download all")}}
                            items(detail.attachments,key={it.id}) {a->
                                val download=disk.downloads[TransferRules.downloadKey(selectedId,a.id)]
                                ClippedPanel(Modifier.fillMaxWidth()) {
                                    Text(a.filename,style=MaterialTheme.typography.titleMedium)
                                    Text("${a.mediaType} \u00b7 ${transferSize(a.byteLength)}",style=MaterialTheme.typography.bodySmall)
                                    Text(when(download?.status){"ready"->"Available offline";"queued"->"Queued";"downloading"->"Downloading ${transferSize(download.bytes)}";"paused"->"Paused";"failed"->download.message ?: "Download failed";else->"On Archive"})
                                    FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                                        if(download?.status=="ready") {
                                            listOf("Preview" to "preview","Open with" to "open","Save a copy" to "save","Share" to "share","Remove download" to "remove").forEach {(label,action)->TextButton(onClick={onFile(selectedId,a,action)}){Text(label)}}
                                        }else if(download?.status in setOf("queued","downloading"))TextButton(onClick={onFile(selectedId,a,"pause")}){Text("Pause")}
                                        else OutlinedButton(onClick={onFile(selectedId,a,"download")}){Text(if(download==null)"Download" else "Resume / retry")}
                                    }
                                }
                            }
                        }
                        item {OutlinedButton(onClick={confirm=true},enabled=selectedId !in disk.deletes){Text(if(selectedId in disk.deletes)"Deletion queued" else "Delete delivery")}}
                    }
                }
            }
        }
    }
    if(confirm && selectedId!=null)AlertDialog(onDismissRequest={confirm=false},title={Text("Delete this delivery?")},text={Text("This removes it from Archive and synced inboxes. Files you saved outside the app remain untouched.")},confirmButton={TextButton(onClick={confirm=false;onDelete(selectedId)}){Text("Delete")}},dismissButton={TextButton(onClick={confirm=false}){Text("Cancel")}})
}
