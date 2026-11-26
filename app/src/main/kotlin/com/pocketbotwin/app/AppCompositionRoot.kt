package com.pocketbotwin.app

import android.content.Context
import com.pocketbotwin.feature.home.HomeRepository
import com.pocketbotwin.feature.settings.data.SettingsRepository

/** The only layer that knows concrete feature implementations. Optional services are lazy. */
class AppCompositionRoot(context:Context) {
    private val context=context.applicationContext
    // Pins outlive a dismissed sheet/Activity. Only the receiving Home checkpoint releases them.
    // A process restart has no pending UI insertions; committed references are then read from Home.
    private val pendingCaptureAttachments = java.util.concurrent.ConcurrentHashMap<String, Set<com.pocketbotwin.core.model.AttachmentId>>()
    fun retainCaptureHandoff(id:String, attachments:List<com.pocketbotwin.core.model.Attachment>) {
        pendingCaptureAttachments[id] = attachments.map { it.id }.toSet()
    }
    fun finishCaptureHandoff(id:String) { pendingCaptureAttachments.remove(id) }
    suspend fun captureAttachmentReferences():Set<com.pocketbotwin.core.model.AttachmentId> {
        // Snapshot pins BEFORE Home: a commit/removal between these reads cannot create a gap.
        val pending = pendingCaptureAttachments.values.flatMap { it }.toSet()
        return pending + home.referencedAttachmentIds()
    }
    @Volatile var isForeground:Boolean=false
    val directTools by lazy { AppDirectTools(java.io.File(this.context.noBackupFilesDir,"direct_tools"),notes,{isForeground}) }
    val settings by lazy { SettingsRepository(this.context) }
    val transfer by lazy { TransferController(this.context, secrets) }
    val archiveVault by lazy { ArchiveVaultController(this.context, secrets) }
    val skills by lazy { SkillsController(this.context, settings, secrets) }
    val services = ServiceAddresses(this.context)
    private var models: TranslationController? = null
    val translation: TranslationController get() = models ?: TranslationController(context,secrets).also { models=it }
    private var newsStore: com.pocketbotwin.feature.news.NewsDatabase? = null
    private var reader: com.pocketbotwin.feature.news.RoomNewsRepository? = null
    val news: com.pocketbotwin.feature.news.RoomNewsRepository get() {
        reader?.let { return it }
        val url = services.read("news")
        val suffix = java.security.MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }
        val db = com.pocketbotwin.feature.news.NewsDatabase.open(context,"news_$suffix.db")
        newsStore = db
        return com.pocketbotwin.feature.news.RoomNewsRepository(db,com.pocketbotwin.adapter.morningwire.MorningWireClient(url),online={
            val manager=context.getSystemService(android.net.ConnectivityManager::class.java)
            url.isNotEmpty() && manager.getNetworkCapabilities(manager.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)==true
        }).also { reader=it }
    }
    fun updateServices(newsUrl:String, ocrUrl:String, translateUrl:String) {
        services.save(newsUrl,ocrUrl,translateUrl)
        models?.close()
        models=null
        reader=null
        newsStore?.close()
        newsStore=null
    }
    val breathing by lazy { BreathingController(this.context) }
    val lights by lazy { com.pocketbotwin.feature.lights.RoomLightsRepository(com.pocketbotwin.feature.lights.LightsStore(com.pocketbotwin.feature.lights.LightsDatabase.open(this.context)),GoveeAccess(this.context,secrets),nearby=com.pocketbotwin.adapter.govee.ble.GoveeNearbyAccess(this.context),online={val m=this.context.getSystemService(android.net.ConnectivityManager::class.java);m.getNetworkCapabilities(m.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)==true}) }
    val shopping by lazy { ShoppingController(this.context,secrets) }
    val phoneSteps by lazy { PhoneStepsController(this.context) }
    val healthServerSync by lazy { HealthServerSyncController(this.context,this) }
    val workoutLibrary by lazy { com.pocketbotwin.feature.workout.WorkoutLibraryStore(this.context) }
    val bodyComposition by lazy { com.pocketbotwin.feature.health.BodyCompositionStore.open(this.context) }
    val bloodPressureStore by lazy { BloodPressureStore(context) }
    val bloodPressure by lazy { BloodPressureController(context,bloodPressureStore) }
    val scale by lazy { ScaleController(context,bodyComposition) }
    val health by lazy { com.pocketbotwin.feature.health.RoomHealthRepository.open(this.context) }
    val healthFetch by lazy { HealthFetchController(this.context,this) }
    val ringObserver by lazy { RingObserverController(this.context, health) }
    val sleepAnalysis by lazy { SleepAnalysis(this.context,health.sleep) {record -> NativeMetricProcessing(this.context,health.metrics).score(record)} }
    val sleepSync by lazy { RingSleepSync(this.context,ringObserver,health.sleep,sleepAnalysis,RingMetricIngestor(health.metrics,this.context),nextHeartRate={healthSchedule.state.value.nextAt}) }
    val healthSchedule by lazy { HealthScheduleController(this.context,health,ringObserver) }
    private var speechInstance:SpeechController?=null
    val speech:SpeechController get()=speechInstance ?: SpeechController(this.context,settings,secrets).also { speechInstance=it }
    fun closeSpeech(){speechInstance?.close();speechInstance=null}
    val meetings by lazy { com.pocketbotwin.feature.meetings.RoomMeetingRepository.open(this.context) }
    val contacts by lazy { com.pocketbotwin.feature.contacts.data.RoomContactsRepository(com.pocketbotwin.feature.contacts.data.ContactsDatabase.open(this.context)) }
    val notes by lazy { com.pocketbotwin.feature.notes.data.RoomNotesRepository(com.pocketbotwin.feature.notes.data.NotesDatabase.open(this.context)) }
    val lists by lazy { com.pocketbotwin.feature.lists.data.RoomListsRepository(com.pocketbotwin.feature.lists.data.ListsDatabase.open(this.context)) }
    val calendar by lazy { com.pocketbotwin.feature.calendar.data.RoomCalendarRepository(com.pocketbotwin.feature.calendar.data.CalendarDatabase.open(this.context)) }
    val reminders by lazy { CalendarReminderController(this.context,calendar) }
    val calendarActions by lazy {reminders.wrap()}
    val notices by lazy {com.pocketbotwin.core.platform.OwnNotificationCenter(this.context)}
    val sync by lazy {SyncController(this.context,this)}
    val diagnostics by lazy {com.pocketbotwin.core.diagnostics.DiagnosticBuffer()}
    val phoneBridge by lazy {PhoneBridgeController(this.context,this)}
    val sharedNotes by lazy { SharedNotesController(this.context, secrets) }
    val ingest by lazy { IngestController(this.context,secrets) }
    val sharedContacts by lazy { SharedContactsController(this.context, secrets) }
    val schedule by lazy { ScheduleController(this.context, secrets) }
    val home by lazy { HomeRepository.open(this.context) }
    val chatImages by lazy { ChatImageStore(this.context,home) }
    val secrets by lazy { com.pocketbotwin.core.security.KeystoreSecretStore(this.context) }
    val connections by lazy { ConnectionController(settings,home,secrets,directTools,imageSource=chatImages,dotsJournal=DotsJournal(java.io.File(this.context.noBackupFilesDir,"dots"))) {run->
        diagnostics.append(com.pocketbotwin.core.model.DiagnosticEvent(timestampEpochMillis=System.currentTimeMillis(),feature="chat",operation="checkpoint",severity=com.pocketbotwin.core.model.Severity.INFO,outcomeCode=run.state.name,traceId=java.util.UUID.randomUUID().toString()))
        if(!isForeground && run.state in setOf(com.pocketbotwin.core.model.RunState.COMPLETED,com.pocketbotwin.core.model.RunState.AWAITING_APPROVAL)) {
            val approval=run.state==com.pocketbotwin.core.model.RunState.AWAITING_APPROVAL
            notices.post(com.pocketbotwin.core.platform.OwnNotice("run-${run.requestId.value}-${run.state}",if(approval)com.pocketbotwin.core.platform.OwnNoticeKind.APPROVAL else com.pocketbotwin.core.platform.OwnNoticeKind.REPLY,if(approval)"Review a request" else "Reply saved","Open Pocket Botwin to review your conversation"))
        }
    } }
}
