package com.pocketbotwin.feature.home

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pocketbotwin.core.contracts.ChatService
import com.pocketbotwin.core.contracts.SharedConversations
import androidx.lifecycle.repeatOnLifecycle
import com.pocketbotwin.core.designsystem.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.home.ui.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Identity and connection are independent root-owned values. This screen never changes a provider. */
@Composable
fun HomeScreen(
    repository: HomeRepository,
    assistantName: String,
    profileLabel: String = "Not configured",
    connectionHealth: ConnectionHealth = ConnectionHealth(),
    connectionId: ConnectionId? = null,
    chatService: ChatService? = null,
    canSend: Boolean = chatService != null && connectionId != null,
    onAttachment: (() -> Unit)? = null,
    onVoice: (() -> Unit)? = null,
    onOpenCalendar: () -> Unit = {},
    onOpenNotes: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onOpenRecord: ((RecordRef) -> Unit)? = null,
    draftInsertion: HomeDraftInsertion? = null,
    onDraftInsertionConsumed: (String) -> Unit = {},
    onDraftInsertionResult: (String, Outcome<Unit>) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
    sharedConversations: SharedConversations? = null,
    speechControls: @Composable (HomeUiState) -> Unit = {},
    attachmentPreview: @Composable (List<AttachmentId>) -> Unit = {},
    sharedImagePreview: @Composable (Message) -> Unit = {},
    conversationFiles: @Composable (ConversationId?) -> Unit = {},
    destinationPicker: @Composable (Boolean) -> Unit = {},
) {
    val vm: HomeViewModel = viewModel(key = if (repository.isDemo) "home-demo" else "home", factory = HomeViewModel.factory(repository))
    val state by vm.state.collectAsStateWithLifecycle()
    var historyOpen by rememberSaveable { mutableStateOf(false) }
    var headerExpanded by remember { mutableStateOf(false) }
    val headerLifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(headerLifecycle) {
        headerLifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { headerExpanded = false; kotlinx.coroutines.awaitCancellation() }
    }
    var deviceHistory by rememberSaveable { mutableStateOf(false) }
    var hasOlder by remember { mutableStateOf(false) }
    var sharedMessage by remember { mutableStateOf<String?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    val sharedScope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    suspend fun refreshShared(older: Boolean = false) {
        val source = sharedConversations ?: return
        val conversation = state.conversation ?: return
        if (conversation.connectionId != source.connectionId || state.activeRun?.conversationId == conversation.id || refreshing) return
        refreshing = true
        try { when (val result = source.refresh(conversation.id, older)) {
            is Outcome.Success -> { hasOlder = result.value.hasOlder; sharedMessage = null }
            is Outcome.Failure -> sharedMessage = result.error.userMessage
            is Outcome.Unsupported -> sharedMessage = result.reason
        } } finally { refreshing = false }
    }
    LaunchedEffect(sharedConversations, state.conversation?.id, state.activeRun?.requestId) {
        hasOlder = false; sharedMessage = null
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) { refreshShared(); delay(30_000) }
        }
    }
    DisposableEffect(lifecycleOwner, vm) {
        val observer = LifecycleEventObserver { _, event ->
            if(event==Lifecycle.Event.ON_STOP){vm.flush();vm.stopObservation()}
            if(event==Lifecycle.Event.ON_START && chatService!=null)state.activeRun?.let {vm.observe(chatService,it.requestId)}
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer); vm.flush();vm.stopObservation() }
    }
    LaunchedEffect(Unit){vm.retryOpen()}
    LaunchedEffect(connectionId){connectionId?.let {vm.useDestination(it)}}
    LaunchedEffect(state.activeRun?.requestId, chatService) {
        if (chatService != null) state.activeRun?.let { vm.observe(chatService, it.requestId) }
    }
    LaunchedEffect(draftInsertion?.id, state.conversation?.id, state.loading) {
        if (!state.loading) draftInsertion?.let { vm.insertDraft(it, onDraftInsertionConsumed, onDraftInsertionResult) }
    }
    BackHandler(historyOpen) { historyOpen = false }
    val colors = PocketTheme.colors
    BoxWithConstraints(modifier.fillMaxSize()) {
        val compact = maxHeight < 560.dp || LocalDensity.current.fontScale > 1.5f
        Column(Modifier.fillMaxSize().padding(horizontal = if (maxWidth < 340.dp) 12.dp else 20.dp)) {
            Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("POCKET BOTWIN", style = PocketTypography.label, color = colors.ink)
                    Text(if (repository.isDemo) "DEMO · ISOLATED LOCAL FIXTURES" else "PERSONAL SUPPORT INTERFACE", style = MaterialTheme.typography.labelSmall, color = colors.inkMuted)
                }
                if (compact || !headerExpanded) PageNumberBadge()
                TextButton(onClick = { deviceHistory = false; historyOpen = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text("History") }
                TextButton(onClick = { headerExpanded = !headerExpanded }, modifier = Modifier.heightIn(min = 48.dp).semantics {
                    contentDescription = if (headerExpanded) "Hide Home header" else "Show Home header"
                    stateDescription = if (headerExpanded) "Expanded" else "Collapsed"
                }) { Text(if (headerExpanded) "Hide ↑" else "Show ↓") }
            }
            destinationPicker(state.activeRun == null && !state.submitting)
            HazardDivider()
            CollapsibleHomeHeader(headerExpanded) {
                speechControls(state)
                if (!compact) SectionHeader("HOME", subtitle = "Your personal operation", modifier = Modifier.padding(vertical = 12.dp))
                Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).semantics(mergeDescendants = true) { contentDescription = "AI assistant $assistantName" }) {
                        if (!compact) Text("AI ASSISTANT", style = PocketTypography.label, color = colors.accentStrong)
                        Text(assistantName, style = if (compact) MaterialTheme.typography.headlineSmall else PocketTypography.headline, color = colors.ink, maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                val verificationDetail = connectionHealth.lastVerifiedAtEpochMillis?.let { checked ->
                    "Last verified ${formatCheckedTime(checked)}${if (connectionHealth.stale) " · stale" else ""}"
                } ?: if (connectionHealth.status == ConnectionStatus.CONNECTING) "Verification in progress" else "Not yet verified"
                ConnectionBadge(
                    label = connectionHealth.status.name.replace('_', ' '),
                    detail = if (compact) verificationDetail else "$profileLabel · $verificationDetail",
                    state = when (connectionHealth.status) {
                        ConnectionStatus.CONNECTED -> ConnectionVisualState.Connected
                        ConnectionStatus.CONNECTING -> ConnectionVisualState.Connecting
                        ConnectionStatus.OFFLINE -> ConnectionVisualState.Offline
                        ConnectionStatus.CONNECTION_ERROR -> ConnectionVisualState.Error
                        ConnectionStatus.NOT_CONFIGURED -> ConnectionVisualState.NotConfigured
                    },
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                )
                if (state.activeRun != null && state.activeRun?.conversationId != state.conversation?.id) {
                    TextButton(onClick = vm::jumpToActive) { Text("A run is active in another conversation · Open") }
                }
                state.error?.let { message ->
                    ClippedPanel(containerColor = colors.errorSurface, borderColor = colors.error, contentPadding = PaddingValues(12.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                        Text(message, color = colors.ink, style = MaterialTheme.typography.bodySmall, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                        Row { TextButton(onClick = vm::dismissError) { Text("Dismiss") }; if (state.conversation == null) TextButton(onClick = vm::retryOpen) { Text("Retry opening") } }
                    }
                }
                if (sharedConversations != null && state.conversation?.connectionId == sharedConversations.connectionId) {
                    Row {
                        TextButton(enabled = !refreshing, onClick = { sharedScope.launch { refreshShared() } }) { Text(if (refreshing) "Refreshing?" else "Refresh shared thread") }
                        if (hasOlder) TextButton(enabled = !refreshing, onClick = { sharedScope.launch { refreshShared(true) } }) { Text("Older messages") }
                    }
                    sharedMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
                conversationFiles(state.conversation?.id)
            }
            ConversationBody(state, assistantName, chatService, vm, onOpenCalendar, onOpenNotes, onOpenSettings, onOpenRecord, attachmentPreview, sharedImagePreview, Modifier.weight(1f))
            Composer(state, assistantName, canSend, onChange = vm::edit, onSend = { vm.send(chatService, connectionId) }, onRetrySave = vm::retrySave, onRemoveAttachment = vm::removeAttachment, onAttachment = onAttachment, onVoice = onVoice, onSettings = onOpenSettings, attachmentPreview = attachmentPreview)
        }
    }
    if (historyOpen) {
        if (sharedConversations != null && !deviceHistory) SharedHistoryDialog(sharedConversations,
            onOpen = { vm.openShared(sharedConversations, it) },
            onNew = { vm.createConversation(); historyOpen = false },
            onDeviceHistory = { deviceHistory = true }, onDismiss = { historyOpen = false })
        else HistoryDialog(state, vm, onDismiss = { historyOpen = false })
    }
}

@Composable
private fun ConversationBody(state: HomeUiState, assistantName: String, service: ChatService?, vm: HomeViewModel, onCalendar: () -> Unit, onNotes: () -> Unit, onSettings: () -> Unit, onOpenRecord: ((RecordRef) -> Unit)?, attachmentPreview: @Composable (List<AttachmentId>) -> Unit, sharedImagePreview: @Composable (Message) -> Unit, modifier: Modifier) {
    val reduceMotion=LocalPocketPreferences.current.accessibility.reduceMotion
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var newResponse by remember(state.conversation?.id) { mutableStateOf(false) }
    val nearLatest by remember { derivedStateOf { val layout = list.layoutInfo; layout.totalItemsCount == 0 || (layout.visibleItemsInfo.lastOrNull()?.index ?: 0) >= layout.totalItemsCount - 2 } }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val currentState by rememberUpdatedState(state)
    LaunchedEffect(lifecycle, state.conversation?.id, state.loading) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            snapshotFlow { !currentState.loading && list.layoutInfo.totalItemsCount >= currentState.messages.size + 1 }
                .first { it }
            // Let the loaded message list reach layout before choosing its last item.
            withFrameNanos { }
            list.scrollToItem((list.layoutInfo.totalItemsCount - 1).coerceAtLeast(0))
            newResponse = false
            kotlinx.coroutines.awaitCancellation()
        }
    }
    LaunchedEffect(state.messages.lastOrNull()?.id, state.messages.lastOrNull()?.text?.length, state.runs.firstOrNull()?.state) {
        if (nearLatest) { if (list.layoutInfo.totalItemsCount > 0) if(reduceMotion)list.scrollToItem(list.layoutInfo.totalItemsCount - 1) else list.animateScrollToItem(list.layoutInfo.totalItemsCount - 1); newResponse = false }
        else if (state.messages.lastOrNull()?.role == MessageRole.ASSISTANT) newResponse = true
    }
    Box(modifier.fillMaxWidth()) {
        LazyColumn(state = list, modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
            if (state.loading) item("loading") { CircularProgressIndicator(Modifier.padding(24.dp)) }
            else if (state.messages.isEmpty()) item("empty") {
                ClippedPanel(modifier = Modifier.fillMaxWidth()) {
                    Text("READY WHEN YOU ARE", style = PocketTypography.label, color = PocketTheme.colors.accentStrong)
                    Text("A quiet place to think, plan, and get things done.", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 8.dp))
                    Text("Your conversations and drafts stay on this device. Connect an AI service in Settings when you want to chat.", style = MaterialTheme.typography.bodyMedium, color = PocketTheme.colors.inkMuted, modifier = Modifier.padding(top = 8.dp))
                    TextButton(onClick = onSettings) { Text("Set up a connection") }
                }
            }
            items(state.messages, key = { it.id.value }, contentType = { it.role }) { message -> MessageBubble(message, assistantName, onOpenRecord, attachmentPreview, sharedImagePreview, onRegenerate = if (service != null && state.activeRun == null && !state.submitting && message.role == MessageRole.ASSISTANT) ({ vm.regenerate(service, message) }) else null) }
            items(state.runs.filter { !it.state.isTerminal || it.state != RunState.COMPLETED || it.partialText.isEmpty() }, key = { "run-${it.requestId.value}" }) { run -> RunStatusCard(run, service, vm) }
            if (state.messages.isEmpty()) item("suggestions") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SuggestionButton("Open calendar", onCalendar, Modifier.fillMaxWidth())
                    SuggestionButton("Review notes", onNotes, Modifier.fillMaxWidth())
                }
            }
            item("conversation-bottom") { Spacer(Modifier.fillMaxWidth().height(1.dp).testTag("conversation-bottom")) }
        }
        if (newResponse && !nearLatest) FilledTonalButton(onClick = { scope.launch { if(reduceMotion)list.scrollToItem((list.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)) else list.animateScrollToItem((list.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)); newResponse = false } }, modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp)) { Text("New response ↓") }
    }
}

