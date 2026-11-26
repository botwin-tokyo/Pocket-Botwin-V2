package com.pocketbotwin.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pocketbotwin.core.model.SyncCollection
import com.pocketbotwin.feature.settings.ui.RecoveryScreen
import com.pocketbotwin.feature.settings.ui.RecoverySelectionUi

/** Activity-retained controller survives rotation and navigation; durable journal survives process death. */
private class RecoveryViewModel(context: android.content.Context, root: AppCompositionRoot) : ViewModel() {
    val controller = RecoveryController(context.applicationContext, root, viewModelScope)
}

@Composable
fun RecoveryRoute(root: AppCompositionRoot, onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val factory = remember(root, context) {
        object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass.isAssignableFrom(RecoveryViewModel::class.java))
                @Suppress("UNCHECKED_CAST")
                return RecoveryViewModel(context, root) as T
            }
        }
    }
    val viewModel: RecoveryViewModel = viewModel(key = "local-recovery", factory = factory)
    val controller = viewModel.controller
    val model by controller.model.collectAsStateWithLifecycle()
    // Save only the request metadata, never private package bytes, in the Activity state bundle.
    var exportRequested by rememberSaveable { mutableStateOf(false) }
    var exportCollections by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var exportSettings by rememberSaveable { mutableStateOf(false) }
    var exportSnapshotId by rememberSaveable { mutableStateOf<String?>(null) }
    val saveDocument = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (exportRequested) {
            val selection = RecoverySelectionUi(exportCollections.map(SyncCollection::valueOf).toSet(), exportSettings)
            controller.saveExport(uri, selection, exportSnapshotId)
        } else if (uri != null) controller.missingExportRequest()
        exportRequested = false
        exportSnapshotId = null
    }
    val openDocument = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> controller.openImport(uri) }
    fun save(selection: RecoverySelectionUi?, snapshot: String? = null) {
        exportRequested = true
        exportCollections = selection?.collections?.map { it.name }.orEmpty()
        exportSettings = selection?.includeSettings ?: false
        exportSnapshotId = snapshot
        try {
            val date = java.time.LocalDate.now().toString()
            saveDocument.launch(if (snapshot == null) "pocket-botwin-recovery-$date.json" else "pocket-botwin-pre-import-$date.json")
        } catch (_: android.content.ActivityNotFoundException) {
            exportRequested = false
            exportSnapshotId = null
            controller.filePickerUnavailable()
        } catch (_: SecurityException) {
            exportRequested = false
            exportSnapshotId = null
            controller.filePickerUnavailable()
        }
    }
    var diagnosticsPreview by remember {mutableStateOf<String?>(null)}
    var diagnosticsPending by remember {mutableStateOf<String?>(null)}
    var diagnosticsStatus by remember {mutableStateOf<String?>(null)}
    val diagnosticsScope=rememberCoroutineScope()
    val saveDiagnostics=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")){uri->
        val content=diagnosticsPending;diagnosticsPending=null
        if(uri!=null && content!=null)diagnosticsScope.launch {
            try {withContext(Dispatchers.IO){requireNotNull(context.contentResolver.openOutputStream(uri,"wt")).use {it.write(content.toByteArray())}};diagnosticsStatus="Sanitized diagnostic file saved"}
            catch(c:kotlinx.coroutines.CancellationException){throw c}
            catch(_:Exception){diagnosticsStatus="Diagnostic export could not finish; the selected file may be incomplete"}
        }
    }
    if(diagnosticsPreview!=null)AlertDialog(onDismissRequest={diagnosticsPreview=null},title={Text("Review sanitized diagnostics")},text={
        Text(diagnosticsPreview!!,modifier=Modifier.heightIn(max=400.dp).verticalScroll(rememberScrollState()))
    },confirmButton={TextButton(onClick={diagnosticsPending=diagnosticsPreview;diagnosticsPreview=null;saveDiagnostics.launch("pocket-diagnostics-${java.time.LocalDate.now()}.json")}){Text("Choose export destination")}},dismissButton={TextButton(onClick={diagnosticsPreview=null}){Text("Cancel")}})
    Column(Modifier.fillMaxSize()) {
        TextButton(onClick = onBack) { Text("Back to settings") }
        TextButton(onClick={diagnosticsPreview=com.pocketbotwin.core.diagnostics.DiagnosticExportCodec.preview(root.diagnostics.snapshot())}){Text("Preview sanitized diagnostics")}
        diagnosticsStatus?.let {Text(it)}
        if (model.error != null) TextButton(onClick = controller::reloadState, enabled = !model.busy) { Text("Reload recovery state") }
        RecoveryScreen(
            model = model,
            onSaveExport = { save(it) },
            onOpenImport = {
                if (controller.canOpenImport()) {
                    try { openDocument.launch(arrayOf("application/json", "application/octet-stream", "text/plain")) }
                    catch (_: android.content.ActivityNotFoundException) { controller.filePickerUnavailable() }
                    catch (_: SecurityException) { controller.filePickerUnavailable() }
                }
            },
            onReviewImport = controller::reviewImport,
            onConfirmImport = controller::confirmImport,
            onResumeImport = controller::resumeImport,
            onResolveConflict = controller::resolveConflict,
            onTestSync = controller::testSync,
            onPauseSync = controller::pauseSync,
            onDisconnectSync = controller::disconnectSync,
            onSavePreImportSnapshot = { controller.snapshotId()?.let { save(null, it) } },
            modifier = Modifier.weight(1f),
        )
    }
}
