package com.pocketbotwin.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable data class ShoppingCounts(val total:Int=0,val pickedUp:Int=0,val toBuy:Int=0)
@Serializable data class ShoppingList(val id:String,val name:String,val revision:Long=0,val contentRevision:Long=0,val position:Long=0,val counts:ShoppingCounts=ShoppingCounts())
@Serializable data class ShoppingItem(val id:String,val listId:String,val name:String,val quantity:String="",val categoryId:String="uncategorized",val pickedUp:Boolean=false,val revision:Long=0,val position:Long=0)
@Serializable data class ShoppingCategory(val id:String,val name:String,val japanese:String="")
@Serializable data class ShoppingSnapshot(val list:ShoppingList,val items:List<ShoppingItem>,val categories:List<ShoppingCategory> = shoppingCategories)
val shoppingCategories=listOf(ShoppingCategory("produce","Produce","野菜・果物"),ShoppingCategory("dairy-eggs","Dairy & eggs","乳製品・卵"),ShoppingCategory("pantry","Pantry","乾物・食品"),ShoppingCategory("household","Household","日用品"),ShoppingCategory("uncategorized","Uncategorized","その他"))
@Serializable enum class ShoppingWriteState { QUEUED, SENDING, UNCERTAIN, CONFLICT, REJECTED }
@Serializable data class ShoppingWrite(val key:String,val operation:String,val listId:String,val itemId:String?=null,val values:JsonObject=JsonObject(emptyMap()),
    val baseRevision:Long?=null,val payload:JsonObject?=null,val state:ShoppingWriteState=ShoppingWriteState.QUEUED,val message:String="",val createdAt:Long=System.currentTimeMillis())
@Serializable data class ShoppingDraft(val name:String="",val quantity:String="",val categoryId:String="uncategorized")
@Serializable data class ShoppingDisk(val lists:List<ShoppingList> = emptyList(),val snapshots:Map<String,ShoppingSnapshot> = emptyMap(),val pending:List<ShoppingWrite> = emptyList(),
    val selectedId:String?=null,val filter:String="All",val drafts:Map<String,ShoppingDraft> = emptyMap(),val lastRefresh:Long?=null) {
    fun visibleLists():List<ShoppingList> = (lists+pending.filter {it.operation=="createList"}.map {ShoppingList(it.listId,it.values.getValue("name").jsonPrimitive.content)}).distinctBy {it.id}
    fun visibleItems(listId:String):List<ShoppingItem> {
        val items=snapshots[listId]?.items.orEmpty().associateBy {it.id}.toMutableMap()
        pending.filter {it.listId==listId}.forEach {w->
            val id=w.itemId ?: return@forEach
            when(w.operation) {
                "createItem" -> items[id]=ShoppingItem(id,listId,w.values.getValue("name").jsonPrimitive.content,w.values["quantity"]?.jsonPrimitive?.content.orEmpty(),w.values["categoryId"]?.jsonPrimitive?.content ?: "uncategorized",position=Long.MAX_VALUE)
                "updateItem" -> items[id]?.let {old->items[id]=old.copy(name=w.values["name"]?.jsonPrimitive?.content ?: old.name,quantity=w.values["quantity"]?.jsonPrimitive?.content ?: old.quantity,categoryId=w.values["categoryId"]?.jsonPrimitive?.content ?: old.categoryId,pickedUp=w.values["pickedUp"]?.jsonPrimitive?.boolean ?: old.pickedUp)}
                "removeItem" -> items.remove(id)
            }
        }
        return items.values.sortedWith(compareBy<ShoppingItem>{it.position}.thenBy {it.id})
    }
}
data class ShoppingState(val disk:ShoppingDisk=ShoppingDisk(),val endpoint:String="",val configured:Boolean=false,val busy:Boolean=false,val message:String="Saved on this device",val broken:Boolean=false)

object ShoppingValidation {
    fun name(value:String)=value.trim().also {require(it.isNotEmpty() && it.length<=200 && it.none(Char::isISOControl)){"Enter a name of 1–200 characters"}}
    fun quantity(value:String)=value.trim().also {require(it.length<=200 && it.none(Char::isISOControl)){"Quantity is too long or contains unsupported characters"}}
}
