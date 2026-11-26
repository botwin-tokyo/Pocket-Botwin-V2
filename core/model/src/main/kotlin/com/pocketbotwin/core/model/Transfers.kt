package com.pocketbotwin.core.model

import kotlinx.serialization.Serializable

@Serializable data class TransferSummary(val id:String,val inboxId:String,val senderLabel:String,val title:String,val publishedAt:String,val expiresAt:String,val attachmentCount:Int,val linkCount:Int,val totalBytes:Long)
@Serializable data class TransferAttachment(val id:String,val filename:String,val mediaType:String,val byteLength:Long,val sha256:String)
@Serializable data class TransferLink(val label:String,val url:String)
@Serializable data class TransferDetail(val id:String,val inboxId:String,val state:String,val senderLabel:String,val title:String,val message:String,val publishedAt:String,val expiresAt:String,val links:List<TransferLink> = emptyList(),val attachments:List<TransferAttachment> = emptyList())
@Serializable data class TransferPage(val items:List<TransferSummary>,val nextCursor:String?=null,val syncCursor:String)
@Serializable data class TransferEvent(val eventId:String,val kind:String,val deliveryId:String,val at:String,val summary:TransferSummary?=null)
@Serializable data class TransferChanges(val events:List<TransferEvent>,val nextCursor:String,val hasMore:Boolean)
@Serializable data class TransferLimits(val maxAttachmentBytes:Long=268435456,val maxDeliveryBytes:Long=536870912,val chunkBytes:Int=4194304,val maxPageSize:Int=100)
@Serializable data class TransferCapabilities(val apiVersion:Int,val defaultInboxId:String,val pushEnabled:Boolean=false,val limits:TransferLimits=TransferLimits())
@Serializable data class TransferDownload(val deliveryId:String,val attachmentId:String,val status:String="queued",val bytes:Long=0,val message:String?=null,val etag:String?=null)
@Serializable data class TransferReceipt(val deliveryId:String,val downloadedAttachmentIds:Set<String> = emptySet(),val opened:Boolean=false)
@Serializable data class TransferDisk(val items:List<TransferSummary> = emptyList(),val details:Map<String,TransferDetail> = emptyMap(),val cursor:String?=null,val syncedAt:Long=0,val opened:Set<String> = emptySet(),val notified:Set<String> = emptySet(),val downloads:Map<String,TransferDownload> = emptyMap(),val receipts:Map<String,TransferReceipt> = emptyMap(),val deletes:Map<String,String> = emptyMap(),val notifications:Boolean=true,val autoDownload:String="off")
data class TransferUiState(val configured:Boolean=false,val disk:TransferDisk=TransferDisk(),val syncing:Boolean=false,val message:String?=null,val broken:Boolean=false)
class TransferFailure(val code:String,val retryAfterMillis:Long=0):Exception(code)
data class TransferChunk(val bytes:ByteArray,val etag:String?)
object TransferRules {
    fun id(value:String):String = value.also {require(it.matches(Regex("[A-Za-z0-9_-]{1,128}")))}
    fun downloadKey(delivery:String,attachment:String)=java.security.MessageDigest.getInstance("SHA-256").digest((id(delivery)+"/"+id(attachment)).toByteArray()).joinToString("") { "%02x".format(it) }
}
