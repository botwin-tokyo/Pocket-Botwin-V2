package com.pocketbotwin.feature.passwordmanager

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.designsystem.*
import com.pocketbotwin.core.model.*

fun filterVault(entries: List<VaultSummary>, query: String) = entries.filter {
    listOfNotNull(it.name, it.domain, it.accountLabel).any { field -> field.contains(query.trim(), ignoreCase = true) }
}
@Composable
fun PasswordManagerScreen(entries: List<VaultSummary> = emptyList(), loading: Boolean = false,
    failure: VaultFailure? = VaultFailure.UNCONFIGURED, configured: Boolean = false,
    onRefresh: () -> Unit = {}, onSelect: (String) -> Unit = {},
    onManage: () -> Unit = {}, query: String = "", onQuery: (String) -> Unit = {}, listState: LazyListState = rememberLazyListState()) {
    Surface(Modifier.fillMaxSize(), color = PocketTheme.colors.canvas, contentColor = PocketTheme.colors.ink) {
        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionHeader("PASSWORD MANAGER", TerminalDestination.PasswordManager.secondaryLabel(LocalPocketPreferences.current.navigationLabelLanguage), compact = true)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(if (configured) "ARCHIVE" else "PRIVATE VAULT", style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = onManage) { Text("Connection") }
                if (configured) TextButton(onClick = onRefresh, enabled = !loading) { Text("Refresh") }
            }
            OutlinedTextField(query, onQuery, label = { Text("Search websites & apps") }, singleLine = true, enabled = configured, modifier = Modifier.fillMaxWidth())
            LazyColumn(Modifier.weight(1f), state = listState, verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                if (failure != null) item { ClippedPanel(Modifier.fillMaxWidth()) {
                    TerminalDestinationIcon(TerminalDestination.PasswordManager, Modifier.size(40.dp), PocketTheme.colors.accentStrong)
                    Text(if (failure == VaultFailure.UNCONFIGURED) "Your logins, in one place" else "Unable to load vault", style = MaterialTheme.typography.titleLarge)
                    Text(vaultFailureText(failure))
                    if (configured && !loading) TextButton(onClick = onRefresh) { Text("Try again") }
                } }
                val visible = filterVault(entries, query)
                if (failure == null && !loading && visible.isEmpty()) item { Text(if (query.isBlank()) "No saved logins yet" else "No matching websites or apps") }
                items(visible, key = { it.id }) { entry ->
                    OutlinedCard(onClick = { onSelect(entry.id) }, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(entry.name, style = MaterialTheme.typography.titleMedium)
                            entry.domain?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                            entry.accountLabel?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                            Text("View login", style = MaterialTheme.typography.labelMedium, color = PocketTheme.colors.accentStrong)
                        }
                    }
                }
            }
        }
    }
}
fun vaultFailureText(reason: VaultFailure): String = when (reason) {
    VaultFailure.UNCONFIGURED -> "Archive connection coming soon. Your websites, apps and login details will appear here once your Archive is connected."
    VaultFailure.OFFLINE -> "Archive is offline. Reconnect to load your logins."
    VaultFailure.UNAUTHORIZED -> "Archive denied access. Check the connection credentials."
    VaultFailure.RATE_LIMITED -> "Archive is receiving too many requests. Wait before retrying."
    VaultFailure.UNAVAILABLE -> "Archive is temporarily unavailable. Try again later."
    VaultFailure.INVALID_RESPONSE -> "Archive returned an unreadable response."
    VaultFailure.NOT_FOUND -> "This login is no longer available. Return to the list and refresh."
}
