package com.pocketbotwin.adapter.v2

import com.pocketbotwin.core.model.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ShoppingSyncEngineTest {
    @Test fun offlineListCreationKeepsUuidAndSelectionWhenServerAcknowledges()=runBlocking {
        val write=ShoppingWrite("shopping-create-list","createList","new-list",values=buildJsonObject{put("name","Groceries")})
        var disk=ShoppingDisk(pending=listOf(write),selectedId="new-list")
        var created=false
        val list=ShoppingList("new-list","Groceries",1)
        val engine=ShoppingSyncEngine({disk},{disk=it(disk)},{op,p,key->
            Outcome.Success(when(op) {
                "listLists"->buildJsonObject{put("lists",Json.encodeToJsonElement(if(created)listOf(list) else emptyList<ShoppingList>()))}
                "createList"->{assertEquals("new-list",p.getValue("id").jsonPrimitive.content);assertEquals(write.key,key);created=true;buildJsonObject{put("actionId",key!!);put("list",Json.encodeToJsonElement(list))}}
                "getList"->Json.encodeToJsonElement(ShoppingSnapshot(list,emptyList()))
                else->error("Unexpected operation")
            })
        })
        engine.sync();assertTrue(created);assertTrue(disk.pending.isEmpty());assertEquals("new-list",disk.selectedId);assertEquals("Groceries",disk.visibleLists().single().name)
    }
    private class Fixture {
        var disk=ShoppingDisk(lists=listOf(ShoppingList("l","Groceries",1)),selectedId="l")
        var items=emptyList<ShoppingItem>()
        var calls=mutableListOf<Triple<String,JsonObject,String?>>()
        val receipts=mutableMapOf<String,JsonElement>()
        var offline=false;var loseResponse=false;var statusUnknown=false;var incomplete=false
        var duringWrite:(()->Unit)?=null
        private val json=Json{encodeDefaults=true}
        fun list()=ShoppingList("l","Groceries",1,items.sumOf{it.revision},counts=ShoppingCounts(items.size+if(incomplete)1 else 0,items.count{it.pickedUp},items.count{!it.pickedUp}))
        fun error(code:String)=Outcome.Failure(AppError("shopping","test",code,"test failure"))
        suspend fun dispatch(op:String,p:JsonObject,key:String?):Outcome<JsonElement> {
            calls.add(Triple(op,p,key))
            if(offline)return error("UNCONFIRMED")
            fun ok(v:JsonElement)=Outcome.Success(v)
            when(op) {
                "listLists"->return ok(buildJsonObject{put("lists",json.encodeToJsonElement(listOf(list())))})
                "getList"->return ok(json.encodeToJsonElement(ShoppingSnapshot(list(),items)))
                "requestStatus"->{val r=receipts[p.getValue("key").jsonPrimitive.content];return ok(buildJsonObject{put("state",if(r==null || statusUnknown)"unknown" else "done");if(r!=null && !statusUnknown)put("result",r)})}
            }
            receipts[key]?.let{return ok(it)}
            duringWrite?.also {duringWrite=null;it()}
            val id=p["itemId"]?.jsonPrimitive?.content ?: p["id"]?.jsonPrimitive?.content!!
            val old=items.firstOrNull{it.id==id}
            if(op!="createItem" && p.getValue("baseRevision").jsonPrimitive.long!=old?.revision)return error("CONFLICT")
            val item=when(op) {
                "createItem"->ShoppingItem(id,"l",p.getValue("name").jsonPrimitive.content,revision=1)
                "updateItem"->old!!.copy(pickedUp=p.getValue("patch").jsonObject["pickedUp"]?.jsonPrimitive?.boolean ?: old.pickedUp,revision=old.revision+1)
                else->null
            }
            items=items.filterNot{it.id==id}+listOfNotNull(item)
            val result=buildJsonObject {put("actionId",key!!);put("list",json.encodeToJsonElement(list()));if(item!=null)put("item",json.encodeToJsonElement(item)) else put("removedIds",buildJsonArray{add(id)})}
            receipts[key!!]=result
            if(loseResponse){loseResponse=false;return error("UNCONFIRMED")}
            return ok(result)
        }
        fun engine()=ShoppingSyncEngine({disk},{disk=it(disk)},::dispatch,{1234L})
        fun create(id:String="i")=ShoppingWrite("shopping-key-$id","createItem","l",id,buildJsonObject{put("name","Apples")})
    }
    @Test fun offlineQueueSurvivesThenCreateEditAndDeleteUseLatestAcknowledgedRevision()=runBlocking {
        val f=Fixture();val create=f.create()
        f.disk=f.disk.copy(pending=listOf(create,ShoppingWrite("edit","updateItem","l","i",buildJsonObject{put("pickedUp",true)}),ShoppingWrite("remove","removeItem","l","i")))
        f.offline=true;assertTrue(f.engine().sync().retry);assertEquals(3,f.disk.pending.size)
        f.offline=false;f.engine().sync();assertTrue(f.disk.pending.isEmpty());assertTrue(f.items.isEmpty())
        assertEquals(1L,f.calls.first{it.first=="updateItem"}.second.getValue("baseRevision").jsonPrimitive.long)
        assertEquals(2L,f.calls.first{it.first=="removeItem"}.second.getValue("baseRevision").jsonPrimitive.long)
    }
    @Test fun responseLossRecoveredThroughReceiptWithoutDuplicateWrite()=runBlocking {
        val f=Fixture();f.disk=f.disk.copy(pending=listOf(f.create()));f.loseResponse=true
        f.engine().sync();assertEquals(ShoppingWriteState.UNCERTAIN,f.disk.pending.single().state)
        val saved=Json.encodeToString(f.disk);f.disk=Json.decodeFromString(saved)
        f.engine().sync();assertTrue(f.disk.pending.isEmpty());assertEquals(1,f.items.size);assertEquals(1,f.calls.count{it.first=="createItem"})
    }
    @Test fun unknownReceiptNeverAutomaticallyResendsAndRetainsExactPayload()=runBlocking {
        val f=Fixture();f.disk=f.disk.copy(pending=listOf(f.create()));f.loseResponse=true;f.engine().sync()
        val before=f.disk.pending.single();f.statusUnknown=true;f.engine().sync()
        assertEquals(before.payload,f.disk.pending.single().payload);assertEquals(before.key,f.disk.pending.single().key);assertEquals(1,f.calls.count{it.first=="createItem"})
    }
    @Test fun staleRevisionPreservesLocalIntentAndPullsServerValue()=runBlocking {
        val f=Fixture();f.items=listOf(ShoppingItem("i","l","Apples",revision=3))
        f.disk=f.disk.copy(pending=listOf(ShoppingWrite("edit","updateItem","l","i",buildJsonObject{put("pickedUp",true)},2)))
        f.engine().sync();assertEquals(ShoppingWriteState.CONFLICT,f.disk.pending.single().state)
        assertFalse(f.items.single().pickedUp);assertTrue(f.disk.visibleItems("l").single().pickedUp)
    }
    @Test fun incomingSnapshotMustBeCompleteBeforeReplacingLocalData()=runBlocking {
        val f=Fixture();f.disk=f.disk.copy(snapshots=mapOf("l" to ShoppingSnapshot(f.list(),listOf(ShoppingItem("old","l","Old",revision=1)))))
        f.incomplete=true;f.engine().sync();assertEquals("old",f.disk.snapshots.getValue("l").items.single().id)
    }
    @Test fun localEditDuringNetworkCallIsNotLostByAcknowledgement()=runBlocking {
        val f=Fixture();f.disk=f.disk.copy(pending=listOf(f.create()));f.duringWrite={f.disk=f.disk.copy(pending=f.disk.pending+f.create("second"))}
        f.engine().sync();assertEquals(setOf("i","second"),f.items.map{it.id}.toSet());assertTrue(f.disk.pending.isEmpty())
    }
    @Test fun clearOnlyRemovesCapturedItemsNotNewDesktopCheckoffs()=runBlocking {
        val f=Fixture();f.items=listOf(ShoppingItem("selected","l","First",pickedUp=true,revision=1),ShoppingItem("new","l","Second",pickedUp=true,revision=1))
        f.disk=f.disk.copy(pending=listOf(ShoppingWrite("remove","removeItem","l","selected",baseRevision=1)))
        f.engine().sync();assertEquals("new",f.items.single().id)
    }
}
