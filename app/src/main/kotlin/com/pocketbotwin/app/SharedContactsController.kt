package com.pocketbotwin.app

import android.content.Context
import android.util.AtomicFile
import com.pocketbotwin.adapter.v2.*
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.io.File
import java.util.UUID

@Serializable private data class ContactsDisk(val configuration: ScheduleConfiguration? = null,
    val catalog: SharedContactCatalog? = null, val draft: SharedContactDraft? = null,
    val pending: ContactWrite? = null, val receipts: List<ContactWrite> = emptyList())

class SharedContactsController(context: Context, private val secrets: SecretStore, private val transport: HttpTransport = SafeHttpTransport()) : SharedContactsService {
    private val portraitDirectory=File(context.cacheDir,"contact-portraits")
    private val portraitSlots=kotlinx.coroutines.sync.Semaphore(3)
    private val file = AtomicFile(File(context.filesDir,"shared-contacts/state.json"))
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var broken = false
    private var disk = try { if(file.baseFile.exists() || File(file.baseFile.path+".bak").exists()) json.decodeFromString<ContactsDisk>(file.readFully().decodeToString()) else ContactsDisk() }
        catch (_: Exception) { broken = true; ContactsDisk() }
    private val mutable = MutableStateFlow(SharedContactsState(disk.configuration != null, catalog = disk.catalog, draft = disk.draft, pending = disk.pending,
        message = if(broken) "Saved Contacts data is unreadable and has not been reset." else null))
    override val state = mutable.asStateFlow()
    suspend fun portrait(id:String,thumb:Boolean,refresh:Boolean=false):Outcome<ByteArray> = portraitSlots.withPermit {
        withContext(Dispatchers.IO) {
            val c=disk.configuration ?: return@withContext Outcome.Unsupported("Connect shared Contacts first")
            if(!id.matches(Regex("p_[0-9a-f]{32}")))return@withContext Outcome.Unsupported("Invalid linked portrait")
            val identity=c.endpoint.toString()+"/"+id+"/"+thumb
            val name=java.security.MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).joinToString(""){"%02x".format(it)}
            portraitDirectory.mkdirs();val cached=File(portraitDirectory,name)
            if(!refresh && cached.exists() && cached.length() in 1..10*1024*1024)return@withContext Outcome.Success(cached.readBytes())
            val result=adapter(c).portrait(id,thumb)
            if(result is Outcome.Success) {
                val atomic=AtomicFile(cached);val out=atomic.startWrite()
                try {out.write(result.value);atomic.finishWrite(out)} catch(e:Exception){atomic.failWrite(out);throw e}
                var total=portraitDirectory.listFiles().orEmpty().sumOf {it.length()}
                portraitDirectory.listFiles().orEmpty().filter {it!=cached}.sortedBy {it.lastModified()}.forEach {if(total>40*1024*1024){val size=it.length();if(it.delete())total-=size}}
            }
            result
        }
    }
    private fun pending() = disk.pending?.state in setOf("prepared","sending","uncertain")
    private fun dirty() = mutable.value.draft?.let { it.base == null || it.values != it.base?.values } == true
    private fun adapter(c: ScheduleConfiguration = requireNotNull(disk.configuration)) = V2ContactsAdapter(V2ScheduleConnection(c.endpoint,c.readSecret,c.writeSecret),transport,secrets)
    private suspend fun persist(next: ContactsDisk) = withContext(Dispatchers.IO + NonCancellable) {
        check(!broken); file.baseFile.parentFile!!.mkdirs(); val out = file.startWrite()
        try { out.write(json.encodeToString(next).toByteArray()); file.finishWrite(out) } catch(e: Exception) { file.failWrite(out); throw e }
        disk = next
        mutable.update { it.copy(configured = next.configuration != null, catalog = next.catalog, pending = next.pending, draftSaved = it.draft == next.draft) }
    }
    private suspend fun setDraft(draft: SharedContactDraft?) { persist(disk.copy(draft=draft)); mutable.update { it.copy(draft=draft,draftSaved=true) } }
    private suspend fun uncertain() { disk.pending?.takeIf { it.state == "sending" }?.let { try { persist(disk.copy(pending=it.copy(state="uncertain"))) } catch (_: Exception) {} } }
    private suspend fun action(block: suspend () -> Outcome<Unit>): Outcome<Unit> = mutex.withLock {
        if(broken) return@withLock Outcome.Unsupported("Saved Contacts data needs recovery before changes")
        mutable.update { it.copy(busy=true,message=null) }
        try {
            val result = block()
            when(result) { is Outcome.Failure -> mutable.update { it.copy(message=result.error.userMessage) }; is Outcome.Unsupported -> mutable.update { it.copy(message=result.reason) }; else -> Unit }
            result
        } catch(e: CancellationException) { withContext(NonCancellable) { uncertain() }; throw e }
        catch (_: Exception) { uncertain(); Outcome.Failure(AppError("contacts","operation","UNCONFIRMED","The operation could not be confirmed. Your draft and saved request are retained.")).also { r -> mutable.update { it.copy(message=r.error.userMessage) } } }
        finally { mutable.update { it.copy(busy=false) } }
    }
    suspend fun configure(endpointText: String, readKey: String, writeKey: String = ""): Outcome<Unit> = action {
        if(pending() || dirty()) return@action Outcome.Unsupported("Review the draft and pending change before changing connection")
        val endpoint = EndpointPolicy.validate(endpointText).valueOrNull() ?: return@action Outcome.Unsupported("Enter a valid HTTPS endpoint")
        if(readKey.isBlank()) return@action Outcome.Unsupported("Enter an API key")
        val r=SecretRef(UUID.randomUUID().toString()); val w=if(writeKey.isBlank()) r else SecretRef(UUID.randomUUID().toString())
        suspend fun store(ref:SecretRef,key:String)=SecretMaterial(key.toByteArray()).use { secrets.store(CredentialBinding(ref,V2ContactsAdapter.PROTOCOL,endpoint),it) }
        if(store(r,readKey) !is Outcome.Success) return@action Outcome.Unsupported("Could not store read credential")
        var saved=false
        try {
            if(w!=r && store(w,writeKey) !is Outcome.Success) return@action Outcome.Unsupported("Could not store write credential")
            val c=ScheduleConfiguration(endpoint,r,w)
            val result=adapter(c).list()
            if(result !is Outcome.Success) return@action when(result) { is Outcome.Failure -> result; else -> Outcome.Unsupported("Contacts read failed") }
            val old=disk.configuration
            persist(if(old?.endpoint==endpoint) disk.copy(configuration=c,catalog=result.value) else ContactsDisk(configuration=c,catalog=result.value))
            saved=true
            mutable.update { it.copy(draft=disk.draft,cached=false,message="Shared Contacts connected") }
            old?.let { secrets.delete(it.readSecret); if(it.writeSecret!=it.readSecret)secrets.delete(it.writeSecret) }
            Outcome.Success(Unit)
        } finally { if(!saved) { secrets.delete(r); if(w!=r) secrets.delete(w) } }
    }
    suspend fun useScheduleConnection(c:ScheduleConfiguration):Outcome<Unit> {
        val r=secrets.read(CredentialBinding(c.readSecret,V2ScheduleAdapter.PROTOCOL,c.endpoint))
        if(r !is Outcome.Success)return Outcome.Unsupported("Calendar key is unavailable")
        return r.value.use { read ->
            if(c.readSecret==c.writeSecret) configure(c.endpoint.origin+c.endpoint.pathScope,read.bytes.toString(Charsets.UTF_8))
            else { val w=secrets.read(CredentialBinding(c.writeSecret,V2ScheduleAdapter.PROTOCOL,c.endpoint)); if(w !is Outcome.Success)return@use Outcome.Unsupported("Write key is unavailable")
                w.value.use { write -> configure(c.endpoint.origin+c.endpoint.pathScope,read.bytes.toString(Charsets.UTF_8),write.bytes.toString(Charsets.UTF_8)) } }
        }
    }
    private suspend fun readCatalog():Outcome<Unit> = when(val r=adapter().list()) {
        is Outcome.Success -> { persist(disk.copy(catalog=r.value)); mutable.update { it.copy(cached=false) }; Outcome.Success(Unit) }
        is Outcome.Failure -> r
        is Outcome.Unsupported -> r
    }
    override suspend fun refresh()=action { if(disk.configuration==null) Outcome.Unsupported("Connect Contacts first") else readCatalog() }
    override suspend fun open(id:String)=action {
        if(dirty() || pending()) return@action Outcome.Unsupported("Save or discard your draft and resolve the pending change first")
        when(val r=adapter().get(id)) {
            is Outcome.Success -> { setDraft(SharedContactDraft(UUID.randomUUID().toString(),r.value)); Outcome.Success(Unit) }
            is Outcome.Failure -> r
            is Outcome.Unsupported -> r
        }
    }
    override suspend fun newDraft()=action {
        if(dirty() || pending())return@action Outcome.Unsupported("Save or discard your current draft first")
        setDraft(SharedContactDraft(UUID.randomUUID().toString())); Outcome.Success(Unit)
    }
    override fun edit(values:SharedContactValues) {
        if(broken || mutable.value.busy || mutable.value.draft==null)return
        mutable.update { it.copy(draft=it.draft?.copy(values=values),draftSaved=false) }
        scope.launch { mutex.withLock { try { persist(disk.copy(draft=mutable.value.draft)) } catch (_: Exception) { mutable.update { it.copy(message="Draft is in memory but not saved on device. Keep this screen open and retry.",draftSaved=false) } } } }
    }
    override suspend fun checkpoint()=action { persist(disk.copy(draft=mutable.value.draft)); Outcome.Success(Unit) }
    override suspend fun discard()=action {
        if(pending())return@action Outcome.Unsupported("Check the pending change before discarding its draft")
        setDraft(null); Outcome.Success(Unit)
    }
    override suspend fun save()=action {
        val d=mutable.value.draft ?: return@action Outcome.Unsupported("Open a contact first")
        d.values.validation()?.let { return@action Outcome.Unsupported(it) }
        mutate(if(d.base==null)"createContact" else "updateContact",V2ContactsAdapter.save(d),d.identity)
    }
    override suspend fun delete()=action {
        if(dirty())return@action Outcome.Unsupported("Save or discard edited fields before deleting")
        val c=mutable.value.draft?.base ?: return@action Outcome.Unsupported("Open a saved contact first")
        mutate("deleteContact",V2ContactsAdapter.delete(c),mutable.value.draft?.identity)
    }
    private suspend fun mutate(op:String,payload:JsonObject,draft:String?=null):Outcome<Unit> {
        if(pending())return Outcome.Unsupported("Resolve the saved request before another change")
        if(disk.configuration==null)return Outcome.Unsupported("Connect Contacts first")
        persist(disk.copy(draft=mutable.value.draft,receipts=(disk.receipts+listOfNotNull(disk.pending)).takeLast(100),pending=ContactWrite(UUID.randomUUID().toString(),op,payload,draft)))
        return sendPending()
    }
    private suspend fun confirmed(p:ContactWrite,result:JsonElement):Outcome<Unit> {
        val row=result.jsonObject
        val contact=if(p.operation in setOf("createContact","updateContact")) V2ContactsAdapter.parse(row).also { c ->
            p.payload["id"]?.let { require(c.id==it.jsonPrimitive.content) }
            p.payload["baseRevision"]?.let { require(c.revision>it.jsonPrimitive.long) }
        } else null
        if(p.operation=="deleteContact")require(row["id"]==p.payload["id"] && row["deleted"]==JsonPrimitive(true))
        val current=mutable.value.draft
        val next=if(current?.identity==p.draftIdentity && contact!=null) {
            val submitted=p.payload["patch"] ?: p.payload["contact"]
            val same=runCatching { V2ContactsAdapter.values(current!!.values)==submitted }.getOrDefault(false)
            current!!.copy(base=contact,values=if(same)contact.values else current.values)
        } else if(p.operation=="deleteContact" && current?.base?.id==p.payload["id"]?.jsonPrimitive?.content) null else current
        persist(disk.copy(pending=p.copy(state="succeeded"),draft=next))
        mutable.update { it.copy(draft=next,draftSaved=true) }
        val refresh=readCatalog()
        mutable.update { it.copy(message=if(refresh is Outcome.Success) "Saved to shared Contacts. Harness backup runs separately." else "Saved successfully; list refresh failed. Refresh without repeating the change.") }
        return Outcome.Success(Unit)
    }
    private suspend fun sendPending():Outcome<Unit> {
        val p=requireNotNull(disk.pending)
        persist(disk.copy(pending=p.copy(state="sending")))
        return when(val r=adapter().dispatch(p.operation,p.payload,p.key)) {
            is Outcome.Success -> confirmed(p,r.value)
            is Outcome.Failure -> {
                val rejected=r.error.code in setOf("CONFLICT","VALIDATION","AUTH_REJECTED","KEY_UNAVAILABLE","INVALID_KEY","CREDENTIAL_SCOPE")
                persist(disk.copy(pending=p.copy(state=if(rejected)"rejected" else "uncertain"))); r
            }
            is Outcome.Unsupported -> { uncertain(); r }
        }
    }
    override suspend fun checkPending()=action {
        val p=disk.pending?.takeIf { pending() } ?: return@action Outcome.Unsupported("No pending change")
        when(val r=adapter().dispatch("requestStatus",buildJsonObject { put("key",p.key) })) {
            is Outcome.Success -> {
                val row=r.value.jsonObject
                if(row["state"]==JsonPrimitive("done")) confirmed(p,row.getValue("result"))
                else Outcome.Unsupported("The backend has not confirmed this request. Refresh records and retry only the original saved request.")
            }
            is Outcome.Failure -> r
            is Outcome.Unsupported -> r
        }
    }
    override suspend fun retryPending()=action { if(pending())sendPending() else Outcome.Unsupported("No pending request") }
    override suspend fun backupStatus()=action {
        when(val r=adapter().dispatch("harnessStatus")) {
            is Outcome.Success -> { val row=r.value.jsonObject; mutable.update { it.copy(backupStatus=listOf("backedUp","pending","awaiting","blocked").joinToString(" · ") { k -> "$k: ${row[k]?.jsonPrimitive?.intOrNull ?: 0}" }) }; Outcome.Success(Unit) }
            is Outcome.Failure -> r
            is Outcome.Unsupported -> r
        }
    }
    override suspend fun retryBackup()=action { mutate("retryHarness",buildJsonObject {}) }
}
