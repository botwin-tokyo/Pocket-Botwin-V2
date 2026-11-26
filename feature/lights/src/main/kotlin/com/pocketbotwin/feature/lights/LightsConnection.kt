package com.pocketbotwin.feature.lights

import android.app.Activity
import android.content.ContextWrapper
import android.content.Intent
import androidx.core.net.toUri
import android.view.WindowManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.contracts.LightsRepository
import com.pocketbotwin.core.model.LightsState
import com.pocketbotwin.core.designsystem.*
import kotlinx.coroutines.launch

@Composable internal fun LightsConnection(repo:LightsRepository,state:LightsState,onBack:()->Unit) {
    val context=LocalContext.current;val scope=rememberCoroutineScope();var key by remember {mutableStateOf("")};var disconnect by remember {mutableStateOf(false)}
    DisposableEffect(context) {
        var c=context;while(c is ContextWrapper && c !is Activity)c=c.baseContext
        val window=(c as? Activity)?.window;val had=window?.attributes?.flags?.and(WindowManager.LayoutParams.FLAG_SECURE)!=0
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose {key="";if(!had)window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)}
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        TextButton(onClick=onBack){Text("Back to lights")}
        SectionHeader("GOVEE CONNECTION",compact=true)
        Text("Use your Govee Developer API key. Your Govee password is not needed. Cloud controls require internet; Govee Home need not stay open.")
        ClippedPanel(Modifier.fillMaxWidth()) {
            Text("CONTROL FROM ANYWHERE",style=MaterialTheme.typography.labelLarge)
            Text("Cloud works over cellular data or Wi-Fi, including away from home. Your lights must stay powered and connected to home internet.")
        }
        Text(state.message,style=MaterialTheme.typography.bodySmall)
        if(state.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        OutlinedTextField(key,{key=it.take(8192)},Modifier.fillMaxWidth(),label={Text("Govee API key")},singleLine=true,visualTransformation=PasswordVisualTransformation(),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password,autoCorrectEnabled=false))
        Button(enabled=key.isNotBlank()&&!state.busy,onClick={val input=key;key="";scope.launch {repo.configure(input)}}){Text(if(state.configured)"Test & replace connection" else "Test & connect")}
        Text("Replacing the key creates a separate local account cache. Re-select lights after connecting. Keys are encrypted on this device.",style=MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick={runCatching {context.startActivity(Intent(Intent.ACTION_VIEW,"https://developer.govee.com/reference/apply-you-govee-api-key".toUri()))}}){Text("How to request an API key")}
        OutlinedButton(onClick={context.packageManager.getLaunchIntentForPackage("com.govee.home")?.let {context.startActivity(it)}}){Text("Open Govee Home")}
        if(state.configured)TextButton(onClick={disconnect=true},enabled=!state.busy){Text("Disconnect Govee")}
        Text("Future lights: set them up in Govee Home, then use Add / Discover lights here. Controls depend on the capabilities exposed for that device.",style=MaterialTheme.typography.bodyMedium)
    }
    if(disconnect)AlertDialog(onDismissRequest={disconnect=false},title={Text("Disconnect Govee?")},text={Text("Removes the cloud key and cancels unsent actions. Verified nearby connections remain available. Lights remain paired with Govee.")},confirmButton={TextButton(onClick={disconnect=false;scope.launch {repo.disconnect()}}){Text("Disconnect")}},dismissButton={TextButton(onClick={disconnect=false}){Text("Cancel")}})
}
