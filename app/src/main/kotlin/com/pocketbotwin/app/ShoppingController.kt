package com.pocketbotwin.app

import android.content.Context
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import com.pocketbotwin.adapter.v2.*
import com.pocketbotwin.feature.shopping.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import java.util.UUID

class ShoppingController(context:Context,private val secrets:SecretStore,private val transport:HttpTransport=SafeHttpTransport()):ShoppingService {
    private val context=context.applicationContext
    private val prefs=context.getSharedPreferences("shopping_connection",Context.MODE_PRIVATE)
    private val store=ShoppingStore(ShoppingDatabase.open(context))
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val mutex=Mutex()
    private val syncMutex=Mutex()
    private val mutable=MutableStateFlow(ShoppingState(endpoint=prefs.getString("endpoint",DEFAULT_ENDPOINT)!!))
    override val state=mutable.asStateFlow()
    private val ready=scope.async {
        try {mutable.update {it.copy(disk=store.load(it.endpoint),configured=prefs.getBoolean("configured",false))}}
        catch(_:Exception){mutable.update {it.copy(broken=true,message="Shopping storage could not be read. Existing data has not been reset.")}}
    }
    private fun endpoint()=requireNotNull(EndpointPolicy.validate(state.value.endpoint).valueOrNull())
    private fun secretRef()=SecretRef("shopping-"+java.security.MessageDigest.getInstance("SHA-256").digest(state.value.endpoint.toByteArray()).joinToString(""){"%02x".format(it)})
    private fun binding()=CredentialBinding(secretRef(),V2ShoppingAdapter.PROTOCOL,endpoint())
    private fun adapter()=V2ShoppingAdapter(V2ScheduleConnection(endpoint(),secretRef()),transport,secrets)
    private fun key()="shopping-"+UUID.randomUUID()
    private suspend fun save(value:ShoppingDisk)=withContext(NonCancellable) {
        store.save(state.value.endpoint,value);mutable.update {it.copy(disk=value)}
    }
    private suspend fun action(block:suspend ()->Unit) {
        ready.await();mutex.withLock {
            if(state.value.broken)return
            try {block()}catch(c:CancellationException){throw c}
            catch(e:IllegalArgumentException){mutable.update {it.copy(message=e.message ?: "Check the entered values")}}
            catch(_:Exception){mutable.update {it.copy(message="Shopping change could not be saved or confirmed. Your saved data is retained.")}}
        }
    }
    suspend fun configure(url:String,credential:String)=action {
        require(!state.value.busy){"Wait for the current sync before changing the connection"}
        val normalized=EndpointPolicy.validate(url.trim()).valueOrNull() ?: error("Use an HTTPS base URL")
        require(normalized.pathScope=="/"){"Enter the server base URL, without /v1/shopping/dispatch"}
        require(credential.isNotBlank() && credential.length<=8192 && credential.all {it.code in 33..126}){"Enter the Shopping API key"}
        val next=normalized.origin
        if(next!=state.value.endpoint) {
            require(state.value.disk.pending.isEmpty()){"Resolve pending Shopping changes before changing server"}
            val disk=store.load(next)
            mutable.update {it.copy(endpoint=next,disk=disk,configured=false)}
        }
        val result=SecretMaterial(credential.toByteArray(Charsets.US_ASCII)).use {secrets.store(binding(),it)}
        check(result is Outcome.Success){"Credential could not be saved"}
        check(prefs.edit().putString("endpoint",next).putBoolean("configured",true).putBoolean("authBlocked",false).commit())
        mutable.update {it.copy(configured=true,message="Connection saved. Refresh to verify.")}
        ShoppingSyncWorker.schedule(context)
    }
    suspend fun disconnect()=action {
        require(!state.value.busy){"Wait for the current sync before disconnecting"}
        secrets.delete(secretRef());check(prefs.edit().putBoolean("configured",false).commit())
        mutable.update {it.copy(configured=false,message="Disconnected. Local lists and pending changes retained.")}
        ShoppingSyncWorker.cancel(context)
    }
    override suspend fun select(id:String)=action {require(state.value.disk.visibleLists().any {it.id==id});save(state.value.disk.copy(selectedId=id))}
    override suspend fun filter(value:String)=action {require(value in listOf("All","To buy","Picked up"));save(state.value.disk.copy(filter=value))}
    override suspend fun draft(value:ShoppingDraft)=action {
        val d=state.value.disk;val id=d.selectedId ?: return@action
        require(value.name.length<=200 && value.quantity.length<=200)
        save(d.copy(drafts=d.drafts+(id to value)))
    }
    private suspend fun enqueue(writes:List<ShoppingWrite>,clearDraft:Boolean=false) {
        val d=state.value.disk
        save(d.copy(pending=d.pending+writes,drafts=if(clearDraft)d.drafts-(d.selectedId ?: "") else d.drafts))
        mutable.update {it.copy(message="Saved on this device · Waiting to sync")}
        if(state.value.configured)ShoppingSyncWorker.schedule(context)
    }
    override suspend fun createList(name:String)=action {
        val name=ShoppingValidation.name(name);val id=UUID.randomUUID().toString()
        require(state.value.disk.visibleLists().size<100){"Shopping supports up to 100 lists"}
        enqueue(listOf(ShoppingWrite(key(),"createList",id,values=buildJsonObject{put("name",name)})))
        save(state.value.disk.copy(selectedId=id))
    }
    override suspend fun addItem(draft:ShoppingDraft)=action {
        val d=state.value.disk;val list=d.selectedId ?: return@action
        require(d.visibleItems(list).size<2000){"Shopping supports up to 2000 items per list"}
        val name=ShoppingValidation.name(draft.name);val quantity=ShoppingValidation.quantity(draft.quantity)
        enqueue(listOf(ShoppingWrite(key(),"createItem",list,UUID.randomUUID().toString(),buildJsonObject {put("name",name);put("quantity",quantity);put("categoryId",draft.categoryId)})),true)
    }
    override suspend fun updateItem(item:ShoppingItem,patch:JsonObject)=action {
        require(patch.isNotEmpty() && patch.keys.all {it in setOf("name","quantity","categoryId","pickedUp")})
        patch["name"]?.let {ShoppingValidation.name(it.jsonPrimitive.content)};patch["quantity"]?.let {ShoppingValidation.quantity(it.jsonPrimitive.content)}
        val d=state.value.disk
        val base=if(d.pending.any {it.itemId==item.id})null else item.revision
        enqueue(listOf(ShoppingWrite(key(),"updateItem",item.listId,item.id,patch,base)))
    }
    override suspend fun removeItems(items:List<ShoppingItem>)=action {
        val d=state.value.disk
        // Capture the exact confirmed selection. New items checked elsewhere are never swept in.
        enqueue(items.distinctBy {it.id}.map {item->ShoppingWrite(key(),"removeItem",item.listId,item.id,baseRevision=if(d.pending.any {it.itemId==item.id})null else item.revision)})
    }
    override suspend fun refresh(){syncNow(manual=true)}
    suspend fun syncNow(manual:Boolean=false):Boolean {
        ready.await()
        if(!syncMutex.tryLock())return false
        try {
            val allowed=mutex.withLock {
                if(state.value.broken || !state.value.configured) {
                    if(!state.value.broken)mutable.update {it.copy(message="Saved on this device · Connect Shopping to sync")}
                    false
                } else if(prefs.getBoolean("authBlocked",false) && !manual) {
                    mutable.update {it.copy(message="Connection needs attention · check the Shopping key")};false
                } else {mutable.update {it.copy(busy=true,message="Syncing")};true}
            }
            if(!allowed)return false
            val api=adapter()
            val engine=ShoppingSyncEngine({state.value.disk},{change->mutex.withLock{save(change(state.value.disk))}},api::dispatch)
            val result=engine.sync()
            prefs.edit().putBoolean("authBlocked",result.auth).apply()
            mutable.update {it.copy(message=result.message)}
            return result.retry
        } catch(c:CancellationException){throw c}
        catch(_:Exception){mutable.update {it.copy(message="Shopping sync could not finish. Saved data and requests are retained.")};return true}
        finally {mutable.update {it.copy(busy=false)};syncMutex.unlock()}
    }
    override suspend fun resolve(key:String,keepLocal:Boolean)=action {
        require(!state.value.busy){"Wait for the current sync"}
        val d=state.value.disk;val w=d.pending.firstOrNull{it.key==key} ?: return@action
        require(w.state in setOf(ShoppingWriteState.CONFLICT,ShoppingWriteState.REJECTED))
        if(keepLocal) {
            require(w.state==ShoppingWriteState.CONFLICT && w.operation in setOf("updateItem","removeItem"))
            val current=d.snapshots[w.listId]?.items?.firstOrNull{it.id==w.itemId} ?: throw IllegalArgumentException("The server item was removed; add a new item if still needed")
            save(d.copy(pending=d.pending.map{if(it.key==key)it.copy(key=key(),baseRevision=current.revision,payload=null,state=ShoppingWriteState.QUEUED,message="") else it}))
        } else {
            // Dependent edits must not run after discarding their failed creation/change.
            save(d.copy(pending=d.pending.filterNot {it.key==key || (w.itemId!=null && it.itemId==w.itemId) || (w.operation=="createList" && it.listId==w.listId)}))
        }
        mutable.update {it.copy(message="Review saved · Waiting to sync")}
        ShoppingSyncWorker.schedule(context)
    }
    override suspend fun retryUncertain(key:String)=action {
        require(!state.value.busy){"Wait for the current sync"}
        val d=state.value.disk
        val w=d.pending.firstOrNull{it.key==key} ?: return@action
        require(w.state in setOf(ShoppingWriteState.SENDING,ShoppingWriteState.UNCERTAIN) && w.payload!=null)
        save(d.copy(pending=d.pending.map{if(it.key==key)it.copy(state=ShoppingWriteState.QUEUED,message="Retrying the same saved request") else it}))
        ShoppingSyncWorker.schedule(context)
    }
    companion object {const val DEFAULT_ENDPOINT=""}
}
