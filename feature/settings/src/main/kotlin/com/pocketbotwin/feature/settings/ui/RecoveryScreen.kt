package com.pocketbotwin.feature.settings.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.designsystem.*
import com.pocketbotwin.core.model.*

/** UI-only types: Settings never imports a runtime implementation. The app maps and owns effects. */
enum class RecoveryImportModeUi { MERGE, REPLACE_MATCHING }
enum class RecoveryConflictChoiceUi { KEEP_LOCAL, USE_IMPORT }
data class RecoverySelectionUi(val collections: Set<SyncCollection>, val includeSettings: Boolean = false)
data class RecoveryPreviewUi(
    val id: String,
    val counts: Map<String, Int>,
    val selection: RecoverySelectionUi,
    val mode: RecoveryImportModeUi,
    val newRecords: Int,
    val matchingRecords: Int,
    val conflictCount: Int,
    val tombstoneCount: Int,
    val warnings: List<String> = emptyList(),
)
data class RecoveryConflictUi(
    val id: String,
    val title: String,
    val baseRevision: Long?,
    val localRevision: Long?,
    val incomingRevision: Long?,
    val localValue: String,
    val incomingValue: String,
    val detail: String,
    val canKeepLocal: Boolean = true,
    val canUseImport: Boolean = true,
)
data class RecoveryUiModel(
    val busy: Boolean = false,
    val importFileName: String? = null,
    val preview: RecoveryPreviewUi? = null,
    val progressCompleted: Int = 0,
    val progressTotal: Int = 0,
    val canResume: Boolean = false,
    val hasPreImportSnapshot: Boolean = false,
    val status: String? = null,
    val error: String? = null,
    val conflicts: List<RecoveryConflictUi> = emptyList(),
    val syncStatus: SyncStatus = SyncStatus(),
    val syncTestResult: String? = null,
)

