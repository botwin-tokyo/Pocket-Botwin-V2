package com.pocketbotwin.feature.contacts.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pocketbotwin.core.contracts.SharedContactsService
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.launch

@Composable fun SharedContactsScreen(service: SharedContactsService, onDial: ((String)->Unit)?=null, onEmail: ((String)->Unit)?=null, portrait: @Composable (kotlinx.serialization.json.JsonObject?,String,Boolean)->Unit = {_,_,_->}) {
    val state by service.state.collectAsStateWithLifecycle()
    val scope=rememberCoroutineScope()
    var search by rememberSaveable { mutableStateOf("") }
    var confirmation by remember { mutableStateOf<String?>(null) }
    val draft=state.draft
    LaunchedEffect(service) { service.refresh() }
    BackHandler(draft!=null) { confirmation="discard" }
    Column(Modifier.fillMaxSize().padding(horizontal=16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Text("SHARED CONTACTS",style=MaterialTheme.typography.titleLarge)
        if(state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if(state.cached) Text("Showing the saved catalog. Refresh to check for changes.",style=MaterialTheme.typography.labelSmall)
        state.message?.let { Text(it,style=MaterialTheme.typography.bodySmall) }
        if(state.pending?.state in setOf("prepared","sending","uncertain")) {
            Text("A saved request needs review before another change.")
            Row {
                TextButton(enabled=!state.busy,onClick={scope.launch {service.checkPending()}}) {Text("Check saved request")}
                TextButton(enabled=!state.busy,onClick={confirmation="retry"}) {Text("Retry exact request")}
            }
        }
        if(draft==null) {
            OutlinedTextField(search,{search=it},Modifier.fillMaxWidth(),label={Text("Search shared people")},singleLine=true)
            Row {
                Button(enabled=!state.busy,onClick={scope.launch {service.newDraft()}}) {Text("New contact")}
                TextButton(enabled=!state.busy,onClick={scope.launch {service.refresh()}}) {Text("Refresh")}
                TextButton(enabled=!state.busy,onClick={scope.launch {service.backupStatus()}}) {Text("Backup status")}
            }
            state.backupStatus?.let { Text(it,style=MaterialTheme.typography.bodySmall); TextButton(enabled=!state.busy,onClick={confirmation="backup"}) {Text("Retry Harness backup")} }
            val rows=state.catalog?.contacts.orEmpty().filter { row -> search.isBlank() || (listOf(row.displayName,row.altName,row.subtitle)+row.search).any {it.contains(search,true)} }
            if(!state.busy && rows.isEmpty())Text("No matching shared contacts")
            LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp),contentPadding=PaddingValues(bottom=24.dp)) {
                items(rows,key={it.id}) {row -> OutlinedCard(onClick={scope.launch {service.open(row.id)}},enabled=!state.busy,modifier=Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(12.dp),horizontalArrangement=Arrangement.spacedBy(12.dp)) {portrait(row.portrait,row.displayName,true);Column {Text(row.displayName,style=MaterialTheme.typography.titleMedium); if(row.subtitle.isNotBlank())Text(row.subtitle); Text("Revision ${row.revision}",style=MaterialTheme.typography.labelSmall)}}
                } }
            }
        } else {
            val v=draft.values
            Row {
                TextButton(enabled=!state.busy,onClick={confirmation="discard"}) {Text("Close")}
                Button(enabled=!state.busy && v.validation()==null,onClick={scope.launch {service.save()}}) {Text("Save")}
                if(draft.base!=null) TextButton(enabled=!state.busy,onClick={confirmation="delete"}) {Text("Delete")}
            }
            Text(if(state.draftSaved) "Draft saved on this device" else "Saving draft…",style=MaterialTheme.typography.labelSmall)
            v.validation()?.let {Text(it,style=MaterialTheme.typography.bodySmall)}
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                @Composable fun field(label:String,value:String,change:(String)->SharedContactValues,multiline:Boolean=false) {
                    OutlinedTextField(value,{service.edit(change(it))},Modifier.fillMaxWidth(),enabled=!state.busy,label={Text(label)},singleLine=!multiline,minLines=if(multiline)3 else 1)
                }
                portrait(v.portrait,v.displayName,false)
                field("Display name",v.displayName,{v.copy(displayName=it)})
                field("Alternate name",v.altName,{v.copy(altName=it)})
                field("Subtitle / organization",v.subtitle,{v.copy(subtitle=it)})
                field("Phone",v.phone,{v.copy(phone=it)})
                if(v.phone.isNotBlank() && onDial!=null)TextButton(onClick={onDial(v.phone)}) {Text("Dial")}
                field("Email",v.email,{v.copy(email=it)})
                if(v.email.isNotBlank() && onEmail!=null)TextButton(onClick={onEmail(v.email)}) {Text("Compose email")}
                field("Twitter / X",v.twitter,{v.copy(twitter=it)})
                field("Postal address",v.postalAddress,{v.copy(postalAddress=it)},true)
                field("Notes",v.notes,{v.copy(notes=it)},true)
                field("Ethereum address",v.eth,{v.copy(eth=it)})
                field("Bitcoin address",v.btc,{v.copy(btc=it)})
                field("Solana address",v.sol,{v.copy(sol=it)})
                Spacer(Modifier.height(24.dp))
            }
        }
    }
    confirmation?.let { action -> AlertDialog(onDismissRequest={confirmation=null},title={Text(when(action){"delete"->"Delete shared contact?";"retry"->"Retry saved request?";"backup"->"Retry Contacts backup?";else->"Close contact draft?"})},
        text={Text(when(action){"delete"->"This removes the contact from shared Contacts. Harness backup retains its history and deletion record; this is not remote erasure.";"retry"->"Resend the exact original payload and key? The earlier request may already have succeeded. Check its status first.";"backup"->"Ask the backend to retry pending contact backups?";else->"Unsaved field changes will be discarded. Your shared record will not be changed."})},
        confirmButton={TextButton(enabled=!state.busy,onClick={scope.launch {when(action){"delete"->service.delete();"retry"->service.retryPending();"backup"->service.retryBackup();else->service.discard()};confirmation=null}}) {Text("Confirm")}},
        dismissButton={TextButton(onClick={confirmation=null}) {Text("Cancel")}}) }
}
