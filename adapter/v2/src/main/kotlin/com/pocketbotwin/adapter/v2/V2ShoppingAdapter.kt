package com.pocketbotwin.adapter.v2

import com.pocketbotwin.core.contracts.SecretStore
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.HttpTransport
import kotlinx.serialization.json.*

class V2ShoppingAdapter(connection:V2ScheduleConnection,transport:HttpTransport,secrets:SecretStore) {
    private val client=V2DispatchClient(connection,transport,secrets,PROTOCOL,"shopping",setOf("capabilities","listLists","getList","requestStatus"),setOf("createList","createItem","updateItem","removeItem"))
    suspend fun dispatch(operation:String,payload:JsonObject=JsonObject(emptyMap()),key:String?=null)=client.dispatch(operation,payload,key)
    companion object {
        const val PROTOCOL="v2-shopping-v1"
        private val json=Json {ignoreUnknownKeys=true}
        fun lists(result:JsonElement):List<ShoppingList> = json.decodeFromJsonElement<List<ShoppingList>>(result.jsonObject.getValue("lists")).also {rows->
            require(rows.size<=100 && rows.map{it.id}.distinct().size==rows.size)
            rows.forEach {require(it.id.isNotBlank() && it.revision>0)}
        }
        fun snapshot(result:JsonElement,expectedId:String):ShoppingSnapshot {
            val value=json.decodeFromJsonElement<ShoppingSnapshot>(result)
            require(value.list.id==expectedId && value.list.revision>0 && value.items.size<=2000)
            require(value.items.map {it.id}.distinct().size==value.items.size)
            value.items.forEach {require(it.listId==expectedId && it.id.isNotBlank() && it.revision>0)}
            // The API reports full-list counts: reject an incomplete snapshot rather than infer deletion.
            require(value.list.counts.total==value.items.size)
            require(value.list.counts.pickedUp==value.items.count{it.pickedUp})
            require(value.list.counts.toBuy==value.items.count{!it.pickedUp})
            return value
        }
        fun item(result:JsonElement)=json.decodeFromJsonElement<ShoppingItem>(result).also {require(it.revision>0)}
        fun list(result:JsonElement)=json.decodeFromJsonElement<ShoppingList>(result).also {require(it.revision>0)}
    }
}
