package com.pocketbotwin.app
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pocketbotwin.adapter.hermes.HermesSession
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.designsystem.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
@Composable fun HermesHistoryScreen(controller:ConnectionController,profile:ConnectionProfile,onBack:()->Unit,onImported:()->Unit) {
    var sessions by remember {mutableStateOf<List<HermesSession>>(emptyList())};var busy by remember {mutableStateOf(false)};var message by remember {mutableStateOf<String?>(null)}
    val scope=rememberCoroutineScope()
    fun load(){busy=true;scope.launch {try {when(val result=controller.listHermesSessions(profile.id)){is Outcome.Success->sessions=result.value;is Outcome.Failure->message=result.error.userMessage;is Outcome.Unsupported->message=result.reason}}catch(c:CancellationException){throw c}catch(_:Exception){message="Session history could not be read"}finally{busy=false}}}
    LaunchedEffect(profile.id){load()}
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        TextButton(onClick=onBack){Text("Back to connections")};SectionHeader("HERMES HISTORY","Read-only native session projections")
        Text("${profile.endpointIdentity.origin}${profile.endpointIdentity.pathScope} · ${profile.endpointIdentity.remoteProfile ?: "default"}")
        Text("Import copies this session's user and assistant text into a separate read-only conversation. It never replays tools or pending runs. Existing local conversations are not matched by text.")
        TextButton(onClick=::load,enabled=!busy){Text("Refresh sessions")}
        message?.let {Text(it)}
        sessions.forEach {session->ClippedPanel(Modifier.fillMaxWidth()) {
            Text(session.title ?: session.id);Text(session.id,style=MaterialTheme.typography.bodySmall)
            Button(enabled=!busy,onClick={busy=true;scope.launch {try {when(val result=controller.importHermesHistory(profile.id,session.id)){is Outcome.Success->onImported();is Outcome.Failure->message=result.error.userMessage;is Outcome.Unsupported->message=result.reason}}catch(c:CancellationException){throw c}catch(_:Exception){message="Import paused safely; try again to resume"}finally{busy=false}}}){Text("Import read-only history")}
        }}
        if(!busy && sessions.isEmpty())Text("No sessions in this bounded first page")
    }
}
