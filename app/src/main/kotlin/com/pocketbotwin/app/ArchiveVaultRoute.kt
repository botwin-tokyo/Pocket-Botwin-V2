package com.pocketbotwin.app

import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.pocketbotwin.core.designsystem.PocketTheme
import kotlinx.coroutines.launch

@Composable
fun ArchiveVaultRoute(controller: ArchiveVaultController) {
    val provider by controller.provider.collectAsState()
    var setup by remember { mutableStateOf(false) }
    if (!setup) PasswordManagerRoute(provider) { setup = true }
    else ArchiveVaultConnection(controller, onBack = { setup = false })
}
@Composable
internal fun ArchiveVaultConnection(controller: ArchiveVaultController, onBack: () -> Unit) {
    var url by remember { mutableStateOf(controller.url) }
    var key by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val provider by controller.provider.collectAsState()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    DisposableEffect(lifecycle) {
        val window = context.hostActivity()?.window
        val secure = window?.attributes?.flags?.and(WindowManager.LayoutParams.FLAG_SECURE) != 0
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) key = "" }
        lifecycle.addObserver(observer)
        onDispose { key = ""; lifecycle.removeObserver(observer); if (!secure) window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
    BackHandler(onBack = onBack)
    Surface(Modifier.fillMaxSize(), color = PocketTheme.colors.canvas, contentColor = PocketTheme.colors.ink) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            TextButton(onClick = onBack) { Text("Back to passwords") }
            Text("Archive connection", style = MaterialTheme.typography.headlineSmall)
            Text(if (provider.configured) "Connection saved. The app reads your list and reveals only the login you select." else "Connect your Archive password vault.")
            OutlinedTextField(url, { url = it }, label = { Text("HTTPS API address") }, singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(key, { key = it }, label = { Text(if (provider.configured) "Replacement API key" else "API key") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
            Text("The API key is stored securely on this phone. Recovery keys are not needed.", style = MaterialTheme.typography.bodySmall)
            Button(onClick = { scope.launch {
                busy = true
                try { message = controller.configure(url, key); if (message == null) { key = ""; onBack() } }
                finally { busy = false }
            } }, enabled = !busy && key.isNotBlank()) { Text(if (busy) "Connecting..." else "Test & connect") }
            if (provider.configured) OutlinedButton(onClick = { scope.launch {
                busy = true
                try { controller.disconnect(); key = ""; onBack() }
                catch (_: Exception) { message = "Could not disconnect. Try again." }
                finally { busy = false }
            } }, enabled = !busy) { Text("Disconnect this phone") }
            message?.let { Text(it) }
        }
    }
}
