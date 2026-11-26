package com.pocketbotwin.feature.settings.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.designsystem.*

@Composable
fun SettingsScreen(
    assistant: AssistantProfile,
    preferences: Preferences,
    onSaveAssistant: (String) -> Unit,
    onSavePreferences: (Preferences) -> Unit,
    saveError: String? = null,
    onConnections: () -> Unit = {},
    onVoice: () -> Unit = {},
    onRecovery: () -> Unit = {},
    modifier: Modifier = Modifier,
    onPhoneBridge:()->Unit = {},
    onSync:()->Unit = {},
    onSchedule:()->Unit = {},
    onSharedNotes:()->Unit = {},
    onRing:()->Unit = {},
    onLauncherIcon:()->Unit = {},
    onLights:()->Unit = {},
    onShopping:()->Unit = {},
    onServiceAddresses: () -> Unit = {},
    otherConnections: @Composable () -> Unit = {},
) {
    var name by rememberSaveable(assistant.revision) { mutableStateOf(assistant.displayName) }
    var timeZone by rememberSaveable(preferences.dateTime.timeZoneId) { mutableStateOf(preferences.dateTime.timeZoneId) }
    val validation=AssistantNameValidator.validate(name)
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement=Arrangement.spacedBy(16.dp)) {
        SectionHeader("SETTINGS", "Your personal terminal")
        TextButton(onClick=onLights) { Text("Govee connection / Manage lights") }
        TextButton(onClick=onShopping) { Text("Shopping connection") }
        ClippedPanel {
            Text("ASSISTANT IDENTITY", style=MaterialTheme.typography.titleMedium)
            Text("A local display name. Your conversations and provider identity stay linked.", style=MaterialTheme.typography.bodySmall)
            TerminalTextField(value=name, onValueChange={name=it}, label="Display name", isError=validation is ValidationResult.Invalid, modifier=Modifier.fillMaxWidth())
            Text("Preview · $name", style=MaterialTheme.typography.titleLarge)
            if (validation is ValidationResult.Invalid) Text(validation.issues.first().message, color=MaterialTheme.colorScheme.error)
            Row { TextButton(onClick={name=assistant.displayName}) { Text("Cancel") }; Button(onClick={onSaveAssistant(name)}, enabled=validation is ValidationResult.Valid && name.trim()!=assistant.displayName) { Text("Save name") } }
        }
        ClippedPanel {
            Text("APPEARANCE", style=MaterialTheme.typography.titleMedium)
            TextButton(onClick=onLauncherIcon) { Text("Home-screen icon") }
            Text("Navigation labels", style=MaterialTheme.typography.titleSmall)
            Text("Keep English names with your choice of Japanese or Simplified Chinese.", style=MaterialTheme.typography.bodySmall)
            NavigationLabelLanguage.entries.forEach { language ->
                Row(Modifier.fillMaxWidth().selectable(
                    selected=preferences.navigationLabelLanguage==language, role=Role.RadioButton,
                    onClick={onSavePreferences(preferences.copy(navigationLabelLanguage=language))}),
                    verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                    RadioButton(selected=preferences.navigationLabelLanguage==language,onClick=null)
                    Text(when(language) {
                        NavigationLabelLanguage.JAPANESE -> "Japanese / 日本語"
                        NavigationLabelLanguage.CHINESE_SIMPLIFIED -> "Chinese / 简体中文"
                    })
                }
            }
            ThemeMode.entries.forEach { theme -> Row(Modifier.fillMaxWidth().selectable(selected=preferences.theme==theme,role=Role.RadioButton,onClick={onSavePreferences(preferences.copy(theme=theme))}), verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                RadioButton(selected=preferences.theme==theme, onClick=null)
                val preview=when(theme) {
                    ThemeMode.LIGHT -> PocketColors.Light
                    ThemeMode.DARK -> PocketColors.Dark
                    ThemeMode.SYSTEM -> PocketTheme.colors
                    ThemeMode.EVA_UNIT_01 -> PocketColors.Unit01
                    ThemeMode.EVA_UNIT_02 -> PocketColors.Unit02
                    ThemeMode.EVA_UNIT_03 -> PocketColors.Unit03
                }
                Column(Modifier.weight(1f).padding(vertical=6.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    Text(when(theme) {ThemeMode.LIGHT->"Light · approved cream";ThemeMode.DARK->"Dark · charcoal";ThemeMode.SYSTEM->"Follow system";ThemeMode.EVA_UNIT_01->"Unit-01 · Purple / neon green";ThemeMode.EVA_UNIT_02->"Unit-02 · Red / orange";ThemeMode.EVA_UNIT_03->"Unit-03 · Black / steel blue"})
                    if(theme!=ThemeMode.SYSTEM) Row(horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                        listOf(preview.canvas,preview.railSelected,preview.accent,preview.warning).forEach {color ->
                            Box(Modifier.size(14.dp).background(color,CircleShape).border(1.dp,MaterialTheme.colorScheme.outline,CircleShape))
                        }
                    }
                }
            } }
            Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) { Checkbox(preferences.accessibility.reduceMotion, { onSavePreferences(preferences.copy(accessibility=preferences.accessibility.copy(reduceMotion=it))) }); Text("Reduce motion") }
        }
        ClippedPanel {
            Text("DATE & TIME", style=MaterialTheme.typography.titleMedium)
            Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) { Checkbox(preferences.dateTime.use24HourTime, {onSavePreferences(preferences.copy(dateTime=preferences.dateTime.copy(use24HourTime=it)))}); Text("24-hour time") }
            TerminalTextField(timeZone,{timeZone=it},label="Time zone (for example Europe/London)",modifier=Modifier.fillMaxWidth())
            val validZone=runCatching { java.time.ZoneId.of(timeZone) }.isSuccess
            TextButton(enabled=validZone,onClick={onSavePreferences(preferences.copy(dateTime=preferences.dateTime.copy(timeZoneId=timeZone)))}) { Text("Save time zone") }
        }
        SuggestionButton("Service addresses",onServiceAddresses,Modifier.fillMaxWidth())
        otherConnections()
        SuggestionButton("AI connection",onConnections,Modifier.fillMaxWidth())
        SuggestionButton("Calendar & To-do connection",onSchedule,Modifier.fillMaxWidth())
        SuggestionButton("Shared Notes connection",onSharedNotes,Modifier.fillMaxWidth())
        SuggestionButton("Voice & meetings",onVoice,Modifier.fillMaxWidth())
        SuggestionButton("Data & recovery",onRecovery,Modifier.fillMaxWidth())
        SuggestionButton("Phone cooperation",onPhoneBridge,Modifier.fillMaxWidth())
        SuggestionButton("Self-hosted sync",onSync,Modifier.fillMaxWidth())
        SuggestionButton("Ring observer",onRing,Modifier.fillMaxWidth())
        if(saveError!=null) InlineError(saveError)
        Text("POCKET BOTWIN · 0.1.0 development\nLocal records stay on this device unless you explicitly choose to share or export them.",style=MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(16.dp))
    }
}