@Composable
private fun MessageBubble(message: Message, assistantName: String, onOpenRecord: ((RecordRef) -> Unit)?, attachmentPreview: @Composable (List<AttachmentId>) -> Unit, sharedImagePreview: @Composable (Message) -> Unit, onRegenerate: (() -> Unit)?) {
    var confirmAlternative by remember { mutableStateOf(false) }
    val colors = PocketTheme.colors
    val isUser = message.role == MessageRole.USER
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val foreground = if (isUser) colors.railInk else colors.ink
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (isUser) Alignment.End else Alignment.Start) {
        ClippedPanel(containerColor = if (isUser) colors.rail else colors.surface, contentColor = foreground, borderColor = if (isUser) colors.rail else colors.outline, modifier = Modifier.fillMaxWidth(if (isUser) .94f else 1f)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                Text(if (isUser) "YOU" else if (message.role == MessageRole.ASSISTANT) assistantName else "SYSTEM", style = PocketTypography.label, color = if (isUser) colors.railInk else colors.accentStrong, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(formatTime(message.createdAtEpochMillis), style = MaterialTheme.typography.labelSmall, color = foreground)
            }
            if (message.alternativeToMessageId != null) Text("Alternative response", style = MaterialTheme.typography.labelSmall, color = foreground)
            SelectionContainer { Column(Modifier.padding(top = 9.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { MarkdownText(message.text, foreground) } }
            if (message.attachmentIds.isNotEmpty()) attachmentPreview(message.attachmentIds) else if(message.remoteImageIds.isNotEmpty()) sharedImagePreview(message)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { clipboard.setText(AnnotatedString(message.text)) }, colors = ButtonDefaults.textButtonColors(contentColor = foreground), modifier = Modifier.semantics { contentDescription = "Copy message" }) { Text("Copy") }
                TextButton(onClick = { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, message.text) }, "Share message")) }, colors = ButtonDefaults.textButtonColors(contentColor = foreground), modifier = Modifier.semantics { contentDescription = "Share message" }) { Text("Share") }
            }
        }
        message.cards.forEach { card -> SafeCard(card, onOpenRecord) }
        if (onRegenerate != null) TextButton(onClick = { confirmAlternative = true }) { Text("Generate alternative") }
    }
    if (confirmAlternative) AlertDialog(onDismissRequest = { confirmAlternative = false }, title = { Text("Generate another response?") }, text = { Text("This sends the original question to its original connection as a new turn. The previous response stays in your history and the new alternative is linked to it.") }, confirmButton = { TextButton(onClick = { confirmAlternative = false; onRegenerate?.invoke() }) { Text("Generate alternative") } }, dismissButton = { TextButton(onClick = { confirmAlternative = false }) { Text("Cancel") } })
}

