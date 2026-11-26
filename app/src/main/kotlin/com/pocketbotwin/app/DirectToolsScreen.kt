package com.pocketbotwin.app
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.designsystem.*
import kotlinx.coroutines.launch
@Composable fun DirectToolsScreen(root:AppCompositionRoot,profile:ConnectionProfile,onBack:()->Unit,onStaged:()->Unit) {
    var title by rememberSaveable {mutableStateOf("")};var body by rememberSaveable {mutableStateOf("")};var message by remember {mutableStateOf<String?>(null)};var busy by remember {mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        TextButton(onClick=onBack){Text("Back to connections")};SectionHeader("PREPARE LOCAL TOOL","Exact new Note · next explicit turn")
        Text("This prepares one exact local Note for the current conversation. The model can request its opaque selection ID, then you approve or deny the displayed content. Only the saved receipt status and record ID return to ${profile.endpointIdentity.origin}. Expires in 10 minutes; never sent automatically.")
        TerminalTextField(title,{title=it},label="Exact Note title",modifier=Modifier.fillMaxWidth())
        TerminalTextField(body,{body=it},label="Exact Note body (max 12,000 characters)",modifier=Modifier.fillMaxWidth(),minLines=5,maxLines=12)
        Button(enabled=!busy && title.isNotBlank() && body.length<=12_000,onClick={busy=true;scope.launch {try {
            val conversation=root.home.restoreOrCreate()
            if(conversation.readOnly || (conversation.connectionId!=null && conversation.connectionId!=profile.id))message="Open or create an editable conversation for this direct profile first"
            else when(val result=root.directTools.stage(profile,conversation.id,title,body)){is Outcome.Success->onStaged();is Outcome.Failure->message=result.error.userMessage;is Outcome.Unsupported->message=result.reason}
        }catch(c:kotlinx.coroutines.CancellationException){throw c}catch(_:Exception){message="Could not persist the tool selection; nothing was executed"}finally{busy=false}}}){Text("Prepare for next message")}
        TextButton(onClick={scope.launch {root.directTools.clearUnsent();message="Unsent preparations cleared; receipts are retained"}},enabled=!busy){Text("Clear unsent preparations")}
        message?.let {Text(it)}
    }
}
