package com.pocketbotwin.app

import android.content.Context
import com.pocketbotwin.adapter.archive.ArchiveTransferClient
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.transfer.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.UUID
import java.security.MessageDigest

class TransferController(context:Context,private val secrets:SecretStore) {
    private val context=context.applicationContext
    private val prefs=this.context.getSharedPreferences("transfer_connection",Context.MODE_PRIVATE)
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val mutex=Mutex()
    private val store=TransferStore.open(this.context)
    private val mutable=MutableStateFlow(TransferUiState())
    val state=mutable.asStateFlow()
    val url get()=prefs.getString("url",ArchiveTransferClient.DEFAULT_URL)!!
    val inbox get()=prefs.getString("inbox","main")!!
    val bindingId get()=prefs.getString("ref",null)
    private val device=prefs.getString("device",null) ?: UUID.randomUUID().toString().also {check(prefs.edit().putString("device",it).commit())}
    private fun scopeKey()=MessageDigest.getInstance("SHA-256").digest((url+"/"+inbox+"/"+bindingId).toByteArray()).joinToString(""){"%02x".format(it)}
    private fun files()=TransferFiles(File(context.filesDir,"transfer/${scopeKey()}"))
    private fun client():TransferApi=ArchiveTransferClient(EndpointPolicy.validate(url).valueOrNull()!!,SecretRef(requireNotNull(bindingId)),inbox,secrets)
    private var api:TransferApi?=null
    private fun api():TransferApi = api ?: client().also {api=it}
    private val ready=scope.async {
        try {
            if(bindingId!=null) {
                val disk=store.read(scopeKey())
                mutable.value=TransferUiState(true,disk)
                TransferWork.schedule(context)
            }
        }catch(_:Exception){mutable.value=TransferUiState(configured=bindingId!=null,broken=true,message="Transfer storage could not be read. Existing files have not been reset.")}
    }
    private suspend fun save(disk:TransferDisk)=withContext(NonCancellable) {store.write(scopeKey(),disk);mutable.update {it.copy(disk=disk)}}
    private fun message(e:Exception)=when((e as? TransferFailure)?.code) {
        "UNAUTHORIZED"->"Archive denied Transfer access. Check the key and inbox grants."
        "NOT_FOUND"->"Transfer endpoint or delivery not found. Archive may still be deploying."
        "EXPIRED"->"This delivery or sync checkpoint has expired. Refresh the inbox."
        "RATE_LIMITED"->"Archive asked us to wait. Background checks will retry later."
        "HASH_MISMATCH"->"File verification failed. Retry the download."
        "QUOTA"->"Not enough space. Remove a download or save it elsewhere first."
        "RANGE_INVALID"->"Archive returned an incompatible download range. Retry from the beginning."
        else->"Transfer could not complete. Saved items remain available; try again later."
    }
    private suspend fun action(block:suspend ()->Unit)=withContext(Dispatchers.IO) {
        ready.await();mutex.withLock {if(state.value.broken)return@withLock
            try {block();mutable.update {it.copy(message=null)}}catch(c:CancellationException){throw c}catch(e:Exception){mutable.update {it.copy(message=message(e))}}
        }
    }
    suspend fun configure(url:String,inbox:String,key:String):String? {
        ready.await();return mutex.withLock {withContext(Dispatchers.IO) {
            val endpoint=EndpointPolicy.validate(url.trim()).valueOrNull() ?: return@withContext "Use a valid HTTPS API address."
            if(!inbox.matches(Regex("[A-Za-z0-9_-]{1,128}")) || key.isBlank() || key.length>8192 || key.any {it.code !in 33..126})return@withContext "Check the inbox ID and API key."
            val ref=SecretRef("transfer-"+UUID.randomUUID());var committed=false
            try {
                val stored=SecretMaterial(key.toByteArray()).use {secrets.store(CredentialBinding(ref,ArchiveTransferClient.PROTOCOL,endpoint),it)}
                if(stored !is Outcome.Success)return@withContext "Could not store the key securely."
                val candidate=ArchiveTransferClient(endpoint,ref,inbox,secrets);candidate.capabilities();candidate.page(null);candidate.register(device)
                val old=bindingId;val oldScope=scopeKey();val oldFiles=files()
                TransferWork.cancel(context)
                check(prefs.edit().putString("url",endpoint.origin+endpoint.pathScope.trimEnd('/')).putString("inbox",inbox).putString("ref",ref.value).putBoolean("authBlocked",false).commit())
                committed=true;api=candidate;mutable.value=TransferUiState(configured=true)
                old?.let {secrets.delete(SecretRef(it));oldFiles.prune(emptySet());store.delete(oldScope)};TransferWork.schedule(context);null
            }catch(c:CancellationException){throw c}catch(e:Exception){message(e)}finally {if(!committed)withContext(NonCancellable){secrets.delete(ref)}}
        }}
    }
    suspend fun disconnect()=action {
        val old=bindingId;TransferWork.cancel(context);files().prune(emptySet());store.delete(scopeKey())
        check(prefs.edit().remove("ref").commit());api=null;mutable.value=TransferUiState();old?.let {secrets.delete(SecretRef(it))}
    }
    suspend fun sync(manual:Boolean=false):Boolean=withContext(Dispatchers.IO) {
        ready.await();mutex.withLock {
            if(!state.value.configured || state.value.broken)return@withLock false
            if(manual)prefs.edit().putBoolean("authBlocked",false).apply()
            if(prefs.getBoolean("authBlocked",false))return@withLock false
            mutable.update {it.copy(syncing=true)}
            try {
                val api=api();api.capabilities();api.register(device)
                suspend fun snapshot() {
                    val all=mutableListOf<TransferSummary>();val seen=mutableSetOf<String>();var cursor:String?=null;var checkpoint:String?=null
                    do {
                        val page=api.page(cursor);if(checkpoint==null)checkpoint=page.syncCursor else require(checkpoint==page.syncCursor)
                        all.addAll(page.items);require(all.size<=10000);cursor=page.nextCursor
                        if(cursor!=null)require(seen.add(cursor!!) && seen.size<=200)
                    }while(cursor!=null)
                    save(TransferReducer.snapshot(state.value.disk,all,requireNotNull(checkpoint),System.currentTimeMillis()))
                }
                if(state.value.disk.cursor==null)snapshot()
                var pages=0
                try {
                    do {
                        val old=state.value.disk;val page=api.changes(requireNotNull(old.cursor));require(!page.hasMore || page.nextCursor!=old.cursor)
                        save(TransferReducer.changes(old,page,System.currentTimeMillis()));pages++;require(pages<=200)
                    }while(page.hasMore)
                }catch(e:TransferFailure){if(e.code in setOf("EXPIRED","CONFLICT"))snapshot() else throw e}
                files().prune(state.value.disk.downloads.keys)
                for((id,request) in state.value.disk.deletes.toMap()) {
                    try {api.delete(id,request)}catch(e:TransferFailure){if(e.code !in setOf("NOT_FOUND","EXPIRED"))throw e}
                    save(TransferReducer.changes(state.value.disk,TransferChanges(listOf(TransferEvent("local-delete","deleted",id,"")),requireNotNull(state.value.disk.cursor),false),System.currentTimeMillis()))
                }
                for((id,receipt) in state.value.disk.receipts.toMap()) {
                    try {api.receipt(device,receipt)}catch(e:TransferFailure){if(e.code !in setOf("NOT_FOUND","EXPIRED"))throw e}
                    save(state.value.disk.copy(receipts=state.value.disk.receipts-id))
                }
                val disk=state.value.disk
                val fresh=disk.items.filter {it.id !in disk.notified && it.id !in disk.opened}
                if(disk.notifications && fresh.isNotEmpty())TransferWork.notifyArrival(context,scopeKey(),fresh.first().id,fresh.size)
                save(disk.copy(notified=disk.items.map {it.id}.toSet()))
                mutable.update {it.copy(message=null)}
                // Auto-download is opt-in, and only modest files; larger deliveries stay explicit.
                if(state.value.disk.autoDownload!="off") {
                    for(item in state.value.disk.items.take(100)) {
                        val detail=state.value.disk.details[item.id] ?: api.detail(item.id).also {save(state.value.disk.copy(details=state.value.disk.details+(item.id to it)))}
                        for(a in detail.attachments.filter {it.byteLength<=10*1024*1024}) {
                            val key=TransferRules.downloadKey(item.id,a.id)
                            if(key !in state.value.disk.downloads)save(state.value.disk.copy(downloads=state.value.disk.downloads+(key to TransferDownload(item.id,a.id))))
                        }
                    }
                    if(state.value.disk.downloads.values.any {it.status=="queued"})TransferWork.download(context,bindingId!!,state.value.disk.autoDownload=="wifi")
                }
                false
            }catch(c:CancellationException){throw c}catch(e:Exception){if((e as? TransferFailure)?.code=="UNAUTHORIZED")prefs.edit().putBoolean("authBlocked",true).apply();mutable.update {it.copy(message=message(e))};(e as? TransferFailure)?.code in setOf("NETWORK","SERVER","RATE_LIMITED")}
            finally {mutable.update {it.copy(syncing=false)}}
        }
    }
    suspend fun open(id:String)=action {
        if(state.value.disk.items.none {it.id==id})return@action
        if(id !in state.value.disk.details)save(state.value.disk.copy(details=state.value.disk.details+(id to api().detail(id))))
        val disk=state.value.disk;val receipt=disk.receipts[id] ?: TransferReceipt(id)
        save(disk.copy(opened=disk.opened+id,receipts=disk.receipts+(id to receipt.copy(opened=true))))
        TransferWork.once(context)
    }
    suspend fun queue(delivery:String,attachment:String)=action {
        val meta=state.value.disk.details[delivery]?.attachments?.firstOrNull {it.id==attachment} ?: return@action
        val key=TransferRules.downloadKey(delivery,attachment);val old=state.value.disk.downloads[key]
        if(old?.status=="ready" && files().ready(key,meta))return@action
        save(state.value.disk.copy(downloads=state.value.disk.downloads+(key to (old ?: TransferDownload(delivery,attachment)).copy(status="queued",message=null))))
        TransferWork.download(context,requireNotNull(bindingId),false)
    }
    suspend fun pause(key:String)=action {
        val old=state.value.disk.downloads[key] ?: return@action
        save(state.value.disk.copy(downloads=state.value.disk.downloads+(key to old.copy(status="paused"))))
    }
    suspend fun removeDownload(key:String)=action {
        files().remove(key);save(state.value.disk.copy(downloads=state.value.disk.downloads-key))
    }
    suspend fun delete(id:String)=action {
        if(state.value.disk.items.none {it.id==id})return@action
        val pending=state.value.disk.deletes[id] ?: UUID.randomUUID().toString()
        save(state.value.disk.copy(deletes=state.value.disk.deletes+(id to pending)));TransferWork.once(context)
    }
    suspend fun preferences(notifications:Boolean,auto:String)=action {
        require(auto in setOf("off","wifi","any"));save(state.value.disk.copy(notifications=notifications,autoDownload=auto));TransferWork.once(context)
    }
    fun acceptsNotification(scope:String)=state.value.configured && scope==scopeKey()
    suspend fun verifiedFile(delivery:String,attachment:String):File=withContext(Dispatchers.IO) {ready.await();mutex.withLock {
        val meta=requireNotNull(state.value.disk.details[delivery]?.attachments?.firstOrNull {it.id==attachment})
        val key=TransferRules.downloadKey(delivery,attachment);require(state.value.disk.downloads[key]?.status=="ready" && files().ready(key,meta));files().file(key)
    }}
    suspend fun downloadOne(expectedBinding:String):Boolean=withContext(Dispatchers.IO) {
        ready.await()
        val job=mutex.withLock {
            if(bindingId!=expectedBinding || state.value.broken)return@withContext false
            val entry=state.value.disk.downloads.entries.firstOrNull {it.value.status in setOf("queued","downloading")} ?: return@withContext false
            val meta=state.value.disk.details[entry.value.deliveryId]?.attachments?.firstOrNull {it.id==entry.value.attachmentId} ?: return@withContext false
            Triple(entry.key,entry.value,meta)
        }
        val (key,record,meta)=job
        val downloadApi=mutex.withLock {if(bindingId!=expectedBinding)return@withContext false;api()}
        try {
            val chunkLimit=downloadApi.capabilities().limits.chunkBytes
            while(true) {
                val start=mutex.withLock {
                    if(bindingId!=expectedBinding)return@withContext false
                    val current=state.value.disk.downloads[key] ?: return@withContext true
                    if(current.status !in setOf("queued","downloading"))return@withContext true
                    if(files().file(key).exists() && files().ready(key,meta)) {
                        val receipt=state.value.disk.receipts[record.deliveryId] ?: TransferReceipt(record.deliveryId,opened=record.deliveryId in state.value.disk.opened)
                        save(state.value.disk.copy(downloads=state.value.disk.downloads+(key to current.copy(status="ready",bytes=meta.byteLength)),receipts=state.value.disk.receipts+(record.deliveryId to receipt.copy(downloadedAttachmentIds=receipt.downloadedAttachmentIds+meta.id))))
                        TransferWork.once(context);return@withContext true
                    }
                    val offset=files().reconcile(key,current.bytes)
                    if(!files().canReserve(meta.byteLength-offset))throw TransferFailure("QUOTA")
                    save(state.value.disk.copy(downloads=state.value.disk.downloads+(key to current.copy(status="downloading",bytes=offset))))
                    current.copy(bytes=offset)
                }
                if(start.bytes==meta.byteLength)break
                val bytes=downloadApi.chunk(record.deliveryId,meta,start.bytes,minOf(chunkLimit.toLong(),meta.byteLength-start.bytes).toInt(),start.etag)
                mutex.withLock {
                    if(bindingId!=expectedBinding)return@withContext false
                    val current=state.value.disk.downloads[key] ?: return@withContext true
                    if(current.status!="downloading")return@withContext true
                    files().append(key,start.bytes,bytes.bytes)
                    save(state.value.disk.copy(downloads=state.value.disk.downloads+(key to current.copy(bytes=start.bytes+bytes.bytes.size,etag=bytes.etag))))
                }
            }
            mutex.withLock {
                if(bindingId!=expectedBinding)return@withContext false
                val current=state.value.disk.downloads[key] ?: return@withContext true
                if(current.status!="downloading")return@withContext true
                files().finish(key,meta)
                val receipt=state.value.disk.receipts[record.deliveryId] ?: TransferReceipt(record.deliveryId,opened=record.deliveryId in state.value.disk.opened)
                save(state.value.disk.copy(downloads=state.value.disk.downloads+(key to current.copy(status="ready",bytes=meta.byteLength)),receipts=state.value.disk.receipts+(record.deliveryId to receipt.copy(downloadedAttachmentIds=receipt.downloadedAttachmentIds+meta.id))))
                TransferWork.once(context)
            }
        }catch(c:CancellationException){throw c}catch(e:Exception){mutex.withLock {
            if(bindingId==expectedBinding)state.value.disk.downloads[key]?.let {old->
                if((e as? TransferFailure)?.code in setOf("HASH_MISMATCH","RANGE_INVALID"))files().remove(key)
                save(state.value.disk.copy(downloads=state.value.disk.downloads+(key to old.copy(status="failed",message=message(e),bytes=if((e as? TransferFailure)?.code in setOf("HASH_MISMATCH","RANGE_INVALID"))0 else old.bytes,etag=if((e as? TransferFailure)?.code=="RANGE_INVALID")null else old.etag))))
            }
        }}
        true
    }
}