/** Save/Open callbacks must use Android CreateDocument/OpenDocument and enforce the runtime byte limit. */
@Composable
fun RecoveryScreen(
    model: RecoveryUiModel,
    onSaveExport: (RecoverySelectionUi) -> Unit,
    onOpenImport: () -> Unit,
    onReviewImport: (RecoverySelectionUi, RecoveryImportModeUi) -> Unit,
    onConfirmImport: (String) -> Unit,
    onResumeImport: () -> Unit,
    onResolveConflict: (String, RecoveryConflictChoiceUi) -> Unit,
    onTestSync: (String, Set<SyncCollection>) -> Unit,
    onPauseSync: () -> Unit,
    onDisconnectSync: () -> Unit,
    onSavePreImportSnapshot: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var selectedNames by rememberSaveable { mutableStateOf(listOf(SyncCollection.NOTES.name, SyncCollection.LISTS.name, SyncCollection.CALENDAR.name)) }
    var includeSettings by rememberSaveable { mutableStateOf(false) }
    var modeName by rememberSaveable { mutableStateOf(RecoveryImportModeUi.MERGE.name) }
    var destination by rememberSaveable { mutableStateOf("") }
    var syncNames by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var confirmingId by rememberSaveable { mutableStateOf<String?>(null) }
    var replacingConflictId by rememberSaveable { mutableStateOf<String?>(null) }
    val selection = RecoverySelectionUi(selectedNames.map(SyncCollection::valueOf).toSet(), includeSettings)
    val mode = RecoveryImportModeUi.valueOf(modeName)
    val hasSelection = selection.collections.isNotEmpty() || includeSettings
    val preview = model.preview
    val previewMatches = preview != null && preview.selection == selection && preview.mode == mode

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SectionHeader("DATA & RECOVERY", "Local first. Yours to move.")
        ClippedPanel {
            Text("LOCAL RECOVERY", style = MaterialTheme.typography.titleMedium)
            Text("Choose the content to save or restore. Files contain private text and contact details; choose a destination you trust.")
            SyncCollection.entries.forEach { collection ->
                CheckRow(collectionLabel(collection), collection.name in selectedNames, !model.busy) { checked ->
                    selectedNames = if (checked) (selectedNames + collection.name).distinct() else selectedNames - collection.name
                }
            }
            CheckRow("Assistant name & preferences on import", includeSettings, !model.busy) { includeSettings = it }
            Text("Export includes the assistant display name and preferences. This switch controls whether import changes them.", style = MaterialTheme.typography.bodySmall)
            Text("History means local conversation text and drafts. It excludes Hermes session mappings, run status, attachments and approvals. Nothing is sent to an AI provider.", style = MaterialTheme.typography.bodySmall)
            Text("New list items append in package order; existing item order stays intact.", style = MaterialTheme.typography.bodySmall)
            Text("No API keys, account tokens, signing keys, temporary recordings or diagnostics are included. Re-enter keys and verify endpoints on a new device.", style = MaterialTheme.typography.bodySmall)
            Button(onClick = { onSaveExport(selection) }, enabled = hasSelection && !model.busy, modifier = Modifier.fillMaxWidth()) { Text("Save recovery file…") }
            OutlinedButton(onClick = onOpenImport, enabled = !model.busy, modifier = Modifier.fillMaxWidth()) { Text("Open recovery file…") }
            model.importFileName?.let { Text("Selected file: $it", style = MaterialTheme.typography.bodySmall) }
            Text("IMPORT MODE", style = MaterialTheme.typography.labelLarge)
            RecoveryImportModeUi.entries.forEach { option ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = mode == option, onClick = { modeName = option.name }, enabled = !model.busy)
                    Text(if (option == RecoveryImportModeUi.MERGE) "Merge · keep conflicts for review" else "Replace matching records · reviewed IDs only")
                }
            }
            Text(if (mode == RecoveryImportModeUi.MERGE) "New records are added. Conflicting notes get recoverable copies; other conflicts wait for your choice."
                else "Only matching IDs in the selected file can be replaced. Records absent from the file are kept. Local deletions stay deleted. Existing message text is immutable.", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { onReviewImport(selection, mode) }, enabled = hasSelection && model.importFileName != null && !model.busy, modifier = Modifier.fillMaxWidth()) { Text("Validate & review import") }
            if (preview != null) {
                HorizontalDivider()
                Text("VALIDATED PREVIEW", style = MaterialTheme.typography.titleSmall)
                preview.counts.forEach { (label, count) -> Text("$label: $count") }
                Text("New: ${preview.newRecords} · Matching: ${preview.matchingRecords}\nConflicts: ${preview.conflictCount} · Protected deletions: ${preview.tombstoneCount}")
                preview.warnings.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                if (!previewMatches) Text("Your selection changed. Review again before importing.", color = MaterialTheme.colorScheme.error)
                Button(onClick = { confirmingId = preview.id }, enabled = previewMatches && !model.busy, modifier = Modifier.fillMaxWidth()) { Text("Confirm import…") }
            }
            if (model.progressTotal > 0) Text("Durable progress: ${model.progressCompleted} / ${model.progressTotal} steps completed. Conflicts remain available below.")
            if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (model.canResume) OutlinedButton(onClick = onResumeImport, enabled = !model.busy, modifier = Modifier.fillMaxWidth()) { Text("Resume confirmed import") }
            if (model.hasPreImportSnapshot) OutlinedButton(onClick = onSavePreImportSnapshot, enabled = !model.busy, modifier = Modifier.fillMaxWidth()) { Text("Save pre-import snapshot…") }
            model.status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            model.error?.let { InlineError(it) }
            Text("Import is a series of durable local writes, not an all-or-nothing transaction across stores. The private pre-import snapshot and per-record progress remain on this device for recovery.", style = MaterialTheme.typography.bodySmall)
        }
        model.conflicts.forEach { conflict ->
            ClippedPanel {
                Text(conflict.title, style = MaterialTheme.typography.titleMedium)
                Text("Base/current at review: ${conflict.baseRevision ?: "absent"} · Local: ${conflict.localRevision ?: "absent"} · Imported: ${conflict.incomingRevision ?: "unversioned"}", style = MaterialTheme.typography.bodySmall)
                Text(conflict.detail)
                ConflictValue("LOCAL VALUE", conflict.localValue)
                ConflictValue("IMPORTED VALUE", conflict.incomingValue)
                if (conflict.canKeepLocal) TextButton(onClick = { onResolveConflict(conflict.id, RecoveryConflictChoiceUi.KEEP_LOCAL) }, enabled = !model.busy) { Text("Keep local value") }
                if (conflict.canUseImport) OutlinedButton(onClick = { replacingConflictId = conflict.id }, enabled = !model.busy) { Text("Use imported value…") }
            }
        }
        ClippedPanel {
            Text("OPTIONAL REPLICATION",style=MaterialTheme.typography.titleMedium)
            Text("The implemented Pocket protocol is in Settings → Self-hosted sync. It has separate destination, credential and exact collection consent. Local recovery does not require a server.")
            Text("An external harness adapter remains unavailable until its real schema and authentication contract are supplied. Archive replication never resumes tools or live Hermes runs.",style=MaterialTheme.typography.bodySmall)
        }
        ClippedPanel {
            Text("LINKED ACCOUNTS", style = MaterialTheme.typography.titleMedium)
            Text("No account provider or OAuth flow is configured. No Pocket Botwin account is required for local use.")
            Text("Provider scopes, token status and revocation will appear only when an actual integration is implemented and selected.", style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.height(20.dp))
    }
    if (confirmingId != null && preview != null && confirmingId == preview.id && previewMatches) {
        AlertDialog(onDismissRequest = { confirmingId = null }, title = { Text(if (mode == RecoveryImportModeUi.MERGE) "Merge selected local data?" else "Replace matching local records?") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Scope: ${selection.collections.joinToString { collectionLabel(it) }}${if (selection.includeSettings) ", assistant name & preferences" else ""}")
                Text(preview.counts.entries.joinToString("\n") { "${it.key}: ${it.value}" })
                Text(if (mode == RecoveryImportModeUi.REPLACE_MATCHING) "This can replace ${preview.matchingRecords} reviewed matching records. Absent records are kept; tombstones block resurrection. A private pre-import snapshot is preserved." else "Existing conflicts are preserved for review. Conflicting notes get recoverable copies.")
                Text("No remote deletion or AI request occurs. Progress may be partial if storage fails.")
            }
        }, confirmButton = { TextButton(onClick = { confirmingId = null; onConfirmImport(preview.id) }) { Text(if (mode == RecoveryImportModeUi.MERGE) "Merge selected data" else "Replace matching records") } }, dismissButton = { TextButton(onClick = { confirmingId = null }) { Text("Cancel") } })
    }
    val replacement = model.conflicts.firstOrNull { it.id == replacingConflictId && it.canUseImport }
    if (replacement != null) AlertDialog(onDismissRequest = { replacingConflictId = null }, title = { Text("Replace this matching record?") }, text = { Text("${replacement.title}\nThe displayed imported value replaces the reviewed local value only if the record has not changed. The pre-import value stays in the private recovery journal.") }, confirmButton = { TextButton(onClick = { replacingConflictId = null; onResolveConflict(replacement.id, RecoveryConflictChoiceUi.USE_IMPORT) }) { Text("Use imported value") } }, dismissButton = { TextButton(onClick = { replacingConflictId = null }) { Text("Cancel") } })
}