@Composable
private fun MarkdownText(text: String, color: androidx.compose.ui.graphics.Color) {
    val blocks = remember(text) { SafeMarkdown.parse(text) }
    blocks.forEach { block ->
        when (block) {
            is MarkdownBlock.Paragraph -> Text(block.text, color = color, style = MaterialTheme.typography.bodyLarge)
            is MarkdownBlock.Heading -> Text(block.text, color = color, style = if (block.level <= 2) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            is MarkdownBlock.Bullet -> Text("• ${block.text}", color = color, style = MaterialTheme.typography.bodyLarge)
            is MarkdownBlock.Quote -> Text(block.text, color = color, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 12.dp))
            is MarkdownBlock.Code -> {
                val clipboard = LocalClipboardManager.current
                Column(Modifier.fillMaxWidth().border(1.dp, color.copy(alpha = .35f)).padding(10.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(block.language.ifBlank { "Code" }, color = color, style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = { clipboard.setText(AnnotatedString(block.text)) }, colors = ButtonDefaults.textButtonColors(contentColor = color)) { Text("Copy code") }
                    }
                    Text(block.text, color = color, fontFamily = FontFamily.Monospace, fontSize = 13.sp, modifier = Modifier.horizontalScroll(rememberScrollState()))
                }
            }
        }
    }
}

