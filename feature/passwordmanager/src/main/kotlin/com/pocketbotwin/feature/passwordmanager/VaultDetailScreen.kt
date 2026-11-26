package com.pocketbotwin.feature.passwordmanager

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.designsystem.*
import com.pocketbotwin.core.model.*

@Composable
fun VaultDetailScreen(state: VaultUiState, onBack: () -> Unit, onRetry: () -> Unit, onCopy: (String) -> Unit) {
    var revealed by remember(state.credential) { mutableStateOf(false) }
    var copied by remember(state.credential) { mutableStateOf(false) }
    BackHandler(onBack = onBack)
    Surface(Modifier.fillMaxSize(), color = PocketTheme.colors.canvas, contentColor = PocketTheme.colors.ink) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            TextButton(onClick = onBack) { Text("Back to passwords") }
            Text(state.selected?.name.orEmpty(), style = MaterialTheme.typography.headlineSmall)
            state.selected?.domain?.let { Text(it) }
            if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            state.failure?.let { Text(vaultFailureText(it)); TextButton(onClick = onRetry) { Text("Retry") } }
            state.credential?.let { credential ->
                ClippedPanel(Modifier.fillMaxWidth()) {
                    Text("USERNAME / EMAIL", style = MaterialTheme.typography.labelSmall)
                    Text(credential.username.ifEmpty { "No username supplied" }, style = MaterialTheme.typography.bodyLarge)
                    OutlinedButton(onClick = { onCopy(credential.username); copied = true }, enabled = credential.username.isNotEmpty()) { Text("Copy username") }
                }
                ClippedPanel(Modifier.fillMaxWidth()) {
                    Text("PASSWORD", style = MaterialTheme.typography.labelSmall)
                    Text(if (revealed) credential.password.ifEmpty { "Empty password" } else "????????????", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyLarge)
                    TextButton(onClick = { revealed = !revealed }) { Text(if (revealed) "Hide password" else "Show password") }
                    OutlinedButton(onClick = { onCopy(credential.password); copied = true }) { Text("Copy password") }
                }
                if (copied) Text("Copied", style = MaterialTheme.typography.labelMedium)
                Text("Details are cleared when you leave this page or background the app.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
