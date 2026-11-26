package com.pocketbotwin.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import com.pocketbotwin.feature.meetings.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pocketbotwin.core.designsystem.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.home.HomeScreen
import com.pocketbotwin.feature.home.HomeDraftInsertion
import com.pocketbotwin.feature.calendar.ui.CalendarScreen
import com.pocketbotwin.feature.lists.ui.ListsScreen
import com.pocketbotwin.feature.notes.ui.NotesScreen
import com.pocketbotwin.feature.contacts.ui.ContactsScreen
import com.pocketbotwin.core.platform.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.CompletableDeferred
import com.pocketbotwin.feature.capture.ui.CaptureSheet
import com.pocketbotwin.feature.capture.domain.CaptureDestination
import com.pocketbotwin.feature.settings.ui.SettingsScreen
import com.pocketbotwin.feature.settings.ui.ConnectionScreen

class MainActivity:ComponentActivity() {
    private val workoutRequest=kotlinx.coroutines.flow.MutableStateFlow(0)
    private val breathingRequest=kotlinx.coroutines.flow.MutableStateFlow(0)
    private val breathingUri=kotlinx.coroutines.flow.MutableStateFlow<android.net.Uri?>(null)
    private val transferRequest=kotlinx.coroutines.flow.MutableStateFlow(0)
    private fun inspectTransfer(intent:android.content.Intent?) {if(intent?.getBooleanExtra("open_transfer",false)==true){transferRequest.value++;intent.removeExtra("open_transfer")}}
    private val meetingRequest=kotlinx.coroutines.flow.MutableStateFlow(0)
    private val healthRequest=kotlinx.coroutines.flow.MutableStateFlow(0)
    private val noticeRequest=kotlinx.coroutines.flow.MutableStateFlow<Pair<String,String?>?>(null)
    private fun inspectNotice(intent:android.content.Intent?) {
        inspectTransfer(intent)
        if(intent?.getBooleanExtra("open_meeting",false)==true){meetingRequest.value++;intent.removeExtra("open_meeting")}
        if(intent?.getBooleanExtra("open_breathing",false)==true){breathingRequest.value++;intent.removeExtra("open_breathing")}
        if(intent?.action==android.content.Intent.ACTION_SEND && intent.type in setOf("text/csv","text/comma-separated-values")){breathingUri.value=androidx.core.content.IntentCompat.getParcelableExtra(intent,android.content.Intent.EXTRA_STREAM,android.net.Uri::class.java);breathingRequest.value++}
        if(intent?.getBooleanExtra("open_workout",false)==true) {workoutRequest.value++;intent.removeExtra("open_workout")}
        if(intent?.getBooleanExtra("open_health",false)==true) { healthRequest.value++; intent.removeExtra("open_health") }
        val route=intent?.getStringExtra(OwnNotificationCenter.EXTRA_ROUTE) ?: return
        val id=intent.getStringExtra(OwnNotificationCenter.EXTRA_RECORD_ID)
        if(runCatching {OwnNoticeRoute.valueOf(route)}.isFailure || id?.let {runCatching {RecordId(it)}.isFailure}==true)return
        noticeRequest.value=route to id
    }
    override fun onNewIntent(intent:android.content.Intent){super.onNewIntent(intent);setIntent(intent);inspectNotice(intent)}
    override fun onStart(){super.onStart();(application as PocketApplication).root.isForeground=true}
    override fun onStop(){(application as PocketApplication).root.isForeground=false;super.onStop()}
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState);enableEdgeToEdge();inspectNotice(intent)
        setContent {
            val vm:AppViewModel=viewModel()
            val assistant by vm.assistant.collectAsStateWithLifecycle()
            val preferences by vm.preferences.collectAsStateWithLifecycle()
            val onboarded by vm.onboarded.collectAsStateWithLifecycle()
            val error by vm.error.collectAsStateWithLifecycle()
            val profiles by vm.connections.collectAsStateWithLifecycle()
            var historyProfileId by rememberSaveable { mutableStateOf<String?>(null) }
            val activeProfile by vm.activeConnection.collectAsStateWithLifecycle()
            val connectionHealth by vm.root.connections.health.collectAsStateWithLifecycle()
            val homeProfile = resolveHomeChatProfile(preferences.homeChatTarget,profiles,activeProfile)
            LaunchedEffect(homeProfile) {
                if(homeProfile?.mode==ConnectionMode.DOTS && !vm.root.connections.canSend(homeProfile.id))vm.root.connections.test(homeProfile,"")
            }
            val homeConnection = homeProfile?.id
            val sharedProfile = homeProfile?.takeIf {it.mode==ConnectionMode.COMPANION}
            val sharedHistory = remember(sharedProfile) { sharedProfile?.let(vm.root.connections::sharedHistory) }
            var settingsPage by rememberSaveable { mutableStateOf("main") }
            val dark=when(preferences.theme){ThemeMode.LIGHT->false;ThemeMode.DARK,ThemeMode.EVA_UNIT_01,ThemeMode.EVA_UNIT_02,ThemeMode.EVA_UNIT_03->true;ThemeMode.SYSTEM->isSystemInDarkTheme()}
            var destination by rememberSaveable { mutableStateOf(TerminalDestination.Home) }
            val openMeeting by meetingRequest.collectAsStateWithLifecycle()
            LaunchedEffect(openMeeting){if(openMeeting>0){destination=TerminalDestination.Meeting;settingsPage="main"}}
            val openWorkout by workoutRequest.collectAsStateWithLifecycle()
            LaunchedEffect(openWorkout) {if(openWorkout>0)destination=TerminalDestination.Workout}
            val openBreathing by breathingRequest.collectAsStateWithLifecycle()
            val importBreathingUri by breathingUri.collectAsStateWithLifecycle()
            LaunchedEffect(openBreathing){if(openBreathing>0)destination=TerminalDestination.Breathing}
            val openTransfer by transferRequest.collectAsStateWithLifecycle()
            LaunchedEffect(openTransfer){if(openTransfer>0)destination=TerminalDestination.Transfer}
            val openHealth by healthRequest.collectAsStateWithLifecycle()
            LaunchedEffect(openHealth) { if(openHealth>0) {destination=TerminalDestination.Health;settingsPage="main"} }
            val savedDestinations=rememberSaveableStateHolder()
            val scope=rememberCoroutineScope()
            var pendingReminder by remember { mutableStateOf<CalendarEvent?>(null) }
            val reminderStatus by vm.root.reminders.status.collectAsStateWithLifecycle()
            val notifyPermission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->pendingReminder?.let {event->scope.launch {vm.root.reminders.schedule(event,preferences.dateTime.timeZoneId)}};pendingReminder=null }
            fun scheduleReminder(event:CalendarEvent){
                if(android.os.Build.VERSION.SDK_INT>=33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED){pendingReminder=event;notifyPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)}
                else scope.launch {vm.root.reminders.schedule(event,preferences.dateTime.timeZoneId)}
            }
            var importCandidate by remember { mutableStateOf<Contact?>(null) }
            var importError by remember { mutableStateOf<String?>(null) }
            val contactPicker=rememberLauncherForActivityResult(ActivityResultContracts.PickContact()) { uri->if(uri!=null)scope.launch { when(val result=SelectedContactReader.readSelected(this@MainActivity,uri)){is Outcome.Success->{importCandidate=result.value;importError=null};is Outcome.Failure->importError=result.error.userMessage;is Outcome.Unsupported->importError=result.reason} } }
            var selectedKind by rememberSaveable { mutableStateOf("") }
            var selectedId by rememberSaveable { mutableStateOf("") }
            var localOpenGeneration by rememberSaveable { mutableStateOf(0L) }
            var selectedContext by rememberSaveable { mutableStateOf("") }
            var contextReview by rememberSaveable { mutableStateOf(false) }
            var insertion by remember { mutableStateOf<HomeDraftInsertion?>(null) }
            var captureOpen by rememberSaveable { mutableStateOf(false) }
            var captureAck by remember { mutableStateOf<CompletableDeferred<Outcome<Unit>>?>(null) }
            fun openRecord(ref:RecordRef) { localOpenGeneration++;selectedKind=ref.kind.name;selectedId=ref.id.value;destination=when(ref.kind){RecordKind.CALENDAR_EVENT->TerminalDestination.Calendar;RecordKind.TASK_LIST,RecordKind.LIST_ITEM->TerminalDestination.Lists;RecordKind.NOTE->TerminalDestination.Notes;RecordKind.CONTACT->TerminalDestination.Contacts;else->TerminalDestination.Home} }
            val incomingNotice by noticeRequest.collectAsStateWithLifecycle()
            LaunchedEffect(incomingNotice){incomingNotice?.let {(route,id)->
                when(OwnNoticeRoute.valueOf(route)) {
                    OwnNoticeRoute.CALENDAR_EVENT->id?.let {openRecord(RecordRef(RecordKind.CALENDAR_EVENT,RecordId(it)))}
                    OwnNoticeRoute.NOTE->id?.let {openRecord(RecordRef(RecordKind.NOTE,RecordId(it)))}
                    OwnNoticeRoute.TASK_LIST->id?.let {openRecord(RecordRef(RecordKind.TASK_LIST,RecordId(it)))}
                    OwnNoticeRoute.PHONE_APPROVAL->{destination=TerminalDestination.Settings;settingsPage="phone-bridge"}
                    else->destination=TerminalDestination.Home
                };noticeRequest.value=null
            }}
            fun reviewContext(ref:RecordRef) { scope.launch { try { selectedContext=when(ref.kind){RecordKind.CALENDAR_EVENT->vm.root.calendar.get(ref.id)?.let { "Selected local event: ${it.title}\n${it.schedule}\nLocation: ${it.location}\n${it.notes}" };RecordKind.TASK_LIST->vm.root.lists.getList(ref.id)?.let { list->"Selected local list: ${list.title}\n"+vm.root.lists.observeItems(ref.id).first().joinToString("\n") { item->"${if(item.completed) "[x]" else "[ ]"} ${item.title}" } };RecordKind.NOTE->vm.root.notes.get(ref.id)?.let { "Selected local note: ${it.title}\n${it.body}" };RecordKind.CONTACT->vm.root.contacts.get(ref.id)?.let { "Selected local contact: ${it.displayName}\n${it.phones.joinToString { f->f.value }}\n${it.emails.joinToString { f->f.value }}\n${it.organization}\n${it.notes}" };else->null} ?: "Source record is no longer available";if(selectedContext.length>90_000)selectedContext=selectedContext.take(89_850)+"\n[Selection shortened to fit chat. Open the original record for the full text.]";contextReview=true } catch(c:kotlinx.coroutines.CancellationException){throw c} catch(_:Exception){selectedContext="Could not read the selected record. Retry from its destination.";contextReview=true} } }
            var notice by remember { mutableStateOf<String?>(null) }
            var homeAttempt by remember { mutableStateOf(0) }
            val history=remember(vm,homeAttempt) { try { Result.success(vm.root.home) } catch(e:Exception){Result.failure(e)} }
            BackHandler(destination!=TerminalDestination.Home || settingsPage!="main") { if(settingsPage!="main")settingsPage="main" else destination=TerminalDestination.Home }
            PocketTheme(dark,preferences) {
                SideEffect { enableEdgeToEdge(statusBarStyle=if(dark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT) else SystemBarStyle.light(android.graphics.Color.TRANSPARENT,android.graphics.Color.TRANSPARENT),navigationBarStyle=if(dark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT) else SystemBarStyle.light(android.graphics.Color.TRANSPARENT,android.graphics.Color.TRANSPARENT)) }
                TerminalScaffold(destination,{destination=it;settingsPage="main";selectedKind="";selectedId=""}) {
                    savedDestinations.SaveableStateProvider(if(destination==TerminalDestination.Settings) "Settings/$settingsPage" else destination.name) { when(destination) {
                        TerminalDestination.Meeting -> {
                            val speechProfiles by vm.root.settings.observeProfiles().collectAsStateWithLifecycle(initialValue=emptyList())
                            MeetingsScreen(vm.root.meetings,vm.root.notes,onRequestSummary={text->
                                activeProfile?.let { vm.root.connections.requestSummary(text,it) } ?: Outcome.Unsupported("Select an AI connection for summaries")
                            },summaryDestination=profiles.firstOrNull { it.id==activeProfile }?.endpointIdentity?.origin ?: "No verified connection",
                                onOpenNote=::openRecord,
                                streamProfile=speechProfiles.firstOrNull { it.id.value=="voice-stt" && it.route==SpeechRoute.WHISPER_COMPATIBLE },
                                onConfigureVoice={destination=TerminalDestination.Settings;settingsPage="voice"})
                        }
                        TerminalDestination.Workout -> WorkoutHubRoute(vm.root)
                        TerminalDestination.Translate -> TranslationRoute(vm.root.translation)
                        TerminalDestination.Shopping -> ShoppingRoute(vm.root.shopping) {destination=TerminalDestination.Settings;settingsPage="shopping-connection"}
                        TerminalDestination.Health -> FeatureEntry("Health", {vm.root.health}) { HealthRoute(vm.root, {destination=TerminalDestination.Settings;settingsPage="ring-observer"},onBreathing={id->vm.root.breathing.openSession.value=id;destination=TerminalDestination.Breathing}) }
                        TerminalDestination.Home -> history.getOrNull()?.let { HomeScreen(it,assistant.displayName,destinationPicker={enabled->HomeChatTargetPicker(preferences.homeChatTarget,homeProfile!=null,enabled){target->vm.savePreferences(preferences.copy(homeChatTarget=target))}},speechControls={chatState->ChatSpeechControls(chatState,vm.root)},attachmentPreview={ids->ChatImagePreviews(ids,vm.root.chatImages)},sharedImagePreview={message->SharedChatImages(message,vm.root)},conversationFiles={id->ConversationFilesButton(id,vm.root)},sharedConversations=sharedHistory,profileLabel=if(preferences.homeChatTarget==HomeChatTarget.CHAT_SERVER)"Chat server" else "Agent Dots",connectionHealth=homeConnection?.let { id->connectionHealth[id] } ?: ConnectionHealth(),connectionId=homeConnection,chatService=if(homeConnection!=null)vm.root.connections.chatService else null,canSend=vm.root.connections.canSend(homeConnection),draftInsertion=insertion,onDraftInsertionResult={id,result->vm.root.finishCaptureHandoff(id);if(insertion?.id==id){captureAck?.complete(result);if(result is Outcome.Success){insertion=null;contextReview=false}else{insertion=null;if(captureAck==null)contextReview=true}}},onOpenRecord=::openRecord,onOpenCalendar={destination=TerminalDestination.Calendar},onOpenNotes={destination=TerminalDestination.Notes},onOpenSettings={destination=TerminalDestination.Settings;settingsPage="connections"},onAttachment={captureOpen=true},onVoice={destination=TerminalDestination.Settings;settingsPage="voice-ingest"}) } ?: InlineError("Conversation storage is unavailable. Open another destination; existing files have not been reset.",onRetry={homeAttempt++})
                        TerminalDestination.Calendar -> ScheduleRoute(vm.root.schedule, true, {destination=TerminalDestination.Settings;settingsPage="schedule"}, localOpenToken=selectedId.takeIf { selectedKind==RecordKind.CALENDAR_EVENT.name && it.isNotBlank() }?.let { "$localOpenGeneration/$it" }) { FeatureEntry("Calendar",{vm.root.calendar}) { CalendarScreen(vm.root.calendarActions,selectedRecordId=selectedId.takeIf { selectedKind==RecordKind.CALENDAR_EVENT.name }?.let(::RecordId),onSelectContext=::reviewContext,onScheduleReminder=::scheduleReminder,onCancelReminder={id->scope.launch {vm.root.reminders.cancel(id)}},reminderStatus=reminderStatus) } }
                        TerminalDestination.Lists -> ScheduleRoute(vm.root.schedule, false, {destination=TerminalDestination.Settings;settingsPage="schedule"}, localOpenToken=selectedId.takeIf { selectedKind in setOf(RecordKind.TASK_LIST.name,RecordKind.LIST_ITEM.name) && it.isNotBlank() }?.let { "$localOpenGeneration/$it" }) { FeatureEntry("Lists",{vm.root.lists}) { ListsScreen(it,selectedRecordId=selectedId.takeIf { selectedKind==RecordKind.TASK_LIST.name }?.let(::RecordId),onSelectContext=::reviewContext) } }
                        TerminalDestination.Notes -> SharedNotesRoute(vm.root.sharedNotes, {destination=TerminalDestination.Settings;settingsPage="notes-connection"}, localOpenToken=selectedId.takeIf { selectedKind==RecordKind.NOTE.name && it.isNotBlank() }?.let { "$localOpenGeneration/$it" }) { FeatureEntry("Notes",{vm.root.notes}) { NotesScreen(it,selectedRecordId=selectedId.takeIf { selectedKind==RecordKind.NOTE.name }?.let(::RecordId),onSelectContext=::reviewContext) } }
                        TerminalDestination.Contacts -> SharedContactsRoute(vm.root.sharedContacts,vm.root.schedule,localOpenToken=if(selectedKind==RecordKind.CONTACT.name && selectedId!=null) "$localOpenGeneration:$selectedId" else null,onDial={SystemContactActions.dial(this@MainActivity,it);Unit},onEmail={SystemContactActions.composeEmail(this@MainActivity,it);Unit}) { FeatureEntry("Contacts",{vm.root.contacts}) { ContactsScreen(it,selectedRecordId=selectedId.takeIf { selectedKind==RecordKind.CONTACT.name }?.let(::RecordId),onSelectContext=::reviewContext,onRequestImport={contactPicker.launch(null)},importCandidate=importCandidate,importError=importError,onImportConsumed={importCandidate=null},onDial={phone->val result=SystemContactActions.dial(this@MainActivity,phone);if(result is PlatformActionResult.Unavailable)notice=result.reason},onEmail={email->val result=SystemContactActions.composeEmail(this@MainActivity,email);if(result is PlatformActionResult.Unavailable)notice=result.reason}) } }
                        TerminalDestination.Breathing -> BreathingRoute(vm.root,importBreathingUri){breathingUri.value=null}
                        TerminalDestination.Lights -> FeatureEntry("Lights",{vm.root.lights}) {com.pocketbotwin.feature.lights.LightsScreen(it)}
                        TerminalDestination.Transfer -> TransferRoute(vm.root.transfer)
                        TerminalDestination.PasswordManager -> ArchiveVaultRoute(vm.root.archiveVault)
                        TerminalDestination.Skills -> FeatureEntry("Skills", {vm.root.skills}) { SkillsRoute(it) {destination=TerminalDestination.Settings;settingsPage="connections"} }
                        TerminalDestination.News -> FeatureEntry("News",{vm.root.news}) { com.pocketbotwin.feature.news.NewsScreen(it) }
                        TerminalDestination.Settings -> if(settingsPage=="vault") ArchiveVaultConnection(vm.root.archiveVault) {settingsPage="main"}
                        else if(settingsPage=="transfer") TransferConnection(vm.root.transfer) {settingsPage="main"}
                        else if(settingsPage=="health-sync") Column {
                            TextButton(onClick={settingsPage="main"}) { Text("Back") }
                            HealthServerSyncCard(vm.root.healthServerSync)
                        } else if(settingsPage=="model-keys") {
                            val controller = vm.root.translation
                            val state by controller.state.collectAsStateWithLifecycle()
                            TranslationConnectionDialog(controller,state) {settingsPage="main"}
                        } else if(settingsPage=="services") ServiceAddressScreen(vm.root) {settingsPage="main"} else if(settingsPage=="govee-connection") com.pocketbotwin.feature.lights.LightsScreen(vm.root.lights,startConnection=true,onBack={settingsPage="main"}) else if(settingsPage=="shopping-connection") ShoppingConnectionScreen(vm.root.shopping,{settingsPage="main"}) else if(settingsPage=="notes-connection") NotesConnectionScreen(vm.root.sharedNotes,vm.root.schedule,{settingsPage="main"}) else if(settingsPage=="schedule") ScheduleConnectionScreen(vm.root.schedule,{settingsPage="main"}) else if(settingsPage=="sync") SyncRoute(vm.root.sync,{settingsPage="main"},onOpenRecord=::openRecord) else if(settingsPage=="phone-bridge") PhoneBridgeRoute(vm.root.phoneBridge,{settingsPage="main"}) else if(settingsPage=="connections") ConnectionScreen(profiles,activeProfile,{vm.selectConnection(it)},vm.root.connections::test,vm.root.connections::save,vm.root.connections::remove,{settingsPage="main"},onOpenHistory={historyProfileId=it.id.value;settingsPage="hermes-history"},onTestDirectCapability=vm.root.connections::testDirectCapability,onPrepareDirectTool={historyProfileId=it.id.value;settingsPage="direct-tools"}) else if(settingsPage=="direct-tools") {
                            val profile=profiles.firstOrNull {it.id.value==historyProfileId}
                            if(profile!=null)DirectToolsScreen(vm.root,profile,{settingsPage="connections"},{destination=TerminalDestination.Home;settingsPage="main"}) else TextButton(onClick={settingsPage="connections"}){Text("Return to connections")}
                        } else if(settingsPage=="hermes-history") {
                            val profile=profiles.firstOrNull {it.id.value==historyProfileId}
                            if(profile!=null)HermesHistoryScreen(vm.root.connections,profile,{settingsPage="connections"},{destination=TerminalDestination.Home;settingsPage="main"}) else TextButton(onClick={settingsPage="connections"}){Text("Return to connections")}
                        } else if(settingsPage=="recovery") RecoveryRoute(vm.root,{settingsPage="main"}) else if(settingsPage=="voice-ingest") {
                            IngestScreen(vm.root.ingest,onInsert={text->insertion=HomeDraftInsertion(java.util.UUID.randomUUID().toString(),text);destination=TerminalDestination.Home;settingsPage="main"},onBack={destination=TerminalDestination.Home;settingsPage="main"},onOtherVoice={settingsPage="voice"})
                        } else if(settingsPage=="voice") {
                            val speech=vm.root.speech
                            Column(Modifier.fillMaxSize()) {
                                Row { TextButton(onClick={settingsPage="main"}){Text("Back")};TextButton(onClick={destination=TerminalDestination.Meeting;settingsPage="main"}){Text("Meeting")}}
                                VoiceScreen(vm.root.settings,speech::transcription,speech::synthesis,onInsertTranscript={text->selectedContext=text;insertion=HomeDraftInsertion(java.util.UUID.randomUUID().toString(),text);destination=TerminalDestination.Home;settingsPage="main"},modifier=Modifier.weight(1f),dictationState=speech.androidStt.state,playbackState=speech.androidTts.state,onFinishDictation=speech.androidStt::finishDictation,onModelDownload=speech.androidStt::requestModelDownload,onSaveCredential=speech::saveCredential,mediaStore=speech.media)
                            }
                        } else if(settingsPage=="launcher-icon") LauncherIconSettings {settingsPage="main"} else if(settingsPage=="ring-observer") RingObserverScreen(vm.root.ringObserver,{settingsPage="main"}) else SettingsScreen(assistant,preferences,{vm.saveName(it)},{vm.savePreferences(it)},error,otherConnections={
                            for ((page,label) in listOf("vault" to "Vault connection","transfer" to "Transfer connection","health-sync" to "Health server connection","model-keys" to "OCR and translation keys")) {
                                TextButton(onClick={settingsPage=page}) { Text(label) }
                            }
                        },onServiceAddresses={settingsPage="services"},onConnections={settingsPage="connections"},onVoice={settingsPage="voice"},onRecovery={settingsPage="recovery"},onPhoneBridge={settingsPage="phone-bridge"},onSync={settingsPage="sync"},onSchedule={settingsPage="schedule"},onSharedNotes={settingsPage="notes-connection"},onRing={settingsPage="ring-observer"},onLauncherIcon={settingsPage="launcher-icon"},onLights={settingsPage="govee-connection"},onShopping={settingsPage="shopping-connection"})
                        else -> Column(Modifier.padding(12.dp)) { SectionHeader(destination.name.uppercase(),"Local workspace");EmptyState("Feature delivery is in progress","This destination gains its own persistent editor in F4.") }
                    } }
                }
                if(captureOpen) {
                    val selectedProfile=profiles.firstOrNull { it.id==activeProfile }
                    val caps=vm.root.connections.capabilities(activeProfile)
                    val target=if(selectedProfile!=null && caps!=null)CaptureDestination.VerifiedEndpoint(selectedProfile.displayLabel,selectedProfile.endpointIdentity,caps) else CaptureDestination.LocalDraft
                    CaptureSheet(vm.root.notes,target,onAttach={ reviewed->
                        vm.root.retainCaptureHandoff(reviewed.selectionId,reviewed.attachments)
                        val ack=CompletableDeferred<Outcome<Unit>>();captureAck=ack
                        insertion=HomeDraftInsertion(reviewed.selectionId,reviewed.reviewedText,reviewed.attachments)
                        try { ack.await() } finally { captureAck=null }
                    },onDismiss={captureOpen=false},homeAttachmentReferences=vm.root::captureAttachmentReferences)
                }
                if(contextReview) AlertDialog(onDismissRequest={contextReview=false},title={Text("Review selected context")},text={Column { Text("This text will be added to your local draft. Sending later shares it with the selected connection. Remove anything you do not want to share.");TerminalTextField(selectedContext,{selectedContext=it},label="Selected text",minLines=3,maxLines=10) }},confirmButton={Button(enabled=selectedContext.isNotBlank(),onClick={insertion=HomeDraftInsertion(java.util.UUID.randomUUID().toString(),selectedContext);destination=TerminalDestination.Home;contextReview=false}){Text("Add reviewed text")}},dismissButton={TextButton(onClick={contextReview=false}){Text("Cancel")}})
                notice?.let { AlertDialog(onDismissRequest={notice=null},title={Text("Local workspace")},text={Text(it)},confirmButton={TextButton(onClick={notice=null}){Text("Close")}}) }
                if(!onboarded) {
                    var name by rememberSaveable { mutableStateOf(assistant.displayName) }
                    val valid=AssistantNameValidator.validate(name)
                    AlertDialog(onDismissRequest={},title={Text("Name your assistant")},text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {Text("Start locally. You can connect your PC later.");TerminalTextField(name,{name=it},label="Display name",isError=valid is ValidationResult.Invalid);if(valid is ValidationResult.Invalid)Text(valid.issues.first().message);error?.let { Text(it) }}},confirmButton={Button(enabled=valid is ValidationResult.Valid,onClick={vm.saveName(name,true)}) {Text("Start locally")}})
                }
            }
        }
    }
}