@Composable
private fun SafeCard(card: CardEnvelope, onOpenRecord: ((RecordRef) -> Unit)?) {
    when (val content = remember(card) { CardValidator.present(card) }) {
        is CardPresentation.Text -> ClippedPanel(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) { SelectionContainer { Text(content.text) } }
        is CardPresentation.Record -> ClippedPanel(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
            Text(content.title, style = PocketTypography.label, color = PocketTheme.colors.accentStrong)
            SelectionContainer { Text(content.text, modifier = Modifier.padding(top = 8.dp)) }
            content.fields.forEach { (key, value) -> Text("$key: $value", style = MaterialTheme.typography.bodyMedium) }
            if (onOpenRecord != null) TextButton(onClick = { onOpenRecord(content.ref) }) { Text("Open ${content.ref.kind.name.lowercase().replace('_', ' ')}") }
            Text("Saved snapshot · available even if the source changes", style = MaterialTheme.typography.labelSmall, color = PocketTheme.colors.inkMuted)
        }
    }
}

@Composable
private fun RunStatusCard(run: RunRecord, service: ChatService?, vm: HomeViewModel) {
    var confirmRelease by remember(run.requestId) { mutableStateOf(false) }
    val description = runStateDescription(run.state)
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(run.approval) { while (run.approval != null) { now = System.currentTimeMillis(); delay(1000) } }
    ClippedPanel(modifier = Modifier.fillMaxWidth()) {
        if (run.state in setOf(RunState.SUBMITTING, RunState.ACCEPTED, RunState.STREAMING, RunState.RECONNECTING, RunState.STOP_REQUESTED)) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp).semantics { contentDescription = "Request in progress" })
        }
        Text(run.state.name.replace('_', ' '), style = PocketTypography.label, color = PocketTheme.colors.accentStrong, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        Text(description, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
        run.activity?.let { label ->
            Text((if (run.state.isTerminal) "Last activity: " else "Activity: ") + label,
                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp).semantics { liveRegion = LiveRegionMode.Polite })
        }
        Text("Origin profile: ${run.originConnectionId.value}", style = MaterialTheme.typography.labelSmall, color = PocketTheme.colors.inkMuted, modifier = Modifier.padding(top = 6.dp))
        if (run.activeSlotReleased) Text("Local active slot released · remote outcome is still unknown unless confirmed above", style = MaterialTheme.typography.bodySmall, color = PocketTheme.colors.inkMuted)
        run.error?.let { Text(it.userMessage, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp)) }
        run.approval?.let { request ->
            HorizontalDivider(Modifier.padding(vertical = 10.dp))
            Text(request.operation, style = MaterialTheme.typography.titleMedium)
            Text("Resource: ${request.affectedResource}\nPurpose: ${request.purpose}\nDestination: ${request.destination}", style = MaterialTheme.typography.bodyMedium)
            request.previewText?.let { preview -> SelectionContainer { Text(preview,style=MaterialTheme.typography.bodySmall,modifier=Modifier.heightIn(max=240.dp).verticalScroll(rememberScrollState())) } }
            if (request.fields.isNotEmpty()) Text("Data: ${request.fields.joinToString()}", style = MaterialTheme.typography.bodySmall)
            Text(if (now >= request.expiresAtEpochMillis) "This approval expired. Check status." else "Expires ${formatTime(request.expiresAtEpochMillis)}", style = MaterialTheme.typography.labelSmall)
            val canDecide = service != null && run.state == RunState.AWAITING_APPROVAL && now < request.expiresAtEpochMillis && request.actionId !in run.approvalDecisionAttempts
            Row {
                TextButton(onClick = { service?.let { vm.approve(it, run, ApprovalChoice.APPROVE_ONCE) } }, enabled = canDecide) { Text("Approve once") }
                TextButton(onClick = { service?.let { vm.approve(it, run, ApprovalChoice.DENY) } }, enabled = canDecide) { Text("Deny") }
            }
        }
        if (run.state == RunState.UNKNOWN_OUTCOME && !run.activeSlotReleased) TextButton(onClick = { confirmRelease = true }, enabled = service != null) { Text("Continue with a new turn…") }
        if (!run.state.isTerminal && run.state != RunState.DRAFT) Row {
            TextButton(onClick = { service?.let { vm.reconcile(it, run.requestId) } }, enabled = service != null) { Text("Check status") }
            if (run.remoteRunId != null) TextButton(onClick = { service?.let { vm.stop(it, run.requestId) } }, enabled = service != null && !run.stopAttempted) { Text(if (run.stopAttempted) "Stop requested" else "Stop") }
        }
    }
    if (confirmRelease) AlertDialog(onDismissRequest = { confirmRelease = false }, title = { Text("Release this device's active slot?") }, text = { Text("The server may still be working and may still perform actions. This only lets you start a new turn on this device. It does not cancel, complete, or resend this run. Its unknown outcome and saved response remain in history. Avoid repeating the same task until you have checked the server.") }, confirmButton = { TextButton(onClick = { confirmRelease = false; service?.let { vm.releaseUnknown(it, run.requestId) } }) { Text("Release local slot") } }, dismissButton = { TextButton(onClick = { confirmRelease = false }) { Text("Keep checking") } })
}