@Composable private fun CheckRow(label: String, checked: Boolean, enabled: Boolean, onChecked: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) { Checkbox(checked, onChecked, enabled = enabled); Text(label, modifier = Modifier.weight(1f)) }
}
@Composable private fun ConflictValue(label: String, value: String) {
    Text(label, style = MaterialTheme.typography.labelLarge)
    SelectionContainer { Text(value.ifBlank { "No value" }, modifier = Modifier.fillMaxWidth().heightIn(max = 180.dp).verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodySmall) }
}
private fun collectionLabel(collection: SyncCollection): String = when (collection) { SyncCollection.NOTES -> "Notes"; SyncCollection.LISTS -> "Lists & items"; SyncCollection.CALENDAR -> "Calendar"; SyncCollection.CONTACTS -> "App contacts"; SyncCollection.HISTORY -> "Local history & drafts" }
private fun phaseLabel(phase: SyncPhase): String = when (phase) { SyncPhase.LOCAL_ONLY -> "Local only"; SyncPhase.IDLE -> "Idle"; SyncPhase.SYNCING -> "Syncing"; SyncPhase.OFFLINE -> "Offline"; SyncPhase.DEGRADED -> "Degraded"; SyncPhase.PAUSED -> "Paused"; SyncPhase.CONFLICT -> "Conflicts need review"; SyncPhase.ERROR -> "Unavailable" }
