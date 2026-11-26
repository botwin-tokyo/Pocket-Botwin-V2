package com.pocketbotwin.app

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.settings.ui.*
import com.pocketbotwin.runtime.sync.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/** App-owned Android file effects and mappings; Settings remains independent of recovery runtime. */
class RecoveryController(
    context: Context,
    private val root: AppCompositionRoot,
    private val scope: CoroutineScope,
) {
    private val context = context.applicationContext
    private val directory = File(this.context.noBackupFilesDir, "recovery")
    private val sources = File(directory, "imports")
    private val pointer = File(sources, "selected-source")
    private val json = Json { encodeDefaults = true; prettyPrint = true }
    private val journal = FileRecoveryJournal(File(directory, "journal"))
    private val coordinator by lazy {
        LocalRecoveryCoordinator(
            notes = root.notes, calendar = root.calendar, lists = root.lists,
            contacts = root.contacts, chat = root.home, profiles = root.settings,
            journal = journal, guard = RecoveryRevisionGuard(::inspect),
            preferencesWriter = RecoveryPreferencesWriter(root.settings::savePreferencesIfUnchanged),
        )
    }
    private val mutableModel = MutableStateFlow(RecoveryUiModel(busy = true))
    val model: StateFlow<RecoveryUiModel> = mutableModel.asStateFlow()
    private var sourceFile: File? = null
    private var operation: RecoveryOperation? = null
    private val initialized = CompletableDeferred<Unit>()

    init {
        scope.launch {
            try {
                withContext(Dispatchers.IO) { restorePrivateState() }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                mutableModel.update { it.copy(error = "The private recovery state could not be read. Existing files have not been reset. Use Reload recovery state to retry.") }
            } finally { mutableModel.update { it.copy(busy = false) }; initialized.complete(Unit) }
        }
    }

    fun reloadState() = runAction("The private recovery state could not be read. Existing files have not been reset; retry Reload recovery state.") {
        restorePrivateState()
    }

    private suspend fun restorePrivateState() {
        try { restoreSelectedSource() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            mutableModel.update { it.copy(error = "The selected source could not be reopened. Any durable import operation is still checked below; private files have not been reset.") }
        }
        val latest = journal.latest()
        val unfinished = latest?.let { it.confirmed && (it.pendingCount > 0 || it.steps.any { step -> step.state == RecoveryStepState.CONFLICT && step.action == RecoveryStepAction.REVIEW }) } == true
        if (latest != null && (unfinished || sourceFile == null || sourceFile?.nameWithoutExtension == latest.sourceDigest)) {
            present(latest)
            if (sourceFile == null || sourceFile?.nameWithoutExtension != latest.sourceDigest) {
                mutableModel.update { it.copy(importFileName = "Privately staged recovery package") }
            }
        } else if (latest != null && sourceFile?.nameWithoutExtension != latest.sourceDigest) {
            // A newer opened file has not been reviewed. Never label an older preview as this file.
            operation = null
            mutableModel.update { it.copy(preview = null, conflicts = emptyList(), progressCompleted = 0, progressTotal = 0, canResume = false, hasPreImportSnapshot = false, status = "The selected file is staged privately. Review its scope before importing.") }
        }
    }

    /** Do not hide the only resumable operation behind a newer preview. */
    fun canOpenImport(): Boolean {
        if (mutableModel.value.busy) return false
        if (hasUnfinishedImport()) {
            showError("Resume the confirmed import and resolve its outstanding conflicts before opening another file. Its private source and snapshot are retained.")
            return false
        }
        return true
    }

    fun openImport(uri: Uri?) {
        if (!initialized.isCompleted) { scope.launch { initialized.await(); openImport(uri) }; return }
        if (uri == null) { notice("File selection cancelled. The previous staged file is unchanged."); return }
        if (!canOpenImport()) return
        runAction("The file could not be opened or validated. The previous staged file and any import progress are retained.") {
            val resolver = context.contentResolver
            var displayName = "Recovery file"
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameColumn >= 0 && !cursor.isNull(nameColumn)) displayName = cursor.getString(nameColumn).filterNot(Char::isISOControl).take(200).ifBlank { "Recovery file" }
                    val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) require(cursor.getLong(sizeColumn) <= RecoveryCodec.MAX_BYTES) { "Import must be no larger than 10 MiB." }
                }
            }
            val bytes = requireNotNull(resolver.openInputStream(uri)) { "The document provider did not open the file." }.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    // Read at most one byte beyond the limit, including providers with no size metadata.
                    val count = input.read(buffer, 0, minOf(buffer.size, RecoveryCodec.MAX_BYTES - output.size() + 1))
                    if (count < 0) break
                    if (count == 0) continue
                    require(output.size() + count <= RecoveryCodec.MAX_BYTES) { "Import must be no larger than 10 MiB." }
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            val validated = RecoveryCodec.preview(bytes)
            check(sources.isDirectory || sources.mkdirs()) { "Private staging storage is unavailable." }
            val staged = File(sources, "${validated.digest}.json")
            atomicWrite(staged, bytes)
            atomicWrite(pointer, (validated.digest + "\n" + displayName).toByteArray(Charsets.UTF_8))
            sourceFile = staged
            operation = null
            mutableModel.update { it.copy(importFileName = displayName, preview = null, conflicts = emptyList(), progressCompleted = 0, progressTotal = 0, canResume = false, hasPreImportSnapshot = false, status = "File validated and staged privately. Choose the scope and review before importing.", error = null) }
        }
    }

    fun reviewImport(selection: RecoverySelectionUi, mode: RecoveryImportModeUi) {
        if (hasUnfinishedImport()) { showError("Resume the confirmed import and resolve its conflicts before starting another review."); return }
        runAction("The import could not be reviewed. No new import was confirmed; its private source remains available.") {
            val bytes = sourceFile?.let(::readBoundedPrivateFile)
                ?: operation?.let { RecoveryCodec.encode(it.source) }
                ?: error("Open a recovery file first.")
            present(coordinator.preview(bytes, selection.toRuntime(), mode.toRuntime()))
            mutableModel.update { it.copy(status = "Review the exact counts below. Import starts only after confirmation.") }
        }
    }

    fun confirmImport(id: String) = runAction("The import was interrupted. Saved records and private recovery files are retained; use Resume if available.", reloadAfterFailure = true) {
        val reviewed = requireNotNull(operation) { "Review the file first." }
        require(reviewed.id == id) { "The preview changed. Review the file again." }
        present(coordinator.confirm(reviewed.id, reviewed.sourceDigest, reviewed.scope, reviewed.mode, ::progress))
    }

    fun resumeImport() = runAction("The import could not continue. Saved records and private recovery files are retained; retry Resume.", reloadAfterFailure = true) {
        val current = requireNotNull(operation) { "There is no staged import to resume." }
        present(coordinator.resume(current.id, ::progress))
    }

    fun resolveConflict(key: String, choice: RecoveryConflictChoiceUi) = runAction("The conflict could not be resolved. Both staged values are retained for review.", reloadAfterFailure = true) {
        val current = requireNotNull(operation)
        val runtimeChoice = when (choice) {
            RecoveryConflictChoiceUi.KEEP_LOCAL -> LocalRecoveryCoordinator.ConflictChoice.KEEP_LOCAL
            RecoveryConflictChoiceUi.USE_IMPORT -> LocalRecoveryCoordinator.ConflictChoice.USE_IMPORT
        }
        present(coordinator.resolve(current.id, key, runtimeChoice, ::progress))
    }

    fun snapshotId(): String? = operation?.id

    /** A SAF cancellation never encodes, writes, or reports a saved document. */
    fun saveExport(uri: Uri?, selection: RecoverySelectionUi?, snapshotId: String? = null) {
        if (!initialized.isCompleted) { scope.launch { initialized.await(); saveExport(uri, selection, snapshotId) }; return }
        if (uri == null) { notice("Save cancelled. No recovery file was written."); return }
        runAction("The recovery file could not be completely written. The chosen document may be empty or partial; choose Save again. Local data and private recovery files are unchanged.") {
            val bytes = if (snapshotId != null) coordinator.exportPreImportSnapshot(snapshotId)
                else coordinator.export(requireNotNull(selection) { "Choose what to export again." }.toRuntime())
            require(bytes.size <= RecoveryCodec.MAX_BYTES) { "Export exceeds 10 MiB; select fewer collections." }
            val output = requireNotNull(context.contentResolver.openOutputStream(uri, "wt")) { "The document provider did not open the destination." }
            output.use { stream -> stream.write(bytes); stream.flush() }
            mutableModel.update { it.copy(status = if (snapshotId == null) "Recovery file saved to your chosen document destination." else "Pre-import snapshot saved to your chosen document destination.", error = null) }
        }
    }

    fun testSync(destination: String, collections: Set<SyncCollection>) = runAction("Compatibility checking is unavailable. No sync connection was configured.") {
        require(EndpointPolicy.validate(destination) is ValidationResult.Valid && collections.isNotEmpty()) { "Enter a valid HTTPS destination and select collections." }
        val result = LocalOnlySyncAdapter().probe(SyncSelection(ConnectionId("unconfigured-local-recovery"), collections))
        val message = when (result) {
            is Outcome.Unsupported -> result.reason
            is Outcome.Failure -> result.error.userMessage
            is Outcome.Success -> "No verified replication adapter is configured. Sync remains local only."
        }
        mutableModel.update { it.copy(syncStatus = SyncStatus(), syncTestResult = message) }
    }

    fun pauseSync() = notice("No replication is configured. Local records remain available.")
    fun disconnectSync() = notice("No sync destination or account is connected. Local records are unchanged.")
    fun filePickerUnavailable() = showError("Android could not open the document picker. No file was written or imported; try again when a document provider is available.")
    fun missingExportRequest() = showError("The save selection could not be restored. Choose Save recovery file again; nothing was written.")

    private fun hasUnfinishedImport(): Boolean = operation?.let { it.confirmed && (it.pendingCount > 0 || it.steps.any { step -> step.state == RecoveryStepState.CONFLICT && step.action == RecoveryStepAction.REVIEW }) } ?: false

    private fun runAction(failure: String, reloadAfterFailure: Boolean = false, action: suspend () -> Unit) {
        if (mutableModel.value.busy) return
        mutableModel.update { it.copy(busy = true, error = null, status = null) }
        scope.launch {
            try { withContext(Dispatchers.IO) { action() } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (reloadAfterFailure) {
                    try { withContext(Dispatchers.IO) { operation?.id?.let { journal.read(it) }?.let { present(it) } } }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { /* Preserve the last acknowledged progress and all private files. */ }
                }
                mutableModel.update { it.copy(error = failure, status = null) }
            } finally { mutableModel.update { it.copy(busy = false) } }
        }
    }

    private fun notice(message: String) { mutableModel.update { it.copy(status = message, error = null) } }
    private fun showError(message: String) { mutableModel.update { it.copy(error = message) } }

    private suspend fun inspect(kind: RecoveryRecordKind, id: String): RecoveryRecordState {
        val state = when (kind) {
            RecoveryRecordKind.NOTE -> root.notes.recoveryState(RecordId(id))
            RecoveryRecordKind.EVENT -> root.calendar.recoveryState(RecordId(id))
            RecoveryRecordKind.TASK_LIST -> root.lists.recoveryState(RecordId(id))
            RecoveryRecordKind.LIST_ITEM -> root.lists.itemRecoveryState(RecordId(id))
            RecoveryRecordKind.CONTACT -> root.contacts.recoveryState(RecordId(id))
            RecoveryRecordKind.CONVERSATION -> root.home.recoveryConversationState(ConversationId(id))
            RecoveryRecordKind.MESSAGE -> root.home.recoveryMessageState(MessageId(id))
            RecoveryRecordKind.DRAFT -> root.home.observeDraft(ConversationId(id)).first()?.revision to false
            RecoveryRecordKind.ASSISTANT -> root.settings.observeAssistant().first().revision to false
            RecoveryRecordKind.PREFERENCES -> 0L to false
        }
        return RecoveryRecordState(state.first, state.second)
    }

    private fun progress(value: RecoveryOperation) {
        operation = value
        mutableModel.update { it.copy(preview = previewUi(value), progressCompleted = value.completedCount, progressTotal = value.steps.size, canResume = value.confirmed && value.pendingCount > 0, hasPreImportSnapshot = true) }
    }

    private suspend fun present(value: RecoveryOperation) {
        progress(value)
        val conflicts = if (!value.confirmed) emptyList() else value.steps.filter { it.state == RecoveryStepState.CONFLICT || (it.action == RecoveryStepAction.COPY_NOTE && it.state == RecoveryStepState.APPLIED) }.map { step ->
            val current = currentValue(step)
            val reviewable = step.state == RecoveryStepState.CONFLICT && step.action == RecoveryStepAction.REVIEW
            RecoveryConflictUi(
                id = step.key, title = "${kindLabel(step.kind)} · ${step.id}", baseRevision = step.expectedRevision,
                localRevision = current.first.revision, incomingRevision = step.sourceRevision,
                localValue = current.second?.let(::pretty) ?: if (current.first.tombstoned) "Deleted locally" else "No local record",
                incomingValue = pretty(step.incomingPayload),
                detail = (step.detail ?: "Both values remain in the private recovery journal.") + when {
                    current.first.tombstoned -> " The local deletion is protected."
                    step.kind == RecoveryRecordKind.MESSAGE -> " Existing message text is immutable; the imported text remains in the journal."
                    reviewable && current.first.revision != step.expectedRevision -> " The current local revision differs from the reviewed revision. A replacement will be rechecked and may remain a conflict."
                    else -> ""
                },
                canKeepLocal = reviewable,
                canUseImport = reviewable && step.kind != RecoveryRecordKind.MESSAGE && !current.first.tombstoned,
            )
        }
        val applied = value.steps.count { it.state == RecoveryStepState.APPLIED }
        val skipped = value.steps.count { it.state == RecoveryStepState.SKIPPED }
        val awaiting = value.steps.count { it.state == RecoveryStepState.CONFLICT }
        val copied = value.steps.count { it.action == RecoveryStepAction.COPY_NOTE && it.state == RecoveryStepState.APPLIED }
        val status = when {
            !value.confirmed -> "A validated private preview is ready. Review and confirm before importing."
            value.pendingCount > 0 -> "Import paused with $applied write steps saved and $skipped skipped. ${value.pendingCount} steps remain; Resume continues the confirmed import."
            awaiting > 0 -> "$applied write steps saved and $skipped skipped. $awaiting conflicts need a choice below."
            else -> "Import finished: $applied write steps saved, $skipped skipped${if (copied > 0) ", $copied note conflict copies preserved" else ""}."
        }
        mutableModel.update { it.copy(conflicts = conflicts, status = status) }
    }

    private fun previewUi(value: RecoveryOperation): RecoveryPreviewUi {
        // Archive-finalization receipts are durable steps, not additional package records.
        val records = value.steps.filterNot { it.key.startsWith("FINALIZE_TASK_LIST:") }
        val counts = value.source.counts().toMutableMap().apply {
            if (value.scope.includeSettings) { put("Assistant profile", 1); put("Preferences", 1) }
        }
        return RecoveryPreviewUi(
            id = value.id, counts = counts,
            selection = RecoverySelectionUi(value.scope.collections, value.scope.includeSettings),
            mode = when (value.mode) { RecoveryMode.MERGE -> RecoveryImportModeUi.MERGE; RecoveryMode.REPLACE_MATCHING -> RecoveryImportModeUi.REPLACE_MATCHING },
            newRecords = records.count { it.expectedRevision == null && it.action != RecoveryStepAction.KEEP_TOMBSTONE },
            matchingRecords = records.count { it.expectedRevision != null && it.action != RecoveryStepAction.KEEP_TOMBSTONE },
            conflictCount = records.count { it.isConflict || it.state == RecoveryStepState.CONFLICT },
            tombstoneCount = records.count { it.action == RecoveryStepAction.KEEP_TOMBSTONE },
            warnings = listOf(
                "Only the selected collections${if (value.scope.includeSettings) " and assistant preferences" else ""} will be imported. Other local records are kept.",
                "Connection settings, keys, accounts, attachments and remote execution state are excluded. Restored history cannot send or execute anything.",
                "A private pre-import snapshot is retained. Writes are durable per record; an interrupted import may be partial and can be resumed.",
            ),
        )
    }

    private suspend fun currentValue(step: RecoveryStep): Pair<RecoveryRecordState, String?> {
        val id = step.id
        val payload = when (step.kind) {
            RecoveryRecordKind.NOTE -> root.notes.get(RecordId(id))?.let { json.encodeToString(it) }
            RecoveryRecordKind.EVENT -> root.calendar.get(RecordId(id))?.let { json.encodeToString(it) }
            RecoveryRecordKind.TASK_LIST -> root.lists.getList(RecordId(id))?.let { json.encodeToString(it) }
            RecoveryRecordKind.LIST_ITEM -> json.decodeFromString<ListItem>(step.incomingPayload).listId.let { parent -> root.lists.observeItems(parent).first().firstOrNull { it.id.value == id }?.let { json.encodeToString(it) } }
            RecoveryRecordKind.CONTACT -> root.contacts.get(RecordId(id))?.let { json.encodeToString(it) }
            RecoveryRecordKind.CONVERSATION -> root.home.getConversation(ConversationId(id))?.let { json.encodeToString(it.copy(connectionId = null)) }
            RecoveryRecordKind.MESSAGE -> json.decodeFromString<Message>(step.incomingPayload).conversationId.let { parent -> root.home.observeMessages(parent).first().firstOrNull { it.id.value == id }?.let { json.encodeToString(it.copy(requestId = null, attachmentIds = emptyList(), cards = emptyList(), alternativeToMessageId = null)) } }
            RecoveryRecordKind.DRAFT -> root.home.observeDraft(ConversationId(id)).first()?.let { json.encodeToString(it.copy(attachmentIds = emptyList())) }
            RecoveryRecordKind.ASSISTANT -> json.encodeToString(root.settings.observeAssistant().first().copy(avatarRef = null))
            RecoveryRecordKind.PREFERENCES -> json.encodeToString(root.settings.observePreferences().first())
        }
        return inspect(step.kind, id) to payload
    }

    private fun pretty(payload: String): String = json.encodeToString(JsonElement.serializer(), json.parseToJsonElement(payload))

    private fun restoreSelectedSource() {
        if (!pointer.isFile) return
        require(pointer.length() <= 4096) { "Invalid private staging pointer." }
        val parts = pointer.readText(Charsets.UTF_8).split('\n', limit = 2)
        val digest = parts.first()
        require(digest.matches(Regex("[a-f0-9]{64}"))) { "Invalid private staging identity." }
        val candidate = File(sources, "$digest.json")
        val bytes = readBoundedPrivateFile(candidate)
        require(RecoveryCodec.preview(bytes).digest == digest) { "The staged source changed." }
        sourceFile = candidate
        mutableModel.update { it.copy(importFileName = parts.getOrNull(1)?.take(200) ?: "Staged recovery file") }
    }

    private fun readBoundedPrivateFile(file: File): ByteArray {
        require(file.isFile && file.length() in 1..RecoveryCodec.MAX_BYTES.toLong()) { "The private source is missing or exceeds 10 MiB." }
        return file.inputStream().use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val count = input.read(buffer, 0, minOf(buffer.size, RecoveryCodec.MAX_BYTES - output.size() + 1))
                if (count < 0) break
                if (count == 0) continue
                require(output.size() + count <= RecoveryCodec.MAX_BYTES) { "The private source exceeds 10 MiB." }
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
    }

    private fun atomicWrite(target: File, bytes: ByteArray) {
        val temporary = File(target.parentFile, "${target.name}.pending")
        FileOutputStream(temporary).use { it.write(bytes); it.fd.sync() }
        Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    private fun RecoverySelectionUi.toRuntime() = RecoveryScope(collections, includeSettings)
    private fun RecoveryImportModeUi.toRuntime() = when (this) { RecoveryImportModeUi.MERGE -> RecoveryMode.MERGE; RecoveryImportModeUi.REPLACE_MATCHING -> RecoveryMode.REPLACE_MATCHING }
    private fun kindLabel(kind: RecoveryRecordKind): String = when (kind) {
        RecoveryRecordKind.NOTE -> "Note"; RecoveryRecordKind.EVENT -> "Calendar event"; RecoveryRecordKind.TASK_LIST -> "List"
        RecoveryRecordKind.LIST_ITEM -> "List item"; RecoveryRecordKind.CONTACT -> "Contact"; RecoveryRecordKind.CONVERSATION -> "Conversation"
        RecoveryRecordKind.MESSAGE -> "Message"; RecoveryRecordKind.DRAFT -> "Draft"; RecoveryRecordKind.ASSISTANT -> "Assistant profile"; RecoveryRecordKind.PREFERENCES -> "Preferences"
    }
}