@Composable
private fun Composer(state: HomeUiState, assistantName: String, connected: Boolean, onChange: (String) -> Unit, onSend: () -> Unit, onRetrySave: () -> Unit, onRemoveAttachment: (AttachmentId) -> Unit, onAttachment: (() -> Unit)?, onVoice: (() -> Unit)?, onSettings: () -> Unit, attachmentPreview: @Composable (List<AttachmentId>) -> Unit) {
    val clipboard = LocalClipboardManager.current
    val colors = PocketTheme.colors
    Column(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 12.dp)) {
        HazardDivider(Modifier.padding(bottom = 8.dp))
        ClippedPanel(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(10.dp), borderColor = if (state.editor.failure != null) colors.error else colors.outline) {
            TerminalTextField(value = state.editor.text, onValueChange = onChange, placeholder = "Message $assistantName…", minLines = 1, maxLines = 5, modifier = Modifier.fillMaxWidth().testTag("chat-composer").semantics { contentDescription = "Message $assistantName" })
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { onAttachment?.invoke() }, enabled = onAttachment != null, modifier = Modifier.size(48.dp).semantics { contentDescription = if (onAttachment == null) "Attachments unavailable" else "Add attachment" }) { ComposerIcon("attach", colors.ink) }
                IconButton(onClick = { onVoice?.invoke() }, enabled = onVoice != null, modifier = Modifier.size(48.dp).semantics { contentDescription = if (onVoice == null) "Voice unavailable" else "Voice input" }) { ComposerIcon("voice", colors.ink) }
                Spacer(Modifier.weight(1f))
                FilledIconButton(onClick = if (connected) onSend else onSettings, enabled = !state.submitting && (if (connected) (state.editor.text.isNotBlank() || state.attachmentIds.isNotEmpty()) && state.activeRun == null && state.submittedEditRevision != state.editor.editRevision else true), shape = PocketShapes.button, modifier = Modifier.size(48.dp).semantics { contentDescription = if (state.submitting) "Sending message" else if (connected) "Send message" else "Configure AI connection" }) { ComposerIcon(if (connected) "send" else "settings", MaterialTheme.colorScheme.onPrimary) }
            }
            if (state.attachmentIds.isNotEmpty()) Column(Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState())) {
            attachmentPreview(state.attachmentIds)
            state.attachmentIds.forEachIndexed { index, id -> Row(verticalAlignment = Alignment.CenterVertically) { Text("Attachment ${index + 1}", style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f)); TextButton(onClick = { onRemoveAttachment(id) }) { Text("Remove") } } }
            }
            Text(when { state.editor.failure != null -> "Not saved · your text is still here"; state.saving || state.editor.dirty -> "Saving draft…"; else -> "Draft saved on this device" }, style = MaterialTheme.typography.labelSmall, color = if (state.editor.failure != null) colors.error else colors.inkMuted)
            state.editor.failure?.let { message ->
                Text(message, style = MaterialTheme.typography.bodySmall, color = colors.error)
                Row { TextButton(onClick = onRetrySave) { Text("Retry save") }; TextButton(onClick = { clipboard.setText(AnnotatedString(state.editor.text)) }) { Text("Copy draft") } }
            }
        }
    }
}

