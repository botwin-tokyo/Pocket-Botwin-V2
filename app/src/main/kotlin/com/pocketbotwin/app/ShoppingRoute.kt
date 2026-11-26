package com.pocketbotwin.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.pocketbotwin.feature.shopping.ShoppingScreen
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle

@Composable fun ShoppingRoute(controller:ShoppingController,onConnection:()->Unit) {
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(controller,lifecycle){lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED){while(true){controller.syncNow();delay(30_000)}}}
    ShoppingScreen(controller,onConnection)
}

@Composable fun ShoppingConnectionScreen(controller:ShoppingController,onBack:()->Unit) {
    val state by controller.state.collectAsState()
    val scope=rememberCoroutineScope()
    var url by rememberSaveable {mutableStateOf(state.endpoint)}
    // Credentials deliberately do not enter saved-instance state.
    var key by remember {mutableStateOf("")}
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        TextButton(onClick=onBack){Text("Back")}
        Text("Shopping connection",style=MaterialTheme.typography.headlineMedium)
        Text("Sync the same Shopping lists with your desktop. Use Refresh on the desktop to see changes.")
        OutlinedTextField(url,{url=it},label={Text("HTTPS server base URL")},modifier=Modifier.fillMaxWidth(),singleLine=true)
        OutlinedTextField(key,{key=it},label={Text(if(state.configured)"Replace Shopping API key" else "Shopping API key")},visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth(),singleLine=true)
        Text("The key is protected by Android Keystore. It is not included in app exports.",style=MaterialTheme.typography.bodySmall)
        Button(enabled=key.isNotBlank() && !state.busy,onClick={val value=key;key="";scope.launch{controller.configure(url,value);controller.refresh()}}){Text("Save connection")}
        OutlinedButton(enabled=state.configured && !state.busy,onClick={scope.launch{controller.refresh()}}){Text("Test connection / Sync now")}
        if(state.configured)TextButton(enabled=!state.busy,onClick={scope.launch{controller.disconnect()}}){Text("Disconnect; keep local lists")}
        Text(state.message)
        Text("${state.disk.pending.size} pending change(s)")
        Text("Offline edits stay on this device until confirmed. Conflicts can be reviewed on the Shopping page.",style=MaterialTheme.typography.bodySmall)
    }
}
