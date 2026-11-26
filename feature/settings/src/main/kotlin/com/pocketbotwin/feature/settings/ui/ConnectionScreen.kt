package com.pocketbotwin.feature.settings.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.designsystem.*
import com.pocketbotwin.core.model.*
import java.time.Instant
import kotlinx.coroutines.launch

/** Secret text is never rememberSaveable, exported, logged, or supplied to a ViewModel state. */
@Composable
fun ConnectionScreen(
    profiles: List<ConnectionProfile>,
    activeProfileId: ConnectionId?,
    onSelectProfile: (ConnectionId?) -> Unit,
    onTest: suspend (ConnectionProfile,String) -> Outcome<CapabilitySnapshot>,
    onSave: suspend (ConnectionProfile,String) -> Outcome<Unit>,
    onDelete: suspend (ConnectionProfile) -> Outcome<Unit>,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenHistory:((ConnectionProfile)->Unit)? = null,
    onTestDirectCapability:(suspend (ConnectionId,Boolean)->Outcome<CapabilitySnapshot>)? = null,
    onPrepareDirectTool:((ConnectionProfile)->Unit)? = null,
) {
    val scope=rememberCoroutineScope()
    var draftId by rememberSaveable { mutableStateOf(java.util.UUID.randomUUID().toString()) }
    var selected by remember { mutableStateOf<ConnectionProfile?>(null) }
    var mode by rememberSaveable { mutableStateOf(ConnectionMode.HERMES) }
    var label by rememberSaveable { mutableStateOf("") }
    var endpoint by rememberSaveable { mutableStateOf("") }
    var model by rememberSaveable { mutableStateOf("") }
    var remoteProfile by rememberSaveable { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<CapabilitySnapshot?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var deletion by remember { mutableStateOf<ConnectionProfile?>(null) }
    fun resetTest() { result=null;message=null }
    fun draft():ConnectionProfile? {
        val valid=EndpointPolicy.validate(endpoint,if(mode==ConnectionMode.HERMES || mode==ConnectionMode.DOTS) remoteProfile.ifBlank { null } else null)
        if(valid !is ValidationResult.Valid || label.isBlank() || (mode==ConnectionMode.DIRECT && model.isBlank())) return null
        return ConnectionProfile(selected?.id ?: ConnectionId(draftId),label.trim(),mode,valid.value,ModelConfig(when(mode) { ConnectionMode.DOTS -> "agent-dots-v1"; ConnectionMode.HERMES -> "hermes-api-v1"; ConnectionMode.COMPANION -> "agent-companion-v1"; ConnectionMode.DIRECT -> "openai-chat-completions-v1" },(if(mode==ConnectionMode.DIRECT) model.ifBlank { null } else null)),selected?.secretRef,selected?.revision ?: 0)
    }
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        TextButton(onClick=onBack) { Text("Back to settings") }
        SectionHeader("CONNECTION","Phone interface · PC execution")
        ClippedPanel {
            Text("Local only is always available",style=MaterialTheme.typography.titleMedium)
            Text("Changing the selected profile affects new conversations. Existing runs stay bound to their original server and session.")
            TextButton(onClick={onSelectProfile(null)}) { Text(if(activeProfileId==null) "Local only · selected" else "Use local only") }
        }
        profiles.forEach { p -> ClippedPanel(Modifier.fillMaxWidth()) {
            Text(p.displayLabel,style=MaterialTheme.typography.titleMedium)
            Text("${p.mode} · ${p.endpointIdentity.origin}${p.endpointIdentity.pathScope}",style=MaterialTheme.typography.bodySmall)
            if(p.mode==ConnectionMode.HERMES && onOpenHistory!=null)TextButton(onClick={onOpenHistory(p)}){Text("Browse native session history")}
            if(p.mode==ConnectionMode.DIRECT) {
                Text("Direct context includes at most 20 messages and 24,000 UTF-8 bytes; older complete messages are omitted. Notes/contacts are never enumerated implicitly.",style=MaterialTheme.typography.bodySmall)
                Text("Optional tests send only a small synthetic prompt and may incur usage. Tool-schema tests execute no local tool.",style=MaterialTheme.typography.bodySmall)
                Row {
                    listOf(false to "Test streaming",true to "Test tool schema").forEach { (tools,title)->TextButton(enabled=!busy && onTestDirectCapability!=null,onClick={busy=true;scope.launchSafely({busy=false;message=it}) {
                        when(val tested=onTestDirectCapability!!(p.id,tools)){is Outcome.Success->{result=tested.value;message="$title passed"};is Outcome.Failure->message=tested.error.userMessage;is Outcome.Unsupported->message=tested.reason};busy=false
                    }}){Text(title)} }
                }
                if(onPrepareDirectTool!=null)TextButton(onClick={onPrepareDirectTool(p)}){Text("Prepare exact local Note tool")}
            }
            Text("Saved configuration · re-test to verify availability",style=MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                TextButton(onClick={onSelectProfile(p.id)}) { Text(if(activeProfileId==p.id) "Selected" else "Select") }
                TextButton(onClick={selected=p;mode=p.mode;label=p.displayLabel;endpoint=p.endpointIdentity.origin+p.endpointIdentity.pathScope;model=p.modelConfig.model.orEmpty();remoteProfile=p.endpointIdentity.remoteProfile.orEmpty();secret="";resetTest()}) { Text("Edit") }
                TextButton(onClick={deletion=p}) { Text("Remove") }
            }
        } }
        ClippedPanel(Modifier.fillMaxWidth()) {
            Text(if(selected==null) "ADD PROFILE" else "EDIT PROFILE",style=MaterialTheme.typography.titleMedium)
            ConnectionMode.entries.forEach { m -> Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) { RadioButton(mode==m,{mode=m;secret="";resetTest()});Text(when(m) { ConnectionMode.DOTS -> "Agent Dots"; ConnectionMode.HERMES -> "Hermes PC"; ConnectionMode.COMPANION -> "Agent companion (shared conversations)"; ConnectionMode.DIRECT -> "Direct provider" }) } }
            TerminalTextField(label,{label=it;resetTest()},label="Display label",modifier=Modifier.fillMaxWidth())
            TerminalTextField(endpoint,{endpoint=it;secret="";resetTest()},label="HTTPS base endpoint",modifier=Modifier.fillMaxWidth())
            if(mode==ConnectionMode.COMPANION) Text("Use the companion HTTPS origin and app bearer key. Home History will show conversations shared across devices. The companion handles Hermes execution and memory capture.")
            if(mode==ConnectionMode.DIRECT) TerminalTextField(model,{model=it;resetTest()},label="Model ID",modifier=Modifier.fillMaxWidth())
            if(mode==ConnectionMode.DOTS) TerminalTextField(remoteProfile,{remoteProfile=it;secret="";resetTest()},label="Dot ID",modifier=Modifier.fillMaxWidth())
            if(mode==ConnectionMode.HERMES) TerminalTextField(remoteProfile,{remoteProfile=it;secret="";resetTest()},label="Operator-provided profile (optional)",modifier=Modifier.fillMaxWidth())
            OutlinedTextField(secret,{secret=it;resetTest()},label={Text(if(selected?.secretRef!=null) "New credential (blank keeps bound key)" else "Credential (optional)")},visualTransformation=PasswordVisualTransformation(),singleLine=true,modifier=Modifier.fillMaxWidth())
            Text("Credentials are encrypted locally and bound to the exact destination. Editing a destination clears the old binding. A Hermes bearer may grant broad access to that PC profile's tools.",style=MaterialTheme.typography.bodySmall)
            Text("Test uses these unsaved values. Direct tests send a short verification prompt and may incur provider usage. No personal records are included.",style=MaterialTheme.typography.bodySmall)
            Button(enabled=!busy && draft()!=null,onClick={ val p=draft() ?: return@Button; busy=true;message=null;scope.launchSafely({busy=false;message=it}) { when(val test=onTest(p,secret)) { is Outcome.Success -> {result=test.value;message="Test completed for these unsaved values"}; is Outcome.Failure -> message=test.error.userMessage; is Outcome.Unsupported -> message=test.reason };busy=false } }) { Text(if(busy) "Testing…" else "Test connection") }
            result?.let { snapshot ->
                Text("Checked ${Instant.ofEpochMilli(snapshot.checkedAtEpochMillis)}",style=MaterialTheme.typography.bodySmall)
                Capability.entries.forEach { capability -> val flag=snapshot.flags[capability]; Text("${capability.name.replace('_',' ')} · ${when { flag?.available==true && flag.evidence==CapabilityEvidence.VERIFIED -> "Verified";flag?.available==true -> "Declared; not verified";else -> "Unavailable" }}${flag?.reason?.let { ": $it" }.orEmpty()}",style=MaterialTheme.typography.bodySmall) }
            }
            message?.let { Text(it,style=MaterialTheme.typography.bodyMedium) }
            Row { TextButton(onClick={selected=null;draftId=java.util.UUID.randomUUID().toString();label="";endpoint="";model="";remoteProfile="";secret="";resetTest()}) { Text("Cancel") }
                Button(enabled=!busy && draft()!=null,onClick={val p=draft() ?: return@Button;busy=true;scope.launchSafely({busy=false;message=it}) {when(val saved=onSave(p,secret)) {is Outcome.Success->{message="Profile saved. Availability is verified separately.";secret="";selected=null};is Outcome.Failure->message=saved.error.userMessage;is Outcome.Unsupported->message=saved.reason};busy=false}}) { Text("Save profile") } }
        }
        Spacer(Modifier.height(24.dp))
    }
    deletion?.let { p -> ConfirmationSheet("Remove ${p.displayLabel}?","Deletes this device's saved profile and credential. It does not revoke the credential at the provider or delete remote sessions.",onConfirm={scope.launchSafely({message=it}) { when(val result=onDelete(p)){is Outcome.Success->deletion=null;is Outcome.Failure->{message=result.error.userMessage;deletion=null};is Outcome.Unsupported->{message=result.reason;deletion=null}} }},onDismiss={deletion=null},confirmLabel="Remove locally",destructive=true) }
}
private fun kotlinx.coroutines.CoroutineScope.launchSafely(onError:(String)->Unit,block:suspend ()->Unit)=launch { try {block()} catch(e:kotlinx.coroutines.CancellationException){throw e} catch(_:Exception){onError("The connection operation failed. Local records are still available.")} }