@Composable
private fun HistoryDialog(state: HomeUiState, vm: HomeViewModel, onDismiss: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var showArchived by rememberSaveable { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<Conversation?>(null) }
    var deleteTarget by remember { mutableStateOf<Conversation?>(null) }
    var title by remember { mutableStateOf("") }
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = PocketShapes.panel, color = PocketTheme.colors.surface, modifier = Modifier.fillMaxWidth().fillMaxHeight(.88f)) {
            Column(Modifier.padding(16.dp)) {
                Text("LOCAL HISTORY", style = PocketTypography.headline)
                Text("Stored on this device", style = MaterialTheme.typography.labelSmall, color = PocketTheme.colors.inkMuted)
                TerminalTextField(query, { query = it }, label = "Search conversation titles", singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(showArchived, { showArchived = it }); Text("Include archived"); Spacer(Modifier.weight(1f)) }
                Button(onClick = { vm.createConversation(); onDismiss() }, modifier = Modifier.fillMaxWidth()) { Text("New conversation") }
                val matches = state.conversations.filter { (showArchived || !it.archived) && it.title.contains(query.trim(), ignoreCase = true) }
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
                    if (matches.isEmpty()) item { Text(if (query.isBlank()) "No conversations yet" else "No matching conversations") }
                    items(matches, key = { it.id.value }) { conversation ->
                        ClippedPanel(contentPadding = PaddingValues(10.dp), modifier = Modifier.fillMaxWidth()) {
                            TextButton(onClick = { vm.openConversation(conversation); onDismiss() }, modifier = Modifier.fillMaxWidth()) { Text(conversation.title, modifier = Modifier.fillMaxWidth(), maxLines = 3, overflow = TextOverflow.Ellipsis) }
                            if (conversation.archived) Text("Archived", style = MaterialTheme.typography.labelSmall)
                            Row { TextButton(onClick = { renameTarget = conversation; title = conversation.title }) { Text("Rename") }; TextButton(onClick = { vm.archive(conversation) }) { Text(if (conversation.archived) "Restore" else "Archive") } }
                            TextButton(onClick = { deleteTarget = conversation }) { Text("Delete local copy", color = PocketTheme.colors.error) }
                        }
                    }
                }
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text("Close") }
            }
        }
    }
    renameTarget?.let { target -> AlertDialog(onDismissRequest = { renameTarget = null }, title = { Text("Rename conversation") }, text = { TerminalTextField(title, { title = it }, label = "Title", singleLine = true) }, confirmButton = { TextButton(onClick = { vm.rename(target, title); renameTarget = null }, enabled = RecordValidators.title(title) is ValidationResult.Valid) { Text("Save") } }, dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Cancel") } }) }
    deleteTarget?.let { target -> AlertDialog(onDismissRequest = { deleteTarget = null }, title = { Text("Delete local copy?") }, text = { Text("Delete “${target.title}”, its messages, and its draft from this device? This does not delete a remote session or erase provider history.") }, confirmButton = { TextButton(onClick = { vm.deleteLocal(target); deleteTarget = null }) { Text("Delete local copy") } }, dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("Cancel") } }) }
}

