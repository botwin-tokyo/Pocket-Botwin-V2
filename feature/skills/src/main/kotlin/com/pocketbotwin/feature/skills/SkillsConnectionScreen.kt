package com.pocketbotwin.feature.skills

import androidx.activity.compose.BackHandler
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun SkillsConnectionScreen(onBack: () -> Unit, onManage: () -> Unit, onSave: suspend (String, String, String, String) -> String?) {
    var label by rememberSaveable { mutableStateOf("") }
    var url by rememberSaveable { mutableStateOf("") }
    var profile by rememberSaveable { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    BackHandler { onBack() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = onBack) { Text("Back to skills") }
        SectionHeader("CATALOG CONNECTION", "Your connected Hermes agent")
        ClippedPanel(Modifier.fillMaxWidth()) {
            Text("Use an existing connection", style = MaterialTheme.typography.titleLarge)
            Text("Follow Home agent to use your existing chat connection and saved key automatically. Saved messenger and native Hermes connections also appear in the Skills source menu.")
            TextButton(onClick = onManage) { Text("Manage saved connections") }
        }
        ClippedPanel(Modifier.fillMaxWidth()) {
            Text("Add a native Hermes connection", style = MaterialTheme.typography.titleLarge)
            Text("Use the Hermes API mount URL, including /p/profile if needed. Saving here keeps your chat destination unchanged.")
            OutlinedTextField(label, { label = it.take(120) }, label = { Text("Display name") }, modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !busy)
            OutlinedTextField(url, { url = it.take(2048); key = "" }, label = { Text("HTTPS API mount URL") }, modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !busy)
            OutlinedTextField(profile, { profile = it.take(64); key = "" }, label = { Text("Remote profile (optional)") }, modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !busy)
            OutlinedTextField(key, { key = it.take(8192) }, label = { Text("Hermes API key") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !busy)
            message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(enabled = !busy && label.isNotBlank() && url.isNotBlank() && key.isNotBlank(), onClick = {
                busy = true; message = null
                scope.launch {
                    try { message = onSave(label, url, profile, key); if (message == null) { key = ""; onBack() } }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { message = "Could not save this connection. Try again." }
                    finally { busy = false }
                }
            }) { Text(if (busy) "Saving..." else "Save catalog connection") }
        }
    }
}
