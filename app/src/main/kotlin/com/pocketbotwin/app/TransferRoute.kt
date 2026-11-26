package com.pocketbotwin.app

import android.Manifest
import android.content.Intent
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.pocketbotwin.core.designsystem.PocketTheme
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.transfer.*
import kotlinx.coroutines.*

@Composable
fun TransferRoute(controller:TransferController) {
    val state by controller.state.collectAsState()
    val context=LocalContext.current
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val scope=rememberCoroutineScope()
    var selected by rememberSaveable(controller.bindingId){mutableStateOf<String?>(null)}
    var connection by remember {mutableStateOf(false)}
    var options by remember {mutableStateOf(false)}
    var notice by remember {mutableStateOf<String?>(null)}
    var preview by remember {mutableStateOf<Pair<String,TransferAttachment>?>(null)}
    var exporting by remember {mutableStateOf<Pair<String,TransferAttachment>?>(null)}
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {allowed->notice=if(allowed)"Notifications enabled. Background checks may be delayed by Android." else "Notifications are off. Your inbox still works."}
    val save=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {uri->
        val item=exporting;exporting=null
        if(uri!=null && item!=null)scope.launch {
            try {withContext(Dispatchers.IO) {val file=controller.verifiedFile(item.first,item.second.id);context.contentResolver.openOutputStream(uri,"wt")!!.use {out->file.inputStream().use {it.copyTo(out)}}};notice="Copy saved"}
            catch(c:CancellationException){throw c}catch(_:Exception){notice="Could not save the copy. Your download is retained."}
        }
    }
    LaunchedEffect(controller,state.configured,connection) {
        if(state.configured && !connection)lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED){controller.sync()}
    }
    if(connection)TransferConnection(controller,onBack={connection=false})
    else TransferScreen(state,selected,onSelect={id->selected=id;scope.launch {controller.open(id)}},onBack={selected=null},
        onRefresh={scope.launch {controller.sync(manual=true)}},onConnection={connection=true},onOptions={options=true},
        onFile={delivery,a,action->scope.launch {
            try {val key=TransferRules.downloadKey(delivery,a.id)
                when(action) {
                    "download"->controller.queue(delivery,a.id)
                    "pause"->controller.pause(key)
                    "remove"->controller.removeDownload(key)
                    "preview"->preview=delivery to a
                    "save"->{exporting=delivery to a;save.launch(a.filename.substringAfterLast('/').substringAfterLast('\\').ifBlank {"attachment"})}
                    "open","share"->{val file=controller.verifiedFile(delivery,a.id);val uri=FileProvider.getUriForFile(context,context.packageName+".attachments",file,a.filename)
                        val intent=if(action=="open")Intent(Intent.ACTION_VIEW).setDataAndType(uri,a.mediaType) else Intent(Intent.ACTION_SEND).setType(a.mediaType).putExtra(Intent.EXTRA_STREAM,uri).apply {clipData=android.content.ClipData.newRawUri("Transfer file",uri)}
                        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        context.startActivity(Intent.createChooser(intent,if(action=="open")"Open transfer" else "Share transfer"))
                    }
                }
            }catch(c:CancellationException){throw c}catch(_:Exception){notice="That file action is unavailable. Download the file or try Save a copy."}
        }},onLink={url->try {context.startActivity(Intent(Intent.ACTION_VIEW,android.net.Uri.parse(url)))}catch(_:Exception){notice="No app is available to open this link."}},onDelete={id->scope.launch {controller.delete(id)}})
    preview?.let {(delivery,a)->TransferPreview(a,{controller.verifiedFile(delivery,a.id)}){preview=null}}
    if(notice!=null)AlertDialog(onDismissRequest={notice=null},text={Text(notice!!)},confirmButton={TextButton(onClick={notice=null}){Text("OK")}})
    if(options)AlertDialog(onDismissRequest={options=false},title={Text("Transfer options")},text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Text("Background checks run about every 15 minutes when Android allows. Open Transfer to catch up immediately. No Firebase or push service is used.")
        Row {Checkbox(state.disk.notifications,{enabled->scope.launch {controller.preferences(enabled,state.disk.autoDownload)};if(enabled && Build.VERSION.SDK_INT>=33)permission.launch(Manifest.permission.POST_NOTIFICATIONS)});Text("New transfer notifications")}
        Text("Auto-download files up to 10 MiB:")
        listOf("off" to "Off","wifi" to "Unmetered / Wi-Fi","any" to "Any network").forEach {(value,label)->Row {RadioButton(state.disk.autoDownload==value,{scope.launch {controller.preferences(state.disk.notifications,value)}});Text(label)}}
        Text("Local download budget: 1 GiB. Saved external copies are separate.",style=MaterialTheme.typography.bodySmall)
    }},confirmButton={TextButton(onClick={options=false}){Text("Done")}})
}
@Composable
internal fun TransferConnection(controller:TransferController,onBack:()->Unit) {
    var url by remember {mutableStateOf(controller.url)};var inbox by remember {mutableStateOf(controller.inbox)}
    var key by remember {mutableStateOf("")};var busy by remember {mutableStateOf(false)};var error by remember {mutableStateOf<String?>(null)}
    val scope=rememberCoroutineScope();val state by controller.state.collectAsState()
    val window=LocalContext.current.hostActivity()?.window
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val secure=window?.attributes?.flags?.and(android.view.WindowManager.LayoutParams.FLAG_SECURE)!=0
        window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        val observer=androidx.lifecycle.LifecycleEventObserver {_,event->if(event==Lifecycle.Event.ON_PAUSE)key=""}
        lifecycle.addObserver(observer)
        onDispose {key="";lifecycle.removeObserver(observer);if(!secure)window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)}
    }
    BackHandler(onBack=onBack)
    Surface(Modifier.fillMaxSize(),color=PocketTheme.colors.canvas,contentColor=PocketTheme.colors.ink) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            TextButton(onClick=onBack){Text("Back to Transfer")};Text("Archive Transfer Hold",style=MaterialTheme.typography.headlineSmall)
            Text("Your agents leave deliveries here until your phone picks them up. This connection is separate from Password Manager.")
            OutlinedTextField(url,{url=it},label={Text("HTTPS API base")},singleLine=true,enabled=!busy,modifier=Modifier.fillMaxWidth())
            OutlinedTextField(inbox,{inbox=it},label={Text("Inbox ID")},singleLine=true,enabled=!busy,modifier=Modifier.fillMaxWidth())
            OutlinedTextField(key,{key=it},label={Text("Archive API key")},visualTransformation=PasswordVisualTransformation(),singleLine=true,enabled=!busy,modifier=Modifier.fillMaxWidth())
            Button(enabled=!busy && key.isNotBlank(),onClick={scope.launch {busy=true;try {error=controller.configure(url,inbox,key);if(error==null){key="";onBack()}}finally{busy=false}}}){Text(if(busy)"Checking..." else "Test & connect")}
            if(state.configured)OutlinedButton(enabled=!busy,onClick={scope.launch {controller.disconnect();key="";onBack()}}){Text("Disconnect and clear private downloads")}
            error?.let {Text(it)}
            Text("Archive must have the new Transfer Hold API and inbox grants enabled. Your password vault key is stored separately for this API scope.",style=MaterialTheme.typography.bodySmall)
        }
    }
}
