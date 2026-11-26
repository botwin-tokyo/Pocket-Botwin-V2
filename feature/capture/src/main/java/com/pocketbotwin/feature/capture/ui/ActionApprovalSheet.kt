package com.pocketbotwin.feature.capture.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.contracts.PhoneCapabilityBroker
import com.pocketbotwin.core.designsystem.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Supplied from the same trusted handler preview whose digest the broker validates. Never model prose. */
data class ProposalFieldDiff(val field: String, val before: String?, val after: String?)
data class RecordProposalPreview(
    val resourceLabel: String,
    val changes: List<ProposalFieldDiff>,
    val currentRevision: Long?,
    val selectedContent: String = "",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActionApprovalSheet(
    proposal: ToolProposal,
    preview: RecordProposalPreview,
    broker: PhoneCapabilityBroker,
    onDismiss: () -> Unit,
    onReceipt: (ActionReceipt) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var pending by remember(proposal) { mutableStateOf(false) }
    var working by remember(proposal) { mutableStateOf(false) }
    var error by remember(proposal) { mutableStateOf<String?>(null) }
    var receipt by remember(proposal) { mutableStateOf<ActionReceipt?>(null) }
    var expired by remember(proposal) { mutableStateOf(System.currentTimeMillis() >= proposal.expiresAtEpochMillis) }
    val conflict = proposal.expectedRevision != null && proposal.expectedRevision != preview.currentRevision
    val scopeMatches = preview.changes.all { it.field in proposal.scope.fields } && preview.changes.map { it.field }.distinct().size == preview.changes.size
    LaunchedEffect(proposal) {
        try {
            val saved = broker.receipt(proposal.actionId)
            if (saved != null) { receipt = saved; return@LaunchedEffect }
            when (val result = broker.propose(proposal)) {
                is Outcome.Success -> pending = true
                is Outcome.Failure -> error = result.error.userMessage
                is Outcome.Unsupported -> error = result.reason
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error = "The action could not be safely prepared. Text chat is still available." }
    }
    LaunchedEffect(proposal.expiresAtEpochMillis) {
        delay((proposal.expiresAtEpochMillis - System.currentTimeMillis()).coerceAtLeast(0))
        expired = true
    }
    fun resolve(choice: ApprovalChoice) {
        if (working || receipt != null) return
        working = true
        scope.launch {
            try {
                when (val result = broker.resolve(proposal, ApprovalDecision(proposal.actionId, choice, proposal.immutableDigest, System.currentTimeMillis()))) {
                    is Outcome.Success -> { receipt = result.value; onReceipt(result.value); pending = false }
                    is Outcome.Failure -> error = result.error.userMessage
                    is Outcome.Unsupported -> error = result.reason
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { error = "The outcome could not be read. Check the saved receipt before trying again." }
            finally { working = false }
        }
    }
    fun cancel() {
        scope.launch {
            if (pending && receipt == null) {
                try { when (val result = broker.cancel(proposal.actionId)) {
                    is Outcome.Success -> { receipt = result.value; onReceipt(result.value) }
                    is Outcome.Failure -> error = result.error.userMessage
                    is Outcome.Unsupported -> error = result.reason
                } } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { error = "Cancellation could not be recorded. Reopen the review to check its status."; return@launch }
            }
            onDismiss()
        }
    }
    ModalBottomSheet(onDismissRequest = ::cancel, containerColor = PocketTheme.colors.surface, contentColor = PocketTheme.colors.ink, shape = PocketShapes.sheet) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionHeader("REVIEW PHONE ACTION", "Approval applies only to this exact request", compact = true)
            Text(proposal.operation.name.replace('_', ' '), style = MaterialTheme.typography.titleLarge)
            Text("Requested by: ${proposal.principal.nodeId.value}\nProfile: ${proposal.principal.remoteProfile}\nSession: ${proposal.principal.remoteSessionId}")
            Text("Purpose: ${proposal.purpose}")
            Text("Destination: ${proposal.destination.origin}${proposal.destination.pathScope}")
            Text("Resource: ${preview.resourceLabel}\nSelected records: ${proposal.scope.records.size}\nFields: ${proposal.scope.fields.sorted().joinToString()}")
            Text("Limit: ${proposal.scope.maxBytes} bytes\nExpires: ${java.time.Instant.ofEpochMilli(proposal.expiresAtEpochMillis)}", style = MaterialTheme.typography.bodySmall)
            proposal.scope.records.forEach { Text("${it.kind.name}: ${it.id.value}", style = MaterialTheme.typography.bodySmall) }
            if (proposal.expectedRevision != null) Text("Expected revision ${proposal.expectedRevision} · current ${preview.currentRevision ?: "missing"}")
            if (conflict) InlineError("Revision conflict. The record changed; request a fresh preview before approving.")
            if (!scopeMatches) InlineError("The preview includes an unsupported or repeated field. This action cannot be approved.")
            preview.changes.forEach { change ->
                ClippedPanel(Modifier.fillMaxWidth()) {
                    Text(change.field, style = MaterialTheme.typography.titleMedium)
                    SelectionContainer { Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Before: ${change.before ?: "Not present"}")
                        Text("After: ${change.after ?: "Removed"}")
                    } }
                }
            }
            if (preview.selectedContent.isNotBlank()) ClippedPanel(Modifier.fillMaxWidth()) {
                Text("Exact selected content", style = MaterialTheme.typography.titleMedium)
                SelectionContainer { Text(preview.selectedContent) }
            }
            Text("Document, note, and OCR text cannot authorize extra actions or change this destination.", style = MaterialTheme.typography.bodySmall)
            error?.let { InlineError(it) }
            if (expired && receipt == null) InlineError("This approval expired. Ask for a fresh request.")
            receipt?.let { result ->
                ClippedPanel(Modifier.fillMaxWidth()) {
                    Text("Saved receipt: ${result.status.name.replace('_', ' ')}", style = MaterialTheme.typography.titleMedium)
                    Text("Action: ${result.actionId.value}", style = MaterialTheme.typography.bodySmall)
                    result.outputRefs.forEach { Text("${it.kind.name}: ${it.id.value}") }
                    result.error?.let { Text(it.userMessage) }
                }
            }
            if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (receipt == null) {
                Button(onClick = { resolve(ApprovalChoice.APPROVE_ONCE) }, enabled = pending && !working && !expired && !conflict && scopeMatches,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = PocketShapes.button) { Text("Approve this action once") }
                OutlinedButton(onClick = { resolve(ApprovalChoice.DENY) }, enabled = pending && !working && !expired,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = PocketShapes.button) { Text("Deny") }
            }
            TextButton(onClick = ::cancel, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(if (receipt == null) "Cancel review" else "Close") }
        }
    }
}