@Composable
private fun formatTime(value: Long): String { val p=LocalPocketPreferences.current.dateTime;return runCatching { DateTimeFormatter.ofPattern(if(p.use24HourTime) "HH:mm" else "h:mm a").withZone(ZoneId.of(p.timeZoneId)).format(Instant.ofEpochMilli(value)) }.getOrDefault("") }

@Composable
private fun ComposerIcon(kind: String, tint: androidx.compose.ui.graphics.Color) {
    Canvas(Modifier.size(24.dp).clearAndSetSemantics { }) {
        val sx = size.width / 24f
        val sy = size.height / 24f
        fun point(x: Float, y: Float) = androidx.compose.ui.geometry.Offset(x * sx, y * sy)
        val stroke = androidx.compose.ui.graphics.drawscope.Stroke(width = 2f * sx, cap = androidx.compose.ui.graphics.StrokeCap.Round)
        when (kind) {
            "attach" -> { drawLine(tint, point(4f, 12f), point(20f, 12f), strokeWidth = stroke.width); drawLine(tint, point(12f, 4f), point(12f, 20f), strokeWidth = stroke.width) }
            "voice" -> { drawRoundRect(tint, point(9f, 2f), androidx.compose.ui.geometry.Size(6f*sx, 12f*sy), androidx.compose.ui.geometry.CornerRadius(3f*sx), style = stroke); drawArc(tint, 0f, 180f, false, point(5f, 7f), androidx.compose.ui.geometry.Size(14f*sx, 12f*sy), style = stroke); drawLine(tint, point(12f, 19f), point(12f, 23f), strokeWidth = stroke.width) }
            "send" -> { val path = androidx.compose.ui.graphics.Path().apply { moveTo(3f*sx, 3f*sy); lineTo(22f*sx, 12f*sy); lineTo(3f*sx, 21f*sy); lineTo(7f*sx, 12f*sy); close() }; drawPath(path, tint) }
            else -> { drawCircle(tint, 8f*sx, point(12f, 12f), style = stroke); drawLine(tint, point(8f, 12f), point(16f, 12f), strokeWidth = stroke.width); drawLine(tint, point(12f, 8f), point(12f, 16f), strokeWidth = stroke.width) }
        }
    }
}

@Composable
private fun formatCheckedTime(value: Long): String { val p=LocalPocketPreferences.current.dateTime;return runCatching { DateTimeFormatter.ofPattern(if(p.use24HourTime) "MMM d, HH:mm" else "MMM d, h:mm a").withZone(ZoneId.of(p.timeZoneId)).format(Instant.ofEpochMilli(value)) }.getOrDefault("unknown time") }
