package com.pocketbotwin.adapter.v2

import com.pocketbotwin.core.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

/** Network I/O never holds the local database mutex. Every commit merges into the latest disk. */
class ShoppingSyncEngine(
    private val read:()->ShoppingDisk,
    private val commit:suspend ((ShoppingDisk)->ShoppingDisk)->Unit,
    private val dispatch:suspend (String,JsonObject,String?)->Outcome<JsonElement>,
    private val now:()->Long=System::currentTimeMillis,
) {
    data class Result(val message:String,val retry:Boolean=false,val auth:Boolean=false)
    private class Remote(val failure:Outcome<*>):Exception()
    private suspend fun call(op:String,payload:JsonObject=JsonObject(emptyMap()),key:String?=null):JsonElement = when(val r=dispatch(op,payload,key)) {
        is Outcome.Success->r.value
        else->throw Remote(r)
    }
    private suspend fun pullList(id:String) {
        val snapshot=V2ShoppingAdapter.snapshot(call("getList",buildJsonObject {put("listId",id)}),id)
        commit {d->d.copy(snapshots=d.snapshots+(id to snapshot),lists=(d.lists.filterNot{it.id==id}+snapshot.list).sortedBy{it.position})}
    }
    private suspend fun mark(w:ShoppingWrite,state:ShoppingWriteState,message:String) {
        commit {d->d.copy(pending=d.pending.map {if(it.key==w.key)it.copy(state=state,message=message) else it})}
    }
    private fun payload(w:ShoppingWrite):JsonObject {
        val item=read().snapshots[w.listId]?.items?.firstOrNull{it.id==w.itemId}
        return buildJsonObject {
            when(w.operation) {
                "createList"->{put("id",w.listId);put("name",w.values.getValue("name"))}
                "createItem"->{put("id",requireNotNull(w.itemId));put("listId",w.listId);w.values.forEach{(k,v)->put(k,v)}}
                "updateItem","removeItem"->{put("listId",w.listId);put("itemId",requireNotNull(w.itemId));put("baseRevision",w.baseRevision ?: requireNotNull(item).revision);if(w.operation=="updateItem")put("patch",w.values)}
                else->error("Unsupported Shopping write")
            }
        }
    }
    private suspend fun accept(w:ShoppingWrite,result:JsonElement) {
        val obj=result.jsonObject
        require(obj["actionId"]?.jsonPrimitive?.content==w.key){"Response action mismatch"}
        val list=V2ShoppingAdapter.list(obj.getValue("list"));require(list.id==w.listId)
        val item=if(w.operation in setOf("createItem","updateItem"))V2ShoppingAdapter.item(obj.getValue("item")).also {require(it.id==w.itemId && it.listId==w.listId)} else null
        val removed=if(w.operation=="removeItem")obj.getValue("removedIds").jsonArray.map {it.jsonPrimitive.content}.also {require(it==listOf(w.itemId))} else emptyList()
        commit {d->
            val old=d.snapshots[w.listId] ?: ShoppingSnapshot(list,emptyList())
            val items=old.items.filterNot{it.id==item?.id || it.id in removed}+listOfNotNull(item)
            d.copy(lists=(d.lists.filterNot{it.id==list.id}+list).sortedBy{it.position},snapshots=d.snapshots+(list.id to old.copy(list=list,items=items)),pending=d.pending.filterNot{it.key==w.key})
        }
    }
    suspend fun sync():Result {
        var sending:ShoppingWrite?=null
        try {
            val lists=V2ShoppingAdapter.lists(call("listLists"))
            commit {d->d.copy(lists=lists,selectedId=d.selectedId?.takeIf{id->lists.any{it.id==id} || d.pending.any{it.operation=="createList" && it.listId==id}} ?: lists.firstOrNull()?.id)}
            val targets=(listOfNotNull(read().selectedId)+read().pending.map{it.listId}).distinct()
            for(id in targets)if(lists.any{it.id==id})pullList(id)
            // Bound one pass; a worker/foreground refresh picks up anything added later.
            repeat(100) {
                val w=read().pending.firstOrNull() ?: return@repeat
                if(w.state in setOf(ShoppingWriteState.CONFLICT,ShoppingWriteState.REJECTED))return Result("Needs attention · review the saved change")
                if(w.state in setOf(ShoppingWriteState.SENDING,ShoppingWriteState.UNCERTAIN)) {
                    val receipt=call("requestStatus",buildJsonObject{put("key",w.key)}).jsonObject
                    if(receipt["state"]?.jsonPrimitive?.content=="done") {
                        accept(w,receipt.getValue("result"));return@repeat
                    }
                    mark(w,ShoppingWriteState.UNCERTAIN,"The server cannot confirm this saved request. Review or retry the exact request.")
                    return Result("Needs attention · saved request not confirmed")
                }
                val current=read().snapshots[w.listId]?.items?.firstOrNull{it.id==w.itemId}
                if(w.payload==null && w.operation in setOf("updateItem","removeItem") && current==null) {
                    if(w.operation=="removeItem") {commit {d->d.copy(pending=d.pending.filterNot{it.key==w.key})};return@repeat}
                    mark(w,ShoppingWriteState.CONFLICT,"This item was removed elsewhere. Your edit is retained for review.")
                    return Result("Needs attention · item removed elsewhere")
                }
                val prepared=w.copy(payload=w.payload ?: payload(w),state=ShoppingWriteState.SENDING,message="Sending saved request")
                commit {d->d.copy(pending=d.pending.map{if(it.key==w.key)prepared else it})}
                sending=prepared
                accept(prepared,call(prepared.operation,requireNotNull(prepared.payload),prepared.key))
                sending=null
            }
            read().selectedId?.takeIf{id->read().lists.any{it.id==id}}?.let {pullList(it)}
            commit {d->d.copy(lastRefresh=now())}
            return if(read().pending.isEmpty())Result("Synced · Saved on this device") else Result("Saved on this device · Waiting to sync",retry=true)
        } catch(c:CancellationException) {throw c}
        catch(e:Remote) {
            val error=(e.failure as? Outcome.Failure)?.error
            val code=error?.code
            val auth=code in setOf("AUTH_REJECTED","KEY_UNAVAILABLE","INVALID_KEY","CREDENTIAL_SCOPE")
            sending?.let {w->
                val state=when {auth->ShoppingWriteState.QUEUED;code=="CONFLICT"->ShoppingWriteState.CONFLICT;code=="VALIDATION"->ShoppingWriteState.REJECTED;else->ShoppingWriteState.UNCERTAIN}
                mark(w,state,when(state){ShoppingWriteState.CONFLICT->"This item changed on another device. Review server and local values.";ShoppingWriteState.REJECTED->"The server rejected this change. Keep server, then correct and re-enter the item.";else->"The request is saved; its result is not confirmed."})
                if(code=="CONFLICT")try{pullList(w.listId)}catch(c:CancellationException){throw c}catch(_:Exception){}
            }
            return Result(if(auth)"Connection needs attention · check the Shopping key" else if(code in setOf("CONFLICT","VALIDATION"))"Needs attention · review the saved change" else "Offline or server unavailable · saved changes retained",retry=!auth && code !in setOf("CONFLICT","VALIDATION"),auth=auth)
        } catch(_:Exception) {
            sending?.let{mark(it,ShoppingWriteState.UNCERTAIN,"The response could not be verified. The exact request is retained.")}
            return Result("Response or storage could not be verified · saved changes retained",retry=true)
        }
    }
}
