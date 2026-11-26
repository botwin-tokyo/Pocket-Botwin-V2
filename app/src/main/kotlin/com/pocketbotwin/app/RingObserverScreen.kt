package com.pocketbotwin.app

import android.Manifest
import android.os.Build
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun RingObserverScreen(controller: RingObserverController, onBack: () -> Unit) {
    val state by controller.state.collectAsState()
    val serviceBusy by RingObserverService.busy.collectAsState()
    var address by rememberSaveable { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var requestedAddress by remember { mutableStateOf<String?>(null) }
    var exportedSnapshot by remember { mutableStateOf<ByteArray?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    fun start(target: String) {
        try { RingObserverService.startFromUser(context, target) }
        catch (failure: Exception) { notice = "Observer could not start: ${failure.message}" }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        val granted = grants.values.all { it }
        val target = requestedAddress
        requestedAddress = null
        if (granted && target != null && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) start(target)
        else notice = "Nearby devices permission was not granted or screen is no longer active"
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-ndjson")) { uri ->
        if (uri != null) scope.launch {
            notice = try {
                withContext(Dispatchers.IO) {
                    val bytes = controller.exportBytes()
                    requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                    bytes
                }.also { exportedSnapshot = it }
                "Export saved"
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { "Export failed: ${failure.message}" }
        }
    }
    DisposableEffect(controller, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) requestedAddress = null
        }
        lifecycle.addObserver(observer)
        onDispose { requestedAddress = null; lifecycle.removeObserver(observer) }
    }
    if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false },
        title = { Text("Clear exported journal?") },
        text = { Text("Deletes the local copy only if it still matches your successful export. The exported file remains where you saved it.") },
        confirmButton = { TextButton(onClick = {
            confirmClear = false
            scope.launch { notice = try {
                val cleared = withContext(Dispatchers.IO) { exportedSnapshot?.let(controller::clearExported) == true }
                if (cleared) { exportedSnapshot = null; "Exported journal cleared" } else "Journal changed; stop and export again before clearing"
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { "Clear failed: ${failure.message}" } }
        }) { Text("Clear local copy") } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } })
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TextButton(onClick = onBack) { Text("Back") }
        Text("Ring observer", style = MaterialTheme.typography.headlineSmall)
        Text("Collect notifications from your ring while Samsung Health measures. This observer does not start measurements itself.")
        Text("Experimental: working alongside Samsung Health is not yet verified. Collection continues with a visible notification when you switch apps. Use Stop here or in the notification to end it.")
        OutlinedTextField(address, { address = it }, label = { Text("Ring Bluetooth address") }, enabled = !serviceBusy, singleLine = true, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !serviceBusy && requestedAddress == null, onClick = {
                notice = ""
                val permissions = buildList {
                    if (Build.VERSION.SDK_INT >= 31) add(Manifest.permission.BLUETOOTH_CONNECT)
                    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                }
                if (permissions.isNotEmpty()) { requestedAddress = address.trim(); permission.launch(permissions.toTypedArray()) }
                else start(address.trim())
            }) { Text("Start observer") }
            OutlinedButton(enabled = serviceBusy, onClick = { RingObserverService.stopFromUser(context, controller) }) { Text("Stop") }
        }
        Text(state.status)
        Text("New readings are saved on the Health page. The export below preserves the earlier 2 MiB observer journal only. Sensor time and reading quality remain unknown.")
        OutlinedButton(onClick = { export.launch("ring-observer.jsonl") }) { Text("Export earlier observer journal") }
        OutlinedButton(enabled = !state.active && exportedSnapshot != null, onClick = { confirmClear = true }) { Text("Clear exported local journal") }
        if (notice.isNotBlank()) Text(notice)
        Text("Recent events (this process)", style = MaterialTheme.typography.titleMedium)
        state.recent.forEach { Text(it) }
    }
}

