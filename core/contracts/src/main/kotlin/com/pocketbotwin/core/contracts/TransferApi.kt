package com.pocketbotwin.core.contracts
import com.pocketbotwin.core.model.*
interface TransferApi {
    suspend fun capabilities():TransferCapabilities
    suspend fun page(cursor:String?):TransferPage
    suspend fun changes(cursor:String):TransferChanges
    suspend fun detail(id:String):TransferDetail
    suspend fun register(device:String)
    suspend fun receipt(device:String,value:TransferReceipt)
    suspend fun delete(id:String,requestId:String)
    suspend fun chunk(delivery:String,attachment:TransferAttachment,offset:Long,count:Int,etag:String?=null):TransferChunk
}
