package com.pocketbotwin.app

import android.content.Context
import com.pocketbotwin.adapter.healthserver.*
import com.pocketbotwin.core.contracts.HealthExportSource
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.RandomAccessFile

data class HealthServerSyncUi(val configured:Boolean=false,val busy:Boolean=false,val message:String="Configure your health server",
    val host:String="Not configured",val automatic:Boolean=false,val ready:Boolean?=null,
    val pending:Int=0,val accepted:Int=0,val quarantined:Int=0,val rejected:Int=0,val reasons:Map<String,Int> = emptyMap(),
    val lastAttempt:Long=0,val lastReceipt:Long=0,val lastAccepted:Long=0,val nextAt:Long=0,val coverage:Map<String,Int> = emptyMap())

class HealthServerSyncController(private val context:Context,private val root:AppCompositionRoot) {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val mutex=Mutex()
    private val settings=HealthServerSettings(context,root.secrets)
    internal val outbox=HealthServerOutbox(context)
    private val mutable=MutableStateFlow(HealthServerSyncUi())
    val state=mutable.asStateFlow()
    init {scope.launch {mutex.withLock {refresh()}}}
    suspend fun refresh()=withContext(Dispatchers.IO) {
        try {publish()}catch(c:CancellationException){throw c}catch(_:Exception){mutable.update {it.copy(message="Health sync storage needs attention; saved history retained")}}
    }
    private fun publish(message:String?=null,busy:Boolean=mutable.value.busy) {
        val c=settings.read();val q=outbox.summary()
        if(message!=null)outbox.setting("message",message)
        mutable.value=HealthServerSyncUi(c!=null,busy,message?:outbox.setting("message")?:if(c==null)"Configure your health server" else "Ready to send saved health records",
            c?.origin?.removePrefix("https://")?:"Not configured",outbox.setting("automatic")=="true",outbox.setting("ready")?.toBooleanStrictOrNull(),
            q.pending,q.accepted,q.quarantined,q.rejected,q.reasons,
            outbox.setting("lastAttempt")?.toLongOrNull()?:0,outbox.setting("lastReceipt")?.toLongOrNull()?:0,
            outbox.setting("lastAccepted")?.toLongOrNull()?:0,outbox.setting("nextMidnight")?.toLongOrNull()?:0,outbox.coverage())
        if(BuildConfig.DEBUG) {
            val status=kotlinx.serialization.json.buildJsonObject {
                put("configured",kotlinx.serialization.json.JsonPrimitive(c!=null));put("busy",kotlinx.serialization.json.JsonPrimitive(busy))
                put("pending",kotlinx.serialization.json.JsonPrimitive(q.pending));put("accepted",kotlinx.serialization.json.JsonPrimitive(q.accepted))
                put("quarantined",kotlinx.serialization.json.JsonPrimitive(q.quarantined));put("errors",kotlinx.serialization.json.JsonPrimitive(q.rejected))
                put("message",kotlinx.serialization.json.JsonPrimitive(mutable.value.message));put("automatic",kotlinx.serialization.json.JsonPrimitive(mutable.value.automatic))
                put("phase",kotlinx.serialization.json.JsonPrimitive(outbox.setting("phase")?:"idle"));put("failureType",kotlinx.serialization.json.JsonPrimitive(outbox.setting("lastFailureType")?:""));put("lastAttempt",kotlinx.serialization.json.JsonPrimitive(mutable.value.lastAttempt));put("nextMidnight",kotlinx.serialization.json.JsonPrimitive(mutable.value.nextAt))
            }
            val file=android.util.AtomicFile(File(context.noBackupFilesDir,"health-server-debug-status.json"));val stream=file.startWrite()
            try {stream.write(status.toString().toByteArray());file.finishWrite(stream)}catch(e:Exception){file.failWrite(stream);throw e}
        }
    }
    suspend fun configure(privateJson:String)=withContext(Dispatchers.IO) {mutex.withLock {
        val config=settings.importPrivate(privateJson)
        outbox.bind(requireNotNull(settings.read()));outbox.setting("ready",config.ingestion_ready.toString());outbox.setting("authStopped","false")
        publish("Connected to health server; ready to send saved records")
    }}
    fun send() {scope.launch {try {requestManual()}catch(c:CancellationException){throw c}catch(_:Exception){mutable.update {it.copy(message="Could not queue sync; saved records retained")}}}}
    internal suspend fun requestManual()=withContext(Dispatchers.IO) {
        mutex.withLock {
        if(settings.read()==null){publish("Import the private health server configuration first");return@withLock}
        val day=HealthExportDay.previous()
        publish("Queued $day and outstanding uploads (UTC)")
        HealthServerSyncWork.enqueue(context)
    }}
    fun resendQuarantined() { scope.launch {
        mutex.withLock { outbox.resendQuarantined() }
        requestManual()
    } }
    fun automatic(enabled:Boolean) {scope.launch {mutex.withLock {HealthServerSchedule.enable(context,enabled);publish()}}}
    suspend fun pollCommands()=withContext(Dispatchers.IO) {mutex.withLock {
        if(outbox.setting("automatic")!="true" || outbox.setting("authStopped")=="true" || (outbox.setting("serverRetryAt")?.toLongOrNull()?:0)>System.currentTimeMillis())return@withLock
        val connection=settings.read()?:return@withLock
        try {val config=HealthServerClient(connection,root.secrets).config()
            outbox.setting("ready",config.ingestion_ready.toString())
            if(config.command_ids.any {outbox.command(it) !in setOf("completed","failed")})HealthServerSchedule.enqueueAutomatic(context)
        }catch(c:CancellationException){throw c}catch(e:HealthServerFailure){
            if(e.status==401)outbox.setting("authStopped","true")
            if(e.retryable)outbox.setting("serverRetryAt",HealthRetry.next(System.currentTimeMillis(),0,e.retryAt).toString())
        }catch(_:Exception){ /* Keep configuration and queue; next recovery checks again. */ }
    }}
    private class ScanYield:RuntimeException()
    private suspend fun collect(day:String):Boolean {
        val sources=listOf<Pair<String,HealthExportSource>>(
            "Health" to root.health.serverExport,"Body" to root.bodyComposition.serverExport,"Breathing" to root.breathing.store.serverExport,
            "Blood pressure" to root.bloodPressureStore.serverExport)
        val failed=mutableListOf<String>()
        var more=false
        suspend fun read(name:String,source:HealthExportSource) {
            outbox.setting("phase","collect $name")
            val page=mutableListOf<Pair<com.pocketbotwin.core.contracts.HealthExportRecord,HealthMapping>>()
            val deadline=System.nanoTime()+240_000_000_000L
            try {
                source.snapshot {row -> currentCoroutineContext().ensureActive()
                    if(day!="all-history" && !HealthExportDay.includes(row,day))return@snapshot
                    val mapping=try {HealthExportMapping.map(row)}catch(_:IllegalArgumentException){HealthMapping(reasons=mapOf("Invalid $name record retained locally" to 1))}
                    page+=row to mapping
                    if(page.size>=32){outbox.stagePage(page);page.clear();if(System.nanoTime()>deadline)throw ScanYield()}
                }
                if(page.isNotEmpty())outbox.stagePage(page)
            }catch(_:ScanYield){more=true}catch(c:CancellationException){throw c}catch(_:Exception){failed+=name}
        }
        for((name,source) in sources)read(name,source)
        try {
            root.bloodPressureStore.stagePending { page ->
                outbox.stagePage(page.map { row -> row to HealthExportMapping.map(row) })
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed += "Blood pressure changes"
        }
        PhoneStepsStore(context).use {read("Phone steps",it.serverExport)}
        outbox.setting("sourceErrors",failed.joinToString(", "))
        outbox.setting("collectionPending",more.toString())
        return more
    }
    private suspend fun deliver(client:HealthServerClient,deadline:Long) {
        while(System.currentTimeMillis()<deadline) {
            currentCoroutineContext().ensureActive()
            val batch=outbox.next(System.currentTimeMillis())?:break
            try {
                if(batch.state!="received") {
                    publish("Uploading saved health records",true)
                    client.submit(batch.id,batch.bytes)
                    outbox.update(batch.id,"received")
                }
                publish("Waiting for server receipts",true)
                outbox.receipt(client.receipt(batch.id),System.currentTimeMillis())
            }catch(c:CancellationException){throw c}
            catch(e:HealthServerFailure) {
                if(e.status==401){outbox.setting("authStopped","true");throw e}
                if(e.retryable || e.status==403) {
                    val next=HealthRetry.next(System.currentTimeMillis(),batch.attempts,e.retryAt)
                    outbox.update(batch.id,if(batch.state=="received")"received" else "retryable",next,true)
                } else {outbox.update(batch.id,"failed");outbox.setting("lastError","HTTP ${e.status}: ${e.code}")}
            } finally {batch.bytes.fill(0)}
        }
    }

    /** True means work remains; no secret or health payload is ever placed in WorkData. */
    suspend fun drain(day:String):Boolean=withContext(Dispatchers.IO) {mutex.withLock {
        val c=settings.read() ?: return@withLock false
        if(day=="all-history") {
            if(outbox.setting("historyAuthorized")!="true")return@withLock false
        } else java.time.LocalDate.parse(day)
        outbox.setting("syncDay",day)
        outbox.bind(c)
        if(outbox.setting("authStopped")=="true"){publish("Credential rejected; import configuration to resume");return@withLock false}
        if((outbox.setting("serverRetryAt")?.toLongOrNull()?:0)>System.currentTimeMillis())return@withLock true
        RandomAccessFile(File(context.noBackupFilesDir,"health-server-drain.lock"),"rw").use {lockFile ->
            val fileLock=try {lockFile.channel.tryLock()}catch(_:java.nio.channels.OverlappingFileLockException){null}
            if(fileLock==null)return@withLock true
            fileLock.use {
                val client=HealthServerClient(c,root.secrets)
                outbox.setting("lastAttempt",System.currentTimeMillis().toString())
                publish("Checking health server",true)
                try {
                    val config=client.config();outbox.setting("ready",config.ingestion_ready.toString())
                    for(command in config.command_ids) {
                        val state=outbox.command(command)
                        if(state==null)outbox.command(command,"syncing")
                        if(state?.startsWith("ack_")==true) {
                            val terminal=state.removePrefix("ack_");client.ack(command,terminal);outbox.command(command,terminal)
                        } else if(state !in setOf("completed","failed"))client.ack(command,"syncing")
                    }
                    outbox.setting("phase","reconcile receipts")
                    deliver(client,System.currentTimeMillis()+30_000)
                    publish("Collecting saved health records",true)
                    try {withTimeout(20_000){root.phoneSteps.refresh()}}catch(c:CancellationException){if(c !is TimeoutCancellationException)throw c}catch(_:Exception){ /* Saved steps remain exportable. */ }
                    val moreHistory=collect(day)
                    outbox.setting("phase","prepare evidence assets")
                    outbox.prepareAssets {id,kind,bytes->client.asset(id,kind,"application/octet-stream",bytes).id}
                    outbox.setting("phase","allocate batches")
                    var made=0
                    val batchLimit=if(day=="all-history")8 else 2
                    while(made<batchLimit && outbox.createBatch(c.namespace)){made++}
                    deliver(client,System.currentTimeMillis()+90_000)
                    val summary=outbox.summary()
                    val pending=summary.pending>0 || outbox.hasDirty() || made==batchLimit || moreHistory || !outbox.setting("sourceErrors").isNullOrEmpty()
                    if(!pending)for(command in config.command_ids) {
                        if(outbox.command(command) !in setOf("completed","failed")) {
                            val terminal=if(summary.quarantined+summary.rejected==0 && outbox.setting("sourceErrors").isNullOrEmpty())"completed" else "failed"
                            outbox.command(command,"ack_$terminal");client.ack(command,terminal);outbox.command(command,terminal)
                        }
                    }
                    val message=when {
                        moreHistory -> "$day: collection incomplete; no other days included"
                        !outbox.setting("sourceErrors").isNullOrEmpty() -> "Delivery checked; source unavailable: ${outbox.setting("sourceErrors")}. Retry to collect it."
                        pending -> "Queued; waiting for network, retry time, or server receipts"
                        summary.quarantined+summary.rejected>0 -> "Server receipts received; some records need attention"
                        summary.accepted>0 -> "$day sync complete"
                        else -> "No new eligible records to send"
                    }
                    publish(message,false)
                    pending
                }catch(c:CancellationException){publish("Sync interrupted; queued records retained",false);throw c}
                catch(e:HealthServerFailure) {
                    if(e.status==401)outbox.setting("authStopped","true")
                    if(e.retryable || e.status==403)outbox.setting("serverRetryAt",HealthRetry.next(System.currentTimeMillis(),0,e.retryAt).toString())
                    publish(if(e.status==401)"Credential rejected; import configuration to resume" else "Health server unavailable (HTTP ${e.status}); queued records retained",false)
                    e.retryable || e.status==403
                }catch(e:Exception){outbox.setting("lastFailureType",e.javaClass.simpleName);publish("Sync needs attention; saved records and queued uploads retained",false);false}
            }
        }
    }}
}

object HealthRetry {
    fun next(now:Long,attempt:Int,retryAfter:Long,jitter:Long=kotlin.random.Random.nextLong(0,15_000)):Long =
        maxOf(retryAfter,now+minOf(6*3600_000L,30_000L*(1L shl attempt.coerceIn(0,10)))+jitter.coerceIn(0,15_000))
}
