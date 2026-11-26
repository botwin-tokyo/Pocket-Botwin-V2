package com.pocketbotwin.adapter.archive

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import java.time.Instant
import java.net.URI
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

class ArchiveTransferClient(private val endpoint:EndpointIdentity,private val ref:SecretRef,private val inbox:String,
    private val secrets:SecretStore,private val transport:HttpTransport=SafeHttpTransport()):TransferApi {
    companion object {const val PROTOCOL="archive-phone-transfer-v1";const val DEFAULT_URL=""}
    private val json=Json {ignoreUnknownKeys=true}
    private fun id(v:String)=TransferRules.id(v)
    private var retryAt=0L
    private fun HttpResponse.header(name:String)=headers.entries.firstOrNull {it.key.equals(name,true)}?.value?.firstOrNull()
    private suspend fun wire(path:String,method:String="GET",body:JsonObject?=null,query:Map<String,String> = emptyMap(),headers:Map<String,String> = emptyMap(),max:Int=1048576):HttpResponse {
        if(System.currentTimeMillis()<retryAt)throw TransferFailure("RATE_LIMITED",retryAt-System.currentTimeMillis())
        val url=endpoint.origin+endpoint.pathScope.trimEnd('/')+path
        val binding=CredentialBinding(ref,PROTOCOL,endpoint)
        require(CredentialBindingValidator.mayUse(binding,PROTOCOL,url,endpoint.remoteProfile))
        val material=(secrets.read(binding) as? Outcome.Success)?.value ?: throw TransferFailure("UNAUTHORIZED")
        val r=try {material.use {
            val key=it.bytes.toString(Charsets.UTF_8);require(key.isNotBlank() && key.length<=8192 && key.all {c->c.code in 33..126})
            transport.execute(HttpRequest(url,method,mapOf("Authorization" to "Bearer $key","Accept" to "application/json","Content-Type" to "application/json","Cache-Control" to "no-store","User-Agent" to "PocketBotwin/1.0")+headers,body?.toString()?.toByteArray(),maxResponseBytes=max,queryParameters=query))
        }}catch(c:CancellationException){throw c}catch(_:Exception){throw TransferFailure("NETWORK")}
        if(r.status !in 200..299) {
            val code=when(r.status){401,403->"UNAUTHORIZED";404->"NOT_FOUND";409->"CONFLICT";410->"EXPIRED";429->"RATE_LIMITED";416->"RANGE_INVALID";507->"QUOTA";else->"SERVER"}
            var wait=0L
            if(r.status==429) {
                val h=r.header("Retry-After")
                wait=h?.toLongOrNull()?.coerceIn(1,604800)?.times(1000) ?: runCatching {(ZonedDateTime.parse(h,DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()-System.currentTimeMillis()).coerceIn(1000,604800000)}.getOrDefault(60000)
                retryAt=System.currentTimeMillis()+wait
            }
            throw TransferFailure(code,wait)
        }
        require(r.body.size<=max)
        return r
    }
    private suspend fun request(path:String,method:String="GET",body:JsonObject?=null,query:Map<String,String> = emptyMap()):JsonElement {
        val r=wire(path,method,body,query)
        val root=json.parseToJsonElement(r.text()).jsonObject
        if(root["ok"]!=JsonPrimitive(true))throw TransferFailure("INVALID_RESPONSE")
        return root.getValue("result")
    }
    private fun summary(v:TransferSummary) {
        id(v.id);require(v.inboxId==inbox && v.title.length<=800 && v.senderLabel.length<=480)
        Instant.parse(v.publishedAt);Instant.parse(v.expiresAt)
        require(v.attachmentCount in 0..10 && v.linkCount in 0..20 && v.totalBytes in 0..536870912)
    }
    override suspend fun capabilities():TransferCapabilities {
        val root=request("/capabilities").jsonObject
        require(root["apiVersion"]?.jsonPrimitive?.content=="1")
        val advertised=root["inboxes"] as? JsonArray
        if(advertised!=null)require(advertised.any {it.jsonObject["id"]?.jsonPrimitive?.content==inbox})
        val normalized=JsonObject(root+mapOf("apiVersion" to JsonPrimitive(1),"defaultInboxId" to (root["defaultInboxId"] ?: JsonPrimitive(inbox))))
        return json.decodeFromJsonElement<TransferCapabilities>(normalized).also {
        require(it.apiVersion==1 && it.limits.chunkBytes in 1..4194304 && it.limits.maxAttachmentBytes>0 && it.limits.maxDeliveryBytes>0 && it.limits.maxPageSize in 1..100)
    }
    }
    override suspend fun page(cursor:String?):TransferPage {
        val query=mutableMapOf("limit" to "100");cursor?.let {require(it.length<=2048);query["cursor"]=it}
        return json.decodeFromJsonElement<TransferPage>(request("/inboxes/${id(inbox)}/deliveries",query=query)).also {
            require(it.items.size<=100 && it.syncCursor.length in 1..2048 && (it.nextCursor?.length ?: 1) in 1..2048);it.items.forEach(::summary)
        }
    }
    override suspend fun changes(cursor:String):TransferChanges = json.decodeFromJsonElement<TransferChanges>(request("/inboxes/${id(inbox)}/changes",query=mapOf("cursor" to cursor,"limit" to "100"))).also {
        require(it.events.size<=100 && it.nextCursor.length in 1..2048)
        it.events.forEach {e->id(e.eventId);id(e.deliveryId);require(e.kind in setOf("created","deleted","expired"));e.summary?.let(::summary);if(e.kind=="created")require(e.summary?.id==e.deliveryId)}
    }
    override suspend fun detail(id:String):TransferDetail = json.decodeFromJsonElement<TransferDetail>(request("/deliveries/${id(id)}")).also {d->
        require(d.id==id && d.inboxId==inbox && d.state=="ready" && d.title.length<=800 && d.message.toByteArray().size<=32768)
        Instant.parse(d.publishedAt);Instant.parse(d.expiresAt)
        require(d.attachments.size<=10 && d.links.size<=20 && d.attachments.map {it.id}.distinct().size==d.attachments.size)
        d.attachments.forEach {a->id(a.id);require(a.byteLength in 0..268435456 && a.sha256.matches(Regex("[a-f0-9]{64}")) && a.filename.toByteArray().size<=255 && a.mediaType.length<=128 && a.mediaType.none(Char::isISOControl))}
        require(d.attachments.sumOf {it.byteLength}<=536870912)
        d.links.forEach {l->val uri=URI(l.url);require(l.url.toByteArray().size<=8192 && uri.scheme in setOf("https","http") && uri.host!=null && uri.userInfo==null && l.label.length<=800)}
    }
    override suspend fun register(device:String) {request("/inboxes/${id(inbox)}/devices/${id(device)}","PUT",buildJsonObject {put("platform","android");put("displayName","Pocket Botwin phone");put("pushToken",JsonNull);put("notificationsEnabled",false)})}
    override suspend fun receipt(device:String,value:TransferReceipt) {request("/deliveries/${id(value.deliveryId)}/receipts/${id(device)}","PUT",buildJsonObject {put("downloadedAttachmentIds",JsonArray(value.downloadedAttachmentIds.map {JsonPrimitive(id(it))}));put("opened",value.opened)})}
    override suspend fun delete(id:String,requestId:String) {request("/deliveries/${id(id)}/delete","POST",buildJsonObject {put("requestId",requestId)})}
    override suspend fun chunk(delivery:String,attachment:TransferAttachment,offset:Long,count:Int,etag:String?):TransferChunk {
        require(offset>=0 && count in 1..4194304 && offset+count<=attachment.byteLength)
        val headers=mutableMapOf("Range" to "bytes=$offset-${offset+count-1}","Accept" to "application/octet-stream");etag?.let {headers["If-Range"]=it}
        val r=wire("/deliveries/${id(delivery)}/attachments/${id(attachment.id)}/content",headers=headers,max=count)
        if(r.status!=206 || r.header("Content-Range")!="bytes $offset-${offset+count-1}/${attachment.byteLength}" || r.body.size!=count)throw TransferFailure("RANGE_INVALID")
        val returned=r.header("ETag")
        if(etag!=null && returned!=etag)throw TransferFailure("RANGE_INVALID")
        return TransferChunk(r.body,returned)
    }
}
