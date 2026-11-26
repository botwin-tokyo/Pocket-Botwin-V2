package com.pocketbotwin.core.designsystem

import android.content.res.Configuration
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp

@Preview(name = "320 • compact", widthDp = 320, heightDp = 760)
@Preview(name = "360 • rail", widthDp = 360, heightDp = 800)
@Preview(name = "390 • light", widthDp = 390, heightDp = 844)
@Preview(name = "412 • light", widthDp = 412, heightDp = 915)
@Preview(name = "600 • tablet", widthDp = 600, heightDp = 960)
@Preview(name = "840 • expanded", widthDp = 840, heightDp = 960)
@Preview(name = "Landscape • scrolling rail", widthDp = 740, heightDp = 360)
@Preview(name = "130% text", widthDp = 390, heightDp = 844, fontScale = 1.3f)
@Preview(name = "200% text • drawer", widthDp = 390, heightDp = 844, fontScale = 2f)
@Preview(name = "Dark", widthDp = 390, heightDp = 844, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Dark • 200%", widthDp = 390, heightDp = 844, fontScale = 2f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun TerminalShellPreview() {
    PocketTheme(dark = isSystemInDarkTheme()) {
        TerminalScaffold(TerminalDestination.Home, {}) {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("POCKET BOTWIN", style = MaterialTheme.typography.labelMedium)
                ConnectionBadge("LOCAL ONLY", "No remote connection configured", ConnectionVisualState.NotConfigured)
                HazardDivider()
                SectionHeader("HOME", "Personal support interface")
                Text("YOUR ASSISTANT", style = MaterialTheme.typography.labelMedium, color = PocketTheme.colors.accentStrong)
                Text("Pocket / 緑", style = MaterialTheme.typography.headlineLarge)
                ClippedPanel(Modifier.fillMaxWidth(), containerColor = PocketTheme.colors.userBubble,
                    contentColor = PocketTheme.colors.onUserBubble, borderColor = PocketTheme.colors.userBubble) {
                    Text("YOU", style = MaterialTheme.typography.labelMedium)
                    Text("What does my day look like?", style = MaterialTheme.typography.bodyLarge)
                }
                ClippedPanel(Modifier.fillMaxWidth()) {
                    Text("PREVIEW FIXTURE", color = PocketTheme.colors.accentStrong, style = MaterialTheme.typography.labelMedium)
                    Text("A clear view of your day, with your notes close at hand.", style = MaterialTheme.typography.bodyLarge)
                }
                SuggestionButton("Open calendar", {}, Modifier.fillMaxWidth())
                SuggestionButton("Review notes", {}, Modifier.fillMaxWidth())
            }
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                HazardDivider()
                Spacer(Modifier.height(8.dp))
                TerminalTextField("", {}, label = "Message Pocket", placeholder = "Write a message…", modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Preview(name = "Feedback • light", widthDp = 390, heightDp = 820)
@Preview(name = "Feedback • dark", widthDp = 390, heightDp = 820, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun TerminalFeedbackPreview() {
    PocketTheme(dark = isSystemInDarkTheme()) {
        androidx.compose.material3.Surface(color = PocketTheme.colors.canvas) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                SectionHeader("NOTES", "Keep an idea close", TerminalDestination.Notes.code, compact = true)
                EmptyState("Your first note", "Write something you want to keep, even when you're offline.", "Create note", {})
                InlineError("This change could not be saved. Your text is still here.", onRetry = {})
                ConnectionBadge("NOT CONFIGURED", state = ConnectionVisualState.NotConfigured)
                ConnectionBadge("CONNECTING", state = ConnectionVisualState.Connecting)
                ConnectionBadge("CONNECTED", "Verified just now", ConnectionVisualState.Connected)
                ConnectionBadge("OFFLINE", state = ConnectionVisualState.Offline)
                ConnectionBadge("CONNECTION ERROR", "Check the saved destination", ConnectionVisualState.Error)
                TerminalTextField("", {}, label = "Note title", isError = true, supportingText = "A title is required", modifier = Modifier.fillMaxWidth())
                SuggestionButton("Unavailable action", {}, Modifier.fillMaxWidth(), enabled = false)
            }
        }
    }
}
