package com.pocketbotwin.core.contracts

import com.pocketbotwin.core.model.*
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonObject

interface ShoppingService {
    val state:StateFlow<ShoppingState>
    suspend fun refresh()
    suspend fun select(id:String)
    suspend fun filter(value:String)
    suspend fun draft(value:ShoppingDraft)
    suspend fun createList(name:String)
    suspend fun addItem(draft:ShoppingDraft)
    suspend fun updateItem(item:ShoppingItem,patch:JsonObject)
    suspend fun removeItems(items:List<ShoppingItem>)
    suspend fun resolve(key:String,keepLocal:Boolean)
    suspend fun retryUncertain(key:String)
}
